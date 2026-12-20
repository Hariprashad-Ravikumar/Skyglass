package io.github.hariprashadravikumar.skyglass

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.OverScroller
import io.github.hariprashadravikumar.skyglass.core.view.Camera
import kotlin.math.max

/**
 * The sky itself. Draws with [SkyRenderer][io.github.hariprashadravikumar.skyglass.core.render.SkyRenderer]
 * and turns touches into pans, zooms and taps.
 */
@SuppressLint("ViewConstructor")
class SkyView(context: Context, private val controller: SkyController) : View(context) {
    private val painter = AndroidPainter(resources.displayMetrics.density)
    private val sensor = OrientationSensor(context) { display?.rotation ?: 0 }
    private val scroller = OverScroller(context)
    private var lastTick = 0L

    val sensorAvailable get() = sensor.available

    /**
     * Draws the current view into a new bitmap of this view's size, with the same overlays.
     * Must run on the main thread: the renderer is not thread-safe.
     */
    fun renderToBitmap(): android.graphics.Bitmap? {
        val renderer = controller.renderer ?: return null
        if (width <= 0 || height <= 0) return null
        val bmp = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val p = AndroidPainter(resources.displayMetrics.density)
        val snap = controller.snapshot()
        p.begin(canvas, width, height)
        renderer.render(p, snap, controller.camera, controller.settings, controller.selection)
        renderer.lastProjection?.let { SkyOverlays.draw(p, controller, it, snap) }
        invalidate()
        return bmp
    }

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val cam = controller.camera
            cam.fovDeg = (cam.fovDeg / detector.scaleFactor).coerceIn(Camera.MIN_FOV, Camera.MAX_FOV)
            controller.cancelAnimation()
            invalidate()
            return true
        }
        override fun onScaleEnd(detector: ScaleGestureDetector) = controller.saveCamera()
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true)
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (scaleDetector.isInProgress) return true
            pan(-dx, -dy)
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (controller.sensorMode) return false
            scroller.fling(0, 0, vx.toInt(), vy.toInt(), Int.MIN_VALUE, Int.MAX_VALUE, Int.MIN_VALUE, Int.MAX_VALUE)
            lastFlingX = 0; lastFlingY = 0
            postInvalidateOnAnimation()
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            val r = controller.renderer ?: return false
            val hit = r.pick(e.x, e.y, 26f * resources.displayMetrics.density)
            controller.selection = hit
            invalidate()
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (scaleDetector.isInProgress) return
            val proj = controller.renderer?.lastProjection ?: return
            val h = proj.unproject(e.x.toDouble(), e.y.toDouble())
            controller.pointedAt = controller.describePoint(h)
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            invalidate()
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val proj = controller.renderer?.lastProjection ?: return false
            val target = proj.unproject(e.x.toDouble(), e.y.toDouble())
            val cam = controller.camera
            if (!controller.sensorMode) {
                controller.stopFollowing()
                controller.aim(target)
            }
            cam.fovDeg = max(Camera.MIN_FOV, cam.fovDeg / 2)
            controller.saveCamera()
            invalidate()
            return true
        }
    })

    private var lastFlingX = 0
    private var lastFlingY = 0

    init {
        isFocusable = true
        contentDescription = "Sky view"
        sensor.onUpdate = { if (controller.sensorMode) postInvalidateOnAnimation() }
    }

    /**
     * Pans by a screen distance in pixels, keeping the horizon level, or the celestial pole on
     * top in the equatorial view. Dragging ends following.
     */
    private fun pan(dx: Float, dy: Float) {
        if (controller.sensorMode) controller.sensorMode = false
        controller.cancelAnimation()
        controller.stopFollowing()
        val proj = controller.renderer?.lastProjection ?: return
        val degPerPx = 1.0 / proj.pixelsPerDegree
        controller.panView(dx * degPerPx, dy * degPerPx)
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP) controller.saveCamera()
        return true
    }

    fun setSensorActive(active: Boolean) {
        if (active && sensor.available) {
            val loc = controller.location
            sensor.setLocation(loc.latitude, loc.longitude, loc.elevationMeters, System.currentTimeMillis())
            sensor.start()
        } else sensor.stop()
        invalidate()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        // Never leave the rotation sensor running while the app is in the background.
        if (visibility == VISIBLE) { if (controller.sensorMode) setSensorActive(true) } else sensor.stop()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        sensor.stop()
    }

    override fun onDraw(canvas: Canvas) {
        val renderer = controller.renderer
        if (renderer == null) {
            canvas.drawColor(0xFF02030A.toInt())
            return
        }
        var needsFrame = false
        if (controller.sensorMode) {
            val f = sensor.forward; val u = sensor.up
            if (f != null && u != null) controller.camera.set(f, u)
            needsFrame = true
        } else if (controller.stepAnimation()) {
            needsFrame = true
        } else if (!scroller.isFinished && scroller.computeScrollOffset()) {
            val x = scroller.currX; val y = scroller.currY
            pan((x - lastFlingX).toFloat(), (y - lastFlingY).toFloat())
            lastFlingX = x; lastFlingY = y
            needsFrame = true
        } else {
            // Keep a followed object centred while time runs.
            controller.followStep()
        }
        val snap = controller.snapshot()
        painter.begin(canvas, width, height)
        renderer.render(painter, snap, controller.camera, controller.settings, controller.selection)
        renderer.lastProjection?.let { SkyOverlays.draw(painter, controller, it, snap) }
        // Readouts in the UI only need a few updates a second.
        val now = System.currentTimeMillis()
        if (now - lastTick > 250) { lastTick = now; controller.frameTick++ }
        if (controller.clock.isFast) needsFrame = true
        if (needsFrame) postInvalidateOnAnimation()
        else {
            // Live sky drifts slowly; redraw about once a second.
            // Following redraws more often so a zoomed-in object doesn't jump.
            removeCallbacks(liveTick)
            postDelayed(liveTick, if (controller.followTarget != null) 250L else 1000L)
        }
    }

    private val liveTick = Runnable { invalidate() }
}
