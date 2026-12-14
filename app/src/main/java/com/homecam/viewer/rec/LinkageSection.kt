package com.homecam.viewer.rec

import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.homecam.viewer.LocalApi
import com.homecam.viewer.ui.ctrlButton
import com.homecam.viewer.ui.dp
import com.homecam.viewer.ui.note
import com.homecam.viewer.ui.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.w3c.dom.Element

/** "Linkage method": what the recorder does when this event happens. */
fun RecPageActivity.linkageSection(box: LinearLayout, title: String, path: String) {
    val card = card(box, title)
    val status = note("Loading…")
    card.addView(status)
    val token = pageToken
    lifecycleScope.launch {
        val loaded = withContext(Dispatchers.IO) {
            val (d, err) = Doc.load(path)
            val outs = RecCatalog.alarmOutputs()
            Triple(d, err, outs)
        }
        if (token != pageToken) return@launch
        val doc = loaded.first as? XmlDoc
        if (doc == null) { status.text = "Not available for this event (${loaded.second})."; return@launch }
        status.visibility = View.GONE
        val root = doc.root
        val list = root.find("EventTriggerNotificationList") ?: root.add("EventTriggerNotificationList")
        val items = list.childElements()
        fun method(e: Element) = e.text("notificationMethod") ?: ""
        val methods = items.map { method(it) }.toSet()
        val outSel = items.filter { method(it) == "IO" }.mapNotNull { it.text("outputIOPortID") ?: it.text("dynOutputIOPortID") }.toSet()
        val recSel = items.filter { method(it) == "record" }.mapNotNull { it.text("videoInputID") ?: it.text("dynVideoInputID") }.toSet()
        val dynRec = root.child("dynVideoInputChannelID") != null || items.any { it.child("dynVideoInputID") != null }
        val channelEvent = root.child("videoInputChannelID") != null || root.child("dynVideoInputChannelID") != null || recSel.isNotEmpty()

        val normal = listOf("beep" to "Audible warning", "center" to "Notify surveillance center (app / Hik-Connect push)",
            "email" to "Send email", "monitorAlarm" to "Full screen monitoring", "FTP" to "Upload to FTP", "cloud" to "Upload to cloud")
            .filter { it.first in methods || it.first in setOf("beep", "center", "email", "monitorAlarm") }
        val boxes = HashMap<String, CheckBox>()
        card.addView(heading2("Normal linkage"))
        for ((m, label) in normal) card.addView(CheckBox(this@linkageSection).apply {
            text = label; isChecked = m in methods; boxes["m:$m"] = this
        })
        val outs = loaded.third
        if (outs.isNotEmpty()) {
            card.addView(heading2("Trigger alarm output"))
            for (o in outs) card.addView(CheckBox(this@linkageSection).apply {
                text = "A->$o"; isChecked = o in outSel; boxes["o:$o"] = this
            })
        }
        if (channelEvent) {
            card.addView(heading2("Trigger recording"))
            for ((id, name) in recCameras()) card.addView(CheckBox(this@linkageSection).apply {
                text = name; isChecked = id.toString() in recSel; boxes["r:$id"] = this
            })
        }
        card.addView(ctrlButton("Save") {
            // Keep anything this screen doesn't show (PTZ links etc.), rebuild the rest.
            val keep = list.childElements().filter {
                val m = method(it); m != "IO" && m != "record" && "m:$m" !in boxes
            }
            list.clear()
            keep.forEach { list.appendChild(it) }
            fun add(id: String, m: String, extra: Pair<String, String>? = null) {
                val n = list.add("EventTriggerNotification")
                n.add("id", id); n.add("notificationMethod", m); n.add("notificationRecurrence", "beginning")
                if (extra != null) n.add(extra.first, extra.second)
            }
            for ((k, cb) in boxes) if (cb.isChecked) {
                val v = k.substring(2)
                when (k[0]) {
                    'm' -> add(v, v)
                    'o' -> add("IO-$v", "IO", "outputIOPortID" to v)
                    'r' -> add("record-$v", "record", (if (dynRec) "dynVideoInputID" else "videoInputID") to v)
                }
            }
            doc.dirty = true
            lifecycleScope.launch {
                val r = withContext(Dispatchers.IO) { doc.save() }
                if (r.ok) toast("Saved") else AlertDialog.Builder(this@linkageSection).setTitle("Not saved")
                    .setMessage("The recorder didn't accept this (${r.message}).").setPositiveButton("OK", null).show()
            }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(8) })
    }
}

fun RecPageActivity.heading2(t: String) = android.widget.TextView(this).apply {
    text = t
    setTextColor(0xFF9ECBFF.toInt())
    setPadding(0, dp(10), 0, dp(2))
}

/** Quick helper for one-shot recorder actions with a result toast. */
fun RecPageActivity.recAction(method: String, path: String, body: String? = null, okMsg: String, after: (() -> Unit)? = null) {
    lifecycleScope.launch {
        val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw(method, path, body?.toByteArray()) }
        if (r.ok) { toast(okMsg); after?.invoke() }
        else AlertDialog.Builder(this@recAction).setTitle("Didn't work")
            .setMessage("The recorder said: ${r.message}").setPositiveButton("OK", null).show()
    }
}
