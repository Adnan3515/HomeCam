package com.afcam.viewer

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import com.afcam.viewer.rec.RecCatalog
import com.afcam.viewer.rec.RecPageActivity
import com.afcam.viewer.rec.RecorderActivity
import com.afcam.viewer.ui.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDialog
import java.io.File

/** Settings without the video SDKs, the network and the keystore, none of which exist on a PC. */
class TestApp : Application() {
    override fun onCreate() { super.onCreate(); Prefs.init(this); Updater.init(this) }
}

/** Plain storage instead of the phone's keystore. */
@Implements(Secrets::class)
class FakeSecrets {
    @Implementation fun encrypt(plain: String) = plain
    @Implementation fun decrypt(stored: String) = stored
}

/** A made-up recorder. Nothing here talks to a real one. */
@Implements(LocalApi::class)
class FakeRecorder {
    @Implementation fun login(): Int = -1
    @Implementation fun snapshot(channel: Int): ByteArray? = null
    @Implementation fun isapiRaw(method: String, path: String, body: ByteArray?, outSize: Int, timeoutMs: Int): LocalApi.IsapiResult {
        sent += "$method $path"
        if (method != "GET") return LocalApi.IsapiResult(true, ByteArray(0), 1, "")
        val x = answers.entries.firstOrNull { path.substringBefore('?').endsWith(it.key) }?.value
            ?: return LocalApi.IsapiResult(false, ByteArray(0), 4, "notSupport")
        return LocalApi.IsapiResult(true, ("<?xml version=\"1.0\" encoding=\"UTF-8\"?>$x").toByteArray(), null, "")
    }

    companion object {
        val sent = java.util.Collections.synchronizedList(ArrayList<String>())
        private fun action(day: String, from: String, to: String, type: String) =
            "<ScheduleAction><id>1</id><ScheduleActionStartTime><DayOfWeek>$day</DayOfWeek><TimeOfDay>$from</TimeOfDay></ScheduleActionStartTime>" +
                "<ScheduleActionEndTime><DayOfWeek>$day</DayOfWeek><TimeOfDay>$to</TimeOfDay></ScheduleActionEndTime><Actions><ActionRecordingMode>$type</ActionRecordingMode></Actions></ScheduleAction>"
        val answers = linkedMapOf(
            "/System/deviceInfo" to "<DeviceInfo><deviceName>Home Recorder</deviceName><deviceID>1</deviceID><model>NVR-DEMO</model><firmwareVersion>V4.0.0</firmwareVersion><telecontrolID>255</telecontrolID></DeviceInfo>",
            "/interfaces/1/capabilities" to "<NetworkInterface><IPAddress><addressingType opt=\"static,dynamic\">static</addressingType></IPAddress><MTU min=\"500\" max=\"1500\">1500</MTU></NetworkInterface>",
            "/interfaces/1" to "<NetworkInterface><id>1</id><IPAddress><ipVersion>dual</ipVersion><addressingType>static</addressingType><ipAddress>192.0.2.10</ipAddress><subnetMask>255.255.255.0</subnetMask>" +
                "<DefaultGateway><ipAddress>192.0.2.1</ipAddress></DefaultGateway></IPAddress><Link><MACAddress>00:00:5e:00:53:01</MACAddress><autoNegotiation>true</autoNegotiation></Link><MTU>1500</MTU></NetworkInterface>",
            "/Security/users" to "<UserList><User><id>1</id><userName>admin</userName><userLevel>Administrator</userLevel></User><User><id>2</id><userName>guard01</userName><userLevel>Viewer</userLevel></User></UserList>",
            "/Storage/hdd" to "<hddList><hdd><id>1</id><capacity>3815447</capacity><freeSpace>20480</freeSpace><status>ok</status><property>RW</property><hddType>local</hddType></hdd></hddList>",
            "/InputProxy/channels/status" to "<InputProxyChannelStatusList><InputProxyChannelStatus><id>1</id><online>true</online></InputProxyChannelStatus><InputProxyChannelStatus><id>2</id><online>false</online><chanDetectResult>netUnreachable</chanDetectResult></InputProxyChannelStatus></InputProxyChannelStatusList>",
            "/InputProxy/channels" to "<InputProxyChannelList>" + listOf(1 to "Front Gate", 2 to "Garden").joinToString("") { (i, n) ->
                "<InputProxyChannel><id>$i</id><name>$n</name><sourceInputPortDescriptor><proxyProtocol>HIKVISION</proxyProtocol><ipAddress>192.0.2.${20 + i}</ipAddress><managePortNo>8000</managePortNo><userName>admin</userName></sourceInputPortDescriptor></InputProxyChannel>" } + "</InputProxyChannelList>",
            "/InputProxy/search" to "<VideoSourceList><VideoSourceDescriptor><ipAddress>192.0.2.30</ipAddress><managePortNo>8000</managePortNo><proxyProtocol>HIKVISION</proxyProtocol><model>CAM-DEMO</model></VideoSourceDescriptor></VideoSourceList>",
            "/Streaming/channels/102" to "<StreamingChannel><id>102</id><Video><videoCodecType>H.265</videoCodecType><videoResolutionWidth>640</videoResolutionWidth><vbrUpperCap>2048</vbrUpperCap></Video></StreamingChannel>",
            "/record/tracks/101/capabilities" to "<Track><TrackSchedule><ScheduleBlockList><ScheduleBlock><ScheduleAction><Actions><ActionRecordingMode opt=\"CMR,MOTION,ALARM,ALARMORMOTION,ALARMANDMOTION,EDR\">CMR</ActionRecordingMode></Actions></ScheduleAction></ScheduleBlock></ScheduleBlockList></TrackSchedule></Track>",
            "/record/tracks/101" to "<Track><id>101</id><Enable>true</Enable><Duration>P30DT0H</Duration><TrackSchedule><ScheduleBlockList><ScheduleBlock>" +
                action("Monday", "00:00:00", "24:00:00", "CMR") + action("Tuesday", "00:00:00", "08:00:00", "MOTION") + action("Tuesday", "08:00:00", "18:00:00", "ALARM") +
                action("Wednesday", "06:00:00", "20:00:00", "ALARMORMOTION") + action("Friday", "00:00:00", "12:00:00", "EDR") + "</ScheduleBlock></ScheduleBlockList></TrackSchedule></Track>",
            "/video/motionDetection" to "<MotionDetection><enabled>true</enabled><Grid><rowGranularity>18</rowGranularity><columnGranularity>22</columnGranularity></Grid>" +
                "<MotionDetectionLayout><sensitivityLevel>60</sensitivityLevel><layout><gridMap>" + ("fffc00".repeat(9) + "000000".repeat(9)) + "</gridMap></layout></MotionDetectionLayout></MotionDetection>",
            "/triggers/VMD-1" to "<EventTrigger><id>VMD-1</id><videoInputChannelID>1</videoInputChannelID><EventTriggerNotificationList><EventTriggerNotification><id>center</id><notificationMethod>center</notificationMethod></EventTriggerNotification></EventTriggerNotificationList></EventTrigger>",
        )
    }
}

/**
 * Opens every screen on the PC, light and dark, and saves a picture of each in app/build/screens.
 * It fails when a screen crashes; how it looks is for a person to check.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = TestApp::class, qualifiers = "w393dp-h851dp-xhdpi", shadows = [FakeSecrets::class, FakeRecorder::class],
    instrumentedPackages = ["com.afcam.viewer"])
class ScreenTest {
    private val out = File("build/screens").apply { mkdirs() }

    @Suppress("UNCHECKED_CAST")
    private fun <T> state(name: String, v: T) {
        val f = Connection::class.java.getDeclaredField(name).apply { isAccessible = true }
        (f.get(Connection) as MutableStateFlow<T>).value = v
    }

    private val cams = listOf("Front Gate", "Garden", "Parking", "Store Room", "Reception").mapIndexed { i, n ->
        Camera(i + 1, n, localChannel = 33 + i, supportPtz = i == 0, supportTalk = true)
    }

    @Before fun connect() {
        Prefs.localIp = "192.0.2.10"; Prefs.localPassword = "not-a-real-one"
        state("_route", Route.LOCAL); state("_cameras", cams); state("_status", "Connected directly to the recorder.")
        FakeRecorder.sent.clear()
    }

    /** Lets the background work of a screen finish. */
    private fun settle() = repeat(12) { Thread.sleep(25); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100)) }

    private fun save(v: View, name: String) {
        val b = Bitmap.createBitmap(maxOf(1, v.width), maxOf(1, v.height), Bitmap.Config.ARGB_8888)
        v.draw(Canvas(b))
        File(out, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()

    private fun <A : Activity> screen(type: Class<A>, name: String, intent: Intent = Intent(), then: (A) -> Unit = {}) {
        val c = Robolectric.buildActivity(type, intent).setup()
        settle()
        val a = c.get()
        save(a.window.decorView, name)
        // The rest of a long page.
        views(a.window.decorView).filterIsInstance<ScrollView>().firstOrNull()?.let { s ->
            if (s.childCount > 0 && s.getChildAt(0).height > s.height + 80) { s.scrollTo(0, s.getChildAt(0).height); save(a.window.decorView, "$name-end") }
        }
        then(a); settle()
        ShadowDialog.getLatestDialog()?.let { d -> if (d.isShowing) { d.window?.decorView?.let { save(it, "$name-dialog") }; d.dismiss() } }
        c.pause().stop().destroy()
    }

    private fun tap(a: Activity, text: String) {
        val v = views(a.window.decorView).firstOrNull { (it as? TextView)?.text?.toString() == text && it.isShown } ?: error("No \"$text\" on ${a.title}")
        generateSequence(v) { it.parent as? View }.first { it.hasOnClickListeners() }.performClick()
    }

    private fun all(tag: String) {
        screen(MainActivity::class.java, "$tag-home")
        screen(SettingsActivity::class.java, "$tag-settings")
        screen(PreferencesActivity::class.java, "$tag-preferences")
        screen(NetworkActivity::class.java, "$tag-network")
        screen(RoleActivity::class.java, "$tag-role")
        screen(SetupActivity::class.java, "$tag-setup")
        screen(WorkersActivity::class.java, "$tag-workers")
        screen(OnlineUsersActivity::class.java, "$tag-online")
        screen(StorageActivity::class.java, "$tag-delete")
        screen(ManageCamerasActivity::class.java, "$tag-cameras")
        screen(GalleryActivity::class.java, "$tag-gallery")
        screen(AlarmsActivity::class.java, "$tag-events")
        screen(PlaybackActivity::class.java, "$tag-playback", Intent().putExtra("tab", true))
        screen(LiveActivity::class.java, "$tag-live", LiveActivity.intent(RuntimeEnvironment.getApplication(), cams[0]))
        screen(LiveActivity::class.java, "$tag-live-empty", LiveActivity.intent(RuntimeEnvironment.getApplication(), cams[0])) { a ->
            // Without the "no recorder" message, for the pictures in the README.
            views(a.window.decorView).filter { it.isShown && (it as? TextView)?.text?.contains("Recorder Login Failed") == true }.forEach { (it.parent as View).visibility = View.INVISIBLE }
            save(a.window.decorView, "$tag-live-empty")
        }
        screen(RecorderActivity::class.java, "$tag-recorder")
        screen(ActivationActivity::class.java, "$tag-install")
    }

    private fun page(group: String, page: String, tab: String): Intent {
        val g = RecCatalog.groups.indexOfFirst { it.title == group }; val p = RecCatalog.groups[g].pages.indexOfFirst { it.title == page }
        return Intent().putExtra("g", g).putExtra("p", p).putExtra("t", RecCatalog.groups[g].pages[p].tabs.indexOfFirst { it.title == tab })
    }

    private fun rec(tag: String) {
        screen(RecPageActivity::class.java, "$tag-rec-info", page("System", "System Settings", "Device Information"))
        screen(RecPageActivity::class.java, "$tag-rec-maintenance", page("System", "Maintenance", "Maintenance")) { tap(it, "Factory Reset") }
        screen(RecPageActivity::class.java, "$tag-rec-users", page("System", "Recorder Users", "Users")) { tap(it, "guard01") }
        screen(RecPageActivity::class.java, "$tag-rec-tcpip", page("Network", "Basic Network", "TCP/IP")) { tap(it, "Static") }
        screen(RecPageActivity::class.java, "$tag-rec-ipcams", page("Cameras", "IP Cameras", "IP Cameras")) { tap(it, "Garden") }
        screen(RecPageActivity::class.java, "$tag-rec-schedule", page("Storage", "Recording Schedule", "Recording Schedule")) { tap(it, "Tue") }
        screen(RecPageActivity::class.java, "$tag-rec-motion", page("Events", "Event Detection", "Motion")) { tap(it, "Edit Motion Area") }
        screen(RecPageActivity::class.java, "$tag-rec-hdd", page("Storage", "Hard Drives", "Hard Drives")) { tap(it, "Hard Drive 1") }
    }

    @Test fun light() { all("light"); rec("light") }
    @Test @Config(qualifiers = "+night") fun dark() { all("dark"); rec("dark") }

    /** Large text must not crash or lose the actions. */
    @Test fun largeText() {
        RuntimeEnvironment.setFontScale(2f)
        screen(MainActivity::class.java, "large-home")
        screen(PlaybackActivity::class.java, "large-playback", Intent().putExtra("tab", true))
        screen(RecPageActivity::class.java, "large-rec-schedule", page("Storage", "Recording Schedule", "Recording Schedule"))
        screen(LiveActivity::class.java, "large-live", LiveActivity.intent(RuntimeEnvironment.getApplication(), cams[0]))
    }

    /** Every tab of every recorder page opens, also when the recorder doesn't support it. */
    @Test fun everyRecorderTab() {
        for (g in RecCatalog.groups) for (p in g.pages) for (t in p.tabs)
            screen(RecPageActivity::class.java, "tab", page(g.title, p.title, t.title))
        assertTrue("Opening pages must never change anything", FakeRecorder.sent.none { !it.startsWith("GET") })
    }

    /** A worker's phone: no navigation, no owner screens, and Playback only when the owner turned it on. */
    @Test fun worker() {
        Prefs.workerMode = true; Prefs.workerChannels = setOf(1, 2); Prefs.workerPlayChannels = emptySet()
        state("_cameras", cams.take(2))
        screen(MainActivity::class.java, "worker-home") { a ->
            assertTrue("A worker without Playback has no navigation bar", a.findViewById<View>(R.id.nav) == null)
        }
        for (type in listOf(SettingsActivity::class.java, NetworkActivity::class.java, PreferencesActivity::class.java, SetupActivity::class.java, WorkersActivity::class.java, OnlineUsersActivity::class.java,
            StorageActivity::class.java, ManageCamerasActivity::class.java, AlarmsActivity::class.java, RecorderActivity::class.java, RecPageActivity::class.java)) {
            val c = Robolectric.buildActivity(type).setup(); settle()
            assertTrue("${type.simpleName} must close on a worker's phone", c.get().isFinishing)
        }
        assertTrue(FakeRecorder.sent.none { !it.startsWith("GET") })
        screen(PlaybackActivity::class.java, "worker-playback-off") { a ->
            assertTrue("Playback shows no video without the permission", views(a.window.decorView).none { it is VideoPane })
        }
        Prefs.workerPlayChannels = setOf(1)
        screen(MainActivity::class.java, "worker-home-playback") { a -> assertTrue(a.findViewById<View>(R.id.nav) != null) }
    }

    @Test fun scanner() = screen(ScanActivity::class.java, "scanner") { a ->
        for (t in listOf("Light", "Cancel")) assertTrue(t, views(a.window.decorView).any { (it as? TextView)?.text?.toString() == t && it.isShown })
    }

    /** Mobile Access: on, answered to the worker's phone, other cameras, and off only when EZVIZ confirms it. */
    @Test fun mobileAccess() {
        val asked = mutableListOf<Pair<String, Map<String, String>>>(); var broken = ""; var saved = ""
        val real = WorkerCloud.post; val login = WorkerCloud.signedIn
        WorkerCloud.signedIn = { true }
        WorkerCloud.post = { url, form ->
            val path = url.substringAfter("/ram/"); asked += path to form
            if (path == "policy/set") saved = form["policy"]!!
            com.google.gson.JsonParser.parseString(when {
                path == broken -> """{"code":"49999","msg":"no"}"""
                path == "account/create" -> """{"code":"200","data":{"accountId":"acc1"}}"""
                path == "account/get" -> """{"code":"200","data":{"accountId":"acc1","policy":$saved}}"""
                path == "token/get" -> """{"code":"200","data":{"accessToken":"pass-1","expireTime":${System.currentTimeMillis() + 7L * 24 * 3_600_000}}}"""
                path == "account/list" -> """{"code":"200","page":{"total":1},"data":[{"accountId":"acc1"}]}"""
                else -> """{"code":"200"}"""
            }).asJsonObject
        }
        try {
            Prefs.appKey = "key"; Prefs.appSecret = "owner-secret"; Prefs.accessToken = "owner-token"; Prefs.tokenExpiry = Long.MAX_VALUE; Prefs.nvrCloudSerial = "ABC123456"; Prefs.apiDomain = "https://isgpopen.ezvizlife.com"
            Prefs.setVerifyCode("ABC123456", "QWERTY")
            Workers.types = listOf(Workers.Type("Guard", listOf(1, 2))); Workers.workers = listOf(Workers.Worker("Ali", "ali", "Guard", 4))
            fun ali() = Workers.workers.single()
            val beat = PresenceCodec.Beat(ts = 10, v = "")
            assertNull("off by default", WorkerCloud.answer("ali", beat))

            broken = "policy/set"; assertTrue(WorkerCloud.turnOn(ali()) != null); assertNull(ali().cloudId)
            assertTrue("nothing is left behind", asked.last().first == "account/delete"); broken = ""
            assertNull(WorkerCloud.turnOn(ali())); assertTrue(ali().cloudId == "acc1")
            screen(WorkersActivity::class.java, "workers-mobile") { a -> tap(a, "Ali") }

            val g = WorkerCloud.answer("ali", beat)!!
            assertTrue(g.on && g.token == "pass-1" && g.ch == listOf(1, 2) && !g.play)
            assertTrue("never the owner's login", listOf("owner-secret", "owner-token").none { it in g.toString() })
            assertNull("has everything", WorkerCloud.answer("ali", beat.copy(v = g.version(), until = g.until)))
            assertNull("an older app", WorkerCloud.answer("ali", beat.copy(v = "-")))

            broken = "account/delete"; assertTrue(WorkerCloud.turnOff(ali()) != null); assertTrue("still on", ali().cloudId == "acc1"); broken = ""
            assertNull(WorkerCloud.turnOff(ali())); val off = WorkerCloud.answer("ali", beat.copy(v = g.version()))!!; assertTrue(!off.on)

            // On the worker's phone.
            Prefs.clearAll(); Prefs.workerMode = true; Prefs.workerChannels = setOf(1); Prefs.workerPlayChannels = setOf(1)
            WorkerCloud.apply(g.copy(host = "https://evil.example")); assertNull(WorkerCloud.grant)
            WorkerCloud.apply(g); assertTrue(WorkerCloud.valid()); assertTrue("only what the recorder allows too", WorkerCloud.cameras().map { it.index } == listOf(1))
            val cam = WorkerCloud.cameras()[0]
            assertTrue(Access.live(cam)); assertTrue("no recordings", !Access.playback(cam))
            assertTrue(!Access.live(cam.copy(cloudCameraNo = 2))); assertTrue(!Access.live(cam.copy(cloudSerial = "OTHER")))
            WorkerCloud.apply(off); assertNull(WorkerCloud.grant); assertTrue(!Access.live(cam) && Prefs.accessToken.isEmpty())
            WorkerCloud.apply(g); assertNull("an older answer changes nothing back", WorkerCloud.grant)
        } finally { WorkerCloud.post = real; WorkerCloud.signedIn = login }
    }

    /** A change shows "Unsaved Changes", is sent only by Save, and leaving asks first. */
    @Test fun unsavedChanges() {
        screen(RecPageActivity::class.java, "unsaved", page("System", "System Settings", "Device Information")) { a ->
            fun bar() = views(a.window.decorView).any { (it as? TextView)?.text?.toString() == "Unsaved Changes" && it.isShown }
            assertTrue(!bar())
            views(a.window.decorView).filterIsInstance<android.widget.EditText>().first().setText("New Name"); settle()
            assertTrue("The bar appears after a change", bar())
            save(a.window.decorView, "unsaved-bar")
            a.onBackPressedDispatcher.onBackPressed(); settle()
            assertTrue("Back asks first", !a.isFinishing && ShadowDialog.getLatestDialog()?.isShowing == true)
            ShadowDialog.getLatestDialog().dismiss()
            assertTrue(FakeRecorder.sent.none { it.startsWith("PUT") })
            tap(a, "Save"); settle()
            assertTrue("Save sends the change", FakeRecorder.sent.any { it == "PUT /ISAPI/System/deviceInfo" })
            assertTrue("The bar goes away after saving", !bar())
        }
    }

    private fun panes(a: Activity) = views(a.window.decorView).filterIsInstance<VideoPane>().filter { it.isShown }
    private fun button(a: View, what: String) = views(a).firstOrNull { it.contentDescription == what && it.isShown }
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))

    /** Turned sideways, the cameras get the whole screen on Home, in Live View and in Playback. */
    @Test @Config(qualifiers = "w851dp-h393dp-land-xhdpi") fun sideways() {
        for ((n, rows, cols) in listOf(Triple(1, 1, 1), Triple(4, 2, 2), Triple(9, 3, 3))) {
            Prefs.gridSize = n
            screen(MainActivity::class.java, "land-home-$n") { a ->
                val all = a.window.decorView; val p = panes(a).first()
                assertTrue("$n: ${p.width}x${p.height} of ${all.width}x${all.height}", p.height >= all.height / rows - 8 && p.width >= all.width / cols - 8)
                assertTrue(a.findViewById<View>(R.id.nav)?.isShown != true && !a.findViewById<View>(R.id.header).isShown)
            }
        }
        Prefs.gridSize = 4
        screen(LiveActivity::class.java, "land-live", LiveActivity.intent(RuntimeEnvironment.getApplication(), cams[0])) { a ->
            val p = panes(a).single()
            assertTrue(p.height == a.window.decorView.height && p.width == a.window.decorView.width)
            assertTrue("The way back is shown first", button(a.window.decorView, "Exit Full Screen") != null)
            pass(5000); assertTrue("then hidden", button(a.window.decorView, "Exit Full Screen") == null)
            p.performClick(); assertTrue("and back after a tap", button(a.window.decorView, "Exit Full Screen") != null)
        }
        screen(PlaybackActivity::class.java, "land-playback", Intent().putExtra("tab", true).putExtra("cam", cams[0]).putExtra("more", intArrayOf(2, 3, 4))) { a ->
            val ps = panes(a)
            assertTrue(ps.size == 4 && ps[0].height >= a.window.decorView.height / 2 - 2 && ps[0].width >= a.window.decorView.width / 2 - 2)
            assertTrue(button(a.window.decorView, "Pause") != null)
            pass(5000); assertTrue("The bar hides by itself", button(a.window.decorView, "Pause") == null); save(a.window.decorView, "land-playback-clean")
            ps[1].onDoubleTap!!(); settle()
            assertTrue("Double tap: only this camera", panes(a).single().let { it === ps[1] && it.height == a.window.decorView.height })
            save(a.window.decorView, "land-playback-solo")
            ps[1].onDoubleTap!!(); settle(); assertTrue("and back to all", panes(a).size == 4)
        }
    }

    /** On Home nothing covers the cameras until one is tapped; only that one shows its buttons. */
    @Test fun tapAndDoubleTap() {
        screen(MainActivity::class.java, "tap-home") { a ->
            val root = a.window.decorView; val ps = panes(a)
            assertTrue(button(root, "Camera Actions") == null && button(root, "Reload Camera") == null)
            assertTrue("No state text under the cameras", views(root).none { (it as? TextView)?.text?.toString() == "Live" })
            ps[0].performClick(); assertTrue(button(ps[0], "Camera Actions") != null && button(ps[0], "Open Live View") != null)
            ps[1].performClick(); assertTrue(button(ps[0], "Camera Actions") == null && button(ps[1], "Camera Actions") != null)
            settle(); save(root, "tap-home-buttons")
            pass(5000); assertTrue(button(root, "Camera Actions") == null)
            ps[1].onDoubleTap!!()
            val i = shadowOf(a).nextStartedActivity
            assertTrue(i.component!!.className.endsWith("LiveActivity") && i.getBooleanExtra("full", false))
        }
        // Full screen opened by a double tap turns the picture sideways; from Playback too.
        screen(LiveActivity::class.java, "tap-live", LiveActivity.intent(RuntimeEnvironment.getApplication(), cams[0], full = true)) { a ->
            assertTrue(a.requestedOrientation == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE)
        }
        screen(PlaybackActivity::class.java, "tap-playback", Intent().putExtra("tab", true).putExtra("cam", cams[0]).putExtra("more", intArrayOf(2, 3, 4))) { a ->
            panes(a)[2].onDoubleTap!!()
            assertTrue(a.requestedOrientation == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE)
        }
    }
}
