package com.afcam.viewer

import com.google.gson.JsonParser
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket

/** The link to AF Cam PC. The numbers are also in LinkTests.cs there, so both apps stay compatible. */
class LinkTest {
    private val CODE = "7K0Q1ZXMA4TC"
    private val SECRET = "088F970C3CF8097D057D5C8AFE74251EC2270DD135A73821E2ECDC4E13C2F189"
    private fun b(from: Int, n: Int) = ByteArray(n) { (from + it).toByte() }

    @Test fun keysAreTheSameAsOnThePc() {
        val (a, b, c) = LinkCodec.keys(b(0, 32), b(100, 16), b(1, 91), b(50, 91)).map { LinkCodec.hex(it) }
        assertEquals("C3056F12D67C832CC81959E0BFD9564EC42BE505AA7BFD3875E85062BDA22C20", a)
        assertEquals("AD593DA8C0986A4A1969023F23741EE69E8524796F9E63363BBB0A7CC7E6AB53", b)
        assertEquals("0A95C460ECA71A3A7433875D191C02A5D9D86FDC3DE3292F125D2FC9EDE94B9E", c)
    }

    @Test fun onlyRealCodesAreRead() {
        assertEquals(CODE, LinkCodec.code(LinkCodec.PREFIX + CODE)); assertEquals(CODE, LinkCodec.code(" ${CODE.lowercase().chunked(4).joinToString(" - ")} "))
        assertEquals(CODE, LinkCodec.code(CODE.replace('0', 'o').replace('1', 'l')))
        assertNull(LinkCodec.code("HOMECAM-WORKER1:abc")); assertNull(LinkCodec.code(CODE.dropLast(1))); assertNull(LinkCodec.code(CODE.replaceFirst('7', '8'))); assertNull(LinkCodec.code(""))
        assertEquals(SECRET, LinkCodec.hex(LinkCodec.secret(CODE)))
    }

    @Test fun messagesCannotBeChangedOrRepeated() {
        val out = ByteArrayOutputStream()
        LinkCodec.Channel(ByteArrayInputStream(ByteArray(0)), out, b(1, 32), b(2, 32), b(3, 32), b(0, 8)).send("secret")
        val sent = out.toByteArray()
        assertFalse(String(sent, Charsets.ISO_8859_1).contains("secret"))
        fun reader(data: ByteArray) = LinkCodec.Channel(ByteArrayInputStream(data), out, b(2, 32), b(1, 32), b(3, 32), b(0, 8))
        assertEquals("secret", reader(sent).receive())
        assertThrows(Exception::class.java) { reader(sent.copyOf().also { it[6] = (it[6] + 1).toByte() }).receive() }
        assertThrows(Exception::class.java) { reader(sent + sent).run { receive(); receive() } }
    }

    @Test fun strangersGetNoAnswer() {
        val out = ByteArrayOutputStream()
        assertNull(LinkCodec.answer(ByteArrayInputStream("HCL1".toByteArray() + b(0, 8) + byteArrayOf(0, 91) + b(0, 91)), out) { null })
        assertEquals(0, out.size())
    }

    /** With AFCAM_LINK_FILE set: plays the phone for the PC's test "Real_Android_code". */
    @Test fun talksToTheRealPcCode() {
        val f = System.getenv("AFCAM_LINK_FILE")?.let { File(it) }; assumeTrue(f != null)
        while (!f!!.exists() || f.length() < 26) Thread.sleep(200)
        val secret = LinkCodec.secret(LinkCodec.code(f.readText())!!)
        fun state(pass: String) = """{"type":"state","name":"Kotlin Phone","sections":{"recorder":{"t":${System.currentTimeMillis()},"data":{"host":"127.0.0.9","port":8000,"user":"admin","pass":"$pass"}}}}"""
        ServerSocket(LinkCodec.PORT, 5, InetAddress.getByName("127.0.0.1")).use { server ->
            val link = server.accept().use { s ->
                val c = LinkCodec.answer(s.getInputStream(), s.getOutputStream()) { id -> secret.takeIf { LinkCodec.id(secret, LinkCodec.PAIR).contentEquals(id) } }!!
                c.send(state("Größe 1"))
                val o = JsonParser.parseString(c.receive()).asJsonObject
                assertEquals("TEST-PC", o.get("name").asString)
                assertEquals("Größe 1", o.getAsJsonObject("sections").getAsJsonObject("recorder").getAsJsonObject("data").get("pass").asString)
                c.send("""{"type":"ok"}"""); c.linkKey
            }
            server.accept().use { s ->
                val c = LinkCodec.answer(s.getInputStream(), s.getOutputStream()) { id -> link.takeIf { LinkCodec.id(link, LinkCodec.LINK).contentEquals(id) } }!!
                assertEquals("state", JsonParser.parseString(c.receive()).asJsonObject.get("type").asString)
                Thread.sleep(1500); c.send(state("changed"))
                Thread.sleep(2000)                    // the PC checks that it arrived
            }
        }
    }
}
