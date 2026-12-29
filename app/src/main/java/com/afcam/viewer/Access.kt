package com.afcam.viewer

/**
 * What this phone may do. On the owner's phone everything; on a worker's phone only live view and playback of
 * the cameras the recorder allows that worker. Checked where the video / recorder is actually used (player,
 * search, recorder requests), not only on the screens, so a changed intent or a hidden screen can't get around it.
 * The recorder checks its own user permissions as well.
 */
object Access {
    const val DENIED = "Not Available For Workers"

    fun live(cam: Camera) = !Prefs.workerMode || (cam.index in Prefs.workerChannels && genuine(cam))
    fun playback(cam: Camera) = !Prefs.workerMode || (cam.index in Prefs.workerPlayChannels && genuine(cam) && (cam.hasLocal || mobile(cam, true)))

    /** The camera number and the recorder channel must belong together (a forged camera could mix them). */
    private fun genuine(cam: Camera) =
        !cam.blocked && cam.cloudSerial == null && cam.localChannel == LocalApi.sdkChannelFor(cam.index) || mobile(cam, false)

    /** Through EZVIZ: only with the owner's Mobile Access, and only the cameras in it. EZVIZ checks this as well. */
    private fun mobile(cam: Camera, playback: Boolean): Boolean {
        val g = WorkerCloud.grant ?: return false
        return WorkerCloud.valid() && !cam.hasLocal && cam.cloudSerial == g.serial && cam.cloudCameraNo == cam.index && cam.index in g.ch && (!playback || g.play)
    }

    /** Playback / search by recorder channel number. */
    fun playbackChannel(channel: Int) = !Prefs.workerMode || LocalApi.isapiId(channel) in Prefs.workerPlayChannels

    /** Things only the owner may do (settings, recording, storage, PTZ, talk, users, updates…). */
    val owner get() = !Prefs.workerMode

    fun isapi(method: String, path: String) = owner || workerMayRequest(method, path, Prefs.workerPlayChannels)

    private val ownPermissions = Regex("^/ISAPI/Security/(users|UserPermission)(/\\d+)?$")
    private val cameraNames = Regex("^/ISAPI/ContentMgmt/InputProxy/channels(/\\d+)?$")
    private val recordDays = Regex("^/ISAPI/ContentMgmt/record/tracks/(\\d+)01/dailyDistribution$")

    /** The only recorder requests a worker phone sends: its own permissions, camera names, and recording days. */
    fun workerMayRequest(method: String, path: String, playChannels: Set<Int>): Boolean = when (method.uppercase()) {
        "GET" -> ownPermissions.matches(path) || cameraNames.matches(path)
        "POST" -> recordDays.find(path)?.groupValues?.get(1)?.toIntOrNull()?.let { it in playChannels } ?: false
        else -> false
    }
}
