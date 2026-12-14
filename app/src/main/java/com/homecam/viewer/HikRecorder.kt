package com.homecam.viewer

import com.hikvision.netsdk.HCNetSDK
import com.hikvision.netsdk.NET_DVR_PREVIEWINFO
import java.io.File

/**
 * Records live video from the recorder straight to the phone over the LAN. The EZVIZ player
 * can't record on the LAN, so this opens a separate (invisible) stream with HCNetSDK and
 * saves it with NET_DVR_SaveRealData.
 */
class HikRecorder(private val camera: Camera, private val mainStream: Boolean) {
    private val sdk = HCNetSDK.getInstance()
    private var handle = -1
    var file: File? = null
        private set
    var lastError = ""
        private set

    /** Blocking. */
    fun start(target: File): Boolean {
        val (uid, channel) = LocalApi.liveTarget(camera) ?: run { lastError = LocalApi.lastError; return false }
        val info = NET_DVR_PREVIEWINFO().apply {
            lChannel = channel
            dwStreamType = if (mainStream) 0 else 1
            dwLinkMode = 0      // TCP
            bBlocked = 1
            hHwnd = null        // no display: this stream is only saved
        }
        val h = sdk.NET_DVR_RealPlay_V40(uid, info, null)
        if (h < 0) { lastError = "Recorder refused the stream (error ${sdk.NET_DVR_GetLastError()})"; return false }
        // Start the file on a key frame so it opens cleanly.
        sdk.NET_DVR_MakeKeyFrame(uid, channel)
        if (!sdk.NET_DVR_SaveRealData(h, target.absolutePath)) {
            lastError = "Couldn't save on the phone (error ${sdk.NET_DVR_GetLastError()})"
            sdk.NET_DVR_StopRealPlay(h)
            return false
        }
        handle = h
        file = target
        return true
    }

    /** Blocking. Returns the raw file (Hikvision MPEG-PS) or null. */
    fun stop(): File? {
        val h = handle
        handle = -1
        if (h >= 0) {
            runCatching { sdk.NET_DVR_StopSaveRealData(h) }
            runCatching { sdk.NET_DVR_StopRealPlay(h) }
        }
        val f = file ?: return null
        file = null
        // HCNetSDK adds "_0", "_1"… to the name it was given (it can split long recordings).
        // Return the largest piece that was actually written.
        if (f.exists() && f.length() > 0) return f
        val base = f.nameWithoutExtension
        return f.parentFile?.listFiles { x -> x.name.startsWith(base) && x.length() > 0 }
            ?.maxByOrNull { it.length() }
            ?.let { actual ->
                // Give it the intended name so the gallery shows a tidy file name.
                if (actual.renameTo(f)) f else actual
            }
    }
}
