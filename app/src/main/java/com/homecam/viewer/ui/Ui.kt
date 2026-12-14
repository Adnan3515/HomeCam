package com.homecam.viewer.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.button.MaterialButton
import com.homecam.viewer.R

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
fun Context.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

fun Context.row(vararg views: View): LinearLayout = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
    views.forEach { addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
}

fun Context.ctrlButton(text: String, onClick: (Button) -> Unit): MaterialButton =
    MaterialButton(this).apply {
        this.text = text
        backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF2A3140.toInt())
        setTextColor(Color.WHITE)
        cornerRadius = dp(10)
        isAllCaps = false
        textSize = 13f
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(6), 0, dp(6), 0)
        setOnClickListener { onClick(this) }
    }

/** A button that fires [onPress](true) while held and [onPress](false) on release (PTZ, talk). */
@SuppressLint("ClickableViewAccessibility")
fun Context.holdButton(text: String, onPress: (Boolean) -> Unit): MaterialButton =
    ctrlButton(text) {}.apply {
        setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { v.isPressed = true; onPress(true) }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { v.isPressed = false; onPress(false) }
            }
            true
        }
    }

fun Context.heading(text: String) = TextView(this).apply {
    this.text = text
    textSize = 15f
    setTextColor(getColor(R.color.accent))
    setPadding(dp(4), dp(16), dp(4), dp(4))
}

fun Context.note(text: String) = TextView(this).apply {
    this.text = text
    textSize = 13f
    setTextColor(getColor(R.color.text_dim))
    setPadding(dp(4), dp(2), dp(4), dp(6))
}

fun Context.field(hint: String, value: String, inputType: Int = android.text.InputType.TYPE_CLASS_TEXT) =
    EditText(this).apply {
        this.hint = hint
        setText(value)
        this.inputType = inputType
        setSingleLine()
        setTextColor(Color.WHITE)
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
    val ctl = WindowCompat.getInsetsController(window, window.decorView)
    if (land) {
        (this as? androidx.appcompat.app.AppCompatActivity)?.supportActionBar?.hide()
        ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl.hide(WindowInsetsCompat.Type.systemBars())
    } else {
        (this as? androidx.appcompat.app.AppCompatActivity)?.supportActionBar?.show()
        ctl.show(WindowInsetsCompat.Type.systemBars())
    }
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
}
