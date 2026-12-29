package com.afcam.viewer.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.afcam.viewer.R
import zxingcpp.BarcodeReader
import java.util.concurrent.Executors

/** Opens the scanner with a short instruction; gives the text of the QR code, or null if it was closed. */
class ScanQr : ActivityResultContract<String, String?>() {
    override fun createIntent(context: Context, input: String) = Intent(context, ScanActivity::class.java).putExtra(ScanActivity.PROMPT, input)
    override fun parseResult(resultCode: Int, intent: Intent?) = intent?.takeIf { resultCode == Activity.RESULT_OK }?.getStringExtra(ScanActivity.TEXT)
}

/** Looks for a QR code in the whole camera picture. Nothing is saved or sent; the decoder works on the phone. */
class ScanActivity : SecureActivity() {
    companion object { const val PROMPT = "prompt"; const val TEXT = "text"; private const val TAG = "Scan" }

    override val allowedForWorkers = true
    private lateinit var view: PreviewView
    private val worker = Executors.newSingleThreadExecutor()
    private var camera: Camera? = null
    @Volatile private var found = false
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) open() else fail("Camera Access Is Off", "Allow the camera for AF Cam in Android settings, or type the code.")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (isFinishing) return
        supportActionBar?.hide()
        view = PreviewView(this).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE; contentDescription = "Camera Picture" }
        val light = button("Light", Look.SECONDARY) { camera?.let { c -> c.cameraControl.enableTorch(c.cameraInfo.torchState.value != 1) } }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(getColor(R.color.video_overlay)); setPadding(dp(16), dp(16), dp(16), dp(32))
            addView(text(intent.getStringExtra(PROMPT) ?: "", R.style.Type_Subtitle, R.color.video_on).apply { gravity = Gravity.CENTER })
            addView(text("Hold the phone about 30 cm away. Tap the code to focus.", R.style.Type_BodyMd, R.color.video_on).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, dp(12)) })
            addView(LinearLayout(this@ScanActivity).apply {
                addView(light, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(8) })
                addView(button("Cancel", Look.SECONDARY) { finish() }, LinearLayout.LayoutParams(0, -2, 1f))
            })
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(getColor(R.color.video_letterbox))
            addView(view, FrameLayout.LayoutParams(-1, -1)); addView(bar, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        })
        tapToFocus()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) open()
        else if (savedInstanceState == null) permission.launch(Manifest.permission.CAMERA)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun tapToFocus() = view.setOnTouchListener { _, e ->
        if (e.action == MotionEvent.ACTION_UP) camera?.cameraControl?.startFocusAndMetering(FocusMeteringAction.Builder(view.meteringPointFactory.createPoint(e.x, e.y)).build())
        true
    }

    private fun open() {
        val coming = ProcessCameraProvider.getInstance(this)
        coming.addListener({ if (!isDestroyed) runCatching { start(coming.get()) }.onFailure { Log.w(TAG, "camera", it); fail("Camera Not Available", "Close other apps that use the camera and try again, or type the code.") } }, ContextCompat.getMainExecutor(this))
    }

    private fun start(cameras: ProcessCameraProvider) {
        val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
        val size = ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
        val frames = ImageAnalysis.Builder().setResolutionSelector(size).setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        val reader = BarcodeReader(BarcodeReader.Options(formats = setOf(BarcodeReader.Format.QR_CODE), tryHarder = true, tryRotate = true, tryInvert = true, tryDownscale = true,
            maxNumberOfSymbols = 1, textMode = BarcodeReader.TextMode.PLAIN))
        var n = 0
        frames.setAnalyzer(worker) { image ->
            val text = image.use {
                if (n++ == 0) Log.i(TAG, "first picture ${it.width}x${it.height}")
                if (found) null else runCatching { reader.read(it).firstOrNull()?.text }.onFailure { e -> if (n < 3) Log.w(TAG, "read", e) }.getOrNull()
            }
            if (!text.isNullOrEmpty() && !found) { found = true; Log.i(TAG, "found after $n pictures"); runOnUiThread { setResult(RESULT_OK, Intent().putExtra(TEXT, text)); finish() } }
        }
        val back = CameraSelector.DEFAULT_BACK_CAMERA
        cameras.unbindAll()
        camera = cameras.bindToLifecycle(this, if (cameras.hasCamera(back)) back else CameraSelector.DEFAULT_FRONT_CAMERA, preview, frames).also { c ->
            // Big camera sensors can't focus on close things. A little zoom lets people hold the phone further away.
            c.cameraControl.setZoomRatio(1.6f.coerceAtMost(c.cameraInfo.zoomState.value?.maxZoomRatio ?: 1f))
        }
    }

    private fun fail(title: String, message: String) {
        if (isFinishing || isDestroyed) return
        HomeDialog(this).setTitle(title).setMessage(message).setPositiveButton("Close") { _, _ -> finish() }.setOnCancelListener { finish() }.show()
    }

    override fun onDestroy() { worker.shutdown(); super.onDestroy() }
}
