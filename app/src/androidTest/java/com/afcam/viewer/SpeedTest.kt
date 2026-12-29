package com.afcam.viewer

import android.content.Intent
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.net.Socket
import java.util.Calendar

/**
 * Measures the player, read-only. With `-e net "<delay> <kbit/s>"` everything goes through tools/slow_relay.py;
 * without it, directly. Results are logged with the tag HCSPEED.
 */
@RunWith(AndroidJUnit4::class)
class SpeedTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private val net = InstrumentationRegistry.getArguments().getString("net")
    private val cloud = InstrumentationRegistry.getArguments().getString("cloud") != null
    private val route = if (cloud) Route.CLOUD else Route.LOCAL
    private fun log(s: String) = Log.i("HCSPEED", "[${net ?: if (cloud) "cloud" else "direct"}] $s")
    private fun control(s: String) = runCatching { Socket("127.0.0.1", 18001).use { it.getOutputStream().write("$s\n".toByteArray()); it.getInputStream().bufferedReader().readLine().toLong() } }.getOrDefault(0L)

    /** One player with an off-screen window; remembers when pictures arrived. */
    private inner class One(val cam: Camera, small: Boolean = false) {
        val screen = RecorderTest.Screen()
        val shown = java.util.Collections.synchronizedList(ArrayList<Long>())
        lateinit var player: CamPlayer
        @Volatile var ready = 0L
        init {
            ins.runOnMainSync {
                player = CamPlayer(ins.targetContext, cam, route, object : CamPlayer.Listener {
                    override fun onState(state: CamPlayer.State, message: String) {
                        if (state == CamPlayer.State.PLAYING) ready = SystemClock.elapsedRealtime()
                        if (state == CamPlayer.State.FAILED || state == CamPlayer.State.NEED_CODE) log("  $state ${message.replace('\n', ' ')}")
                    }
                }, small)
                player.attach(screen.holder)
            }
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            screen.onFrame = { shown += SystemClock.elapsedRealtime(); main.post { player.frameShown() } }
        }
        /** Milliseconds from [go] to the first picture, or -1. */
        fun time(sec: Int = 45, go: () -> Unit): Long {
            ready = 0; val t = SystemClock.elapsedRealtime(); ins.runOnMainSync { go() }
            while (ready == 0L && SystemClock.elapsedRealtime() - t < sec * 1000) Thread.sleep(5)
            return if (ready == 0L) -1 else ready - t
        }
        /** Time without a new picture (gaps over 1 s) and pictures per second during [sec] seconds. */
        fun smooth(sec: Int): String {
            val from = SystemClock.elapsedRealtime(); shown.clear(); Thread.sleep(sec * 1000L)
            val all = listOf(from) + shown.toList() + SystemClock.elapsedRealtime()
            val gaps = all.zipWithNext { a, b -> b - a }.filter { it > 1000 }
            return "frozen=${gaps.sum()}ms in ${gaps.size} gaps, fps=${(all.size - 2) / sec}"
        }
        fun close() { ins.runOnMainSync { player.release() }; Thread.sleep(700); screen.close() }
    }

    @Before fun ready() {
        val front = ins.startActivitySync(Intent(ins.targetContext, com.afcam.viewer.ui.PreferencesActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        ins.runOnMainSync { front.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        assumeTrue(!Prefs.workerMode && Prefs.localConfigured)
        val t = SystemClock.elapsedRealtime()
        while (Connection.route.value == Route.NONE && SystemClock.elapsedRealtime() - t < 20_000) Thread.sleep(20)
        log("app start to connected: ${SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()} ms")
        Thread.sleep(4000)
        if (net != null) { control("set $net"); LocalApi.logout(); LocalApi.testEndpoint = "127.0.0.1" to 18000 }
    }
    @After fun back() { if (net != null) { control("set 0 0"); LocalApi.logout(); LocalApi.testEndpoint = null } }

    private fun cams(): List<Camera> = (if (cloud) Connection.cameras.value.filter { it.hasCloud } else LocalApi.cameras()).filter { it.cloudOnline && !it.blocked }

    @Test fun live() {
        val t = SystemClock.elapsedRealtime(); if (!cloud) LocalApi.login(); log("login: ${SystemClock.elapsedRealtime() - t} ms")
        val cams = cams()
        val a = One(cams[0])
        val b0 = control("bytes")
        ins.runOnMainSync { a.player.setHd(false) }
        log("live first picture: ${(1..3).map { i -> a.time { a.player.playLive() }.also { Thread.sleep(1500) } }} ms")
        log("live running: ${a.smooth(20)}; ${(control("bytes") - b0) / 1024} KB so far")
        val b1 = control("bytes")
        log("HD first picture: ${a.time { a.player.setHd(true) }} ms, ${a.smooth(20)}; ${(control("bytes") - b1) / 1024} KB")
        log("automatic: starts in ${if (NetPerf.startHd(route)) "HD" else "SD"} after ${a.time { a.player.setHd(null); a.player.playLive() }} ms, ${a.smooth(20)}, then ${a.smooth(20)}, now ${if (a.player.isHd) "HD" else "SD"}, ${NetPerf.state.value}")
        a.close()
        val four = cams.take(4).map { One(it, small = true) }; val s = SystemClock.elapsedRealtime(); val cpu = Process.getElapsedCpuTime()
        ins.runOnMainSync { four.forEach { it.player.playLive() } }
        while (four.any { it.ready == 0L } && SystemClock.elapsedRealtime() - s < 45_000) Thread.sleep(10)
        log("4 cameras ready at: ${four.map { if (it.ready == 0L) -1 else it.ready - s }.sorted()} ms")
        Thread.sleep(8000)
        log("4 cameras: cpu ${(Process.getElapsedCpuTime() - cpu) * 100 / (SystemClock.elapsedRealtime() - s)}%, memory ${Debug.getPss() / 1024} MB")
        four.forEach { it.close() }
    }

    @Test fun recordings() {
        val c = cams()[0]
        val day = Calendar.getInstance().apply { add(Calendar.DAY_OF_MONTH, -1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        val end = (day.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59) }
        fun search(): List<RecordSegment> = if (cloud) CloudApi.searchRecords(c.cloudSerial!!, c.cloudCameraNo, day, end) else LocalApi.searchRecords(c.localChannel, day, end)
        var segs = emptyList<RecordSegment>()
        log("search one day: ${(1..2).map { val t = SystemClock.elapsedRealtime(); segs = search(); SystemClock.elapsedRealtime() - t }} ms, ${segs.size} recordings")
        val seg = segs.filter { it.end.timeInMillis - it.start.timeInMillis > 10 * 60_000 }.let { it.getOrNull(it.size / 2) } ?: segs.lastOrNull()
        assumeTrue("a recording", seg != null)
        val a = One(c); val b0 = control("bytes")
        log("playback first picture: ${a.time { a.player.playRecord(seg!!) }} ms, ${a.smooth(15)}; ${(control("bytes") - b0) / 1024} KB")
        fun at(min: Int) = (seg!!.start.clone() as Calendar).apply { add(Calendar.MINUTE, min) }
        log("seek: ${listOf(3, 6, 2).map { m -> a.time { a.player.playRecord(seg!!, at(m)) }.also { Thread.sleep(1500) } }} ms")
        a.close()
    }

    /** The network disappears for 6 seconds: how long until the picture moves again? */
    @Test fun interruption() {
        assumeTrue(net != null)
        val a = One(cams()[0]); a.time { a.player.playLive() }; Thread.sleep(3000)
        val t = SystemClock.elapsedRealtime(); control("cut 6000"); Thread.sleep(1000); a.shown.clear()
        while (SystemClock.elapsedRealtime() - t < 6000) { Thread.sleep(50); if (SystemClock.elapsedRealtime() - t < 5900) a.shown.clear() }
        while (a.shown.isEmpty() && SystemClock.elapsedRealtime() - t < 60_000) Thread.sleep(10)
        log("after a 6 s interruption: picture moves again ${SystemClock.elapsedRealtime() - t - 6000} ms later; then ${a.smooth(10)}")
        a.close()
    }
}
