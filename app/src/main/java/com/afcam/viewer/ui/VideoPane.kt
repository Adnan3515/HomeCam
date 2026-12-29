package com.afcam.viewer.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.SurfaceHolder
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.afcam.viewer.CamPlayer
import com.afcam.viewer.LoadStage
import com.afcam.viewer.R
import com.afcam.viewer.ZoomState

/** Lets the Hikvision / EZVIZ players, which want a SurfaceHolder, draw into a TextureView. */
private class TextureHolder(texture: SurfaceTexture) : SurfaceHolder {
    private val s = Surface(texture)
    override fun getSurface(): Surface = s
    override fun addCallback(c: SurfaceHolder.Callback?) {}
    override fun removeCallback(c: SurfaceHolder.Callback?) {}
    override fun isCreating() = false
    @Deprecated("Deprecated in Java") override fun setType(type: Int) {}
    override fun setFixedSize(w: Int, h: Int) {}
    override fun setSizeFromLayout() {}
    override fun setFormat(f: Int) {}
    override fun setKeepScreenOn(on: Boolean) {}
    override fun lockCanvas(): Canvas = s.lockCanvas(null)
    override fun lockCanvas(r: Rect?): Canvas = s.lockCanvas(r)
    override fun unlockCanvasAndPost(c: Canvas) = s.unlockCanvasAndPost(c)
    override fun getSurfaceFrame() = Rect()
}

/**
 * One camera window, used on the home grid, in live view and in playback: the video, digital zoom
 * (pinch, drag, buttons), the loading percentage, errors and the reload icon.
 *
 * Zooming only transforms this window's own texture, so every camera has its own zoom, the video never leaves
 * its window, and the camera itself isn't moved (that is PTZ zoom, a separate control).
 */
class VideoPane @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : FrameLayout(ctx, attrs), TextureView.SurfaceTextureListener {
    private val texture = TextureView(ctx)
    /** Black, or a preview picture, until the first real frame is drawn. */
    val cover = ImageView(ctx)
    private val scrim = LinearLayout(ctx)
    private val ring = CircularProgressIndicator(ctx)
    private val percent = TextView(ctx)
    private val message = TextView(ctx)
    private val errorIcon = ImageView(ctx)
    private val bigReload = ctx.ctrlButton("Reload") { reload() }
    private val reloadBtn = icon(R.drawable.ic_reload, "Reload Camera") { reload() }
    private val zoomBox = LinearLayout(ctx)
    private val topBox = LinearLayout(ctx)
    private val waitChip = TextView(ctx)
    private val zoomResetBtn = icon(R.drawable.ic_zoom_reset, "Reset Zoom") { resetZoom() }

    val zoom = ZoomState()
    private var holder: TextureHolder? = null
    private var sent: TextureHolder? = null
    private var shown = false

    var onTap: (() -> Unit)? = null
    /** Opens or leaves full screen. Enlarging the picture is done with two fingers or the zoom buttons. */
    var onDoubleTap: (() -> Unit)? = null
    var onHold: (() -> Unit)? = null
    /** Off while cameras are being arranged: touches then belong to the drag. */
    var gestures = true
        set(v) { field = v; layoutControls() }
    /** Single big window: render more pixels than the window has, so zooming into HD video stays sharp. */
    var large = false
        set(v) { if (field != v) { field = v; texture.surfaceTexture?.let { sizeBuffer(it) } } }
    /** The buttons on the video appeared or went away. */
    var onControls: ((Boolean) -> Unit)? = null
    var controlsShown = false
        private set
    /** Space at the bottom that a bar of the screen covers while the buttons are shown. */
    var bottomInset = 0
        set(v) { if (field != v) { field = v; (zoomBox.layoutParams as LayoutParams).bottomMargin = v; layoutControls(); zoomBox.requestLayout() } }
    /** The video failed and will not come back by itself: reloading must not be hidden. */
    private var failed = false
    private val hide = Runnable { hideControls() }
    /** With a screen reader nothing disappears: hidden buttons could not be found. */
    val alwaysShown get() = (context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? android.view.accessibility.AccessibilityManager)?.isTouchExplorationEnabled == true

    /** The player that draws into this window. */
    var player: CamPlayer? = null
        set(v) {
            if (field === v) return
            field?.attach(null)
            field = v
            sent = null
            failed = false
            cover.visibility = VISIBLE
            if (v == null) hideStatus() else publish()
            layoutControls()
        }

    init {
        setBackgroundColor(ctx.getColor(R.color.video_letterbox))
        clipChildren = true
        texture.isOpaque = true
        texture.surfaceTextureListener = this
        addView(texture, LayoutParams(-1, -1))
        cover.scaleType = ImageView.ScaleType.CENTER_CROP
        cover.setBackgroundColor(ctx.getColor(R.color.video_viewport))
        addView(cover, LayoutParams(-1, -1))

        scrim.orientation = LinearLayout.VERTICAL
        scrim.gravity = Gravity.CENTER
        scrim.setBackgroundColor(ctx.getColor(R.color.video_overlay))
        ring.indicatorSize = dp(40); ring.trackThickness = dp(4)
        ring.setIndicatorColor(ctx.getColor(R.color.primary)); ring.trackColor = ctx.getColor(R.color.video_overlay)
        percent.type(R.style.Type_Caption, R.color.video_on); percent.gravity = Gravity.CENTER
        val ringBox = FrameLayout(ctx)
        ringBox.addView(ring, LayoutParams(-2, -2, Gravity.CENTER)); ringBox.addView(percent, LayoutParams(-2, -2, Gravity.CENTER))
        ringBox.tag = "ring"
        scrim.addView(ringBox, LinearLayout.LayoutParams(-2, -2))
        errorIcon.setImageResource(R.drawable.ic_warning); errorIcon.setColorFilter(ctx.getColor(R.color.video_alert))
        scrim.addView(errorIcon, LinearLayout.LayoutParams(dp(28), dp(28)))
        message.type(R.style.Type_Caption, R.color.video_on); message.gravity = Gravity.CENTER
        message.maxLines = 3; message.setPadding(dp(8), dp(4), dp(8), 0)
        scrim.addView(message, LinearLayout.LayoutParams(-1, -2))
        bigReload.setIconResource(R.drawable.ic_reload)
        scrim.addView(bigReload, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8) })
        scrim.visibility = GONE
        addView(scrim, LayoutParams(-1, -1))

        waitChip.type(R.style.Type_Caption, R.color.video_on); waitChip.text = "Buffering"
        waitChip.setBackgroundColor(ctx.getColor(R.color.video_overlay)); waitChip.setPadding(dp(8), dp(4), dp(8), dp(4))
        waitChip.visibility = GONE
        addView(waitChip, LayoutParams(-2, -2, Gravity.CENTER))

        zoomBox.orientation = LinearLayout.VERTICAL
        zoomBox.addView(icon(R.drawable.ic_zoom_in, "Zoom In") { showControls(); zoomStep(1.5f) })
        zoomBox.addView(icon(R.drawable.ic_zoom_out, "Zoom Out") { showControls(); zoomStep(1 / 1.5f) })
        zoomBox.addView(zoomResetBtn)
        addView(zoomBox, LayoutParams(-2, -2, Gravity.END or Gravity.BOTTOM))
        topBox.addView(reloadBtn)
        addView(topBox, LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
        layoutControls()
    }

    /** One more button at the top of the video, shown and hidden with the others. */
    fun addControl(icon: Int, what: String, click: () -> Unit) { topBox.addView(icon(icon, what) { showControls(); click() }) }

    /** Shows the buttons on the video; they go away by themselves after a few seconds without a touch. */
    fun showControls() { setControls(true) }
    fun hideControls() { setControls(false) }

    private fun setControls(on: Boolean) {
        removeCallbacks(hide)
        if (on && !alwaysShown) postDelayed(hide, CONTROLS_MS)
        if (on == controlsShown) return
        controlsShown = on
        layoutControls()
        onControls?.invoke(on)
    }

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); hideControls() }

    private companion object { const val CONTROLS_MS = 4_000L }

    private fun dp(v: Int) = context.dp(v)

    private fun icon(res: Int, what: String, click: () -> Unit) = ImageButton(context).apply {
        setImageResource(res)
        contentDescription = what
        setColorFilter(context.getColor(R.color.video_on))
        // A 48 dp target around a small round button, so little of the picture is covered.
        background = android.graphics.drawable.InsetDrawable(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(context.getColor(R.color.video_overlay)) }, dp(8))
        setPadding(dp(12), dp(12), dp(12), dp(12))
        scaleType = ImageView.ScaleType.FIT_CENTER
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        setOnClickListener { click() }
    }

    fun reload() {
        val p = player ?: return
        resetZoom()
        p.reload()
    }

    // ---- video surface ----

    private fun sizeBuffer(t: SurfaceTexture) {
        val w = width; val h = height
        if (w <= 0 || h <= 0) return
        // The decoder draws at this size; the window scales it. Same shape as the window, so nothing is distorted.
        val k = maxOf(1f, (if (large) 1920f else 704f) / w)
        t.setDefaultBufferSize((w * k).toInt(), (h * k).toInt())
    }

    private fun publish() {
        val h = if (shown) holder else null
        if (h === sent) return
        sent = h
        player?.attach(h)
    }

    override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) { sizeBuffer(t); holder = TextureHolder(t); publish() }
    override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) { sizeBuffer(t) }
    override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean {
        val old = holder
        holder = null; publish()
        old?.surface?.release()
        return true
    }
    /** A new picture was really drawn: this is what tells the player the video is alive. */
    override fun onSurfaceTextureUpdated(t: SurfaceTexture) { player?.frameShown() }

    /** Hidden windows stop drawing, as a decoder would otherwise wait for them. */
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        shown = isVisible
        publish()
    }

    // ---- state ----

    /** Call from the player's listener. */
    fun show(state: CamPlayer.State, text: String = "") {
        failed = state == CamPlayer.State.FAILED || state == CamPlayer.State.NEED_CODE
        when (state) {
            CamPlayer.State.CONNECTING -> loading(LoadStage.CONNECTING)
            CamPlayer.State.PLAYING -> { cover.visibility = GONE; hideStatus() }
            CamPlayer.State.STOPPED -> hideStatus()
            CamPlayer.State.FINISHED -> note("End Of Recording")
            CamPlayer.State.RETRYING -> status(text, error = true, button = false)
            CamPlayer.State.FAILED, CamPlayer.State.NEED_CODE -> status(text.ifEmpty { "Video Unavailable" }, error = true, button = true)
        }
        layoutControls()
    }

    /** The player really reached this step. At 100 % the picture is on the screen and the indicator goes away. */
    fun loading(stage: LoadStage) {
        if (stage == LoadStage.READY) { hideStatus(); return }
        scrim.visibility = VISIBLE
        scrim.findViewWithTag<View>("ring").visibility = VISIBLE
        errorIcon.visibility = GONE; bigReload.visibility = GONE
        ring.progress = stage.percent
        percent.text = "${stage.percent}%"
        message.text = stage.label
        message.visibility = if (height in 1 until dp(84)) GONE else VISIBLE
        scrim.contentDescription = "${stage.label}, ${stage.percent} percent"
    }

    /** A plain text over the video, without a loading ring or an error sign. */
    fun note(text: String) { status(text, error = false, button = false) }

    private fun status(text: String, error: Boolean, button: Boolean) {
        scrim.visibility = VISIBLE
        scrim.findViewWithTag<View>("ring").visibility = GONE
        val room = height == 0 || height > dp(120)
        errorIcon.visibility = if (error && room) VISIBLE else GONE
        // In small windows the reload icon in the corner does the same.
        bigReload.visibility = if (button && height > dp(160) && player != null) VISIBLE else GONE
        message.visibility = VISIBLE
        message.text = text
        scrim.contentDescription = text
    }

    fun hideStatus() { scrim.visibility = GONE }

    /** The last picture stays visible while more video is on its way. */
    fun buffering(on: Boolean) { waitChip.visibility = if (on && scrim.visibility != VISIBLE) VISIBLE else GONE }

    // ---- zoom ----

    fun resetZoom() { zoom.reset(); applyZoom() }
    private fun zoomStep(f: Float) { zoom.zoomBy(f); applyZoom() }

    private fun applyZoom() {
        texture.setTransform(Matrix().apply { setScale(zoom.scale, zoom.scale); postTranslate(zoom.tx, zoom.ty) })
        texture.invalidate()
        layoutControls()
    }

    /** Which buttons are on the video now: none until it is tapped; + and − only where there is room. */
    private fun layoutControls() {
        val on = (controlsShown || alwaysShown) && gestures
        val zoomed = zoom.zoomed
        val plusMinus = on && player != null && width >= dp(220) && height - bottomInset >= dp(if (zoomed) 192 else 148)
        zoomBox.getChildAt(0).visibility = if (plusMinus) VISIBLE else GONE
        zoomBox.getChildAt(1).visibility = if (plusMinus) VISIBLE else GONE
        zoomResetBtn.visibility = if (on && player != null && zoomed) VISIBLE else GONE
        // A narrow window has room for two buttons. Its reload is then in the camera's menu.
        val narrow = topBox.childCount > 2 && width in 1 until dp(148)
        reloadBtn.visibility = if (player != null && ((on && !narrow) || (failed && bigReload.visibility != VISIBLE))) VISIBLE else GONE
        for (i in 1 until topBox.childCount) topBox.getChildAt(i).visibility = if (on) VISIBLE else GONE
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        zoom.resize(w.toFloat(), h.toFloat())
        post { applyZoom() }
    }

    private val pinch = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        private var fx = 0f
        private var fy = 0f
        override fun onScaleBegin(d: ScaleGestureDetector): Boolean { fx = d.focusX; fy = d.focusY; return true }
        override fun onScale(d: ScaleGestureDetector): Boolean {
            zoom.pan(d.focusX - fx, d.focusY - fy)
            fx = d.focusX; fy = d.focusY
            zoom.zoomBy(d.scaleFactor, fx, fy)
            applyZoom()
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    private val taps = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { performClick(); return true }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            onDoubleTap?.invoke()
            return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (e2.pointerCount > 1 || pinch.isInProgress || !zoom.zoomed) return false
            zoom.pan(-dx, -dy); applyZoom()
            return true
        }
        override fun onLongPress(e: MotionEvent) { if (!pinch.isInProgress && !zoom.zoomed) onHold?.invoke() }
    })

    override fun performClick(): Boolean {
        super.performClick()
        if (gestures) setControls(!controlsShown)
        onTap?.invoke()
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        // Two fingers, or a zoomed picture: the touch is for the video, not for scrolling the screen.
        if (gestures && (e.pointerCount > 1 || zoom.zoomed)) parent?.requestDisallowInterceptTouchEvent(true)
        if (gestures) pinch.onTouchEvent(e)
        taps.onTouchEvent(e)
        return true
    }
}
