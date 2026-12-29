package com.afcam.viewer

import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64

class LogicTest {
    // ---- mobile access of workers ----

    @Test fun mobileAccessIsPrivateAndOnlyForOneWorker() {
        val g = PresenceCodec.Grant(5, 7, true, "key", "ABC123456", "https://isgpopen.ezvizlife.com", "token", 99, "QWERTY", true, listOf(1, 3))
        val p = PresenceCodec.encodeGrant("ali", "secret", g)
        assertEquals(g, PresenceCodec.decodeGrant(p, "ali", "secret"))
        assertNull(PresenceCodec.decodeGrant(p, "ali", "other")); assertNull(PresenceCodec.decodeGrant(p, "bob", "secret"))
        for (i in p.indices) assertNull(PresenceCodec.decodeGrant(p.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }, "ali", "secret"))
        assertNull("not a worker's message", PresenceCodec.decode(p, mapOf("ali" to "secret")))
        assertNull(PresenceCodec.decodeGrant(PresenceCodec.encode("ali", "secret", PresenceCodec.Beat()), "ali", "secret"))
        // The same number is in LogicTests.cs of AF Cam PC.
        assertEquals("a630a8350b64e7fd", g.version()); assertEquals(g.version(), g.copy(re = 1, token = "x", until = 1, host = "").version()); assertNotEquals(g.version(), g.copy(ch = listOf(1)).version())
    }

    /** Made by the real code of AF Cam PC. */
    @Test fun answersOfThePcAreRead() {
        val g = PresenceCodec.decodeGrant("48435002C7915507214926476A7CEDE3CA479AEA62FF1A08F1E565B1B76288B670D7B689E4A3B19AB3BF1D5A59B21AE53180AC6E13ECAB82830632A69F3333DAB02603666DB6EB01C07B8ADE969D55C207C9FE9DE6FBCB5A5509F47B5313750E41EA19F5C2727F1AAF57E2D24C005A1C92B325CE7A62EFC3FDAB27814D5A451D841B86CD490C1B972FD7AC9F7FED1A57AD751E1240D9118D8BA8A552344B40F08DA08A7DDA0E6F554021BA0E9ADBF49C541CB608A1DE00CD01C5005E7FF1D726C04362AC73737E46375D345E93D75E34392B99009D4D22D95469".chunked(2).map { it.toInt(16).toByte() }.toByteArray(), "ali", "secret")!!
        assertTrue(g.on && !g.play); assertEquals(listOf(10L, 7L), listOf(g.re, g.at)); assertEquals(listOf("pass-1", "ABC123456", "QWERTY", "key"), listOf(g.token, g.serial, g.code, g.key)); assertEquals(listOf(1, 2), g.ch)
        assertTrue(WorkerCloud.trusted(g.host))
    }

    @Test fun ezvizAllowsAWorkerOnlyTheirCameras() {
        assertEquals("""{"Statement":[{"Permission":"Get","Resource":["dev:ABC123456"]},{"Permission":"Get,Real","Resource":["cam:ABC123456:1","cam:ABC123456:3"]}]}""", WorkerCloud.policy("ABC123456", listOf(3, 1), false))
        assertTrue(WorkerCloud.policy("ABC123456", listOf(1), true).contains("Replay"))
    }

    @Test fun thePassGoesOnlyToEzviz() {
        assertTrue(WorkerCloud.trusted("https://isgpopen.ezvizlife.com"))
        for (u in listOf("", "http://isgpopen.ezvizlife.com", "https://ezvizlife.com.evil.net", "https://evil.net/.ezvizlife.com", "https://a@evil.net", "https://evilezvizlife.com")) assertFalse(u, WorkerCloud.trusted(u))
    }

    // ---- loading and reload ----

    @Test fun stagesOnlyGoUpAndOnlyReadyIs100() {
        val p = LoadStage.values().map { it.percent }
        assertEquals(p.sorted(), p)
        assertEquals(listOf(LoadStage.READY), LoadStage.values().filter { it.percent == 100 })
    }

    @Test fun retriesAreLimitedAndGetSlower() {
        val r = RetryPolicy()
        val waits = generateSequence { r.next() }.take(100).toList()
        assertEquals(r.max, waits.size)
        assertEquals(waits.sorted(), waits)
        assertNull(r.next())
        r.reset()
        assertEquals(waits.first(), r.next())
    }

    @Test fun stallNeedsRealInactivity() {
        val t = 100_000L
        assertFalse(StallRule.stalled(t, t - 1000, t - 1000, true))
        assertTrue(StallRule.stalled(t, t - 9000, t - 9000, true))
        assertFalse("data still arrives", StallRule.stalled(t, t - 9000, t - 100, true))
        assertTrue("data arrives but nothing is drawn", StallRule.stalled(t, t - 16_000, t - 100, true))
        assertFalse("hidden window", StallRule.stalled(t, 0, 0, false))
    }

    // ---- zoom ----

    @Test fun zoomKeepsPointAndStaysInside() {
        val z = ZoomState().apply { resize(1000f, 500f) }
        z.zoomBy(2f, 1000f, 0f)                       // top right corner stays in the corner
        assertEquals(2f, z.scale, 0.001f); assertEquals(-1000f, z.tx, 0.01f); assertEquals(0f, z.ty, 0.01f)
        z.pan(5000f, 5000f); assertEquals(0f, z.tx, 0f); assertEquals(0f, z.ty, 0f)
        z.pan(-5000f, -5000f); assertEquals(-1000f, z.tx, 0f); assertEquals(-500f, z.ty, 0f)
        z.zoomBy(100f); assertEquals(z.maxScale, z.scale, 0f)
        z.zoomBy(0.001f); assertFalse(z.zoomed); assertEquals(0f, z.tx, 0f); assertEquals(1f, z.scale, 0f)
    }

    @Test fun zoomSurvivesRotationAndResets() {
        val z = ZoomState().apply { resize(1000f, 500f); zoomBy(2f, 500f, 250f) }
        z.resize(2000f, 1000f)
        assertEquals(-1000f, z.tx, 0.01f); assertEquals(-500f, z.ty, 0.01f)
        z.reset(); assertEquals(1f, z.scale, 0f); assertEquals(0f, z.tx, 0f)
        z.pan(50f, 50f); assertEquals("no panning when not zoomed", 0f, z.tx, 0f)
    }

    @Test fun windowsZoomIndependently() {
        val a = ZoomState().apply { resize(100f, 100f) }; val b = ZoomState().apply { resize(100f, 100f) }
        a.zoomBy(3f)
        assertTrue(a.zoomed); assertFalse(b.zoomed)
    }

    // ---- worker permissions ----

    private fun doc(general: String, vararg ch: Triple<Int, Boolean, Boolean>) = "<UserPermission><id>3</id><localPermission><preview>true</preview><playBack>true</playBack></localPermission>" +
        "<remotePermission><upgrade>true</upgrade><ptzControl>true</ptzControl><preview>true</preview><playBack>$general</playBack><videoChannelPermissionList>" +
        ch.joinToString("") { "<videoChannelPermission><id>${it.first}</id><preview>${it.second}</preview><playBack>${it.third}</playBack><record>true</record></videoChannelPermission>" } +
        "</videoChannelPermissionList></remotePermission></UserPermission>"

    @Test fun readsPermissions() {
        val d = doc("true", Triple(1, true, true), Triple(2, true, false), Triple(3, false, false))
        assertEquals(setOf(1, 2), Workers.remoteLiveChannels(d))
        assertEquals(setOf(1), Workers.remotePlaybackChannels(d))
        assertEquals("switched off for the whole user", emptySet<Int>(), Workers.remotePlaybackChannels(doc("false", Triple(1, true, true))))
        assertNull(Workers.remotePlaybackChannels("<UserPermission/>"))
    }

    @Test fun writesOnlyLiveAndPlaybackOfChosenCameras() {
        val d = doc("true", Triple(1, true, true), Triple(2, true, true), Triple(3, true, true))
        val live = Workers.permissionsXml(d, setOf(2), false)
        assertEquals(setOf(2), Workers.remoteLiveChannels(live)); assertEquals(emptySet<Int>(), Workers.remotePlaybackChannels(live))
        val both = Workers.permissionsXml(d, setOf(2, 3), true)
        assertEquals(setOf(2, 3), Workers.remoteLiveChannels(both)); assertEquals(setOf(2, 3), Workers.remotePlaybackChannels(both))
        for (x in listOf(live, both)) {
            assertFalse(x.contains("<upgrade>true")); assertFalse(x.contains("<ptzControl>true")); assertFalse(x.contains("<record>true"))
            assertFalse(x.substringBefore("</localPermission>").contains(">true<"))
        }
    }

    @Test fun workerRequestsAreLimited() {
        val ok = setOf(2)
        fun may(m: String, p: String) = Access.workerMayRequest(m, p, ok)
        assertTrue(may("GET", "/ISAPI/Security/UserPermission")); assertTrue(may("GET", "/ISAPI/ContentMgmt/InputProxy/channels"))
        assertTrue(may("POST", "/ISAPI/ContentMgmt/record/tracks/201/dailyDistribution"))
        assertFalse("other camera", may("POST", "/ISAPI/ContentMgmt/record/tracks/301/dailyDistribution"))
        assertFalse(may("PUT", "/ISAPI/Security/UserPermission/3")); assertFalse(may("DELETE", "/ISAPI/Security/users/3"))
        assertFalse(may("PUT", "/ISAPI/System/reboot")); assertFalse(may("GET", "/ISAPI/ContentMgmt/Storage/hdd"))
        assertFalse(may("PUT", "/ISAPI/ContentMgmt/record/tracks/201")); assertFalse(may("GET", "/ISAPI/Security/onlineUser"))
        assertFalse(may("GET", "/ISAPI/Security/users/../../System/configurationData"))
    }

    // ---- online users ----

    private val logins = mapOf("ali" to "Abc234xyzKLM", "omar" to "Qwe789rtyNOP")

    @Test fun beatIsPrivateAndAuthentic() {
        val b = PresenceCodec.Beat(123, "s", "on", 4, "Live view: GATE", "Phone", "Android 14", "1.3")
        val p = PresenceCodec.encode("ali", logins["ali"]!!, b)
        assertEquals("ali" to b, PresenceCodec.decode(p, logins))
        val raw = String(p, Charsets.ISO_8859_1)
        assertFalse(raw.contains("ali")); assertFalse(raw.contains("GATE")); assertFalse(raw.contains("Abc234"))
        for (i in p.indices) assertNull("changed byte $i", PresenceCodec.decode(p.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }, logins))
        assertNull(PresenceCodec.decode(p, mapOf("ali" to "otherPassword1")))
        assertNull(PresenceCodec.decode(ByteArray(5), logins)); assertNull(PresenceCodec.decode(ByteArray(0), logins))
    }

    @Test fun oldOrRepeatedBeatsAreIgnored() {
        val now = 10_000_000_000L
        assertTrue(PresenceRule.fresh(now, now - 10_000, now))
        assertFalse(PresenceRule.fresh(now - 10_000, now - 10_000, now))
        assertFalse(PresenceRule.fresh(now - 3_600_000, 0, now))
    }

    @Test fun nobodyStaysOnlineForever() {
        val t = 1_000_000_000L
        fun s(age: Long, st: String = "on", act: Long = t) = PresenceRule.status(t, t - age, act, st)
        assertEquals(PresenceRule.Dot.ONLINE, s(5_000).dot); assertTrue(s(5_000).active)
        assertFalse("open but not touched", s(5_000, act = t - 120_000).active)
        assertEquals(PresenceRule.Dot.IDLE, s(30_000).dot)
        assertEquals(PresenceRule.Dot.IDLE, s(5_000, "bg").dot)
        assertEquals(PresenceRule.Dot.OFFLINE, s(61_000).dot); assertEquals(PresenceRule.Dot.OFFLINE, s(61_000, "bg").dot)
        assertEquals(PresenceRule.Dot.OFFLINE, s(1_000, "bye").dot)
        assertEquals(PresenceRule.Dot.OFFLINE, PresenceRule.status(t, 0, 0, "").dot)
    }

    @Test fun readsRecorderLoginList() {
        val l = RecorderUser.parse("<OnlineUserList><OnlineUser><id>1</id><userName>admin</userName><loginTime>2026-01-02T03:04:05</loginTime><ipAddress>10.0.0.5</ipAddress></OnlineUser><OnlineUser><id>2</id><userName>ali</userName></OnlineUser></OnlineUserList>")
        assertEquals(listOf("admin", "ali"), l.map { it.user }); assertEquals("10.0.0.5", l[0].ip)
    }

    // ---- updates ----

    @Test fun comparesVersions() {
        assertTrue(UpdateManifest.compareVersions("v1.10", "1.9") > 0); assertEquals(0, UpdateManifest.compareVersions("v1.3", "1.3.0"))
        assertTrue(UpdateManifest.compareVersions("1.2", "1.3") < 0)
    }

    @Test fun onlyGenuineManifestsAreAccepted() {
        val keys = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val mine = keys.generateKeyPair(); val other = keys.generateKeyPair()
        fun sign(b: ByteArray, k: java.security.KeyPair) = Base64.getMimeEncoder().encodeToString(Signature.getInstance("SHA256withRSA").run { initSign(k.private); update(b); sign() })
        val json = """{"package":"com.homecam.viewer","versionCode":9,"versionName":"1.9","minSdk":24,"apk":"AFCam.apk","size":5,"sha256":"AB"}""".toByteArray()
        val m = UpdateManifest.verified(json, sign(json, mine), mine.public)
        assertEquals(9, m.versionCode); assertEquals("ab", m.sha256)
        fun refused(j: ByteArray, s: String) = assertTrue(runCatching { UpdateManifest.verified(j, s, mine.public) }.isFailure)
        refused(json, sign(json, other))
        refused(String(json).replace("\"versionCode\":9", "\"versionCode\":10").toByteArray(), sign(json, mine))
        refused(json, ""); refused(json, "!!!")
        val foreign = String(json).replace("com.homecam.viewer", "com.other").toByteArray(); refused(foreign, sign(foreign, mine))
    }

    // ---- network performance ----

    @Test fun profileFollowsMeasurements() {
        assertEquals(Profile.HIGH, ProfileRule.pick(8, 0, 0, local = true))
        assertEquals(Profile.HIGH, ProfileRule.pick(null, 0, 0, local = true))
        assertEquals("the cloud must first prove itself", Profile.BALANCED, ProfileRule.pick(null, 0, 0, local = false))
        assertEquals(Profile.BALANCED, ProfileRule.pick(200, 0, 0, local = false))
        assertEquals("pictures standing still count, however fast the answers are", Profile.LOW, ProfileRule.pick(5, 7_000, 3, local = true))
        assertEquals(Profile.LOW, ProfileRule.pick(900, 0, 0, local = false))
    }

    @Test fun qualityGoesDownFastAndUpSlowly() {
        val r = QualityRule(10_000); var t = 0L; var hd = true; val steps = mutableListOf<Pair<Long, QualityRule.Step>>()
        fun run(sec: Int, still: Long, up: Boolean = true) = repeat(sec * 2) { t += 500; val s = r.tick(t, still, hd, up && !hd); if (s != QualityRule.Step.STAY) { steps += t to s; hd = s == QualityRule.Step.UP } }
        run(30, 0); assertTrue("a good network is left alone", steps.isEmpty())
        run(4, 500); assertEquals(QualityRule.Step.DOWN, steps.single().second)
        run(8, 0); assertEquals(1, steps.size)
        run(5, 0); assertEquals(QualityRule.Step.UP, steps.last().second)
        run(4, 500); assertEquals(QualityRule.Step.DOWN, steps.last().second)
        val n = steps.size; run(300, 0, up = false); assertEquals("not up while HD is blocked", n, steps.size)
    }

    @Test fun hdStaysAwayLongerEachTime() {
        val b = HdBackoff(); assertTrue(b.allowed(0))
        var t = 0L; val waits = (1..6).map { b.failed(t); val s = t; while (!b.allowed(t)) t += 60_000; ((t - s) / 60_000).toInt() }
        assertEquals(listOf(1, 2, 4, 8, 10, 10), waits)
        b.proven(); assertTrue(b.allowed(t))
    }

    @Test fun tilesStartInOrderAndNotAllAtOnce() {
        var limit = 2; val g = StartGate { limit }; val started = mutableListOf<Int>()
        (1..5).forEach { n -> g.enter { started += n } }
        assertEquals(listOf(1, 2), started)
        g.leave(); assertEquals(listOf(1, 2, 3), started)
        limit = 1; g.leave(); assertEquals("fewer at once on a weak network", listOf(1, 2, 3), started)
        g.leave(); g.leave(); g.leave(); assertEquals(listOf(1, 2, 3, 4, 5), started); assertEquals(0, g.active)
    }

    @Test fun homeNetworkIsRecognised() {
        val own = byteArrayOf(192.toByte(), 168.toByte(), 1, 77)
        assertTrue(sameSubnet("192.168.1.5", own, 24)); assertTrue(!sameSubnet("192.168.2.5", own, 24)); assertTrue(sameSubnet("192.168.2.5", own, 16))
        assertTrue(!sameSubnet("recorder.example", own, 24)); assertTrue(!sameSubnet("", own, 24)); assertTrue(!sameSubnet("192.168.1.5", ByteArray(16), 64))
    }
}
