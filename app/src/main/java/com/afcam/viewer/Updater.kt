package com.afcam.viewer

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

/**
 * Updates from the public GitHub releases (owner's phone only). Nothing secret is needed or sent.
 *
 * check → signed manifest ([UpdateManifest]) → download → size, SHA-256, package, version and signer checks →
 * Android's own installer asks the user → after the restart the installed version is confirmed.
 * Runs in the background of the open app, so watching cameras isn't interrupted.
 */
object Updater {
    const val REPO = "Adnan3515/HomeCam"
    const val CHANNEL = "updates"
    private const val TAG = "Updater"
    private const val DAY = 24 * 3_600_000L

    data class Release(val version: String, val date: String, val notes: String, val page: String, val manifest: UpdateManifest?, val apkUrl: String?)

    sealed class State {
        object Idle : State()
        object Checking : State()
        /** Newest version is installed. [latest] may be null when nothing was published yet. */
        data class UpToDate(val latest: Release?) : State()
        data class Available(val release: Release) : State()
        data class Downloading(val release: Release, val percent: Int) : State()
        data class Verifying(val release: Release) : State()
        data class Installing(val release: Release) : State()
        data class Failed(val message: String, val release: Release?) : State()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private var job: Job? = null

    val installed get() = BuildConfig.VERSION_NAME
    private val running get() = state.value.let { it is State.Downloading || it is State.Verifying || it is State.Checking }

    fun check() {
        if (!Access.owner || running) return
        job = scope.launch {
            _state.value = State.Checking
            _state.value = runCatching { find() }.getOrElse { State.Failed(textOf(it), null) }
        }
    }

    /** Once a day, when the app is opened and the owner left automatic checks on. Failures stay silent. */
    fun autoCheck(ctx: Context) {
        val now = System.currentTimeMillis()
        if (!Access.owner || !Prefs.activated || !Prefs.autoUpdateCheck || running || now - Prefs.lastUpdateCheck in 0 until DAY) return
        job = scope.launch {
            val r = runCatching { find() }.onFailure { Log.i(TAG, "automatic check: ${it.javaClass.simpleName}") }.getOrNull() ?: return@launch
            if (_state.value is State.Idle || _state.value is State.UpToDate) _state.value = r
            if (r is State.Available && now > Prefs.updateSnoozeUntil) notifyAvailable(ctx.applicationContext, r.release)
        }
    }

    /** Something to tell the user about now (not snoozed with "Remind me later"). */
    fun toAnnounce(): Release? =
        (state.value as? State.Available)?.release?.takeIf { Access.owner && System.currentTimeMillis() > Prefs.updateSnoozeUntil }

    fun remindLater(ctx: Context) {
        Prefs.updateSnoozeUntil = System.currentTimeMillis() + DAY
        ctx.getSystemService(NotificationManager::class.java).cancel(NOTE_ID)
    }

    // ---- checking ----

    private fun get(url: String): ByteArray {
        val req = Request.Builder().url(url).header("Accept", if (url.contains("api.github.com")) "application/vnd.github+json" else "application/octet-stream").build()
        CloudApi.http.newCall(req).execute().use { r ->
            when (r.code()) {
                in 200..299 -> {
                    val body = r.body() ?: error("Empty answer from GitHub")
                    check(body.contentLength() <= 2_000_000) { "Unexpected answer from GitHub" }
                    return body.bytes()
                }
                404 -> throw NoRelease()
                403, 429 -> error("GitHub is limiting requests from this network. Try again in an hour.")
                else -> error("GitHub answered with an error (${r.code()})")
            }
        }
    }

    private class NoRelease : Exception("No release is published")

    private fun find(): State {
        val o: JsonObject = try {
            JsonParser.parseString(String(get("https://api.github.com/repos/$REPO/releases/latest"))).asJsonObject
        } catch (_: NoRelease) {
            Prefs.lastUpdateCheck = System.currentTimeMillis()
            return State.UpToDate(null)
        }
        val tag = o.get("tag_name").asString
        val assets = o.getAsJsonArray("assets").map { it.asJsonObject }.associate { it.get("name").asString to it.get("browser_download_url").asString }
        fun text(k: String) = o.get(k)?.takeIf { !it.isJsonNull }?.asString ?: ""
        val base = Release(tag.removePrefix("v"), text("published_at").take(10), text("body"), text("html_url"), null, null)
        Prefs.lastUpdateCheck = System.currentTimeMillis()
        if (UpdateManifest.compareVersions(tag, installed) <= 0) return State.UpToDate(base)

        val json = assets["update.json"]; val sig = assets["update.json.sig"]
        if (json == null || sig == null) return State.Failed("Version ${base.version} is published, but without the signed update file. It can't be installed from the app.", base)
        val m = UpdateManifest.verified(get(json), String(get(sig)), signerOf(installedInfo())?.publicKey ?: error("Couldn't read this app's own signature"))
        if (m.versionCode <= BuildConfig.VERSION_CODE) return State.UpToDate(base)
        if (m.minSdk > Build.VERSION.SDK_INT) return State.Failed("Version ${m.versionName} needs a newer Android version than this phone has.", base)
        val apk = assets[m.apk] ?: return State.Failed("The release has no app file", base)
        return State.Available(base.copy(version = m.versionName, manifest = m, apkUrl = apk))
    }

    // ---- downloading and installing ----

    private lateinit var app: Context
    fun init(ctx: Context) {
        app = ctx.applicationContext
        // Left-overs of an earlier download.
        scope.launch { folder().listFiles()?.forEach { it.delete() } }
    }

    private fun folder() = File(app.cacheDir, "updates").apply { mkdirs() }

    fun cancel() {
        val r = (state.value as? State.Downloading)?.release ?: return
        job?.cancel()
        _state.value = State.Available(r)
    }

    fun downloadAndInstall() {
        if (!Access.owner || running) return
        val rel = when (val s = state.value) {
            is State.Available -> s.release
            is State.Failed -> s.release
            is State.Installing -> s.release
            else -> null
        } ?: return
        val m = rel.manifest ?: return
        val url = rel.apkUrl ?: return
        job = scope.launch {
            val file = File(folder(), "AFCam-${m.versionCode}.apk")
            try {
                // Room for the download, Android's own copy and the installed app.
                if (folder().usableSpace < m.size * 4) error("Not enough free space. Free about ${m.size * 4 / 1_000_000} MB and try again.")
                _state.value = State.Downloading(rel, 0)
                download(url, file, m) { p -> _state.value = State.Downloading(rel, p) }
                _state.value = State.Verifying(rel)
                checkApk(file, m)
                _state.value = State.Installing(rel)
                install(file, m)
            } catch (c: CancellationException) {
                file.delete(); throw c
            } catch (t: Throwable) {
                file.delete()
                Log.w(TAG, "update: ${t.javaClass.simpleName}")
                _state.value = State.Failed(textOf(t), rel)
            }
        }
    }

    private suspend fun download(url: String, file: File, m: UpdateManifest, progress: (Int) -> Unit) {
        val sha = MessageDigest.getInstance("SHA-256")
        CloudApi.http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) error("The download failed (${r.code()})")
            var done = 0L; var shown = 0
            r.body()!!.byteStream().use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        kotlin.coroutines.coroutineContext.ensureActive()
                        val n = input.read(buf); if (n < 0) break
                        out.write(buf, 0, n); sha.update(buf, 0, n); done += n
                        check(done <= m.size) { "The downloaded file is not the released one. It was deleted." }
                        val p = (done * 100 / m.size).toInt()
                        if (p != shown) { shown = p; progress(p) }
                    }
                }
            }
            check(done == m.size) { "The download was cut off. Try again." }
        }
        check(UpdateManifest.sha256(sha) == m.sha256) { "The downloaded file is damaged or was changed. It was deleted." }
    }

    @Suppress("DEPRECATION")
    private val signFlag get() = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    private fun installedInfo(): PackageInfo = app.packageManager.getPackageInfo(app.packageName, signFlag)

    @Suppress("DEPRECATION")
    private fun signerOf(p: PackageInfo): X509Certificate? {
        val s: Signature = (if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.apkContentsSigners else p.signatures)?.firstOrNull() ?: return null
        return CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(s.toByteArray())) as X509Certificate
    }

    private fun checkApk(file: File, m: UpdateManifest) {
        val p = app.packageManager.getPackageArchiveInfo(file.absolutePath, signFlag) ?: error("The downloaded file isn't a valid app")
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode.toInt() else p.versionCode
        check(p.packageName == app.packageName) { "The downloaded file is a different app" }
        check(code == m.versionCode && code > BuildConfig.VERSION_CODE) { "The downloaded version isn't newer than the installed one" }
        check(signerOf(p) != null && signerOf(p) == signerOf(installedInfo())) { "The downloaded app is signed with a different key. It was not installed." }
    }

    /** Hands the file to Android's installer, which shows its own "Update this app?" question. */
    private fun install(file: File, m: UpdateManifest) {
        val pi = app.packageManager.packageInstaller
        pi.mySessions.forEach { runCatching { pi.abandonSession(it.sessionId) } }
        val id = pi.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName); setSize(file.length())
        })
        pi.openSession(id).use { s ->
            s.openWrite("AFCam.apk", 0, file.length()).use { out -> file.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            Prefs.updatePending = m.versionCode
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            s.commit(PendingIntent.getBroadcast(app, id, Intent(app, UpdateReceiver::class.java).setAction(UpdateReceiver.STATUS), flags).intentSender)
        }
        file.delete()
    }

    /** Answer of Android's installer. */
    fun onInstallStatus(status: Int, message: String?) {
        val rel = (state.value as? State.Installing)?.release
        Prefs.updatePending = 0
        _state.value = if (status == PackageInstaller.STATUS_FAILURE_ABORTED && rel != null) State.Available(rel)
        else State.Failed(when (status) {
            PackageInstaller.STATUS_FAILURE_STORAGE -> "Not enough free space. Free some storage and try again."
            PackageInstaller.STATUS_FAILURE_CONFLICT -> "Android refused it, because it is signed with another key."
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "It doesn't work on this phone."
            PackageInstaller.STATUS_FAILURE_BLOCKED -> "Android blocked it (Play Protect or a phone policy)."
            else -> "Android didn't install the update${message?.let { " ($it)" } ?: ""}"
        }, rel)
    }

    /** After an update was handed to the installer: the version now installed, or null if there's nothing to report. */
    fun confirmInstalled(): String? {
        val want = Prefs.updatePending
        if (want == 0 || BuildConfig.VERSION_CODE < want) return null
        Prefs.updatePending = 0
        return installed
    }

    private const val NOTE_ID = 9001

    private fun notifyAvailable(ctx: Context, r: Release) {
        val open = PendingIntent.getActivity(ctx, 0, Intent(ctx, com.afcam.viewer.ui.PreferencesActivity::class.java).putExtra("updates", true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(R.drawable.ic_update).setContentTitle("Update Available")
            .setContentText("AF Cam ${r.version} · Tap To View").setContentIntent(open).setAutoCancel(true).build()
        runCatching { ctx.getSystemService(NotificationManager::class.java).notify(NOTE_ID, n) }
    }

    private fun textOf(t: Throwable) = when (t) {
        is java.net.UnknownHostException, is java.net.ConnectException, is java.net.SocketTimeoutException -> "GitHub Unavailable. Check the internet connection."
        is javax.net.ssl.SSLException -> "GitHub Connection Not Secure. Check the date and time of this phone."
        is java.io.IOException -> "Connection Lost. Try again."
        is IllegalStateException -> t.message ?: "The update failed"
        else -> "The update failed (${t.javaClass.simpleName})"
    }
}

/** Receives the installer's answer. */
class UpdateReceiver : BroadcastReceiver() {
    companion object { const val STATUS = "com.afcam.viewer.UPDATE_STATUS" }

    override fun onReceive(ctx: Context, i: Intent) {
        if (i.action != STATUS) return
        when (val s = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val ask = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                runCatching { ctx.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit      // this process is replaced by the new version
            else -> Updater.onInstallStatus(s, i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        }
    }
}
