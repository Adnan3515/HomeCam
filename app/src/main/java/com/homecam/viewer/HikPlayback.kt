package com.homecam.viewer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.view.SurfaceHolder
import com.hikvision.netsdk.HCNetSDK
import com.hikvision.netsdk.NET_DVR_TIME
import com.hikvision.netsdk.PlaybackCallBack
import org.MediaPlayer.PlayM4.Player
import java.io.File
import java.util.Calendar

/**
 * Plays recordings straight from the Hikvision recorder on the LAN (like Hik-Connect),
 * using HCNetSDK "playback by time" and the PlayM4 decoder. The EZVIZ player can only
 * do live view on the LAN, so playback uses this instead.
 */
class HikPlayback(private val channel: Int) {
    companion object {
        private const val TAG = "HikPlayback"
        private const val PLAYSTART = 1
        private const val PLAYPAUSE = 3
        private const val PLAYRESTART = 4
        private const val PLAYFAST = 5
        private const val PLAYSLOW = 6
        private const val PLAYNORMAL = 7
    }

    private val sdk = HCNetSDK.getInstance()
    private val pm = Player.getInstance()
    @Volatile private var handle = -1
    @Volatile private var port = -1
    @Volatile private var holder: SurfaceHolder? = null
    /** 0 = normal; +n = n steps faster; -n = n steps slower. */
    private var speedStep = 0
    var soundOn = false
        private set
    var saving: File? = null
        private set
    var onFirstFrame: (() -> Unit)? = null
    private var gotData = false

    fun attach(h: SurfaceHolder?) {
        holder = h
        val p = port
        if (p >= 0 && h != null) runCatching { pm.play(p, h) }
    }

    /** Starts playing from [from] until [to]. Blocking; returns an error text or null on success. */
    fun start(from: Calendar, to: Calendar): String? {
        stop()
        val uid = LocalApi.login()
        if (uid < 0) return LocalApi.lastError
        val h = sdk.NET_DVR_PlayBackByTime(uid, channel, from.toDvr(), to.toDvr())
        if (h < 0) return "Recorder refused playback (error ${sdk.NET_DVR_GetLastError()})"
        handle = h
        gotData = false
        val cb = PlaybackCallBack { _, type, buf, size -> onData(type, buf, size) }
        if (!sdk.NET_DVR_SetPlayDataCallBack(h, cb)) {
            val err = sdk.NET_DVR_GetLastError(); stop(); return "Playback setup failed (error $err)"
        }
        if (!sdk.NET_DVR_PlayBackControl_V40(h, PLAYSTART, null, 0, null)) {
            val err = sdk.NET_DVR_GetLastError(); stop(); return "Playback start failed (error $err)"
        }
        speedStep = 0
        return null
    }

    private fun onData(type: Int, buf: ByteArray, size: Int) {
        if (size <= 0) return
        if (type == 1) { // system header: open the decoder
            if (port >= 0) return
            val p = pm.port
            if (p < 0) { Log.w(TAG, "no free decoder port"); return }
            pm.setStreamOpenMode(p, 1)                // file mode: lets fast/slow/pause work
            if (!pm.openStream(p, buf, size, 2 * 1024 * 1024)) { pm.freePort(p); return }
            port = p
            holder?.let { pm.play(p, it) }
            if (soundOn) pm.playSound(p)
            return
        }
        val p = port
        if (p < 0) return
        // The decoder buffer may be full: retry briefly rather than dropping data.
        var tries = 0
        while (!pm.inputData(p, buf, size) && tries++ < 200 && handle >= 0) Thread.sleep(10)
        if (!gotData) { gotData = true; onFirstFrame?.invoke() }
    }

    fun pause(): Boolean {
        val h = handle; if (h < 0) return false
        port.takeIf { it >= 0 }?.let { pm.pause(it, 1) }
        return sdk.NET_DVR_PlayBackControl_V40(h, PLAYPAUSE, null, 0, null)
    }

    fun resume(): Boolean {
        val h = handle; if (h < 0) return false
        port.takeIf { it >= 0 }?.let { pm.pause(it, 0) }
        return sdk.NET_DVR_PlayBackControl_V40(h, PLAYRESTART, null, 0, null)
    }

    /** [target] steps: e.g. 2 = 4×, -1 = ½×, 0 = normal. */
    fun setSpeed(target: Int): Boolean {
        val h = handle; val p = port
        if (h < 0) return false
        sdk.NET_DVR_PlayBackControl_V40(h, PLAYNORMAL, null, 0, null)
        if (p >= 0) pm.resetBuffer(p, 1)
        var ok = true
        repeat(kotlin.math.abs(target)) {
            ok = ok && if (target > 0) {
                sdk.NET_DVR_PlayBackControl_V40(h, PLAYFAST, null, 0, null).also { if (p >= 0) pm.fast(p) }
            } else {
                sdk.NET_DVR_PlayBackControl_V40(h, PLAYSLOW, null, 0, null).also { if (p >= 0) pm.slow(p) }
            }
        }
        speedStep = target
        return ok
    }

    fun toggleSound(): Boolean {
        soundOn = !soundOn
        val p = port
        if (p >= 0) { if (soundOn) pm.playSound(p) else pm.stopSound() }
        return soundOn
    }

    fun osdTime(): Calendar? {
        val p = port; if (p < 0) return null
        val t = Player.MPSystemTime()
        if (!pm.getSystemTime(p, t) || t.year < 2000) return null
        return Calendar.getInstance().apply { set(t.year, t.month - 1, t.day, t.hour, t.min, t.sec) }
    }

    fun snapshot(): Bitmap? {
        val p = port; if (p < 0) return null
        val w = Player.MPInteger(); val hgt = Player.MPInteger()
        if (!pm.getPictureSize(p, w, hgt) || w.value <= 0) return null
        val buf = ByteArray(w.value * hgt.value * 3 / 2 + 1024 * 64)
        val len = Player.MPInteger()
        if (!pm.getJPEG(p, buf, buf.size, len) || len.value <= 0) return null
        return BitmapFactory.decodeByteArray(buf, 0, len.value)
    }

    /** Saves the stream as it plays (recorder's native MPEG-PS format). */
    fun startSaving(file: File): Boolean {
        val h = handle; if (h < 0) return false
        val ok = sdk.NET_DVR_PlayBackSaveData(h, file.absolutePath)
        if (ok) saving = file
        return ok
    }

    fun stopSaving(): File? {
        val h = handle
        val f = saving ?: return null
        if (h >= 0) sdk.NET_DVR_StopPlayBackSave(h)
        saving = null
        return f
    }

    fun stop() {
        val h = handle
        handle = -1
        if (h >= 0) {
            if (saving != null) runCatching { sdk.NET_DVR_StopPlayBackSave(h) }
            runCatching { sdk.NET_DVR_StopPlayBack(h) }
        }
        val p = port
        port = -1
        if (p >= 0) runCatching {
            if (soundOn) pm.stopSound()
            pm.stop(p); pm.closeStream(p); pm.freePort(p)
        }
    }

    private fun Calendar.toDvr() = NET_DVR_TIME().also {
        it.dwYear = get(Calendar.YEAR); it.dwMonth = get(Calendar.MONTH) + 1; it.dwDay = get(Calendar.DAY_OF_MONTH)
        it.dwHour = get(Calendar.HOUR_OF_DAY); it.dwMinute = get(Calendar.MINUTE); it.dwSecond = get(Calendar.SECOND)
    }
}
