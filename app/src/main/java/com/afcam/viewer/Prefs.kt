package com.afcam.viewer

import android.content.Context
import android.content.SharedPreferences

/** How the app decides where to get video from. */
enum class ModePref { AUTO, LOCAL, CLOUD }

/** App settings, stored in private app storage (not backed up). */
object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("homecam", Context.MODE_PRIVATE)
        // Encrypt any passwords saved by older versions in plain text.
        val e = sp.edit()
        for ((k, v) in sp.all) if (v is String && isSecretKey(k) && v.isNotEmpty() && !v.startsWith(Secrets.PREFIX))
            runCatching { e.putString(k, Secrets.encrypt(v)) }
        e.apply()
    }

    private fun isSecretKey(k: String) =
        k == "local_pass" || k == "app_secret" || k == "access_token" || k.startsWith("vc_") || k.startsWith("campass_") || k.startsWith("wpass_")
    private fun secret(k: String): String = Secrets.decrypt(sp.getString(k, "")!!)
    private fun putSecret(k: String, v: String) = sp.edit().putString(k, Secrets.encrypt(v)).apply()

    // ---- Local recorder (Hik-Connect style, over home Wi-Fi) ----
    var localIp: String
        get() = sp.getString("local_ip", "")!!
        set(v) = sp.edit().putString("local_ip", v.trim()).apply()
    var localPort: Int
        get() = sp.getInt("local_port", 8000)
        set(v) = sp.edit().putInt("local_port", v).apply()
    var localUser: String
        get() = sp.getString("local_user", "admin")!!
        set(v) = sp.edit().putString("local_user", v.trim()).apply()
    var localPassword: String
        get() = secret("local_pass")
        set(v) = putSecret("local_pass", v)

    val localConfigured get() = localIp.isNotEmpty() && localPassword.isNotEmpty()

    // ---- EZVIZ cloud (over mobile data) ----
    var appKey: String
        get() = sp.getString("app_key", "")!!
        set(v) = sp.edit().putString("app_key", v.trim()).apply()
    var appSecret: String
        get() = secret("app_secret")
        set(v) = putSecret("app_secret", v.trim())
    var accessToken: String
        get() = secret("access_token")
        set(v) = putSecret("access_token", v)
    var tokenExpiry: Long
        get() = sp.getLong("token_expiry", 0)
        set(v) = sp.edit().putLong("token_expiry", v).apply()
    var apiDomain: String
        get() = sp.getString("api_domain", "https://open.ezvizlife.com")!!
        set(v) = sp.edit().putString("api_domain", v).apply()

    val cloudConfigured get() = appKey.isNotEmpty() && (appSecret.isNotEmpty() || accessToken.isNotEmpty())

    /** Device video-encryption code (6 capital letters on the device label), per serial. */
    fun verifyCode(serial: String): String = secret("vc_$serial")
    fun setVerifyCode(serial: String, code: String) =
        putSecret("vc_$serial", code.trim().uppercase())
    /** Fallback code used for any device without its own. */
    var defaultVerifyCode: String
        get() = secret("vc_default")
        set(v) = putSecret("vc_default", v.trim().uppercase())

    fun codeFor(serial: String) = verifyCode(serial).ifEmpty { defaultVerifyCode }

    // ---- General ----
    var mode: ModePref
        get() = runCatching { ModePref.valueOf(sp.getString("mode", "AUTO")!!) }.getOrDefault(ModePref.AUTO)
        set(v) = sp.edit().putString("mode", v.name).apply()
    /** "system", "light" or "dark". */
    var theme: String
        get() = sp.getString("theme", "system")!!
        set(v) { sp.edit().putString("theme", v).apply(); applyTheme() }
    fun applyTheme() = androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(when (theme) {
        "light" -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
        "dark" -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
        else -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
    })
    var lastConnected: Long
        get() = sp.getLong("last_connected", 0L)
        set(v) = sp.edit().putLong("last_connected", v).apply()
    /** Cameras last opened in Playback, so the Playback tab opens them again. */
    var playbackCameras: List<Int>
        get() = sp.getString("playback_cams", "")!!.split(",").mapNotNull { it.toIntOrNull() }
        set(v) = sp.edit().putString("playback_cams", v.joinToString(",")).apply()
    var gridSize: Int
        get() = sp.getInt("grid", 4)
        set(v) = sp.edit().putInt("grid", v).apply()
    var gridLive: Boolean
        get() = sp.getBoolean("grid_live", true)
        set(v) = sp.edit().putBoolean("grid_live", v).apply()
    var alarmNotify: Boolean
        get() = sp.getBoolean("alarm_notify", false)
        set(v) = sp.edit().putBoolean("alarm_notify", v).apply()
    var lastAlarmSeen: String
        get() = sp.getString("last_alarm", "")!!
        set(v) = sp.edit().putString("last_alarm", v).apply()
    /** Best quality of a large video: HD or SD. With [autoQuality], lower when the network can't carry it. */
    var preferHd: Boolean
        get() = sp.getBoolean("prefer_hd", true)
        set(v) = sp.edit().putBoolean("prefer_hd", v).apply()
    var autoQuality: Boolean
        get() = sp.getBoolean("auto_quality", true)
        set(v) = sp.edit().putBoolean("auto_quality", v).apply()
    var dataSaver: Boolean
        get() = sp.getBoolean("data_saver", false)
        set(v) = sp.edit().putBoolean("data_saver", v).apply()
    /** Playback collects a little video before it continues after an interruption. */
    var playbackBuffer: Boolean
        get() = sp.getBoolean("play_buffer", true)
        set(v) = sp.edit().putBoolean("play_buffer", v).apply()
    /** Update checks, event checks and preview pictures wait while a camera is being watched. */
    var pauseBackground: Boolean
        get() = sp.getBoolean("pause_background", true)
        set(v) = sp.edit().putBoolean("pause_background", v).apply()
    /** The recorder's preview stream limits (kbit/s) before AF Cam lowered them: camera number -> value. */
    var previewLimits: Map<Int, Int>
        get() = sp.getString("preview_limits", "")!!.split(",").mapNotNull { x -> x.split("=").takeIf { it.size == 2 }?.let { (a, b) -> a.toInt() to b.toInt() } }.toMap()
        set(v) = sp.edit().putString("preview_limits", v.entries.joinToString(",") { "${it.key}=${it.value}" }).apply()

    /** Ask for fingerprint (or phone PIN) when opening the app. */
    var appLock: Boolean
        get() = sp.getBoolean("app_lock", false)
        set(v) = sp.edit().putBoolean("app_lock", v).apply()

    /** Let screenshots / screen recording see the app (off = blocked, safer). */
    var allowScreenshots: Boolean
        get() = sp.getBoolean("allow_shots", false)
        set(v) = sp.edit().putBoolean("allow_shots", v).apply()
    /** Also copy snapshots / recordings into the phone's shared Gallery (other apps can see them there). */
    var copyToGallery: Boolean
        get() = sp.getBoolean("copy_gallery", true)
        set(v) = sp.edit().putBoolean("copy_gallery", v).apply()
    /** We've already suggested turning on the fingerprint lock once. */
    var lockSuggested: Boolean
        get() = sp.getBoolean("lock_suggested", false)
        set(v) = sp.edit().putBoolean("lock_suggested", v).apply()

    // ---- Workers ----
    /** This phone belongs to a worker: live view of some cameras on the home network, nothing else. */
    var workerMode: Boolean
        get() = sp.getBoolean("worker_mode", false)
        set(v) = sp.edit().putBoolean("worker_mode", v).apply()
    var workerName: String
        get() = sp.getString("worker_name", "")!!
        set(v) = sp.edit().putString("worker_name", v).apply()
    var workerChannels: Set<Int>
        get() = sp.getString("worker_channels", "")!!.split(",").mapNotNull { it.trim().toIntOrNull() }.toSet()
        set(v) = sp.edit().putString("worker_channels", v.sorted().joinToString(",")).apply()
    /** Of those, the cameras whose recordings this worker may play (the recorder decides; this is the last known answer). */
    var workerPlayChannels: Set<Int>
        get() = sp.getString("worker_play", "")!!.split(",").mapNotNull { it.trim().toIntOrNull() }.toSet()
        set(v) = sp.edit().putString("worker_play", v.sorted().joinToString(",")).apply()
    /** Mobile Access on a worker's phone (see [WorkerCloud]): what is allowed, and its version. */
    var workerCloudJson: String
        get() = sp.getString("worker_cloud", "")!!
        set(v) = sp.edit().putString("worker_cloud", v).apply()
    var workerCloudVersion: String
        get() = sp.getString("worker_cloud_v", "")!!
        set(v) = sp.edit().putString("worker_cloud_v", v).apply()
    var workerNamesJson: String
        get() = sp.getString("worker_names", "{}")!!
        set(v) = sp.edit().putString("worker_names", v).apply()
    /** Owner's phone: worker types and workers (JSON), and each worker's password (encrypted). */
    var workerTypesJson: String
        get() = sp.getString("worker_types", "[]")!!
        set(v) = sp.edit().putString("worker_types", v).apply()
    var workersJson: String
        get() = sp.getString("workers", "[]")!!
        set(v) = sp.edit().putString("workers", v).apply()
    fun workerPassword(user: String): String = secret("wpass_$user")
    fun setWorkerPassword(user: String, pass: String?) =
        if (pass == null) sp.edit().remove("wpass_$user").apply() else putSecret("wpass_$user", pass)

    /** Owner's phone: when each worker was last seen (JSON, see [Presence]). */
    var presenceJson: String
        get() = sp.getString("presence", "{}")!!
        set(v) = sp.edit().putString("presence", v).apply()

    // ---- Linked PCs (see [PcLink]) ----
    var pcLinksJson: String
        get() = secret("pc_links")
        set(v) = putSecret("pc_links", v)
    /** Fingerprints of the shared settings, so kept encrypted too. */
    var linkTimesJson: String
        get() = secret("link_times")
        set(v) = putSecret("link_times", v)

    // ---- App updates ----
    var autoUpdateCheck: Boolean
        get() = sp.getBoolean("upd_auto", true)
        set(v) = sp.edit().putBoolean("upd_auto", v).apply()
    var lastUpdateCheck: Long
        get() = sp.getLong("upd_checked", 0L)
        set(v) = sp.edit().putLong("upd_checked", v).apply()
    /** "Remind me later": no update message before this time. */
    var updateSnoozeUntil: Long
        get() = sp.getLong("upd_snooze", 0L)
        set(v) = sp.edit().putLong("upd_snooze", v).apply()
    /** Version code of an update handed to Android's installer, to confirm it after the restart. */
    var updatePending: Int
        get() = sp.getInt("upd_pending", 0)
        set(v) = sp.edit().putInt("upd_pending", v).apply()

    /** Removes everything (used when a worker phone is reset) – except that the install code was entered. */
    fun clearAll() {
        val act = activated
        sp.edit().clear().apply()
        activated = act
    }

    // ---- Install code (asked once on every phone the app is installed on) ----
    var activated: Boolean
        get() = sp.getBoolean("activated_v2", false)
        set(v) = sp.edit().putBoolean("activated_v2", v).apply()
    var codeFails: Int
        get() = sp.getInt("code_fails", 0)
        set(v) = sp.edit().putInt("code_fails", v).apply()
    var codeLockUntil: Long
        get() = sp.getLong("code_lock_until", 0L)
        set(v) = sp.edit().putLong("code_lock_until", v).apply()

    /** A camera's own login password (if different from the recorder's), keyed by its IP. */
    fun cameraPassword(ip: String): String = secret("campass_$ip")
    fun setCameraPassword(ip: String, pass: String) = putSecret("campass_$ip", pass)

    /** The camera's real port, remembered while it is blocked on the recorder. */
    fun blockedOriginalPort(chan: Int): Int? = sp.getInt("blockport_$chan", 0).takeIf { it > 0 }
    fun setBlockedOriginalPort(chan: Int, port: Int?) =
        sp.edit().apply { if (port == null) remove("blockport_$chan") else putInt("blockport_$chan", port) }.apply()

    /** A camera being cleared: its previous retention days and when clearing started (ms). */
    fun clearing(chan: Int): Pair<Int, Long>? =
        sp.getString("clear_$chan", null)?.split("|")?.let { it[0].toInt() to it[1].toLong() }
    fun setClearing(chan: Int, v: Pair<Int, Long>?) =
        sp.edit().apply { if (v == null) remove("clear_$chan") else putString("clear_$chan", "${v.first}|${v.second}") }.apply()

    /** Recordings of this camera from before this time (ms) were deleted by the user; AF Cam never shows them. */
    fun deletedBefore(chan: Int): Long =
        sp.getLong("deleted_before_$chan", 0L).takeIf { it > 0L } ?: clearing(chan)?.second ?: 0L
    fun setDeletedBefore(chan: Int, v: Long) = sp.edit().putLong("deleted_before_$chan", v).apply()

    /** Recordings with the deleted part cut off. */
    fun withoutDeleted(chan: Int, segs: List<com.afcam.viewer.RecordSegment>): List<com.afcam.viewer.RecordSegment> {
        val cut = deletedBefore(chan)
        if (cut <= 0L || chan < 0) return segs
        return segs.filter { it.end.timeInMillis > cut }.map {
            if (it.start.timeInMillis >= cut) it
            else it.copy(start = java.util.Calendar.getInstance().apply { timeInMillis = cut })
        }
    }

    /** How much video (ms) the camera had when "Delete all" started; used for the progress %. */
    fun clearingTotal(chan: Int): Long = sp.getLong("clear_total2_$chan", 0L)
    fun setClearingTotal(chan: Int, v: Long) = sp.edit().putLong("clear_total2_$chan", v).apply()

    /** Cameras the user chose to hide, keyed by channel index (1-based). */
    fun isHidden(index: Int): Boolean = sp.getStringSet("hidden", emptySet())!!.contains(index.toString())
    fun setHidden(index: Int, hidden: Boolean) {
        val set = sp.getStringSet("hidden", emptySet())!!.toMutableSet()
        if (hidden) set += index.toString() else set -= index.toString()
        sp.edit().putStringSet("hidden", set).apply()
    }

    /** Custom names for cameras, keyed by channel index (1-based). */
    /** The order the user arranged the cameras in (camera numbers); others follow by number. */
    var cameraOrder: List<Int>
        get() = sp.getString("camera_order", "")!!.split(",").mapNotNull { it.trim().toIntOrNull() }
        set(v) = sp.edit().putString("camera_order", v.joinToString(",")).apply()

    fun <T> arranged(list: List<T>, index: (T) -> Int): List<T> {
        val order = cameraOrder
        if (order.isEmpty()) return list
        val pos = order.withIndex().associate { it.value to it.index }
        return list.sortedWith(compareBy({ pos[index(it)] ?: Int.MAX_VALUE }, { index(it) }))
    }

    /** Recorder channels that really have a camera (learned on the home network) and the recorder's EZVIZ serial. */
    var localChannels: Set<Int>
        get() = sp.getString("local_channels", "")!!.split(",").mapNotNull { it.trim().toIntOrNull() }.toSet()
        set(v) = sp.edit().putString("local_channels", v.sorted().joinToString(",")).apply()
    var nvrCloudSerial: String
        get() = sp.getString("nvr_cloud_serial", "")!!
        set(v) = sp.edit().putString("nvr_cloud_serial", v).apply()
    /** Camera names read from the recorder, used in cloud mode too (JSON index -> name). */
    var localNames: Map<Int, String>
        get() = runCatching {
            val o = com.google.gson.JsonParser.parseString(sp.getString("local_names", "{}")!!).asJsonObject
            o.entrySet().associate { it.key.toInt() to it.value.asString }
        }.getOrDefault(emptyMap())
        set(v) = sp.edit().putString("local_names", com.google.gson.Gson().toJson(v.mapKeys { it.key.toString() })).apply()

    /** Last camera list (JSON), shown at start-up before the connection is ready. */
    /** The last camera list of one route, for the recorder / account set up now; "" = none. */
    fun cameraList(r: Route): String = sp.getString("cams_${r.name}", "")!!.takeIf { sp.getString("cams_${r.name}_of", "") == owner(r) } ?: ""
    fun saveCameraList(r: Route, json: String) = sp.edit().putString("cams_${r.name}", json).putString("cams_${r.name}_of", owner(r)).apply()
    private fun owner(r: Route) = if (r == Route.LOCAL) "$localIp:$localPort" else appKey

    var cameraCache: String
        get() = sp.getString("camera_cache", "")!!
        set(v) = sp.edit().putString("camera_cache", v).apply()

    fun cameraName(index: Int): String = sp.getString("name_$index", "")!!
    fun setCameraName(index: Int, name: String) = sp.edit().putString("name_$index", name.trim()).apply()
}
