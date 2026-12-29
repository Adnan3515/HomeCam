package com.afcam.viewer.rec

import android.app.DatePickerDialog
import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.afcam.viewer.LocalApi
import com.afcam.viewer.R
import com.afcam.viewer.ui.Choice
import com.afcam.viewer.ui.HomeDialog
import com.afcam.viewer.ui.Look
import com.afcam.viewer.ui.button
import com.afcam.viewer.ui.card
import com.afcam.viewer.ui.dangerButton
import com.afcam.viewer.ui.dialogBody
import com.afcam.viewer.ui.dp
import com.afcam.viewer.ui.inform
import com.afcam.viewer.ui.sheet
import com.afcam.viewer.ui.text
import com.afcam.viewer.ui.type
import java.util.Calendar

// Building blocks used only by the Recorder Settings screens.

/** A named drop-down: shows the current choice and opens the list of choices. */
class Picker(ctx: Context, label: String, private val names: List<String>, start: Int, private val onPick: (Int) -> Unit) : LinearLayout(ctx) {
    var index = start.coerceIn(0, maxOf(0, names.size - 1))
        private set
    private val value: MaterialButton = ctx.button(names.getOrElse(index) { "" }, Look.SECONDARY, R.drawable.ic_down) {
        ctx.sheet(label, names.mapIndexed { i, n -> Choice(n, on = i == index) { pick(i) } })
    }

    init {
        orientation = VERTICAL
        setPadding(0, ctx.dp(8), 0, ctx.dp(4))
        addView(ctx.text(label, R.style.Type_Label, R.color.ink_secondary).apply { setPadding(0, 0, 0, ctx.dp(4)) })
        value.iconGravity = MaterialButton.ICON_GRAVITY_END
        value.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        value.contentDescription = "$label, ${value.text}"
        addView(value, LayoutParams(-1, -2))
        this.tag = label
    }

    private fun pick(i: Int) {
        if (i == index) return
        index = i; value.text = names[i]; value.contentDescription = "$tag, ${names[i]}"
        onPick(i)
    }
}

fun Context.picker(label: String, names: List<String>, start: Int = 0, onPick: (Int) -> Unit = {}) = Picker(this, label, names, start, onPick)

fun Context.check(label: CharSequence, on: Boolean = false, onChange: (Boolean) -> Unit = {}) = MaterialCheckBox(this).apply {
    text = label; isChecked = on
    type(R.style.Type_BodyMd); minHeight = dp(48)
    setOnCheckedChangeListener { _, v -> onChange(v) }
}

/** A titled block on a settings page. */
fun RecPageActivity.card(box: LinearLayout, title: String?): LinearLayout {
    val c = card()
    if (title != null) c.addView(text(title, R.style.Type_Title).apply { setPadding(0, 0, 0, dp(4)); ViewCompat.setAccessibilityHeading(this, true) })
    box.addView(c, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
    return c
}

/** A smaller title inside a block. */
fun Context.heading2(t: String): TextView = text(t, R.style.Type_Label, R.color.ink_secondary).apply {
    setPadding(0, dp(16), 0, dp(4))
    ViewCompat.setAccessibilityHeading(this, true)
}

/** A full-width button in a block. */
fun Context.wideButton(box: LinearLayout, label: String, look: Look = Look.SECONDARY, icon: Int = 0, go: () -> Unit): MaterialButton =
    button(label, look, icon) { go() }.also { box.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }) }

/** A dialog with fields. It stays open until [ok] returns true, so nothing typed is lost over a mistake. */
fun Context.formDialog(title: String, action: String, vararg views: View, danger: Boolean = false, ok: () -> Boolean): AlertDialog {
    val d = HomeDialog(this).setTitle(title).setView(dialogBody(*views)).setPositiveButton(action, null).setNegativeButton("Cancel", null).show()
    if (danger) d.dangerButton()
    d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { if (ok()) d.dismiss() }
    return d
}

/** Something long-running that must not be left. [set] shows what the device itself reports. */
class Progress(ctx: Context, title: String, start: String) {
    private val bar = LinearProgressIndicator(ctx).apply { isIndeterminate = true }
    private val words = ctx.text(start).apply { setPadding(0, 0, 0, ctx.dp(12)); accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val dialog = HomeDialog(ctx).setTitle(title).setView(ctx.dialogBody(words, bar)).setCancelable(false).show()
    fun set(message: String, percent: Int? = null) {
        words.text = message
        if (percent != null) { if (bar.isIndeterminate) bar.isIndeterminate = false; bar.setProgressCompat(percent, true) }
    }
    fun done() { runCatching { dialog.dismiss() } }
}

/** "Recording Not Saved." + a reason people can act on. */
fun Context.failed(title: String, r: LocalApi.IsapiResult) = inform(title, reasonOf(r.message))

/** The recorder's short technical answers in plain words. */
fun reasonOf(m: String): String {
    val k = m.lowercase()
    return when {
        m.isBlank() -> "The recorder gave no reason. Try again."
        ' ' in m && !k.startsWith("error ") && !k.startsWith("status ") && !k.startsWith("web port") && !k.startsWith("http ") ->
            m.replaceFirstChar { it.uppercase() }.let { if (it.last() in ".!?") it else "$it." }
        "notsupport" in k || "methodnotallowed" in k || "invalidoperation" in k || k == "error 23" || k == "http 404" -> "This recorder or camera doesn't support it."
        "privilege" in k || "permission" in k || "unauthorized" in k || k == "error 2" -> "The recorder account isn't allowed to do this."
        "badxml" in k || "invalidxml" in k || "badparam" in k || "range" in k || "format" in k || k == "error 17" -> "The recorder doesn't accept one of the values. Check the fields and try again."
        "busy" in k || k == "error 24" -> "The recorder is busy. Try again in a minute."
        "reboot" in k -> "The recorder must be rebooted first."
        k in setOf("error 7", "error 8", "error 9", "error 10") || k.startsWith("web port") -> "Recorder Unavailable. Check the Home Network connection and try again."
        else -> "The recorder answered: ${humanize(m)}."
    }
}

fun dayText(c: Calendar): String = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(c.time)

/** A button that shows a date and lets the user choose another one. */
fun Context.dateButton(label: String, day: Calendar): MaterialButton = button("$label ${dayText(day)}", icon = R.drawable.ic_calendar) { b ->
    DatePickerDialog(this, { _, y, m, d -> day.set(y, m, d); b.text = "$label ${dayText(day)}" },
        day.get(Calendar.YEAR), day.get(Calendar.MONTH), day.get(Calendar.DAY_OF_MONTH)).show()
}
