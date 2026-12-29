package com.afcam.viewer

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.SurfaceHolder
import com.videogo.openapi.EZConstants
import com.videogo.openapi.EZPlayer
import com.videogo.openapi.bean.EZCloudRecordFile
import com.videogo.openapi.bean.EZDeviceRecordFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.Calendar

/**
 * One video player, working the same way on the LAN and through the cloud.
 * Live view, playback, snapshot, recording to the phone, sound and two-way talk.
 *
 * Starting and reloading: every start is an "attempt" ([begin]). It stops the old session completely, then goes
 * through the real steps of [LoadStage]. [watch] looks at what really arrives (data from the recorder, frames
 * drawn on the screen). If an attempt fails or a running video stops, only this camera is started again, after
 * the waits in [RetryPolicy]; when those are used up it stays failed until [reload].
 */
class CamPlayer(
    private val ctx: Context,
    val camera: Camera,
    val route: Route,
    private val listener: Listener,
    /** One of several small windows: always the light preview stream, started in order with the others. */
    val small: Boolean = false,
) {
    companion object {
        /** Cloud video quality already set per camera in this session. */
        private val levels = java.util.concurrent.ConcurrentHashMap<String, Int>()
        /** EZVIZ says this quality is already set: no need to ask for it again before playing. */
        fun levelIs(serial: String, no: Int, level: Int) { levels["$serial/$no"] = level }
        /** A quality change that takes longer than this is shown as loading; until then the last picture stays. */
        private const val QUIET_MS = 3_000L
        /** Automatic reloads start at most two at a time, so a recorder that just came back isn't flooded. */
        private val retryGate = Semaphore(2)
        private const val LOCAL_TIMEOUT = 20_000L
        private const val CLOUD_TIMEOUT = 35_000L
        /** This long without trouble counts as recovered: the next failure gets the full number of tries again. */
        private const val HEALTHY_MS = 30_000L
        private fun now() = android.os.SystemClock.elapsedRealtime()
    }

    interface Listener {
        fun onState(state: State, message: String = "")
        /** A start-up step was really reached. [LoadStage.READY] = the first picture is on the screen. */
        fun onProgress(stage: LoadStage) {}
        /** The picture stands still while video is on its way. */
        fun onBuffering(on: Boolean) {}
        /** The quality changed, by the user or automatically. */
        fun onQuality() {}
        fun onRecording(active: Boolean, file: File?) {}
        fun onTalk(active: Boolean, message: String = "") {}
    }

    /** RETRYING = waiting before an automatic reload; the message says how long and which try. */
    enum class State { CONNECTING, PLAYING, STOPPED, FAILED, RETRYING, NEED_CODE, FINISHED }

    var state = State.STOPPED
        private set
    private fun tell(s: State, message: String = "") { state = s; listener.onState(s, message) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var player: EZPlayer? = null
    private var holder: SurfaceHolder? = null
    private var hd = false
    /** HD / SD chosen for this video by the user; null = automatic. */
    var fixedHd: Boolean? = null
        private set
    private val rule = QualityRule(if (route == Route.LOCAL) 10_000L else 20_000L)
    /** An automatic quality change is under way: the old picture stays until the new one is there. */
    private var quiet = false
    private var noPreview = false
    private var fps = 0
    /** Pictures since the last call (about one second). */
    fun takeFps(): Int { val n = fps; fps = 0; return n }
    var buffering = false
        private set
    private var beganAt = 0L
    private var inGate = false
    var isPlayback = false
        private set
    var soundOn = false
        private set
    var recordFile: File? = null
        private set
    var talking = false
        private set
    @Volatile private var released = false
    private val main = Handler(Looper.getMainLooper())
    /** LAN playback engine (the EZVIZ player only does live view on the LAN). */
    private var hik: HikPlayback? = null
    private val useHik get() = isPlayback && hik != null
    /** LAN live recorder (the EZVIZ player can't record on the LAN). */
    private var hikRec: HikRecorder? = null

    // ---- attempts ----
    /** What to play; used again by every reload. */
    private sealed class Want {
        object Live : Want()
        class Rec(val seg: RecordSegment?, val from: Calendar) : Want()
    }
    private var want: Want? = null
    /** Number of the current attempt: anything still arriving from an older one is ignored. */
    @Volatile private var gen = 0
    private val engine = Mutex()
    private val retry = RetryPolicy()
    private var stage: LoadStage? = null
    private var loading = false
    /** The stream request was sent; frames and data before this belong to the previous session. */
    @Volatile private var opened = false
    @Volatile private var framesSeen = 0
    @Volatile private var lastFrameAt = 0L
    private var lastDataAt = 0L
    private var lastFlow = 0L
    private var paused = false
    private var lastPosition = 0L
    private var watchJob: Job? = null
    private var retryJob: Job? = null
    /** End of the day's last recording (ms): video stopping there is the normal end, not a failure. */
    var recordingsEnd = 0L

    private fun advance(g: Int, s: LoadStage) {
        if (released || g != gen || !loading) return
        val cur = stage
        if (cur != null && s.percent <= cur.percent) return
        stage = s
        if (!quiet) listener.onProgress(s)
        if (s == LoadStage.READY) {
            loading = false; leaveGate()
            if (!quiet && !small && holder != null) NetPerf.started(now() - beganAt)
            quiet = false
            tell(State.PLAYING)
        }
    }

    /** Called by the video window each time a picture is really drawn. */
    fun frameShown() {
        if (!opened) return
        val t = now()
        if (!loading && !paused && t - lastFrameAt > 1_000) NetPerf.froze(t - lastFrameAt)
        lastFrameAt = t
        framesSeen++; fps++
        if (buffering && hik?.buffering != true) { buffering = false; listener.onBuffering(false) }
        if (loading && (framesSeen >= 3 || (stage ?: LoadStage.CONNECTING) >= LoadStage.RECEIVING)) advance(gen, LoadStage.READY)
    }

    /** SDK messages of one attempt. */
    private fun handlerFor(g: Int) = Handler(Looper.getMainLooper()) { msg ->
        if (!released && g == gen) when (msg.what) {
            127, 219 -> advance(g, LoadStage.RECEIVING)                              // connected to the device
            102, 205 -> advance(g, LoadStage.RENDERING)                              // the SDK started playing
            103, 206, 208 -> {
                val code = msg.arg1
                if (route == Route.LOCAL && !hd && !isPlayback && !triedMain) {
                    // Some recorders have no sub-stream on a channel: retry with the main stream.
                    triedMain = true; noPreview = true; hd = true; begin()
                } else attemptFailed(g, failText(code), code !in FINAL_CODES)
            }
            111, 112, 209, 210 -> {
                endAttempt(); stopLater()
                tell(State.NEED_CODE, "Verification Code Required. This camera's video is encrypted.")
            }
            201 -> { endAttempt(); tell(State.FINISHED) }
            113 -> { talking = true; listener.onTalk(true) }
            114 -> { talking = false; listener.onTalk(false, "Talk Failed (${msg.arg1})") }
            115 -> { talking = false; listener.onTalk(false) }
        }
        true
    }
    private var triedMain = false
    /** Trying again can't fix these: wrong verification code, or nothing recorded at this time. */
    private val FINAL_CODES = setOf(400035, 400036, 380045, 380355, 400034)

    private fun failText(code: Int): String {
        val base = when (code) {
            400035, 400036, 380045 -> "Verification Code Incorrect. Check The Recorder's Label."
            400901, 380121 -> "Camera Offline. Check Its Power And Network."
            380355, 400034 -> "Playback Unavailable. Select Another Time."
            395416, 380209 -> "Video Unavailable. Too Many Viewers Are Connected."
            in 360000..369999 -> "Video Unavailable. Check The Network Connection."
            else -> "Video Unavailable"
        }
        return "$base (code $code)"
    }

    val canTalk get() = Access.owner && (camera.supportTalk || route == Route.LOCAL)

    private fun createPlayer(g: Int): EZPlayer? {
        val sdk = CloudApi.sdk
        val p = when (route) {
            Route.LOCAL -> {
                // From the recorder, or straight from the camera if it's blocked on the recorder.
                val (uid, ch) = LocalApi.liveTarget(camera) ?: return null
                sdk.createPlayerWithUserId(uid, ch, if (hd) 1 else 2)
            }
            Route.CLOUD -> {
                val serial = camera.cloudSerial ?: return null
                sdk.createPlayer(serial, camera.cloudCameraNo).also { pl ->
                    val code = Prefs.codeFor(serial)
                    if (code.isNotEmpty()) pl.setPlayVerifyCode(code)
                }
            }
            Route.NONE -> null
        } ?: return null
        p.setHandler(handlerFor(g))
        holder?.let { p.setSurfaceHold(it) }
        return p
    }

    fun attach(h: SurfaceHolder?) {
        holder = h
        player?.setSurfaceHold(h)
        hik?.attach(h)
        if (h != null) lastFrameAt = now()     // visible again: judge from now on
    }

    /** Starts live view. */
    fun playLive() = play(Want.Live)

    /** Plays a recording segment found by the record search. */
    fun playRecord(seg: RecordSegment, from: Calendar = seg.start) = play(Want.Rec(seg, from))

    /** Plays recordings from a given time (LAN or cloud). */
    fun playAt(from: Calendar) = play(Want.Rec(null, from))

    private fun play(w: Want) {
        want = w
        isPlayback = w is Want.Rec
        lastPosition = 0L
        retry.reset()
        hd = if (small) false else fixedHd ?: NetPerf.startHd(route)
        listener.onQuality()
        NetPerf.opened(this)
        listenForNetwork()
        begin()
    }

    private var networkJob: Job? = null
    /** The network came back: a camera that had given up gets a new chance at once. */
    private fun listenForNetwork() {
        if (networkJob != null) return
        networkJob = scope.launch { Connection.restored.collect { if (state == State.FAILED && mayRetry) reload() } }
    }
    private var mayRetry = false

    /** Hard reload by the user: closes this camera's session, frees it, and connects again from scratch. */
    fun reload() {
        if (released || want == null) return
        retry.reset()
        begin(checkSession = true)
    }

    private fun endOfDay(c: Calendar) = (c.clone() as Calendar).apply {
        set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59)
    }

    private fun endAttempt() {
        loading = false; leaveGate()
        if (buffering) { buffering = false; listener.onBuffering(false) }
        watchJob?.cancel(); watchJob = null
        retryJob?.cancel(); retryJob = null
    }

    private fun leaveGate() { if (inGate) { inGate = false; NetPerf.gate.leave() } }

    /** Frees the recorder's stream while this camera waits or has failed. */
    private fun stopLater() {
        opened = false
        scope.launch { withContext(Dispatchers.IO) { engine.withLock { stopEngine() } } }
    }

    /** One complete start. [checkSession]: also make sure the recorder login is still valid. */
    private fun begin(checkSession: Boolean = false, automatic: Boolean = false, silent: Boolean = false) {
        val w = want ?: return
        val g = ++gen
        endAttempt()
        opened = false; framesSeen = 0; stage = null; paused = false
        loading = true; quiet = silent; beganAt = now()
        if (!silent) tell(State.CONNECTING)
        advance(g, LoadStage.CONNECTING)
        if (small && w is Want.Live) NetPerf.gate.enter {
            // Its turn came; by then the window may be gone or showing something else.
            if (g != gen || released) NetPerf.gate.leave() else { inGate = true; open(g, w, checkSession, automatic) }
        } else open(g, w, checkSession, automatic)
    }

    private fun open(g: Int, w: Want, checkSession: Boolean, automatic: Boolean) {
        val wasRecording = recordFile != null
        // Reloading a recording continues where it stopped.
        val from = (w as? Want.Rec)?.let { r ->
            if (lastPosition > r.from.timeInMillis) Calendar.getInstance().apply { timeInMillis = lastPosition } else r.from
        }
        fun step(s: LoadStage) { main.post { advance(g, s) } }
        watch(g)
        scope.launch {
            val err = withContext(Dispatchers.IO) {
                engine.withLock {
                    if (g != gen) return@withLock null
                    val out = runCatching { stopEngine() }.getOrNull()
                    if (wasRecording) main.post { if (!released) listener.onRecording(false, out) }
                    val open = { runCatching { openStream(g, w, from, checkSession, ::step) }.onFailure { Log.w("CamPlayer", "start", it) }
                        .getOrElse { it.message ?: "Video Unavailable" } }
                    if (automatic) retryGate.withPermit { open() } else open()
                }
            }
            if (!released && g == gen && err != null) attemptFailed(g, err, !LocalApi.loginRejected && err != Access.DENIED)
        }
    }

    /** Runs on an IO thread. Returns an error text or null. */
    private fun openStream(g: Int, w: Want, from: Calendar?, checkSession: Boolean, step: (LoadStage) -> Unit): String? {
        step(LoadStage.AUTHENTICATING)
        when (route) {
            Route.LOCAL -> {
                if (checkSession) LocalApi.renewDeadSession()
                if (LocalApi.login() < 0) return LocalApi.lastError.ifEmpty { "Recorder Login Failed" }
            }
            Route.CLOUD -> if (!CloudApi.ensureToken()) return CloudApi.lastError.ifEmpty { "Cloud Connection Failed. Check Your EZVIZ Setup." }
            Route.NONE -> return "Disconnected. Check The Connection."
        }
        if (!(if (w is Want.Live) Access.live(camera) else Access.playback(camera))) return Access.DENIED
        step(LoadStage.OPENING)
        if (w is Want.Rec && route == Route.LOCAL) {
            // Asked for exactly the beginning of a recording, the recorder first sends the end of the one before, which
            // can't be shown: seconds of waiting for nothing. One second later it starts with the right picture.
            val seg = w.seg
            val start = if (seg != null && from == seg.start && seg.end.timeInMillis - seg.start.timeInMillis > 5_000)
                (seg.start.clone() as Calendar).apply { add(Calendar.SECOND, 1) } else from!!
            val hp = HikPlayback(camera.localChannel).also { hik = it }
            hp.attach(holder)
            hp.onReceiving = { step(LoadStage.RECEIVING) }
            hp.onFirstFrame = { step(LoadStage.RENDERING) }
            if (soundOn) hp.toggleSound()
            markOpened()
            return hp.start(start, endOfDay(start))
        }
        hik = null
        if (route == Route.CLOUD && camera.cloudSerial != null) {
            // 0 = fluent, 1 = balanced, 2 = HD
            val level = if (hd) 2 else 0
            val key = "${camera.cloudSerial}/${camera.cloudCameraNo}"
            // A web request: only when the quality actually changes, not before every start.
            if (levels[key] != level && runCatching { CloudApi.sdk.setVideoLevel(camera.cloudSerial, camera.cloudCameraNo, level) }.isSuccess)
                levels[key] = level
        }
        val p = createPlayer(g) ?: return if (route == Route.LOCAL) LocalApi.lastError.ifEmpty { "Video Unavailable" } else "Video Unavailable"
        player = p
        markOpened()
        val ok = if (w is Want.Rec) startRecord(p, w.seg, from!!) else p.startRealPlay()
        if (ok) { if (soundOn) p.openSound() else p.closeSound() }
        return if (ok) null else "Video Unavailable"
    }

    private fun markOpened() { lastFlow = flow(); opened = true }

    private fun startRecord(p: EZPlayer, seg: RecordSegment?, from: Calendar): Boolean = when (val f = seg?.cloudFile) {
        is EZDeviceRecordFile -> if (from == seg.start) p.startPlayback(f) else p.startPlayback(from, seg.end)
        is EZCloudRecordFile -> p.startPlayback(f)
        else -> p.startPlayback(from, endOfDay(from))
    }

    /** A number that changes whenever video data arrives. */
    private fun flow(): Long = hik?.lastDataAt ?: runCatching { player?.streamFlow ?: 0L }.getOrDefault(0L)

    /** Watches one attempt: data arriving, pictures drawn, and time limits. */
    private fun watch(g: Int) {
        var t0 = now()
        lastFrameAt = t0; lastDataAt = t0
        watchJob = scope.launch {
            var readyAt = 0L
            judgedAt = t0
            while (isActive && g == gen) {
                delay(if (loading) 100 else 500)
                val t = now()
                if (opened) {
                    val f = flow()
                    if (f != lastFlow) { lastFlow = f; lastDataAt = t; advance(g, LoadStage.RECEIVING) }
                }
                if (isPlayback && !loading) osdTime()?.timeInMillis?.let { if (it > 0) lastPosition = it }
                if (loading) {
                    if (holder == null) t0 += 100      // hidden window: nothing can be drawn, so don't count this time
                    if (inGate && t - t0 > 4_000) leaveGate()          // a slow camera doesn't hold up the others
                    if (quiet && t - beganAt > QUIET_MS) { quiet = false; tell(State.CONNECTING); stage?.let { listener.onProgress(it) } }
                    if (t - t0 > (if (route == Route.CLOUD) CLOUD_TIMEOUT else LOCAL_TIMEOUT)) {
                        attemptFailed(g, if ((stage ?: LoadStage.CONNECTING) < LoadStage.RECEIVING) "Video Unavailable. The Camera Did Not Answer." else "No Video Received", true)
                        return@launch
                    }
                    continue
                }
                if (readyAt == 0L) { readyAt = t; judgedAt = t }
                if (!paused && holder != null) {
                    val still = t - lastFrameAt
                    if (isPlayback && Prefs.playbackBuffer) hik?.keepSmooth(still)
                    if (!buffering && (still > 1_200 || hik?.buffering == true) && !(isPlayback && atEnd())) { buffering = true; listener.onBuffering(true) }
                    if (adapt(t, still)) return@launch
                }
                if (t - readyAt > HEALTHY_MS && retry.used > 0) retry.reset()
                if (!paused && StallRule.stalled(t, lastFrameAt, lastDataAt, holder != null)) {
                    if (isPlayback && atEnd()) { endAttempt(); tell(State.FINISHED) }
                    else { NetPerf.froze(t - lastFrameAt); attemptFailed(g, "Video Stopped", true) }
                    return@launch
                }
            }
        }
    }

    private var judgedAt = 0L
    /** Automatic quality of a large live video. True = this attempt ended, because another quality is being started. */
    private fun adapt(t: Long, still: Long): Boolean {
        val since = t - judgedAt; judgedAt = t
        if (small || isPlayback || fixedHd != null || !Prefs.autoQuality || noPreview) return false
        val step = rule.tick(t, if (still > 1_000) since else 0L, hd, !hd && NetPerf.mayGoUp(route))
        if (hd && rule.proven(t)) NetPerf.hdProven(route)
        // Changing the stream would cut a recording or a conversation.
        if (step == QualityRule.Step.STAY || talking || (recordFile != null && hikRec == null)) return false
        hd = step == QualityRule.Step.UP
        if (!hd) NetPerf.hdFailed(route)
        Log.i("CamPlayer", "camera ${camera.index}: now ${if (hd) "HD" else "SD"}, ${NetPerf.profile}")
        listener.onQuality()
        begin(silent = true)
        return true
    }

    private fun atEnd() = hik?.allSent() == true || (recordingsEnd > 0 && lastPosition >= recordingsEnd - 20_000L)

    private fun attemptFailed(g: Int, message: String, canRetry: Boolean) {
        if (released || g != gen) return
        mayRetry = canRetry
        // HD was too much for this network: go on with the light stream.
        if (canRetry && hd && !small && !isPlayback && fixedHd == null && Prefs.autoQuality && !noPreview) {
            hd = false; NetPerf.hdFailed(route); listener.onQuality()
            if (quiet) { begin(silent = true); return }
        }
        quiet = false
        if (canRetry && !Connection.networkUp(route)) {
            // No network: waiting costs nothing, so no try is used up. The network that comes back decides.
            endAttempt(); stopLater()
            tell(State.RETRYING, "${if (route == Route.LOCAL) "Wi-Fi" else "Network"} Unavailable\nContinues When It Is Back")
            retryJob = scope.launch {
                while (!Connection.networkUp(route)) delay(300)
                delay(500); retryJob = null
                begin(checkSession = true, automatic = true)
            }
            return
        }
        val wait = if (canRetry) retry.next() else null
        endAttempt()
        stopLater()
        if (wait == null) {
            tell(State.FAILED, if (canRetry) "${message.trimEnd('.')}. Tried ${retry.max} more times." else message)
            return
        }
        Log.i("CamPlayer", "camera ${camera.index}: $message - reload ${retry.used}/${retry.max} in $wait s")
        retryJob = scope.launch {
            for (s in wait downTo 1) {
                tell(State.RETRYING, "$message\nReconnecting In $s s (${retry.used} Of ${retry.max})")
                if (withTimeoutOrNull(1000) { Connection.restored.first() } != null) break       // the network is back
            }
            retryJob = null
            begin(checkSession = true, automatic = true)
        }
    }

    /** HD or SD for this video, whatever the network does; null = automatic again. */
    fun setHd(value: Boolean?) {
        fixedHd = value
        val to = value ?: NetPerf.startHd(route)
        if (hd == to) { listener.onQuality(); return }
        hd = to
        triedMain = to
        listener.onQuality()
        // On the LAN the stream type is fixed when the player is created, so start again.
        if (want != null && state != State.STOPPED) { retry.reset(); begin(silent = state == State.PLAYING) }
    }

    val isHd get() = hd

    /** Orders to the recorder, one after the other, away from the screen's thread: each waits for an answer. */
    private fun order(then: () -> Unit = {}, what: () -> Unit) {
        val g = gen
        scope.launch { withContext(Dispatchers.IO) { engine.withLock { if (g == gen) runCatching(what) } }; if (!released) then() }
    }

    fun pause() { paused = true; order { if (useHik) hik?.pause() else player?.pausePlayback() } }
    fun resume() = order(then = { lastFrameAt = now(); lastDataAt = now(); paused = false }) { if (useHik) hik?.resume() else player?.resumePlayback() }

    /** [done] gets whether it worked. */
    fun setSpeed(rate: EZConstants.EZPlaybackRate, done: (Boolean) -> Unit = {}) { var ok = false; order(then = { done(ok) }) { ok = speed(rate) == true } }

    private fun speed(rate: EZConstants.EZPlaybackRate): Boolean? {
        if (useHik) {
            val step = when (rate) {
                EZConstants.EZPlaybackRate.EZ_PLAYBACK_RATE_4_1 -> -2
                EZConstants.EZPlaybackRate.EZ_PLAYBACK_RATE_2_1 -> -1
                EZConstants.EZPlaybackRate.EZ_PLAYBACK_RATE_2 -> 1
                EZConstants.EZPlaybackRate.EZ_PLAYBACK_RATE_4 -> 2
                EZConstants.EZPlaybackRate.EZ_PLAYBACK_RATE_8 -> 3
                EZConstants.EZPlaybackRate.EZ_PLAYBACK_RATE_16 -> 4
                else -> 0
            }
            return hik?.setSpeed(step)
        }
        return player?.setPlaybackRate(rate)
    }

    fun osdTime(): Calendar? = runCatching { if (useHik) hik?.osdTime() else player?.osdTime }.getOrNull()

    fun toggleSound(): Boolean {
        if (useHik) { soundOn = hik!!.toggleSound(); return soundOn }
        val p = player ?: return false
        soundOn = !soundOn
        if (soundOn) p.openSound() else p.closeSound()
        return soundOn
    }

    fun snapshot(): File? {
        if (!Access.owner) return null
        val bmp = runCatching { if (useHik) hik?.snapshot() else player?.capturePicture() }.getOrNull() ?: return null
        return MediaStoreHelper.saveSnapshot(ctx, bmp, camera.name)
    }

    fun startRecording(): Boolean {
        if (!Access.owner) return false
        if (route == Route.LOCAL && !isPlayback) {
            val f = MediaStoreHelper.newVideoFile(ctx, camera.name)
            val rec = HikRecorder(camera, mainStream = true)
            recordFile = f
            listener.onRecording(true, f)
            scope.launch {
                val ok = withContext(Dispatchers.IO) { rec.start(f) }
                if (ok) hikRec = rec
                else {
                    recordFile = null
                    listener.onRecording(false, null)
                    android.widget.Toast.makeText(ctx, "Unable To Save Recording. ${rec.lastError}", android.widget.Toast.LENGTH_LONG).show()
                }
            }
            return true
        }
        if (useHik) {
            val f = MediaStoreHelper.newVideoFile(ctx, camera.name)
            val ok = hik!!.startSaving(f)
            if (ok) { recordFile = f; listener.onRecording(true, f) }
            return ok
        }
        val p = player ?: return false
        val f = MediaStoreHelper.newVideoFile(ctx, camera.name)
        val ok = p.startLocalRecordWithFile(f.absolutePath)
        if (ok) { recordFile = f; listener.onRecording(true, f) }
        return ok
    }

    fun stopRecording() {
        hikRec?.let { rec ->
            hikRec = null
            recordFile = null
            scope.launch {
                val out = withContext(Dispatchers.IO) { rec.stop()?.let { finishRecording(null, it) } }
                listener.onRecording(false, out)
            }
            return
        }
        if (useHik) {
            val f = hik!!.stopSaving() ?: return
            recordFile = null
            scope.launch {
                val out = withContext(Dispatchers.IO) { finishRecording(null, f) }
                listener.onRecording(false, out)
            }
            return
        }
        val p = player ?: return
        val f = recordFile ?: return
        p.stopLocalRecord()
        recordFile = null
        scope.launch {
            val out = withContext(Dispatchers.IO) { finishRecording(p, f) }
            listener.onRecording(false, out)
        }
    }

    /** The SDK may write MPEG-PS; convert that to MP4 so any phone player can open it. */
    private fun finishRecording(p: EZPlayer?, f: File): File {
        if (!f.exists() || f.length() < 4) { Log.w("CamPlayer", "recording missing: $f"); return f }
        val head = f.inputStream().use { ByteArray(4).also { b -> it.read(b) } }
        val isPs = (head[0] == 0.toByte() && head[1] == 0.toByte() && head[2] == 1.toByte() && head[3] == 0xBA.toByte()) ||
            String(head, Charsets.US_ASCII) == "IMKH"   // Hikvision file header + MPEG-PS
        var result = f
        if (isPs) {
            val mp4 = File(f.parentFile, f.nameWithoutExtension + "_c.mp4")
            val conv = p ?: runCatching { EZPlayer() }.onFailure { Log.w("CamPlayer", "EZPlayer()", it) }.getOrNull()
            if (conv != null && runCatching { conv.tryTransPsToMp4(f.absolutePath, mp4.absolutePath) }.getOrDefault(false) && mp4.length() > 0) {
                f.delete(); mp4.renameTo(f); result = f
            } else {
                // Couldn't convert: keep it as MPEG-PS, which VLC and most players open.
                mp4.delete()
                val mpg = File(f.parentFile, f.nameWithoutExtension + ".mpg")
                if (f.renameTo(mpg)) result = mpg
            }
        }
        Log.i("CamPlayer", "recording saved: ${result.name} ${result.length()} bytes, ps=$isPs head=${head.joinToString(" ") { "%02x".format(it) }}")
        MediaStoreHelper.publish(ctx, result, isVideo = true)
        return result
    }

    fun startTalk(): Boolean {
        if (!Access.owner) return false
        val p = player ?: return false
        val ok = runCatching { p.startVoiceTalk() }.getOrDefault(false)
        if (!ok) listener.onTalk(false, "Talk Unavailable")
        return ok
    }

    fun stopTalk() {
        runCatching { player?.stopVoiceTalk() }
        talking = false
        listener.onTalk(false)
    }

    /** Blocking. Stops and frees everything of this camera; returns the recording that was being made, if any. */
    private fun stopEngine(): File? {
        var out: File? = null
        hikRec?.let { rec -> hikRec = null; recordFile = null; out = rec.stop()?.let { finishRecording(null, it) } }
        hik?.let { h ->
            hik = null
            h.stopSaving()?.let { f -> recordFile = null; out = finishRecording(null, f) }
            h.onReceiving = null; h.onFirstFrame = null
            h.stop()
        }
        val p = player ?: return out
        player = null
        val rec = recordFile
        recordFile = null
        if (rec != null) runCatching { p.stopLocalRecord() }
        if (talking) { runCatching { p.stopVoiceTalk() }; talking = false; main.post { if (!released) listener.onTalk(false) } }
        runCatching { p.stopRealPlay() }
        runCatching { p.stopPlayback() }
        if (rec != null) out = runCatching { finishRecording(p, rec) }.getOrNull()
        runCatching { p.setSurfaceHold(null) }
        runCatching { CloudApi.sdk.releasePlayer(p) }
        return out
    }

    fun stop() {
        gen++
        endAttempt()
        opened = false
        val wasRecording = recordFile != null
        scope.launch {
            val out = withContext(Dispatchers.IO) { engine.withLock { stopEngine() } }
            if (released) return@launch
            if (wasRecording) listener.onRecording(false, out)
        }
        NetPerf.closed(this)
        tell(State.STOPPED)
    }

    fun release() {
        released = true
        gen++
        NetPerf.closed(this); networkJob?.cancel()
        endAttempt()
        opened = false
        main.removeCallbacksAndMessages(null)
        // Run on a plain IO coroutine so release finishes even after the screen is gone.
        CoroutineScope(Dispatchers.IO).launch { engine.withLock { runCatching { stopEngine() } } }
    }
}
