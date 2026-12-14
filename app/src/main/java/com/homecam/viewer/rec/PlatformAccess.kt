package com.homecam.viewer.rec

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.homecam.viewer.LocalApi
import com.homecam.viewer.ui.ctrlButton
import com.homecam.viewer.ui.dp
import com.homecam.viewer.ui.note
import com.homecam.viewer.ui.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Network → Platform access: Hik-Connect settings, device QR code and unbind. */
fun RecPageActivity.platformAccessTab(box: LinearLayout) {
    formSection(box, FormSpec("Hik-Connect", "/ISAPI/System/Network/EZVIZ"))
    val c = card(box, "Device QR code")
    val img = ImageView(this)
    val msg = note("Loading…")
    c.addView(msg)
    c.addView(img, LinearLayout.LayoutParams(dp(220), dp(220)).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL })
    c.addView(note("Scan with the Hik-Connect app to add this recorder."))
    lifecycleScope.launch {
        val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("GET", "/ISAPI/System/Network/EZVIZ/QRCode?format=json") }
        val bmp = withContext(Dispatchers.Default) { if (r.ok) qrBitmap(r.text) else null }
        if (bmp != null) { img.setImageBitmap(bmp); msg.text = "" } else msg.text = "The recorder didn't provide a QR code (${r.message.ifEmpty { "not supported" }})."
    }
    c.addView(ctrlButton("Unbind from Hik-Connect account") {
        confirmDanger("Unbind the recorder?", "The recorder is removed from the Hik-Connect / EZVIZ account it's bound to. " +
            "Remote viewing over mobile data stops until it's added to an account again.", "UNBIND") {
            lifecycleScope.launch {
                val r = withContext(Dispatchers.IO) {
                    LocalApi.isapiRaw("PUT", "/ISAPI/System/Network/EZVIZ/unbind?format=json").takeIf { it.ok }
                        ?: LocalApi.isapiRaw("PUT", "/ISAPI/System/Network/EZVIZ/unbind")
                }
                if (r.ok) toast("Unbound") else AlertDialog.Builder(this@platformAccessTab).setTitle("Couldn't unbind")
                    .setMessage("This recorder only allows unbinding on its own screen (Network → Platform Access → Unbind) " +
                        "or in the Hik-Connect app. (${r.message})").setPositiveButton("OK", null).show()
            }
        }
    }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)).apply { topMargin = dp(8) })
}

/** Finds a picture or a QR text in the recorder's answer and turns it into an image. */
private fun qrBitmap(text: String): Bitmap? {
    val strings = ArrayList<String>()
    fun walk(v: Any?) {
        when (v) {
            is JSONObject -> v.keys().forEach { walk(v.opt(it)) }
            is JSONArray -> for (i in 0 until v.length()) walk(v.opt(i))
            is String -> if (v.isNotBlank()) strings += v
        }
    }
    runCatching { walk(JSONObject(text)) }
    for (s in strings) {
        val b64 = s.substringAfter("base64,", s)
        if (b64.startsWith("iVBOR") || b64.startsWith("/9j/")) {
            val bytes = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: continue
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { return it }
        }
    }
    val content = strings.maxByOrNull { it.length } ?: return null
    val m = runCatching { QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 512, 512) }.getOrNull() ?: return null
    val bmp = Bitmap.createBitmap(m.width, m.height, Bitmap.Config.RGB_565)
    for (x in 0 until m.width) for (y in 0 until m.height) bmp.setPixel(x, y, if (m[x, y]) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
    return bmp
}
