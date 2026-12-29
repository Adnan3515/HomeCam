package com.afcam.viewer

import java.util.Calendar

/** The route the video currently travels. */
enum class Route(val label: String) { LOCAL("Home Network"), CLOUD("Cloud Connection"), NONE("Disconnected") }

/**
 * One camera, merged from the local recorder and the EZVIZ cloud.
 * [index] is the 1-based channel number on the recorder (and the EZVIZ camera number).
 */
data class Camera(
    val index: Int,
    val name: String,
    /** HCNetSDK channel number used on the LAN, or -1 if unknown. */
    val localChannel: Int = -1,
    /** EZVIZ device serial, or null if the camera is not in the cloud account. */
    val cloudSerial: String? = null,
    val cloudCameraNo: Int = -1,
    val cloudOnline: Boolean = true,
    val supportPtz: Boolean = false,
    val supportTalk: Boolean = false,
    val coverUrl: String? = null,
    /** Blocked on the recorder (other devices see it offline); viewed directly on the LAN. */
    val blocked: Boolean = false,
) : java.io.Serializable {
    val hasLocal get() = localChannel >= 0
    val hasCloud get() = cloudSerial != null
}

/** A piece of recorded video on the recorder's disk. */
data class RecordSegment(
    val start: Calendar,
    val end: Calendar,
    /** Raw SDK object for cloud playback (EZDeviceRecordFile), or null on LAN. */
    val cloudFile: Any? = null,
    val label: String = "",
)

/** A motion / alarm event from the EZVIZ cloud. */
data class AlarmEvent(
    val id: String,
    val name: String,
    val deviceSerial: String,
    val cameraNo: Int,
    val time: String,
    val picUrl: String?,
    val encrypted: Boolean,
    val read: Boolean,
)
