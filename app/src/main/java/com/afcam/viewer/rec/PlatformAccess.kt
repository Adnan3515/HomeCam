package com.afcam.viewer.rec

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.lifecycle.lifecycleScope
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.afcam.viewer.LocalApi
import com.afcam.viewer.ui.Look
import com.afcam.viewer.ui.confirmTyped
import com.afcam.viewer.ui.dp
import com.afcam.viewer.ui.inform
import com.afcam.viewer.ui.note
import com.afcam.viewer.ui.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Platform Access: Hik-Connect settings, the recorder's QR code, and removing it from its account. */
fun RecPageActivity.platformAccessTab(box: LinearLayout) {
    formSection(box, FormSpec("Hik-Connect", "/ISAPI/System/Network/EZVIZ"))
    val c = card(box, "Recorder QR Code")
    val msg = note("Loading")
    val img = ImageView(this).apply { contentDescription = "Recorder QR Code"; visibility = android.view.View.GONE }
    c.addView(msg)
    c.addView(img, LinearLayout.LayoutParams(dp(224), dp(224)).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL })
    lifecycleScope.launch {
        val r = withContext(Dispatchers.IO) { LocalApi.isapiRaw("GET", "/ISAPI/System/Network/EZVIZ/QRCode?format=json") }
        val bmp = withContext(Dispatchers.Default) { if (r.ok) qrBitmap(r.text) else null }
        msg.text = if (bmp != null) "Scan it with the Hik-Connect app to add this recorder." else "QR Code Not Available. ${reasonOf(r.message.ifEmpty { "notSupport" })}"
        if (bmp != null) { img.setImageBitmap(bmp); img.visibility = android.view.View.VISIBLE }
    }
    wideButton(c, "Unbind Recorder", Look.DANGER_QUIET) {
        confirmTyped("Unbind Recorder?", "The recorder is removed from its Hik-Connect or EZVIZ account. The Cloud Connection stops until the recorder is added to an account again.", "UNBIND", "Unbind") {
            lifecycleScope.launch {
                val r = withContext(Dispatchers.IO) {
                    LocalApi.isapiRaw("PUT", "/ISAPI/System/Network/EZVIZ/unbind?format=json").takeIf { it.ok }
                        ?: LocalApi.isapiRaw("PUT", "/ISAPI/System/Network/EZVIZ/unbind")
                }
                if (r.ok) toast("Recorder Unbound")
                else inform("Unbind Failed", reasonOf(r.message) + "\n\nUse the recorder's own screen (Network, Platform Access, Unbind) or the Hik-Connect app instead.")
            }
        }
    }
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
    for (x in 0 until m.width) for (y in 0 until m.height) bmp.setPixel(x, y, if (m[x, y]) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
    return bmp
}
