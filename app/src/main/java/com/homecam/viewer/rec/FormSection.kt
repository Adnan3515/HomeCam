package com.homecam.viewer.rec

import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.android.material.materialswitch.MaterialSwitch
import com.homecam.viewer.LocalApi
import com.homecam.viewer.ui.ctrlButton
import com.homecam.viewer.ui.dp
import com.homecam.viewer.ui.note
import com.homecam.viewer.ui.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.w3c.dom.Element

/** What one settings block shows and where it saves. */
class FormSpec(
    val title: String?,
    val path: String,
    val capPath: String? = null,
    /** When set, only these setting names can be changed; the rest are shown read-only. */
    val editable: Set<String>? = null,
    val readOnly: Boolean = false,
    /** Setting names not shown at all. */
    val hide: Set<String> = emptySet(),
    /** Shown before saving; the user must confirm. */
    val warn: String? = null,
    val method: String = "PUT",
    /** For "Copy to…": the same settings' address for another camera (by ISAPI id). */
    val copyPath: ((Int) -> String)? = null,
    /** Camera (SDK channel) whose picture is used when drawing areas. */
    val snapshotChannel: Int? = null,
    /** Extra buttons that work on the loaded settings. */
    val actions: List<Pair<String, (RecPageActivity, Doc) -> Unit>> = emptyList(),
    /** Called after the settings loaded (e.g. to show a status line). */
    val onLoaded: ((Doc) -> String?)? = null,
    val saveLabel: String = "Save",
    /** Tried when [path] isn't available. */
    val alt: String? = null,
)

/** Loads [FormSpec.path], or [FormSpec.alt] when the first isn't available. */
fun loadSpec(spec: FormSpec): Pair<Doc?, String> {
    val first = Doc.load(spec.path)
    if (first.first != null || spec.alt == null) return first
    return Doc.load(spec.alt)
}

private val secretRe = Regex("(?i)(password|passwd|secretkey|encryptkey|encryptionkey|community|verificationcode|validatecode)$")
private val alwaysReadOnly = setOf("id", "Id", "version")

/** Adds a settings block to [box] and fills it once the recorder answers. */
fun RecPageActivity.formSection(box: LinearLayout, spec: FormSpec) {
    val card = card(box, spec.title)
    val status = note("Loading…")
    card.addView(status)
    val token = pageToken
    lifecycleScope.launch {
        val (doc, err) = withContext(Dispatchers.IO) { loadSpec(spec) }
        val caps = if (doc is XmlDoc && !spec.readOnly) withContext(Dispatchers.IO) { Doc.caps(doc.path, spec.capPath) } else emptyMap()
        if (token != pageToken) return@launch
        if (doc == null) {
            status.text = "Not available on this recorder or camera ($err)."
            return@launch
        }
        status.visibility = View.GONE
        if (doc is XmlDoc) doc.skip = spec.hide + SPECIAL_TAGS
        spec.onLoaded?.invoke(doc)?.let { card.addView(note(it)) }
        renderForm(card, doc, caps, spec)
    }
}

/** Tags drawn by dedicated editors instead of as plain fields. */
val SPECIAL_TAGS = setOf("gridMap", "RegionCoordinatesList", "TimeBlockList", "TrackSchedule", "HolidaySchedule",
    "HolidayBlockList", "EventTriggerNotificationList")

fun RecPageActivity.renderForm(card: LinearLayout, doc: Doc, caps: Map<String, Cap>, spec: FormSpec) {
    val rows = doc.rows()
    var shown = 0
    for (r in rows) when (r) {
        is Row.Group -> if (r.name !in spec.hide) card.addView(TextView(this).apply {
            text = humanize(r.name)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(0xFF9ECBFF.toInt())
            setPadding(dp(4 + 12 * r.depth), dp(10), 0, dp(2))
        })
        is Row.Field -> {
            val l = r.leaf
            if (l.name in spec.hide) continue
            val ro = spec.readOnly || l.name in alwaysReadOnly || (spec.editable != null && l.name !in spec.editable)
            card.addView(leafView(doc, l, caps[l.key], ro))
            shown++
        }
    }
    if (shown == 0) card.addView(note("No settings here."))

    // Area drawing for motion grids / privacy masks / tamper areas.
    if (doc is XmlDoc && !spec.readOnly) {
        val root = doc.root
        val hasGrid = root.find("gridMap") != null
        val regionList = findRegionList(root)
        if (hasGrid || regionList != null) {
            card.addView(ctrlButton(if (hasGrid) "Draw detection area" else "Draw areas on picture") {
                AreaEditor.open(this, doc, spec.snapshotChannel)
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(8) })
        }
    }

    val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0) }
    val copied = LinkedHashMap<String, String>()
    if (!spec.readOnly) {
        buttons.addView(ctrlButton(spec.saveLabel) {
            val go = {
                copied.putAll(doc.changes)
                lifecycleScope.launch {
                    val r = withContext(Dispatchers.IO) { doc.save(spec.method) }
                    if (r.ok) {
                        if (r.rebootNeeded) askReboot("Saved. The recorder needs a restart for this change to take effect.")
                        else toast("Saved")
                    } else AlertDialog.Builder(this@renderForm).setTitle("Not saved")
                        .setMessage("The recorder didn't accept this change (${r.message}).").setPositiveButton("OK", null).show()
                }
            }
            if (spec.warn != null) AlertDialog.Builder(this).setTitle("Are you sure?").setMessage(spec.warn)
                .setPositiveButton("Save") { _, _ -> go() }.setNegativeButton("Cancel", null).show()
            else go()
        }, LinearLayout.LayoutParams(0, dp(48), 1f))
    }
    spec.actions.forEach { (label, fn) ->
        buttons.addView(ctrlButton(label) { fn(this, doc) }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(6) })
    }
    if (spec.copyPath != null && !spec.readOnly) {
        buttons.addView(ctrlButton("Copy to…") {
            val ch = copied + doc.changes
            if (ch.isEmpty()) { toast("Change something first, then copy it to other cameras"); return@ctrlButton }
            copyToCameras(spec.copyPath) { target ->
                val (d, _) = Doc.load(target)
                if (d == null) false else { d.applyChanges(ch); d.save(spec.method).ok }
            }
        }, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(6) })
    }
    if (buttons.childCount > 0) card.addView(buttons)
}

fun findRegionList(root: Element): Element? {
    if (root.tagName.endsWith("RegionList") && root.findAll("RegionCoordinatesList").isNotEmpty()) return root
    for (c in root.childElements()) findRegionList(c)?.let { return it }
    return null
}

private fun RecPageActivity.leafView(doc: Doc, l: Leaf, cap: Cap?, readOnly: Boolean): View {
    val pad = dp(4 + 12 * l.depth)
    val label = humanize(l.name)
    if (readOnly) return TextView(this).apply {
        text = "$label:  ${l.get().ifEmpty { "–" }}"
        setTextColor(0xFFCCCCCC.toInt())
        setPadding(pad, dp(4), 0, dp(4))
        setTextIsSelectable(true)
    }
    val opts = cap?.opt
    if (l.isBool || (opts != null && opts.toSet() == setOf("true", "false"))) {
        return MaterialSwitch(this).apply {
            text = label
            isChecked = l.get() == "true"
            setPadding(pad, 0, 0, 0)
            setOnCheckedChangeListener { _, on -> doc.change(l, on.toString()) }
        }
    }
    if (opts != null && opts.size > 1) {
        val values = opts.toMutableList().also { if (l.get() !in it && l.get().isNotEmpty()) it.add(0, l.get()) }
        val sp = Spinner(this)
        sp.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, values.map { optLabel(it) })
        sp.setSelection(values.indexOf(l.get()).coerceAtLeast(0))
        var first = true
        sp.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (first) { first = false; return }
                doc.change(l, values[pos])
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        return labeled(label, sp, pad)
    }
    val secret = secretRe.containsMatchIn(l.name)
    val et = EditText(this).apply {
        setSingleLine()
        if (secret) {
            hint = "unchanged"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        } else {
            setText(l.get())
            val range = listOfNotNull(cap?.min, cap?.max).takeIf { it.size == 2 }?.joinToString("–")
            if (range != null) hint = range
            inputType = if (l.isNumber || (cap?.min != null && cap.max != null && l.get().toLongOrNull() != null))
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED else InputType.TYPE_CLASS_TEXT
        }
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val v = s?.toString() ?: ""
                if (secret && v.isEmpty()) return
                doc.change(l, v)
            }
        })
    }
    return labeled(label, et, pad)
}

private fun RecPageActivity.labeled(label: String, v: View, pad: Int): View = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = android.view.Gravity.CENTER_VERTICAL
    setPadding(pad, 0, 0, 0)
    addView(TextView(this@labeled).apply {
        text = label
        setTextColor(0xFFEEEEEE.toInt())
    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f))
}

/** A titled block on a settings page. */
fun RecPageActivity.card(box: LinearLayout, title: String?): LinearLayout {
    val c = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(8), dp(12), dp(12))
        setBackgroundColor(0xFF1C1F24.toInt())
    }
    if (title != null) c.addView(TextView(this).apply {
        text = title
        textSize = 17f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(0xFFFFFFFF.toInt())
        setPadding(0, 0, 0, dp(6))
    })
    box.addView(c, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(10) })
    return c
}

/** Offers to restart the recorder. */
fun RecPageActivity.askReboot(msg: String) {
    AlertDialog.Builder(this).setTitle("Restart needed").setMessage(msg)
        .setPositiveButton("Restart now") { _, _ ->
            lifecycleScope.launch {
                val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("PUT", "/ISAPI/System/reboot") }
                toast(if (r.ok) "Restarting the recorder… it's back in about 2 minutes" else "Couldn't restart: ${r.message}")
            }
        }
        .setNegativeButton("Later", null).show()
}

/** Lets the user pick other cameras and applies [apply] to each one's address. */
fun RecPageActivity.copyToCameras(pathFor: (Int) -> String, apply: (String) -> Boolean) {
    val cams = recCameras().filter { it.first != currentCameraId() }
    if (cams.isEmpty()) { toast("No other cameras"); return }
    val checked = BooleanArray(cams.size)
    AlertDialog.Builder(this).setTitle("Copy to cameras")
        .setMultiChoiceItems(cams.map { it.second }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
        .setNeutralButton("All") { _, _ -> checked.fill(true); runCopy(cams, checked, pathFor, apply) }
        .setPositiveButton("Copy") { _, _ -> runCopy(cams, checked, pathFor, apply) }
        .setNegativeButton("Cancel", null).show()
}

private fun RecPageActivity.runCopy(cams: List<Pair<Int, String>>, checked: BooleanArray, pathFor: (Int) -> String, apply: (String) -> Boolean) {
    val picked = cams.filterIndexed { i, _ -> checked[i] }
    if (picked.isEmpty()) return
    lifecycleScope.launch {
        val failed = withContext(Dispatchers.IO) { picked.filter { !runCatching { apply(pathFor(it.first)) }.getOrDefault(false) } }
        toast(if (failed.isEmpty()) "Copied to ${picked.size} camera(s)" else "Copied, but not to: ${failed.joinToString { it.second }}")
    }
}
