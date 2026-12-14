package com.homecam.viewer.rec

import com.homecam.viewer.LocalApi
import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.StringWriter
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.dom.DOMSource
import javax.xml.transform.stream.StreamResult

/** Limits for one setting, from the recorder's "capabilities" answer. */
data class Cap(val opt: List<String>?, val min: String?, val max: String?)

/**
 * One editable leaf setting. [key] is its path from the root without list indexes
 * (used for capabilities and for "copy to other cameras"); [label] is for display.
 */
class Leaf(
    val key: String,
    val name: String,
    val depth: Int,
    val get: () -> String,
    val set: (String) -> Unit,
    val isBool: Boolean,
    val isNumber: Boolean,
)

/** A row of the generic form: a group heading or a leaf. */
sealed class Row {
    class Group(val name: String, val depth: Int, val element: Any) : Row()
    class Field(val leaf: Leaf) : Row()
}

/** Settings fetched from one recorder address, editable in place, and sent back with [save]. */
abstract class Doc(val path: String) {
    abstract fun rows(): List<Row>
    abstract fun serialize(): ByteArray
    var dirty = false
    /** Values the user changed, by [Leaf.key]: used to copy the same change to other cameras. */
    val changes = LinkedHashMap<String, String>()

    fun leaves() = rows().filterIsInstance<Row.Field>().map { it.leaf }

    fun change(leaf: Leaf, v: String) {
        leaf.set(v); dirty = true; changes[leaf.key] = v
    }

    /** Applies changes recorded on another document (same kind of settings, other camera). */
    fun applyChanges(from: Map<String, String>): Int {
        val byKey = leaves().groupBy { it.key }
        var n = 0
        for ((k, v) in from) {
            val special = specialAppliers[k]
            if (special != null) { special(this, v); n++ } else byKey[k]?.forEach { it.set(v); n++ }
        }
        if (n > 0) dirty = true
        return n
    }

    fun save(method: String = "PUT"): LocalApi.IsapiResult =
        LocalApi.isapiRaw(method, path, serialize()).also { if (it.ok) { dirty = false; changes.clear() } }

    companion object {
        /** Changes that aren't single fields (e.g. a whole weekly plan), by their key in [changes]. */
        val specialAppliers = HashMap<String, (Doc, String) -> Unit>()

        /** Loads the settings at [path]. Returns null and an error message when the recorder doesn't have them. */
        fun load(path: String): Pair<Doc?, String> {
            val r = LocalApi.isapiRaw("GET", path)
            if (!r.ok) return null to r.message.ifEmpty { "not available" }
            val text = r.text.trim().trimStart('﻿')
            return runCatching<Doc> {
                if (text.startsWith("{")) JsonDoc(path, JSONObject(text)) else XmlDoc(path, parseXml(text))
            }.fold({ it to "" }, { null to "unreadable answer" })
        }

        fun parseXml(text: String): Document {
            val f = DocumentBuilderFactory.newInstance()
            f.isNamespaceAware = false
            runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            return f.newDocumentBuilder().parse(text.byteInputStream(Charsets.UTF_8))
        }

        /** Capabilities for an XML address, keyed like [Leaf.key]. Empty when unavailable. */
        fun caps(path: String, capPath: String? = null): Map<String, Cap> {
            if (path.contains("format=json")) return emptyMap()
            val p = capPath ?: (path.substringBefore('?').trimEnd('/') + "/capabilities")
            val r = LocalApi.isapiRaw("GET", p)
            if (!r.ok) return emptyMap()
            val doc = runCatching { parseXml(r.text.trim().trimStart('﻿')) }.getOrNull() ?: return emptyMap()
            val out = HashMap<String, Cap>()
            fun walk(e: Element, prefix: String) {
                val kids = e.childElements()
                if (kids.isEmpty()) {
                    val opt = e.getAttribute("opt").takeIf { it.isNotEmpty() }?.split(',')?.map { it.trim() }
                    val min = e.getAttribute("min").takeIf { it.isNotEmpty() }
                    val max = e.getAttribute("max").takeIf { it.isNotEmpty() }
                    if (opt != null || min != null || max != null) out.putIfAbsent(prefix, Cap(opt, min, max))
                } else for (k in kids) walk(k, if (prefix.isEmpty()) k.tagName else "$prefix/${k.tagName}")
            }
            walk(doc.documentElement, "")
            return out
        }
    }
}

fun Element.childElements(): List<Element> {
    val l = ArrayList<Element>()
    var n = firstChild
    while (n != null) { if (n is Element) l += n; n = n.nextSibling }
    return l
}

fun Element.child(name: String): Element? = childElements().firstOrNull { it.tagName == name }
fun Element.text(name: String): String? = child(name)?.textContent?.trim()
fun Element.find(name: String): Element? {
    if (tagName == name) return this
    for (c in childElements()) c.find(name)?.let { return it }
    return null
}
fun Element.findAll(name: String, out: MutableList<Element> = ArrayList()): List<Element> {
    if (tagName == name) out += this
    for (c in childElements()) c.findAll(name, out)
    return out
}
fun Element.setText(name: String, v: String) {
    val c = child(name) ?: ownerDocument.createElement(name).also { appendChild(it) }
    c.textContent = v
}
fun Element.add(name: String, text: String? = null): Element =
    ownerDocument.createElement(name).also { if (text != null) it.textContent = text; appendChild(it) }
fun Element.clear() { while (firstChild != null) removeChild(firstChild) }

private val numberRe = Regex("^-?\\d+(\\.\\d+)?$")

class XmlDoc(path: String, val doc: Document) : Doc(path) {
    val root: Element get() = doc.documentElement

    /** Elements drawn by special editors (areas, schedules, linkage), not as plain fields. */
    var skip: Set<String> = emptySet()

    override fun rows(): List<Row> {
        val out = ArrayList<Row>()
        fun walk(e: Element, prefix: String, depth: Int) {
            for (k in e.childElements()) {
                if (k.tagName in skip) continue
                val key = if (prefix.isEmpty()) k.tagName else "$prefix/${k.tagName}"
                val kids = k.childElements()
                if (kids.isEmpty()) {
                    val v = k.textContent.trim()
                    out += Row.Field(Leaf(key, k.tagName, depth, { k.textContent.trim() }, { k.textContent = it },
                        v == "true" || v == "false", numberRe.matches(v)))
                } else {
                    out += Row.Group(k.tagName, depth, k)
                    walk(k, key, depth + 1)
                }
            }
        }
        walk(root, "", 0)
        return out
    }

    override fun serialize(): ByteArray {
        val t = TransformerFactory.newInstance().newTransformer()
        t.setOutputProperty(OutputKeys.ENCODING, "UTF-8")
        t.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "no")
        val w = StringWriter()
        t.transform(DOMSource(doc), StreamResult(w))
        return w.toString().toByteArray(Charsets.UTF_8)
    }
}

class JsonDoc(path: String, val json: JSONObject) : Doc(path) {
    override fun rows(): List<Row> {
        val out = ArrayList<Row>()
        fun walkObj(o: JSONObject, prefix: String, depth: Int) {
            for (k in o.keys().asSequence().toList()) {
                val key = if (prefix.isEmpty()) k else "$prefix/$k"
                when (val v = o.get(k)) {
                    is JSONObject -> { out += Row.Group(k, depth, v); walkObj(v, key, depth + 1) }
                    is JSONArray -> {
                        if ((0 until v.length()).all { v.get(it) is JSONObject }) {
                            for (i in 0 until v.length()) {
                                out += Row.Group("$k ${i + 1}", depth, v)
                                walkObj(v.getJSONObject(i), key, depth + 1)
                            }
                        } else {
                            out += Row.Field(Leaf(key, k, depth,
                                { (0 until v.length()).joinToString(", ") { v.get(it).toString() } },
                                { s ->
                                    val a = JSONArray()
                                    s.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                                        .forEach { p -> a.put(p.toLongOrNull() ?: p) }
                                    o.put(k, a)
                                }, false, false))
                        }
                    }
                    else -> {
                        out += Row.Field(Leaf(key, k, depth, { o.opt(k)?.toString() ?: "" }, { s ->
                            when (v) {
                                is Boolean -> o.put(k, s == "true")
                                is Int, is Long -> o.put(k, s.toLongOrNull() ?: s)
                                is Double -> o.put(k, s.toDoubleOrNull() ?: s)
                                else -> o.put(k, s)
                            }
                        }, v is Boolean, v is Number))
                    }
                }
            }
        }
        walkObj(json, "", 0)
        return out
    }

    override fun serialize(): ByteArray = json.toString().toByteArray(Charsets.UTF_8)
}

/** Turns "managePortNo" into "Manage port no", fixing common abbreviations. */
fun humanize(tag: String): String {
    val words = tag.replace(Regex("([a-z0-9])([A-Z])"), "$1 $2").replace(Regex("([A-Z]+)([A-Z][a-z])"), "$1 $2")
        .replace('_', ' ').replace('-', ' ').trim().split(' ').filter { it.isNotEmpty() }
    val upper = setOf("ip", "ipv4", "ipv6", "ntp", "dns", "ddns", "rtsp", "http", "https", "ssh", "smtp", "onvif", "mtu", "mac",
        "id", "upnp", "snmp", "osd", "hdd", "nas", "ptz", "url", "ftp", "io", "nic", "pppoe", "dhcp", "isapi", "sdk", "tls",
        "ssl", "vca", "cbr", "vbr", "fps", "gop", "svc", "ezviz", "ipc", "dst", "utc", "gmt", "uid", "nvr", "dvr", "vga",
        "hdmi", "cvbs", "ir", "wdr", "blc", "hlc", "dnr", "agc", "smart", "eap", "md5", "rs485", "rs232")
    return words.mapIndexed { i, w ->
        when {
            w.lowercase() in upper -> w.uppercase()
            i == 0 -> w.replaceFirstChar { it.uppercase() }
            else -> w.lowercase()
        }
    }.joinToString(" ")
}

/** Friendly names for common option values. */
fun optLabel(v: String): String = when (v) {
    "CMR" -> "Continuous"; "MOTION" -> "Motion"; "ALARM" -> "Alarm"; "EDR" -> "Event"
    "ALARMANDMOTION" -> "Motion & Alarm"; "ALARMORMOTION", "MOTIONORALARM" -> "Motion | Alarm"
    "true" -> "On"; "false" -> "Off"
    "NTP" -> "NTP (internet time)"; "manual" -> "Manual"
    else -> v
}

/** Recorder answers can be read by the app's logic too. */
fun Node.textOf(name: String): String? = (this as? Element)?.find(name)?.textContent?.trim()
