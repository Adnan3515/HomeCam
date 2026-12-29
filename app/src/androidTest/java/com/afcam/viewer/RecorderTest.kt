package com.afcam.viewer

import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Calendar
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Checks the real player against the recorder this phone is already set up for. Only reads: live video, a
 * recording and the login list. Nothing is changed or saved; no pictures, names or addresses are logged.
 */
@RunWith(AndroidJUnit4::class)
class RecorderTest {
    private val ins = InstrumentationRegistry.getInstrumentation()
    private fun log(s: String) = Log.i("HCTEST", s)

    /** An off-screen window that counts the frames the SDK really draws. */
    internal class Screen {
        val thread = HandlerThread("frames").apply { start() }
        val reader: ImageReader = ImageReader.newInstance(704, 396, PixelFormat.RGBA_8888, 3)
        val frames = AtomicInteger()
        @Volatile var bright = 0
        var onFrame: (() -> Unit)? = null
        init {
            reader.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.use { im ->
                val b = im.planes[0].buffer; var hi = 0; var lo = 255
                for (i in 0 until b.capacity() step 4099) { val v = b.get(i).toInt() and 0xff; hi = maxOf(hi, v); if (i % 4 != 3) lo = minOf(lo, v) }
                bright = hi - lo
                frames.incrementAndGet(); onFrame?.invoke() } }, Handler(thread.looper))
        }
        val holder = java.lang.reflect.Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SurfaceHolder::class.java)) { _, m, _ ->
            if (m.name == "getSurface") reader.surface as Surface else if (m.returnType == java.lang.Boolean.TYPE) false else null } as SurfaceHolder
        fun close() { reader.close(); thread.quitSafely() }
    }

    private class Run(ins: android.app.Instrumentation, cam: Camera) {
        val screen = Screen()
        val stages = CopyOnWriteArrayList<Pair<LoadStage, Long>>()
        val states = CopyOnWriteArrayList<CamPlayer.State>()
        lateinit var player: CamPlayer
        private val t0 = SystemClock.elapsedRealtime()
        init {
            ins.runOnMainSync {
                player = CamPlayer(ins.targetContext, cam, Route.LOCAL, object : CamPlayer.Listener {
                    override fun onState(state: CamPlayer.State, message: String) { if (states.lastOrNull() != state) states += state; if (message.isNotEmpty()) Log.i("HCTEST", "  $state: ${message.replace('\n', ' ')}") }
                    override fun onProgress(stage: LoadStage) { stages += stage to SystemClock.elapsedRealtime() - t0 }
                })
                player.attach(screen.holder)
            }
            val main = Handler(android.os.Looper.getMainLooper())
            screen.onFrame = { main.post { player.frameShown() } }
        }
        fun wait(s: CamPlayer.State, sec: Int): Boolean {
            val end = SystemClock.elapsedRealtime() + sec * 1000
            while (SystemClock.elapsedRealtime() < end) { if (player.state == s) return true; Thread.sleep(50) }
            return false
        }
        fun text() = stages.joinToString(" ") { "${it.first.percent}%@${it.second}ms" }
    }

    @Before fun ready() {
        // Some phones freeze an app without a screen after a few seconds, which would stop every timer in it.
        // It may stay locked: the tests need no screen of the app, only that one is in front.
        val front = ins.startActivitySync(android.content.Intent(ins.targetContext, com.afcam.viewer.ui.PreferencesActivity::class.java)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
        ins.runOnMainSync { front.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
        assumeTrue("needs a phone set up as owner on the home Wi-Fi", Prefs.localConfigured && !Prefs.workerMode && Connection.onWifi() && LocalApi.reachable() && LocalApi.login() >= 0)
    }

    private fun camera(n: Int = 0) = LocalApi.cameras().filter { it.cloudOnline && !it.blocked }[n]

    @Test fun liveStagesReloadAndStop() {
        val r = Run(ins, camera())
        ins.runOnMainSync { r.player.playLive() }
        assertTrue("live video", r.wait(CamPlayer.State.PLAYING, 25)); log("live start: ${r.text()}")
        assertEquals("every step was real and in order", r.stages.map { it.first }.sorted(), r.stages.map { it.first })
        Thread.sleep(3000); val n = r.screen.frames.get(); log("frames in 3 s: $n contrast=${r.screen.bright}")
        assertTrue(n > 5); assertTrue("a real picture", r.screen.bright > 20)
        r.stages.clear()
        ins.runOnMainSync { r.player.reload() }
        assertEquals(CamPlayer.State.CONNECTING, r.player.state)
        assertTrue("after hard reload", r.wait(CamPlayer.State.PLAYING, 25)); log("hard reload: ${r.text()}")
        // The window stops getting pictures: the player must notice and start this camera again by itself.
        r.stages.clear(); val hold = r.screen.onFrame; r.screen.onFrame = null
        assertTrue("stall noticed", r.wait(CamPlayer.State.RETRYING, 25)); log("stall noticed")
        r.screen.onFrame = hold
        assertTrue("recovered by itself", r.wait(CamPlayer.State.PLAYING, 30)); log("automatic reload: ${r.text()}")
        ins.runOnMainSync { r.player.stop() }
        Thread.sleep(1500); val f = r.screen.frames.get(); Thread.sleep(2000)
        assertEquals("nothing is streamed after stop", f, r.screen.frames.get())
        ins.runOnMainSync { r.player.release() }; Thread.sleep(1000); r.screen.close()
    }

    @Test fun fourCamerasAndQuickRestarts() {
        val cams = LocalApi.cameras().filter { it.cloudOnline && !it.blocked }.take(4)
        val runs = cams.map { Run(ins, it) }
        ins.runOnMainSync { runs.forEach { it.player.playLive() } }
        runs.forEachIndexed { i, r -> assertTrue("camera ${i + 1}", r.wait(CamPlayer.State.PLAYING, 30)); log("camera ${i + 1} of ${runs.size}: ${r.text()}") }
        // Reloading one leaves the others running.
        val before = runs.drop(1).map { it.screen.frames.get() }
        ins.runOnMainSync { runs[0].player.reload() }
        assertTrue(runs[0].wait(CamPlayer.State.PLAYING, 30)); Thread.sleep(1500)
        runs.drop(1).forEachIndexed { i, r -> assertEquals(CamPlayer.State.PLAYING, r.player.state); assertTrue(r.screen.frames.get() > before[i]) }
        // Impatient tapping on reload must not pile up sessions.
        repeat(6) { ins.runOnMainSync { runs[0].player.reload() }; Thread.sleep(120) }
        assertTrue(runs[0].wait(CamPlayer.State.PLAYING, 30)); log("after 6 quick reloads: playing")
        ins.runOnMainSync { runs.forEach { it.player.release() } }; Thread.sleep(2000); runs.forEach { it.screen.close() }
    }

    @Test fun failsWithoutLooping() {
        val r = Run(ins, camera().copy(localChannel = 33 + 250))       // a channel that doesn't exist
        ins.runOnMainSync { r.player.playLive() }
        assertTrue("tries again", r.wait(CamPlayer.State.RETRYING, 30))
        assertTrue("then gives up", r.wait(CamPlayer.State.FAILED, 260)); log("missing camera: ${r.states.size} state changes, gave up")
        Thread.sleep(8000); assertEquals(CamPlayer.State.FAILED, r.player.state)
        ins.runOnMainSync { r.player.release() }; r.screen.close()
    }

    @Test fun playback() {
        val now = Calendar.getInstance(); val from = (now.clone() as Calendar).apply { add(Calendar.HOUR_OF_DAY, -24) }
        val hit = LocalApi.cameras().filter { !it.blocked }.firstNotNullOfOrNull { c ->
            LocalApi.searchRecords(c.localChannel, from, now).lastOrNull { it.end.timeInMillis - it.start.timeInMillis > 60_000 }?.let { c to it } }
        assumeTrue("a recording exists", hit != null)
        val (c, seg) = hit!!
        assertEquals(true, LocalApi.mayPlayBack(c.localChannel))
        val r = Run(ins, c)
        ins.runOnMainSync { r.player.playRecord(seg) }
        assertTrue("recording plays", r.wait(CamPlayer.State.PLAYING, 30)); log("playback start: ${r.text()}")
        Thread.sleep(3000)
        val t = r.player.osdTime()?.timeInMillis ?: 0; log("picture time is ${(t - seg.start.timeInMillis) / 1000} s after the segment start")
        assertTrue(t > 0)
        ins.runOnMainSync { r.player.pause() }; Thread.sleep(18_000)
        assertEquals("a pause isn't a failure", CamPlayer.State.PLAYING, r.player.state)
        ins.runOnMainSync { r.player.resume() }; Thread.sleep(2000)
        r.stages.clear(); ins.runOnMainSync { r.player.reload() }
        assertTrue(r.wait(CamPlayer.State.PLAYING, 30)); Thread.sleep(2500)
        val t2 = r.player.osdTime()?.timeInMillis ?: 0; log("after reload: ${(t2 - t) / 1000} s further, ${r.text()}")
        assertTrue("continues where it was", t2 >= t - 15_000)
        ins.runOnMainSync { r.player.release() }; Thread.sleep(1000); r.screen.close()
    }

    @Test fun sessionCheckAndLoginList() {
        val id = LocalApi.login(); LocalApi.renewDeadSession()
        assertEquals("a working session is kept", id, LocalApi.login())
        val xml = LocalApi.isapiRaw("GET", "/ISAPI/Security/onlineUser")
        val l = Presence.recorderSessions()
        log("login list ok=${xml.ok} entries=${l?.size} withAddress=${l?.count { it.ip.isNotEmpty() }} withTime=${l?.count { it.since.isNotEmpty() }} tags=${Regex("<(\\w+)").findAll(xml.text).map { it.groupValues[1] }.distinct().toList()}")
    }
}
