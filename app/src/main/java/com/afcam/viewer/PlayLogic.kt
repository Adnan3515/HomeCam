package com.afcam.viewer

// Plain logic used by the player and the video windows. No Android classes, so it can be unit-tested.

/** The real steps of starting a video. The percentage shown to the user only moves when the step is really reached. */
enum class LoadStage(val percent: Int, val label: String) {
    CONNECTING(10, "Connecting"),
    AUTHENTICATING(30, "Signing In"),
    OPENING(50, "Opening Video"),
    RECEIVING(75, "Receiving Video"),
    RENDERING(90, "Showing Video"),
    READY(100, "Ready"),
}

/** How long to wait before each automatic reload. Ends after [delaysSec] is used up, so it can never loop forever. */
class RetryPolicy(private val delaysSec: List<Int> = listOf(2, 5, 10, 20, 40)) {
    var used = 0
        private set
    val max get() = delaysSec.size
    /** Seconds to wait before the next try, or null when the limit is reached. */
    fun next(): Int? = delaysSec.getOrNull(used)?.also { used++ }
    fun reset() { used = 0 }
}

/** Decides from real activity (frames drawn, data received) whether a running video has stopped. Times in ms. */
object StallRule {
    const val NO_DATA_MS = 8_000L
    const val NO_FRAME_MS = 15_000L

    fun stalled(now: Long, lastFrameAt: Long, lastDataAt: Long, onScreen: Boolean): Boolean {
        if (!onScreen) return false                       // nothing is drawn while hidden, so nothing can be judged
        val noFrame = now - lastFrameAt
        return (noFrame > NO_DATA_MS && now - lastDataAt > NO_DATA_MS) || noFrame > NO_FRAME_MS
    }
}

/** Digital zoom of one video window: scale and position, always keeping the window filled with video. */
class ZoomState(val maxScale: Float = 6f) {
    var scale = 1f
        private set
    var tx = 0f
        private set
    var ty = 0f
        private set
    private var w = 0f
    private var h = 0f
    val zoomed get() = scale > 1.01f

    /** The window changed size (e.g. rotation): keep the same part of the picture in the middle. */
    fun resize(nw: Float, nh: Float) {
        if (nw <= 0f || nh <= 0f) return
        if (w > 0f && h > 0f) { tx = tx / w * nw; ty = ty / h * nh }
        w = nw; h = nh
        clamp()
    }

    /** Zooms by [factor], keeping the point ([fx], [fy]) under the fingers. */
    fun zoomBy(factor: Float, fx: Float = w / 2, fy: Float = h / 2) {
        if (factor <= 0f || factor.isNaN()) return
        val s = (scale * factor).coerceIn(1f, maxScale)
        val k = s / scale
        tx = fx - (fx - tx) * k
        ty = fy - (fy - ty) * k
        scale = s
        if (!zoomed) reset() else clamp()
    }

    fun pan(dx: Float, dy: Float) {
        if (!zoomed) return
        tx += dx; ty += dy
        clamp()
    }

    fun reset() { scale = 1f; tx = 0f; ty = 0f }

    private fun clamp() {
        tx = tx.coerceIn(w * (1 - scale), 0f)
        ty = ty.coerceIn(h * (1 - scale), 0f)
    }
}

/** How the active network performs. It decides stream quality and how much is opened at once, never which network is used. */
enum class Profile(val label: String, val tilesAtOnce: Int) { HIGH("High Performance", 6), BALANCED("Balanced", 3), LOW("Low Bandwidth", 2) }

object ProfileRule {
    /**
     * Picks a profile from measurements: [latencyMs] (null = unknown), and, for the last minute of watching, how long
     * pictures stood still ([frozenMs]) and how often ([freezes]). Signal bars aren't used: they say little about speed.
     */
    fun pick(latencyMs: Int?, frozenMs: Long, freezes: Int, local: Boolean): Profile = when {
        frozenMs >= 6_000 || freezes >= 5 || (latencyMs ?: 0) > 500 -> Profile.LOW
        frozenMs < 1_500 && freezes <= 1 && (latencyMs ?: if (local) 0 else 999) <= (if (local) 80 else 150) -> Profile.HIGH
        else -> Profile.BALANCED
    }
}

/**
 * Automatic quality of one large video. Goes down as soon as the picture really stands still, and up again only
 * after a quiet time that doubles with every failed try, so it can't keep jumping between the two.
 */
class QualityRule(private val firstUpMs: Long) {
    enum class Step { STAY, DOWN, UP }
    private val bad = ArrayDeque<Pair<Long, Long>>()
    private var cleanSince = -1L
    private var hdSince = -1L

    /** Call regularly. [stillMs] = how long the picture has been standing still since the last call. */
    fun tick(now: Long, stillMs: Long, hd: Boolean, mayGoUp: Boolean, upAfterMs: Long = firstUpMs): Step {
        if (cleanSince < 0) cleanSince = now
        if (stillMs > 0) { bad += now to stillMs; cleanSince = now }
        while (bad.isNotEmpty() && now - bad.first().first > WINDOW_MS) bad.removeFirst()
        if (!hd) hdSince = -1 else if (hdSince < 0) hdSince = now
        return when {
            hd && bad.sumOf { it.second } >= DOWN_MS -> { restart(now); Step.DOWN }
            !hd && mayGoUp && now - cleanSince >= upAfterMs -> { restart(now); Step.UP }
            else -> Step.STAY
        }
    }
    /** HD has run for a while without trouble. */
    fun proven(now: Long) = hdSince >= 0 && now - hdSince > 120_000 && bad.isEmpty()
    private fun restart(now: Long) { bad.clear(); cleanSince = now; hdSince = -1 }

    companion object { const val WINDOW_MS = 20_000L; const val DOWN_MS = 2_500L }
}

/** How long to stay away from HD after it failed: 1, 2, 4, 8, then 10 minutes. */
class HdBackoff {
    private var fails = 0
    private var until = 0L
    fun failed(now: Long) { until = now + minutes[fails.coerceAtMost(minutes.lastIndex)] * 60_000L; fails++ }
    fun proven() { fails = 0; until = 0 }
    fun allowed(now: Long) = now >= until
    private companion object { val minutes = listOf(1, 2, 4, 8, 10) }
}

/** Lets only so many camera tiles start at the same time, in the order they asked. Use from one thread. */
class StartGate(private val limit: () -> Int) {
    private val waiting = ArrayDeque<() -> Unit>()
    var active = 0
        private set
    /** Runs [go] now or when there is room; every [go] needs one [leave]. */
    fun enter(go: () -> Unit) { if (active < limit()) { active++; go() } else waiting += go }
    fun leave() { active--; while (active < limit() && waiting.isNotEmpty()) { active++; waiting.removeFirst()() } }
}

/** Is [ip] inside the network [own]/[prefix]? Only for plain IPv4 addresses. */
fun sameSubnet(ip: String, own: ByteArray, prefix: Int): Boolean {
    val a = ip.split('.').map { it.toIntOrNull() ?: return false }
    if (a.size != 4 || own.size != 4 || prefix !in 8..32 || a.any { it !in 0..255 }) return false
    fun num(b: List<Int>) = b.fold(0L) { s, v -> s * 256 + v }
    val mask = (0xffffffffL shl (32 - prefix)) and 0xffffffffL
    return num(a) and mask == num(own.map { it.toInt() and 0xff }) and mask
}
