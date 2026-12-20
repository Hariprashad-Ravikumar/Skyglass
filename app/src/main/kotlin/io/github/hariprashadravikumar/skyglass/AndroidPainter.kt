package io.github.hariprashadravikumar.skyglass

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import io.github.hariprashadravikumar.skyglass.core.render.Painter

/** Draws the sky with Canvas. One instance per view, reused across frames. */
class AndroidPainter(override val density: Float) : Painter {
    var canvas: Canvas? = null
    override var width: Int = 0
        private set
    override var height: Int = 0
        private set

    fun begin(c: Canvas, w: Int, h: Int) {
        canvas = c; width = w; height = h
        frame++
        // Safety net for slots the renderer never released: drop pictures not drawn for a while.
        if (frame % 60L == 0L && slots.isNotEmpty()) {
            val it = slots.values.iterator()
            while (it.hasNext()) if (frame - it.next().lastDrawn > SLOT_IDLE_FRAMES) it.remove()
        }
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val pointPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val vertexPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        setShadowLayer(3f, 0f, 0f, Color.argb(200, 0, 0, 0))
    }
    private val boldText = Paint(textPaint).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val path = Path()
    private val rect = RectF()
    private var colorBuf = IntArray(0)

    private val glowBitmap: Bitmap = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).also { bmp ->
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = RadialGradient(64f, 64f, 64f, intArrayOf(Color.WHITE, Color.argb(64, 255, 255, 255), Color.TRANSPARENT),
            floatArrayOf(0f, 0.35f, 1f), Shader.TileMode.CLAMP)
        c.drawCircle(64f, 64f, 64f, p)
    }
    private val filters = HashMap<Int, PorterDuffColorFilter>()

    override fun clear(color: Int) {
        canvas?.drawColor(color or (0xff shl 24))
    }

    override fun triangles(xy: FloatArray, colors: IntArray, vertexCount: Int) {
        val c = canvas ?: return
        // Some Android versions check the colour array against the float count, so pad it.
        if (colorBuf.size < vertexCount * 2) colorBuf = IntArray(vertexCount * 2)
        System.arraycopy(colors, 0, colorBuf, 0, vertexCount)
        c.drawVertices(Canvas.VertexMode.TRIANGLES, vertexCount * 2, xy, 0, null, 0, colorBuf, 0, null, 0, 0, vertexPaint)
    }

    override fun lines(xy: FloatArray, floatCount: Int, color: Int, width: Float) {
        if (floatCount < 4) return
        stroke.color = color; stroke.strokeWidth = width
        canvas?.drawLines(xy, 0, floatCount - floatCount % 4, stroke)
    }

    override fun points(xy: FloatArray, pointCount: Int, diameter: Float, color: Int) {
        if (pointCount == 0) return
        pointPaint.color = color; pointPaint.strokeWidth = diameter
        canvas?.drawPoints(xy, 0, pointCount * 2, pointPaint)
    }

    override fun glow(x: Float, y: Float, radius: Float, color: Int) {
        val c = canvas ?: return
        if (radius < 0.5f) return
        if (filters.size > 512) filters.clear()
        glowPaint.colorFilter = filters.getOrPut(color) { PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN) }
        rect.set(x - radius, y - radius, x + radius, y + radius)
        c.drawBitmap(glowBitmap, null, rect, glowPaint)
    }

    override fun circle(x: Float, y: Float, radius: Float, color: Int, fill: Boolean, strokeWidth: Float) {
        val p = if (fill) this.fill else stroke
        p.color = color
        if (!fill) p.strokeWidth = strokeWidth
        canvas?.drawCircle(x, y, radius, p)
    }

    override fun ellipse(x: Float, y: Float, rx: Float, ry: Float, rotationDeg: Float, color: Int, fill: Boolean, strokeWidth: Float) {
        val c = canvas ?: return
        val p = if (fill) this.fill else stroke
        p.color = color
        if (!fill) p.strokeWidth = strokeWidth
        c.save()
        c.rotate(rotationDeg, x, y)
        rect.set(x - rx, y - ry, x + rx, y + ry)
        c.drawOval(rect, p)
        c.restore()
    }

    override fun polygon(xy: FloatArray, pointCount: Int, color: Int) {
        if (pointCount < 3) return
        path.rewind()
        path.moveTo(xy[0], xy[1])
        for (k in 1 until pointCount) path.lineTo(xy[k * 2], xy[k * 2 + 1])
        path.close()
        fill.color = color
        canvas?.drawPath(path, fill)
    }

    override fun text(text: String, x: Float, y: Float, size: Float, color: Int, align: Int, bold: Boolean) {
        val p = if (bold) boldText else textPaint
        p.textSize = size
        p.color = color
        p.textAlign = when (align) { 0 -> Paint.Align.CENTER; 1 -> Paint.Align.RIGHT; else -> Paint.Align.LEFT }
        canvas?.drawText(text, x, y, p)
    }

    // One bitmap per body. The GPU uploads bitmaps after the frame is recorded, so two bodies
    // must never share one, and pixels are copied only when their version changes.
    // Bitmaps are only dropped from the map, never recycled: the frame being drawn may still use them.
    private class Slot(var bitmap: Bitmap, var version: Int, var lastDrawn: Long)
    private val slots = HashMap<Int, Slot>()
    private var frame = 0L
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    override fun image(pixels: IntArray, size: Int, x: Float, y: Float, drawSize: Float, rotationDeg: Float, slot: Int, version: Int) {
        val c = canvas ?: return
        var s = slots[slot]
        if (s == null || s.bitmap.width != size) {
            s = Slot(Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888), version - 1, frame)
            slots[slot] = s
        }
        s.lastDrawn = frame
        if (s.version != version) {
            s.bitmap.setPixels(pixels, 0, size, 0, 0, size, size)
            s.version = version
        }
        val half = drawSize / 2
        rect.set(x - half, y - half, x + half, y + half)
        c.save()
        c.rotate(rotationDeg, x, y)
        c.drawBitmap(s.bitmap, null, rect, imagePaint)
        c.restore()
    }

    override fun release(slot: Int) {
        slots.remove(slot)
    }

    override fun textWidth(text: String, size: Float, bold: Boolean): Float {
        val p = if (bold) boldText else textPaint
        p.textSize = size
        return p.measureText(text)
    }

    private companion object {
        const val SLOT_IDLE_FRAMES = 300L
    }
}
