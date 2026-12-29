package com.afcam.viewer.rec

import android.widget.LinearLayout
import androidx.lifecycle.lifecycleScope
import com.google.android.material.checkbox.MaterialCheckBox
import com.afcam.viewer.LocalApi
import com.afcam.viewer.ui.skeleton
import com.afcam.viewer.ui.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.w3c.dom.Element

/** What the recorder does when this event happens. */
fun RecPageActivity.linkageSection(box: LinearLayout, title: String, path: String) {
    val card = card(box, title)
    val waiting = skeleton(3)
    card.addView(waiting)
    val token = pageToken
    lifecycleScope.launch {
        val (loaded, err, outs) = withContext(Dispatchers.IO) {
            val (d, e) = Doc.load(path)
            Triple(d, e, RecCatalog.alarmOutputs())
        }
        if (token != pageToken) return@launch
        card.removeView(waiting)
        val doc = loaded as? XmlDoc
        if (doc == null) { card.addView(unavailable(err)); return@launch }
        val root = doc.root
        val list = root.find("EventTriggerNotificationList") ?: root.add("EventTriggerNotificationList")
        val items = list.childElements()
        fun method(e: Element) = e.text("notificationMethod") ?: ""
        val methods = items.map { method(it) }.toSet()
        val outSel = items.filter { method(it) == "IO" }.mapNotNull { it.text("outputIOPortID") ?: it.text("dynOutputIOPortID") }.toSet()
        val recSel = items.filter { method(it) == "record" }.mapNotNull { it.text("videoInputID") ?: it.text("dynVideoInputID") }.toSet()
        val dynRec = root.child("dynVideoInputChannelID") != null || items.any { it.child("dynVideoInputID") != null }
        val channelEvent = root.child("videoInputChannelID") != null || root.child("dynVideoInputChannelID") != null || recSel.isNotEmpty()

        doc.onDirty = { changed() }
        val boxes = HashMap<String, MaterialCheckBox>()
        fun add(key: String, label: String, on: Boolean) {
            val c = check(label, on) { doc.dirty = true }
            boxes[key] = c
            card.addView(c)
        }

        val normal = listOf("beep" to "Audible Warning", "center" to "Notify Hik-Connect App",
            "email" to "Send Email", "monitorAlarm" to "Full Screen On Recorder", "FTP" to "Upload To FTP", "cloud" to "Upload To Cloud Storage")
            .filter { it.first in methods || it.first in setOf("beep", "center", "email", "monitorAlarm") }
        card.addView(heading2("Notifications"))
        for ((m, label) in normal) add("m:$m", label, m in methods)
        if (outs.isNotEmpty()) {
            card.addView(heading2("Turn On Alarm Output"))
            for (o in outs) add("o:$o", "Alarm Output $o", o in outSel)
        }
        if (channelEvent) {
            card.addView(heading2("Start Recorder Recording"))
            for ((id, name) in recCameras()) add("r:$id", name, id.toString() in recSel)
        }

        edit(Edit(title, null, { doc.dirty }) {
            // Keep anything this screen doesn't show (PTZ links etc.), rebuild the rest.
            val keep = list.childElements().filter { val m = method(it); m != "IO" && m != "record" && "m:$m" !in boxes }
            list.clear()
            keep.forEach { list.appendChild(it) }
            fun put(id: String, m: String, extra: Pair<String, String>? = null) {
                val n = list.add("EventTriggerNotification")
                n.add("id", id); n.add("notificationMethod", m); n.add("notificationRecurrence", "beginning")
                if (extra != null) n.add(extra.first, extra.second)
            }
            for ((k, cb) in boxes) if (cb.isChecked) {
                val v = k.substring(2)
                when (k[0]) {
                    'm' -> put(v, v)
                    'o' -> put("IO-$v", "IO", "outputIOPortID" to v)
                    'r' -> put("record-$v", "record", (if (dynRec) "dynVideoInputID" else "videoInputID") to v)
                }
            }
            doc.save()
        })
    }
}

/** A one-shot recorder action: says when it worked, and explains when it didn't. */
fun RecPageActivity.recAction(method: String, path: String, body: String? = null, okMsg: String, after: (() -> Unit)? = null) {
    lifecycleScope.launch {
        val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw(method, path, body?.toByteArray()) }
        if (r.ok) { toast(okMsg); after?.invoke() } else failed("Action Failed", r)
    }
}
