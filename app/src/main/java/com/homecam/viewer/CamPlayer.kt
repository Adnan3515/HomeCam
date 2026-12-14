package com.homecam.viewer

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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Calendar

/**
 * One video player, working the same way on the LAN and through the cloud.
 * Live view, playback, snapshot, recording to the phone, sound and two-way talk.
 */
class CamPlayer(
    private val ctx: Context,
    val camera: Camera,
    val route: Route,
    private val listener: Listener,
) {
    companion object {
        /** Cloud video quality already set per camera in this session. */
        private val levels = java.util.concurrent.ConcurrentHashMap<String, Int>()
    }

    interface Listener {
        fun onState(state: State, message: String = "")
        fun onRecording(active: Boolean, file: File?) {}
        fun onTalk(active: Boolean, message: String = "") {}
    }

    enum class State { CONNECTING, PLAYING, STOPPED, FAILED, NEED_CODE, FINISHED }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var player: EZPlayer? = null
    private var holder: SurfaceHolder? = null
    private var wantPlay: (() -> Unit)? = null
    private var hd = Prefs.hdDefault
    var isPlayback = false
        private set
    var soundOn = false
        private set
    var recordFile: File? = null
        private set
    var talking = false
        private set
    private var released = false
    /** LAN playback engine (the EZVIZ player only does live view on the LAN). */
    private var hik: HikPlayback? = null
    private val useHik get() = isPlayback && hik != null
    /** LAN live recorder (the EZVIZ player can't record on the LAN). */
    private var hikRec: HikRecorder? = null

    private val handler = Handler(Looper.getMainLooper()) { msg ->
        when (msg.what) {
            102, 205 -> listener.onState(State.PLAYING)                                  // play success
            103, 206, 208 -> {
                val code = msg.arg1
                if (route == Route.LOCAL && !hd && !isPlayback && !triedMain) {
                    // Some recorders have no sub-stream on a channel: retry with the main stream.
                    triedMain = true; hd = true; restart()
                } else listener.onState(State.FAILED, failText(code, msg.obj))
            }
            111, 112, 209, 210 -> listener.onState(State.NEED_CODE, "This camera's video is encrypted. Enter its verification code.")
            201 -> listener.onState(State.FINISHED)
            113 -> { talking = true; listener.onTalk(true) }
            114 -> { talking = false; listener.onTalk(false, "Two-way talk failed (${msg.arg1})") }
            115 -> { talking = false; listener.onTalk(false) }
        }
        true
    }
    private var triedMain = false

    private fun failText(code: Int, obj: Any?): String {
        val base = when (code) {
            400035, 400036, 380045 -> "Encrypted video – verification code is wrong"
            400901, 380121 -> "Camera is offline"
            380355, 400034 -> "No recording at this time"
            395416, 380209 -> "Too many people watching this camera"
            in 360000..369999 -> "Network problem talking to the device"
            else -> "Couldn't play"
        }
        return "$base (code $code)"
    }

    val canTalk get() = camera.supportTalk || route == Route.LOCAL

    private fun createPlayer(): EZPlayer? {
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
        p.setHandler(handler)
        holder?.let { p.setSurfaceHold(it) }
        return p
    }

    fun attach(h: SurfaceHolder?) {
        holder = h
        player?.setSurfaceHold(h)
        hik?.attach(h)
    }

    /** Starts live view. */
    fun playLive() {
        isPlayback = false
        start { it.startRealPlay() }
    }

    /** Plays a recording segment found by the record search. */
    fun playRecord(seg: RecordSegment, from: Calendar = seg.start) {
        isPlayback = true
        if (route == Route.LOCAL) { playLocal(from, endOfDay(from)); return }
        start { p ->
            when (val f = seg.cloudFile) {
                is EZDeviceRecordFile -> if (from == seg.start) p.startPlayback(f) else p.startPlayback(from, seg.end)
                is EZCloudRecordFile -> p.startPlayback(f)
                else -> p.startPlayback(from, endOfDay(from))
            }
        }
    }

    /** Plays recordings from a given time (LAN or cloud). */
    fun playAt(from: Calendar) {
        isPlayback = true
        if (route == Route.LOCAL) { playLocal(from, endOfDay(from)); return }
        start { it.startPlayback(from, endOfDay(from)) }
    }

    private fun playLocal(from: Calendar, to: Calendar) {
        listener.onState(State.CONNECTING)
        scope.launch {
            val err = withContext(Dispatchers.IO) {
                runCatching {
                    stopInternal()
                    val hp = hik ?: HikPlayback(camera.localChannel).also { hik = it }
                    hp.attach(holder)
                    hp.onFirstFrame = { handler.post { if (!released) listener.onState(State.PLAYING) } }
                    if (soundOn && !hp.soundOn) hp.toggleSound()
                    hp.start(from, to)
                }.getOrElse { it.message ?: "Playback failed" }
            }
            if (!released && err != null) listener.onState(State.FAILED, err)
        }
    }

    private fun endOfDay(c: Calendar) = (c.clone() as Calendar).apply {
        set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59)
    }

    private var lastStart: ((EZPlayer) -> Boolean)? = null

    private fun start(action: (EZPlayer) -> Boolean) {
        lastStart = action
        listener.onState(State.CONNECTING)
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    stopInternal()
                    if (route == Route.CLOUD && camera.cloudSerial != null) {
                        // 0 = fluent, 1 = balanced, 2 = HD
                        val level = if (hd) 2 else 0
                        val key = "${camera.cloudSerial}/${camera.cloudCameraNo}"
                        // A web request: only when the quality actually changes, not before every start.
                        if (levels[key] != level && runCatching { CloudApi.sdk.setVideoLevel(camera.cloudSerial, camera.cloudCameraNo, level) }.isSuccess)
                            levels[key] = level
                    }
                    val p = player ?: createPlayer().also { player = it } ?: return@runCatching false
                    action(p).also { if (soundOn) p.openSound() else p.closeSound() }
                }.onFailure { Log.w("CamPlayer", "start", it) }.getOrDefault(false)
            }
            if (released) return@launch
            if (!ok) listener.onState(
                State.FAILED,
                if (route == Route.LOCAL) LocalApi.lastError.ifEmpty { "Couldn't start video" } else "Couldn't start video"
            )
        }
    }

    private fun restart() {
        val a = lastStart ?: return
        scope.launch {
            withContext(Dispatchers.IO) { stopInternal(); player?.let { CloudApi.sdk.releasePlayer(it) }; player = null }
            start(a)
        }
    }

    fun setHd(value: Boolean) {
        if (hd == value) return
        hd = value
        triedMain = value
        // On the LAN the stream type is fixed when the player is created, so recreate it.
        restart()
    }

    val isHd get() = hd

    fun pause() = if (useHik) hik?.pause() else player?.pausePlayback()
    fun resume() = if (useHik) hik?.resume() else player?.resumePlayback()

    fun setSpeed(rate: EZConstants.EZPlaybackRate): Boolean? {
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
        val bmp = runCatching { if (useHik) hik?.snapshot() else player?.capturePicture() }.getOrNull() ?: return null
        return MediaStoreHelper.saveSnapshot(ctx, bmp, camera.name)
    }

    fun startRecording(): Boolean {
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
                    listener.onState(State.PLAYING, "")
                    android.widget.Toast.makeText(ctx, "Recording failed: ${rec.lastError}", android.widget.Toast.LENGTH_LONG).show()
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
        val p = player ?: return false
        val ok = runCatching { p.startVoiceTalk() }.getOrDefault(false)
        if (!ok) listener.onTalk(false, "Two-way talk not available")
        return ok
    }

    fun stopTalk() {
        runCatching { player?.stopVoiceTalk() }
        talking = false
        listener.onTalk(false)
    }

    private fun stopInternal() {
        hikRec?.let { rec -> hikRec = null; recordFile = null; rec.stop()?.let { finishRecording(null, it) } }
        hik?.let { h ->
            h.stopSaving()?.let { f -> recordFile = null; finishRecording(null, f) }
            h.stop()
        }
        val p = player ?: return
        runCatching { if (recordFile != null) p.stopLocalRecord() }
        runCatching { if (talking) p.stopVoiceTalk() }
        runCatching { p.stopRealPlay() }
        runCatching { p.stopPlayback() }
    }

    fun stop() {
        val p = player
        val wasRecording = recordFile != null
        val rec = if (useHik || hikRec != null) null else recordFile
        scope.launch {
            withContext(Dispatchers.IO) {
                stopInternal()
                if (rec != null && p != null) { recordFile = null; finishRecording(p, rec) }
            }
            if (wasRecording) listener.onRecording(false, rec)
            listener.onState(State.STOPPED)
        }
    }

    fun release() {
        released = true
        val p = player
        player = null
        // A recording made by the LAN recorder or LAN playback is finished by those, not the EZVIZ player.
        val rec = if (hikRec != null || useHik) null else recordFile
        recordFile = null
        val hp = hik
        hik = null
        val hr = hikRec
        hikRec = null
        // Run on a plain IO coroutine so release finishes even after the screen is gone.
        CoroutineScope(Dispatchers.IO).launch {
            hr?.stop()?.let { runCatching { finishRecording(null, it) } }
            if (hp != null) {
                hp.stopSaving()?.let { runCatching { finishRecording(null, it) } }
                hp.stop()
            }
            if (p != null) {
                runCatching { if (rec != null) p.stopLocalRecord() }
                runCatching { if (talking) p.stopVoiceTalk() }
                runCatching { p.stopRealPlay() }
                runCatching { p.stopPlayback() }
                if (rec != null) runCatching { finishRecording(p, rec) }
                runCatching { p.setSurfaceHold(null) }
                runCatching { CloudApi.sdk.releasePlayer(p) }
            }
        }
        handler.removeCallbacksAndMessages(null)
    }
}
