package com.afcam.viewer.rec

import android.content.Context
import android.text.InputType
import android.view.View
import android.widget.LinearLayout
import androidx.lifecycle.lifecycleScope
import com.google.android.material.materialswitch.MaterialSwitch
import com.afcam.viewer.LocalApi
import com.afcam.viewer.R
import com.afcam.viewer.ui.HomeDialog
import com.afcam.viewer.ui.Tone
import com.afcam.viewer.ui.WrapRow
import com.afcam.viewer.ui.alertBox
import com.afcam.viewer.ui.button
import com.afcam.viewer.ui.confirmTyped
import com.afcam.viewer.ui.dp
import com.afcam.viewer.ui.field
import com.afcam.viewer.ui.inform
import com.afcam.viewer.ui.note
import com.afcam.viewer.ui.skeleton
import com.afcam.viewer.ui.text
import com.afcam.viewer.ui.toast
import com.afcam.viewer.ui.type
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
    /** What saving can break; shown for confirmation. */
    val warn: String? = null,
    val method: String = "PUT",
    /** For "Copy": the same settings' address for another camera (by ISAPI id). */
    val copyPath: ((Int) -> String)? = null,
    /** Camera (SDK channel) whose picture is used when drawing areas. */
    val snapshotChannel: Int? = null,
    /** Extra buttons that work on the loaded settings. */
    val actions: List<Pair<String, (RecPageActivity, Doc) -> Unit>> = emptyList(),
    /** Called after the settings loaded (e.g. to show a status line). */
    val onLoaded: ((Doc) -> String?)? = null,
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
/** Numbers the recorder needs for itself; they mean nothing to a person. */
private val internalNames = setOf("id", "version", "rowGranularity", "columnGranularity", "normalizedScreenWidth", "normalizedScreenHeight")

/** Adds a settings block to [box] and fills it once the recorder answers. */
fun RecPageActivity.formSection(box: LinearLayout, spec: FormSpec) {
    val card = card(box, spec.title)
    val waiting = skeleton(3)
    card.addView(waiting)
    val token = pageToken
    lifecycleScope.launch {
        val (doc, err) = withContext(Dispatchers.IO) { loadSpec(spec) }
        val caps = if (doc is XmlDoc && !spec.readOnly) withContext(Dispatchers.IO) { Doc.caps(doc.path, spec.capPath) } else emptyMap()
        if (token != pageToken) return@launch
        card.removeView(waiting)
        if (doc == null) { card.addView(unavailable(err)); return@launch }
        if (doc is XmlDoc) doc.skip = spec.hide + SPECIAL_TAGS
        spec.onLoaded?.invoke(doc)?.let { card.addView(note(it)) }
        renderForm(card, doc, caps, spec)
    }
}

/** Says why a block is empty instead of showing controls that do nothing. */
fun Context.unavailable(reason: String) = alertBox("Not Available. ${reasonOf(reason)}", Tone.NEUTRAL)

/** Tags drawn by dedicated editors instead of as plain fields. */
val SPECIAL_TAGS = setOf("gridMap", "RegionCoordinatesList", "TimeBlockList", "TrackSchedule", "HolidaySchedule",
    "HolidayBlockList", "EventTriggerNotificationList")

fun RecPageActivity.renderForm(card: LinearLayout, doc: Doc, caps: Map<String, Cap>, spec: FormSpec) {
    val rows = doc.rows()
    var shown = 0
    // A heading is added only when a setting follows below it.
    var headings = emptyList<Row.Group>()
    for (r in rows) when (r) {
        is Row.Group -> headings = headings.filter { it.depth < r.depth } + r
        is Row.Field -> {
            val l = r.leaf
            if (l.name in spec.hide || l.name in internalNames) continue
            headings.filter { it.depth < l.depth && it.name !in spec.hide }.forEach { card.addView(heading2(humanize(it.name)).apply { setPaddingRelative(indent(it.depth), dp(16), 0, dp(4)) }) }
            headings = emptyList()
            val ro = spec.readOnly || (spec.editable != null && l.name !in spec.editable)
            card.addView(leafView(doc, l, caps[l.key], ro))
            shown++
        }
    }
    if (shown == 0) card.addView(note("The recorder reports no settings here."))

    // Area drawing for motion grids / privacy masks / tamper areas.
    if (doc is XmlDoc && !spec.readOnly) {
        val root = doc.root
        val hasGrid = root.find("gridMap") != null
        val regionList = findRegionList(root)
        if (hasGrid || regionList != null) {
            wideButton(card, if (hasGrid) "Edit Motion Area" else "Edit Areas", icon = R.drawable.ic_edit) { AreaEditor.open(this, doc, spec.snapshotChannel) }
        }
    }

    val copied = LinkedHashMap<String, String>()
    if (!spec.readOnly) {
        doc.onDirty = { changed() }
        edit(Edit(spec.title ?: title.toString(), spec.warn, { doc.dirty }) { copied.putAll(doc.changes); doc.save(spec.method) })
    }
    val buttons = WrapRow(this, 2).apply { setPadding(0, 0, 0, 0) }
    spec.actions.forEach { (label, fn) -> buttons.addView(button(label) { fn(this, doc) }) }
    if (spec.copyPath != null && !spec.readOnly) buttons.addView(button("Copy To Cameras") {
        val ch = copied + doc.changes
        if (ch.isEmpty()) { inform("Nothing To Copy", "Change a setting here first. Copy then makes the same change on the cameras you choose."); return@button }
        copyToCameras(spec.copyPath) { target ->
            val (d, _) = Doc.load(target)
            if (d == null) false else { d.applyChanges(ch); d.save(spec.method).ok }
        }
    })
    if (buttons.childCount > 0) card.addView(buttons, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
}

private fun Context.indent(depth: Int) = dp(if (depth == 0) 0 else if (depth == 1) 12 else 24)

fun findRegionList(root: Element): Element? {
    if (root.tagName.endsWith("RegionList") && root.findAll("RegionCoordinatesList").isNotEmpty()) return root
    for (c in root.childElements()) findRegionList(c)?.let { return it }
    return null
}

private fun RecPageActivity.leafView(doc: Doc, l: Leaf, cap: Cap?, readOnly: Boolean): View {
    val pad = indent(l.depth)
    val label = humanize(l.name)
    val secret = secretRe.containsMatchIn(l.name)
    if (readOnly) return LinearLayout(this).apply {
        setPaddingRelative(pad, dp(8), 0, dp(8))
        addView(text(label, R.style.Type_BodySm, R.color.ink_muted), LinearLayout.LayoutParams(0, -2, 1f))
        addView(text(if (secret && l.get().isNotEmpty()) "Hidden" else optLabel(l.get()).ifEmpty { "Not Set" }, R.style.Type_BodyMd).apply { setTextIsSelectable(true) },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(12) })
    }
    val opts = cap?.opt
    if (l.isBool || (opts != null && opts.toSet() == setOf("true", "false"))) return MaterialSwitch(this).apply {
        text = label
        type(R.style.Type_BodyLg); minHeight = dp(48)
        isChecked = l.get() == "true"
        setPaddingRelative(pad, 0, 0, 0)
        setOnCheckedChangeListener { _, on -> doc.change(l, on.toString()) }
    }
    if (opts != null && opts.size > 1) {
        val values = opts.toMutableList().also { if (l.get() !in it && l.get().isNotEmpty()) it.add(0, l.get()) }
        return picker(label, values.map { optLabel(it) }, values.indexOf(l.get())) { doc.change(l, values[it]) }.apply { setPaddingRelative(pad, dp(8), 0, dp(4)) }
    }
    val number = l.isNumber || (cap?.min != null && cap.max != null && l.get().toLongOrNull() != null)
    return field(label, if (secret) "" else l.get(), when {
        secret -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        number -> InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL
        else -> InputType.TYPE_CLASS_TEXT
    }).apply {
        setPaddingRelative(pad, dp(8), 0, dp(4))
        val low = cap?.min?.toDoubleOrNull(); val high = cap?.max?.toDoubleOrNull()
        if (secret) example = "Not Changed" else if (low != null && high != null && number) example = "${cap.min}–${cap.max}"
        onChange { v ->
            if (secret && v.isEmpty()) return@onChange
            doc.change(l, v)
            val n = v.toDoubleOrNull()
            if (number && low != null && high != null && high > low && v.isNotEmpty() && (n == null || n < low || n > high)) error = "Enter a number from ${cap.min} to ${cap.max}."
        }
    }
}

/** Offers to reboot the recorder; needs the typed word. */
fun RecPageActivity.confirmReboot(title: String = "Reboot Recorder?", msg: String = "Live View and Playback will be interrupted while the recorder restarts. Cameras don't record for about 2 minutes.", cancel: String = "Cancel") =
    confirmTyped(title, msg, "REBOOT", "Reboot", cancel) { recAction("PUT", "/ISAPI/System/reboot", okMsg = "Recorder Rebooting") }

/** Lets the user pick other cameras and applies [apply] to each one's address. */
fun RecPageActivity.copyToCameras(pathFor: (Int) -> String, apply: (String) -> Boolean) {
    val cams = recCameras().filter { it.first != currentCameraId() }
    if (cams.isEmpty()) { toast("No Other Cameras"); return }
    val checked = BooleanArray(cams.size)
    HomeDialog(this).setTitle("Copy To Cameras")
        .setMultiChoiceItems(cams.map { it.second }.toTypedArray(), checked) { _, i, on -> checked[i] = on }
        .setNeutralButton("Copy To All") { _, _ -> checked.fill(true); runCopy(cams, checked, pathFor, apply) }
        .setPositiveButton("Copy") { _, _ -> runCopy(cams, checked, pathFor, apply) }
        .setNegativeButton("Cancel", null).show()
}

private fun RecPageActivity.runCopy(cams: List<Pair<Int, String>>, checked: BooleanArray, pathFor: (Int) -> String, apply: (String) -> Boolean) {
    val picked = cams.filterIndexed { i, _ -> checked[i] }
    if (picked.isEmpty()) return
    lifecycleScope.launch {
        val failed = withContext(Dispatchers.IO) { picked.filter { !runCatching { apply(pathFor(it.first)) }.getOrDefault(false) } }
        if (failed.isEmpty()) toast("Changes Copied")
        else inform("Some Changes Not Copied", "These cameras didn't accept the change:\n" + failed.joinToString("\n") { it.second })
    }
}
