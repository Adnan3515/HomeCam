package com.afcam.viewer.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.afcam.viewer.R

// AF Cam's shared components. Colours, sizes and text styles come from the design tokens (see DESIGN_SYSTEM.md);
// screens use these functions instead of styling their own buttons, cards and fields.

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
fun Context.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
private fun tint(c: Int) = ColorStateList.valueOf(c)

/** Text in one of the type styles (R.style.Type_…), optionally in another token colour. */
fun Context.text(s: CharSequence, style: Int = R.style.Type_BodyMd, color: Int = R.color.ink) = TextView(this).apply {
    text = s
    type(style, color)
}
fun TextView.type(style: Int, color: Int = R.color.ink) { setTextAppearance(style); setTextColor(context.getColor(color)) }

fun Context.row(vararg views: View): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    views.forEachIndexed { i, v ->
        addView(v, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            topMargin = dp(4); bottomMargin = dp(4); if (i > 0) marginStart = dp(8)
        })
    }
}

/** Equal boxes, [columns] in a line; hidden ones leave no gap. With large text there are fewer in a line, so words fit. */
@SuppressLint("ViewConstructor")
class WrapRow(ctx: Context, private val columns: Int) : ViewGroup(ctx) {
    private val gap = ctx.dp(8)
    private val cols get() = if (resources.configuration.fontScale > 1.4f) maxOf(2, columns / 2) else columns
    private val shown get() = (0 until childCount).map { getChildAt(it) }.filter { it.visibility != GONE }
    private var rowHeights = listOf<Int>()
    override fun onMeasure(w: Int, h: Int) {
        val width = MeasureSpec.getSize(w); val cw = (width - gap * (cols - 1)) / cols
        rowHeights = shown.chunked(cols).map { line -> line.onEach { it.measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED) }.maxOf { it.measuredHeight } }
        shown.chunked(cols).forEachIndexed { i, line -> line.forEach { it.measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(rowHeights[i], MeasureSpec.EXACTLY)) } }
        setMeasuredDimension(width, rowHeights.sumOf { it + gap })
    }
    override fun onLayout(c: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val cw = (width - gap * (cols - 1)) / cols
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        var y = 0
        shown.chunked(cols).forEachIndexed { i, line ->
            line.forEachIndexed { k, v -> val x = (if (rtl) cols - 1 - k else k) * (cw + gap); v.layout(x, y, x + cw, y + rowHeights[i]) }
            y += rowHeights[i] + gap
        }
    }
}

// ---- Buttons ----

/** PRIMARY: the one main action. SECONDARY: other actions. QUIET: low emphasis. DANGER / DANGER_QUIET: destructive. */
enum class Look { PRIMARY, SECONDARY, QUIET, DANGER, DANGER_QUIET }

private fun disabledAware(normal: Int, disabled: Int) =
    ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(disabled, normal))

fun MaterialButton.look(l: Look): MaterialButton = apply {
    val fill = when (l) { Look.PRIMARY -> R.color.primary; Look.DANGER -> R.color.danger_fill; Look.SECONDARY -> R.color.surface; else -> android.R.color.transparent }
    val ink = when (l) { Look.PRIMARY, Look.DANGER -> R.color.on_primary; Look.DANGER_QUIET -> R.color.danger; Look.QUIET -> R.color.primary_text; else -> R.color.ink }
    val filled = l == Look.PRIMARY || l == Look.DANGER
    backgroundTintList = disabledAware(context.getColor(fill), context.getColor(if (filled) R.color.surface_sunken else android.R.color.transparent))
    val inks = disabledAware(context.getColor(ink), context.getColor(R.color.ink_faint))
    setTextColor(inks); iconTint = inks
    rippleColor = tint(context.getColor(if (filled) R.color.primary_active else R.color.primary_soft))
    strokeWidth = if (l == Look.SECONDARY || l == Look.DANGER_QUIET) context.dp(1) else 0
    strokeColor = tint(context.getColor(R.color.border_strong))
}

private fun MaterialButton.base() = apply {
    isAllCaps = false
    setTextAppearance(R.style.Type_Button)
    letterSpacing = 0f
    cornerRadius = context.dp(8)
    insetTop = 0; insetBottom = 0
    minWidth = 0; minimumWidth = 0
    minHeight = context.dp(48); minimumHeight = context.dp(48)
    setPadding(context.dp(12), context.dp(4), context.dp(12), context.dp(4))
    iconSize = context.dp(20)
    iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
    iconPadding = if (text.isEmpty()) 0 else context.dp(8)
    elevation = 0f; stateListAnimator = null
}

fun Context.button(text: String, look: Look = Look.SECONDARY, icon: Int = 0, onClick: (MaterialButton) -> Unit): MaterialButton =
    MaterialButton(this).apply {
        this.text = text
        base()
        if (icon != 0) setIconResource(icon)
        look(look)
        setOnClickListener { onClick(this) }
    }

fun Context.ctrlButton(text: String, onClick: (Button) -> Unit): MaterialButton = button(text) { onClick(it) }

/** A button with an icon (and a short text if given). [what] is read out by screen readers. */
fun Context.iconButton(icon: Int, what: String, text: String = "", onClick: (Button) -> Unit): MaterialButton =
    button(text, if (text.isEmpty()) Look.QUIET else Look.SECONDARY, icon) { onClick(it) }.apply {
        contentDescription = what
        androidx.appcompat.widget.TooltipCompat.setTooltipText(this, if (text.isEmpty()) what else null)
        if (text.isEmpty()) {
            setPadding(0, 0, 0, 0); minWidth = dp(48); minimumWidth = dp(48)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START; iconSize = dp(24)
            iconTint = disabledAware(getColor(R.color.ink), getColor(R.color.ink_faint))
        }
    }

/** A control under a video: icon above a short name. */
fun Context.control(icon: Int, text: String, what: String = text, onClick: (MaterialButton) -> Unit): MaterialButton =
    button(text, Look.SECONDARY) { onClick(it) }.apply {
        // The icon comes last: set earlier, the text would be measured as if it stood beside it.
        iconGravity = MaterialButton.ICON_GRAVITY_TOP
        iconPadding = dp(4)
        setIconResource(icon)
        setTextAppearance(R.style.Type_Caption); setTextColor(getColor(R.color.ink))
        setPadding(dp(4), dp(8), dp(4), dp(8))
        minHeight = dp(64); minimumHeight = dp(64)
        maxLines = 2
        contentDescription = what
    }

/** Shows that a control is on (or the chosen one): blue border, soft fill, and "Selected" for screen readers. */
fun MaterialButton.chosen(on: Boolean, alert: Boolean = false) {
    look(Look.SECONDARY)
    isSelected = on
    if (on) {
        val c = context.getColor(if (alert) R.color.danger else R.color.primary_text)
        backgroundTintList = tint(context.getColor(if (alert) R.color.danger_soft else R.color.primary_soft))
        strokeColor = tint(c); setTextColor(c); iconTint = tint(c)
    }
}

/** A button that fires [onPress](true) while held and [onPress](false) on release (PTZ, talk). */
@SuppressLint("ClickableViewAccessibility")
fun Context.holdButton(text: String, icon: Int = 0, onPress: (Boolean) -> Unit): MaterialButton =
    (if (icon != 0) control(icon, text) {} else ctrlButton(text) {}).apply {
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { v.isPressed = true; onPress(true) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.isPressed = false; onPress(false) }
            }
            true
        }
        // Screen readers can't hold a button: a double tap moves for a moment.
        setOnClickListener { onPress(true); postDelayed({ onPress(false) }, 400) }
    }

/** A small icon in front of a text. */
fun TextView.startIcon(icon: Int, color: Int = currentTextColor, size: Int = 16) {
    val d = context.getDrawable(icon)!!.mutate()
    d.setTint(color); d.setBounds(0, 0, context.dp(size), context.dp(size))
    setCompoundDrawablesRelative(d, null, null, null)
    compoundDrawablePadding = context.dp(4)
}
fun TextView.noIcon() = setCompoundDrawablesRelative(null, null, null, null)

/** An icon for the title bar, in the theme's text colour. */
fun Context.barIcon(icon: Int) = getDrawable(icon)!!.mutate().apply { setTint(getColor(R.color.ink)) }

fun Context.iconView(icon: Int, color: Int = R.color.ink_muted) = ImageView(this).apply {
    setImageResource(icon); setColorFilter(getColor(color))
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

// ---- Text blocks ----

fun Context.heading(text: String) = text(text, R.style.Type_Subtitle).apply {
    setPadding(0, dp(24), 0, dp(8))
    ViewCompat.setAccessibilityHeading(this, true)
}

fun Context.note(text: String) = text(text, R.style.Type_BodySm, R.color.ink_muted).apply { setPadding(0, dp(4), 0, dp(8)) }

// ---- Fields ----

/** An input with its name always visible above it; secrets are hidden with a button to show them. */
@SuppressLint("ViewConstructor")
class Field(ctx: Context, val label: String, value: String, type: Int) : LinearLayout(ctx) {
    private val box = TextInputLayout(ctx, null, com.google.android.material.R.attr.textInputOutlinedStyle)
    val edit = TextInputEditText(box.context)
    private val secret = type and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
        type and InputType.TYPE_MASK_VARIATION in setOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)

    init {
        orientation = VERTICAL
        setPadding(0, ctx.dp(8), 0, ctx.dp(4))
        edit.id = View.generateViewId()
        addView(ctx.text(label, R.style.Type_Label, R.color.ink_secondary).apply { labelFor = edit.id; setPadding(0, 0, 0, ctx.dp(4)) })
        box.isHintEnabled = false
        val r = ctx.resources.getDimension(R.dimen.radius_md)
        box.setBoxCornerRadii(r, r, r, r)
        box.setBoxBackgroundColorStateList(tint(ctx.getColor(R.color.surface)))
        edit.setTextAppearance(R.style.Type_BodyLg)
        edit.inputType = type
        if (secret) {
            edit.typeface = android.graphics.Typeface.DEFAULT
            box.endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
            box.endIconContentDescription = "Show Or Hide $label"
        }
        edit.setSingleLine()
        if (secret) edit.transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
        edit.setText(value)
        edit.minHeight = ctx.dp(48)
        edit.setPadding(ctx.dp(12), ctx.dp(12), ctx.dp(12), ctx.dp(12))
        box.addView(edit, LayoutParams(-1, -2))
        addView(box, LayoutParams(-1, -2))
    }

    val text: Editable get() = edit.text!!
    fun setText(s: CharSequence) = edit.setText(s)
    /** Shown under the field until the text changes. */
    var error: CharSequence? get() = box.error
        set(v) { box.error = v; if (v == null) box.isErrorEnabled = false }
    var example: CharSequence? get() = edit.hint
        set(v) { edit.hint = v; edit.setHintTextColor(context.getColor(R.color.ink_muted)) }
    fun onChange(go: (String) -> Unit) { edit.doAfterTextChanged { if (error != null) error = null; go(it.toString()) } }
    override fun setEnabled(on: Boolean) { super.setEnabled(on); box.isEnabled = on; edit.isEnabled = on }
    fun code(): Field = apply { edit.typeface = android.graphics.Typeface.MONOSPACE }
}

fun Context.field(label: String, value: String, inputType: Int = InputType.TYPE_CLASS_TEXT) = Field(this, label, value, inputType)

// ---- Surfaces ----

fun Context.shape(fill: Int, line: Int = 0, radius: Int = 12) = GradientDrawable().apply {
    setColor(getColor(fill)); cornerRadius = dp(radius).toFloat()
    if (line != 0) setStroke(dp(1), getColor(line))
}

/** A white (dark: grey) panel with a thin border. */
fun Context.card(padding: Int = 16): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    background = shape(R.color.surface, R.color.hairline)
    clipToOutline = true
    setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) }
}

/** A card of rows with thin lines between them. */
fun Context.group(vararg rows: View): LinearLayout = card(0).apply { rows.forEach { addRow(it) } }
fun LinearLayout.addRow(v: View) {
    if (childCount > 0) addView(View(context).apply { setBackgroundColor(context.getColor(R.color.hairline)) },
        LinearLayout.LayoutParams(-1, context.dp(1)).apply { marginStart = context.dp(16) })
    addView(v, LinearLayout.LayoutParams(-1, -2))
}

fun View.ripple() {
    val v = android.util.TypedValue()
    context.theme.resolveAttribute(android.R.attr.selectableItemBackground, v, true)
    foreground = context.getDrawable(v.resourceId)
}

/** One line of a settings list: icon, name, optional explanation, and an arrow when it opens something. */
fun Context.listRow(icon: Int, title: String, sub: String? = null, danger: Boolean = false, trailing: View? = null, onClick: (() -> Unit)?): LinearLayout =
    LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(56)
        setPadding(dp(16), dp(8), dp(12), dp(8))
        if (icon != 0) addView(iconView(icon, if (danger) R.color.danger else R.color.ink_secondary), LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(16) })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(title, R.style.Type_BodyLg, if (danger) R.color.danger else R.color.ink))
            if (!sub.isNullOrEmpty()) addView(text(sub, R.style.Type_BodySm, R.color.ink_muted))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (trailing != null) addView(trailing, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        else if (onClick != null) addView(iconView(R.drawable.ic_next, R.color.ink_faint), LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginStart = dp(8) })
        if (onClick != null) { ripple(); setOnClickListener { onClick() } }
    }

// ---- Status ----

enum class Tone(val ink: Int, val soft: Int) {
    NEUTRAL(R.color.ink_muted, R.color.surface_sunken), INFO(R.color.info, R.color.info_soft), SUCCESS(R.color.success, R.color.success_soft),
    WARNING(R.color.warning, R.color.warning_soft), DANGER(R.color.danger, R.color.danger_soft)
}

/** A small status label: always a text, with an icon where it helps. */
fun Context.chip(text: String, tone: Tone, icon: Int = 0): TextView = TextView(this).apply { chip(text, tone, icon) }
fun TextView.chip(s: String, tone: Tone, icon: Int = 0) {
    text = s
    type(R.style.Type_Label, tone.ink); textSize = 12f
    background = context.shape(tone.soft, radius = 5)
    setPadding(context.dp(8), context.dp(4), context.dp(8), context.dp(4))
    maxLines = 1
    if (icon != 0) startIcon(icon, size = 12) else noIcon()
}

/** A lasting condition (not a toast): soft coloured box with icon, text and an optional action. */
fun Context.alertBox(message: String, tone: Tone = Tone.WARNING, action: String? = null, onAction: () -> Unit = {}): LinearLayout = LinearLayout(this).apply {
    gravity = Gravity.CENTER_VERTICAL
    background = shape(tone.soft, radius = 8)
    setPadding(dp(12), dp(12), dp(12), dp(12))
    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8); bottomMargin = dp(12) }
    addView(iconView(if (tone == Tone.SUCCESS) R.drawable.ic_check else if (tone == Tone.INFO || tone == Tone.NEUTRAL) R.drawable.ic_info else R.drawable.ic_warning, tone.ink),
        LinearLayout.LayoutParams(dp(20), dp(20)).apply { marginEnd = dp(12) })
    addView(text(message, R.style.Type_BodySm), LinearLayout.LayoutParams(0, -2, 1f))
    if (action != null) addView(button(action, Look.QUIET) { onAction() }, LinearLayout.LayoutParams(-2, -2))
}

/** "No Cameras Found" and the like, with at most one useful action. */
fun Context.emptyState(icon: Int, title: String, message: String = "", action: String? = null, onAction: () -> Unit = {}): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    gravity = Gravity.CENTER
    setPadding(dp(32), dp(48), dp(32), dp(48))
    addView(iconView(icon, R.color.ink_faint), LinearLayout.LayoutParams(dp(40), dp(40)).apply { bottomMargin = dp(12) })
    addView(text(title, R.style.Type_Title).apply { gravity = Gravity.CENTER })
    if (message.isNotEmpty()) addView(text(message, R.style.Type_BodySm, R.color.ink_muted).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) })
    if (action != null) addView(button(action) { onAction() }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(16) })
}

/** Grey placeholders while a list loads, so the screen doesn't jump. */
fun Context.skeleton(rows: Int = 4): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    contentDescription = "Loading"
    isFocusable = true
    repeat(rows) { addView(View(context).apply { background = shape(R.color.surface_sunken, radius = 8) },
        LinearLayout.LayoutParams(-1, context.dp(56)).apply { topMargin = context.dp(8) }) }
}

// ---- Screens ----

private fun Context.activity(): Activity? { var c: Context? = this; while (c is ContextWrapper) { if (c is Activity) return c; c = c.baseContext }; return null }

/** A scrolling page with the standard margins. Returns the column to fill. */
fun AppCompatActivity.page(name: String, root: Boolean = false): LinearLayout {
    title = name
    supportActionBar?.setDisplayHomeAsUpEnabled(!root)
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(40)) }
    val scroll = ScrollView(this).apply { addView(box) }
    setContentView(if (root) withNav(scroll, NAV_SETTINGS) else scroll)
    return box
}

const val NAV_HOME = 1
const val NAV_PLAYBACK = 2
const val NAV_SETTINGS = 3

/**
 * Puts the main navigation around a screen: a bar at the bottom, or a rail at the side on wide screens.
 * Owners: Home, Playback, Settings. Workers never see Settings, and see Playback only if the owner turned it on.
 */
fun AppCompatActivity.withNav(content: View, here: Int): View {
    val worker = com.afcam.viewer.Prefs.workerMode
    val rail = resources.configuration.smallestScreenWidthDp >= 600
    val nav: com.google.android.material.navigation.NavigationBarView =
        if (rail) com.google.android.material.navigationrail.NavigationRailView(this) else com.google.android.material.bottomnavigation.BottomNavigationView(this)
    nav.id = R.id.nav
    nav.labelVisibilityMode = com.google.android.material.navigation.NavigationBarView.LABEL_VISIBILITY_LABELED
    nav.setBackgroundColor(getColor(R.color.canvas_soft)); nav.elevation = 0f
    val inks = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(getColor(R.color.primary_text), getColor(R.color.ink_muted)))
    nav.itemIconTintList = inks; nav.itemTextColor = inks
    nav.menu.add(0, NAV_HOME, 0, "Home").setIcon(R.drawable.ic_home)
    nav.menu.add(0, NAV_PLAYBACK, 1, "Playback").setIcon(R.drawable.ic_playback)
    if (!worker) nav.menu.add(0, NAV_SETTINGS, 2, "Settings").setIcon(R.drawable.ic_settings)
    nav.selectedItemId = here
    // The other destinations are separate screens that stay open, so each keeps its state.
    nav.setOnItemSelectedListener {
        if (it.itemId != here) {
            val to = when (it.itemId) { NAV_HOME -> MainActivity::class.java; NAV_PLAYBACK -> PlaybackActivity::class.java; else -> SettingsActivity::class.java }
            startActivity(android.content.Intent(this, to).putExtra("tab", true)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION))
        }
        it.itemId == here
    }
    return LinearLayout(this).apply {
        orientation = if (rail) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val line = View(context).apply { setBackgroundColor(getColor(R.color.hairline)) }
        if (rail) {
            addView(nav, LinearLayout.LayoutParams(-2, -1)); addView(line, LinearLayout.LayoutParams(dp(1), -1))
            addView(content, LinearLayout.LayoutParams(0, -1, 1f))
        } else {
            addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(line, LinearLayout.LayoutParams(-1, dp(1))); addView(nav, LinearLayout.LayoutParams(-1, -2))
        }
    }
}

// ---- Dialogs and sheets ----

/** Dialogs are windows of their own: keep them out of screenshots when the screen is. */
private fun Context.protect(w: android.view.Window?) {
    val secure = activity()?.window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_SECURE) ?: 0
    if (secure != 0) w?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
}

class HomeDialog(private val ctx: Context) : MaterialAlertDialogBuilder(ctx) {
    override fun create(): AlertDialog = super.create().also { ctx.protect(it.window) }
}

/** Puts views into a dialog with the same margins as its text. */
fun Context.dialogBody(vararg views: View): View = ScrollView(this).apply {
    addView(LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(24), dp(8), dp(24), 0)
        views.forEach { addView(it, LinearLayout.LayoutParams(-1, -2)) }
    })
}

fun Context.inform(title: String, message: CharSequence, then: () -> Unit = {}): AlertDialog =
    HomeDialog(this).setTitle(title).setMessage(message).setPositiveButton("Close") { _, _ -> then() }.show()

/** Asks before something happens. [action] is the verb on the button; [danger] makes it red. */
fun Context.confirm(title: String, message: CharSequence, action: String, danger: Boolean = false, cancel: String = "Cancel",
                    onCancel: () -> Unit = {}, go: () -> Unit): AlertDialog =
    HomeDialog(this).setTitle(title).setMessage(message)
        .setPositiveButton(action) { _, _ -> go() }
        .setNegativeButton(cancel) { _, _ -> onCancel() }
        .setOnCancelListener { onCancel() }
        .show().also { if (danger) it.dangerButton() }

fun AlertDialog.dangerButton() = (getButton(AlertDialog.BUTTON_POSITIVE) as? MaterialButton)?.look(Look.DANGER)

/** Big changes: what will happen, the word [word] typed in, and then the fingerprint or phone PIN (when the phone has one). */
fun AppCompatActivity.confirmTyped(title: String, message: CharSequence, word: String, action: String, cancel: String = "Cancel", go: () -> Unit) {
    val input = field("Type $word To Confirm", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
    val d = HomeDialog(this).setTitle(title).setView(dialogBody(text(message, R.style.Type_BodyMd, R.color.ink_secondary), input))
        .setPositiveButton(action) { _, _ ->
            if (AppLock.unavailableReason(this) == null) AppLock.prompt(this, title.trimEnd('?'), onSuccess = go, onFail = { toast("Nothing Changed") })
            else go()
        }
        .setNegativeButton(cancel, null).show()
    d.dangerButton()
    val ok = d.getButton(AlertDialog.BUTTON_POSITIVE)
    ok.isEnabled = false
    input.onChange { ok.isEnabled = it.trim().uppercase() == word }
}

class Choice(val text: String, val icon: Int = 0, val sub: String? = null, val danger: Boolean = false, val on: Boolean? = null, val go: () -> Unit)

/** Choices that slide up from the bottom. [Choice.on] marks the current one. */
fun Context.sheet(title: String, choices: List<Choice>, sub: String? = null, top: View? = null): BottomSheetDialog {
    val d = BottomSheetDialog(this)
    val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(20), 0, dp(16)) }
    box.addView(text(title, R.style.Type_Heading3).apply { setPadding(dp(16), 0, dp(16), dp(4)); ViewCompat.setAccessibilityHeading(this, true) })
    if (!sub.isNullOrEmpty()) box.addView(note(sub).apply { setPadding(dp(16), 0, dp(16), dp(8)) })
    if (top != null) box.addView(top)
    for (c in choices) box.addView(listRow(c.icon, c.text, c.sub, c.danger,
        trailing = if (c.on == true) iconView(R.drawable.ic_check, R.color.primary_text) else android.widget.Space(this)) { d.dismiss(); c.go() }
        .apply { if (c.on != null) { isSelected = c.on; ViewCompat.setStateDescription(this, if (c.on) "Selected" else "Not Selected") } })
    d.setContentView(ScrollView(this).apply { addView(box) })
    d.behavior.skipCollapsed = true
    d.behavior.state = BottomSheetBehavior.STATE_EXPANDED
    protect(d.window)
    d.show()
    return d
}

/** Gives the whole screen to the video: no title, navigation or system bars. A swipe from the edge shows the system bars. */
fun AppCompatActivity.immersive(on: Boolean) {
    val ctl = WindowCompat.getInsetsController(window, window.decorView)
    if (on) {
        supportActionBar?.hide()
        ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl.hide(WindowInsetsCompat.Type.systemBars())
    } else { supportActionBar?.show(); ctl.show(WindowInsetsCompat.Type.systemBars()) }
    findViewById<View>(R.id.nav)?.let { nav ->
        nav.visibility = if (on) View.GONE else View.VISIBLE
        (nav.parent as ViewGroup).getChildAt(1).visibility = nav.visibility      // the line beside it
    }
}

/** A bar over the video. Touching it counts as using the buttons, so it stays while it is in use. */
class OverlayBar(ctx: Context, private val touched: () -> Unit) : LinearLayout(ctx) {
    init { orientation = VERTICAL; isClickable = true }
    override fun dispatchTouchEvent(e: android.view.MotionEvent): Boolean { touched(); return super.dispatchTouchEvent(e) }
}

/**
 * The Full Screen button and double tap turn the picture sideways without turning the phone. Once the phone is
 * really held that way, it decides again, so turning it back later works as expected.
 */
class ScreenTurner(private val a: Activity) {
    private val sensor = object : android.view.OrientationEventListener(a) {
        override fun onOrientationChanged(deg: Int) {
            if (deg == ORIENTATION_UNKNOWN) return
            val held = if (deg in 60..120 || deg in 240..300) true else if (deg < 30 || deg > 330 || deg in 150..210) false else return
            if (held != wanted) return
            disable()
            // With the phone's own auto-rotate off, letting go would turn the picture back at once.
            if (android.provider.Settings.System.getInt(a.contentResolver, android.provider.Settings.System.ACCELEROMETER_ROTATION, 0) == 1)
                a.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    private var wanted = false

    fun landscape(on: Boolean) {
        wanted = on
        a.requestedOrientation = if (on) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        if (sensor.canDetectOrientation()) sensor.enable()
    }
    fun stop() = sensor.disable()
}

/** Video box: 16:9 in portrait, full-screen in landscape. */
fun Activity.applyVideoLayout(videoBox: View, controls: View) {
    val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val w = resources.displayMetrics.widthPixels
    videoBox.layoutParams = videoBox.layoutParams.apply {
        height = if (land) ViewGroup.LayoutParams.MATCH_PARENT else w * 9 / 16
    }
    (videoBox.layoutParams as? LinearLayout.LayoutParams)?.weight = if (land) 1f else 0f
    controls.visibility = if (land) View.GONE else View.VISIBLE
    (this as? AppCompatActivity)?.immersive(land)
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
}
