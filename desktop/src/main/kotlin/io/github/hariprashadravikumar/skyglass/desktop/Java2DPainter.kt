package io.github.hariprashadravikumar.skyglass.desktop

import io.github.hariprashadravikumar.skyglass.core.render.Painter
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.MultipleGradientPaint
import java.awt.RadialGradientPaint
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.geom.Ellipse2D
import java.awt.geom.GeneralPath
import java.awt.geom.Line2D
import java.awt.image.BufferedImage

/** Draws the sky into a BufferedImage so the engine can be checked without a phone. */
class Java2DPainter(override val width: Int, override val height: Int, override val density: Float = 1f) : Painter {
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    private val g: Graphics2D = image.createGraphics().apply {
        setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
    }

    private fun c(argb: Int) = Color(argb, true)

    override fun clear(color: Int) {
        g.color = c(color or (0xff shl 24)); g.fillRect(0, 0, width, height)
    }

    override fun triangles(xy: FloatArray, colors: IntArray, vertexCount: Int) {
        // Software Gouraud shading straight into the pixel buffer, matching Canvas.drawVertices.
        val px = (image.raster.dataBuffer as java.awt.image.DataBufferInt).data
        var i = 0
        while (i + 2 < vertexCount) {
            fillTriangle(px, xy[i * 2], xy[i * 2 + 1], colors[i], xy[i * 2 + 2], xy[i * 2 + 3], colors[i + 1],
                xy[i * 2 + 4], xy[i * 2 + 5], colors[i + 2])
            i += 3
        }
    }

    private fun fillTriangle(px: IntArray, x0: Float, y0: Float, c0: Int, x1: Float, y1: Float, c1: Int, x2: Float, y2: Float, c2: Int) {
        val minX = maxOf(0, kotlin.math.floor(minOf(x0, x1, x2)).toInt())
        val maxX = minOf(width - 1, kotlin.math.ceil(maxOf(x0, x1, x2)).toInt())
        val minY = maxOf(0, kotlin.math.floor(minOf(y0, y1, y2)).toInt())
        val maxY = minOf(height - 1, kotlin.math.ceil(maxOf(y0, y1, y2)).toInt())
        if (minX > maxX || minY > maxY) return
        val area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
        if (kotlin.math.abs(area) < 1e-6f) return
        val inv = 1f / area
        fun ch(c: Int, s: Int) = ((c ushr s) and 255).toFloat()
        for (y in minY..maxY) {
            val fy = y + 0.5f
            for (x in minX..maxX) {
                val fx = x + 0.5f
                val w0 = ((x1 - fx) * (y2 - fy) - (x2 - fx) * (y1 - fy)) * inv
                val w1 = ((x2 - fx) * (y0 - fy) - (x0 - fx) * (y2 - fy)) * inv
                val w2 = 1f - w0 - w1
                if (w0 < -1e-4f || w1 < -1e-4f || w2 < -1e-4f) continue
                val a = (ch(c0, 24) * w0 + ch(c1, 24) * w1 + ch(c2, 24) * w2) / 255f
                if (a <= 0f) continue
                val r = ch(c0, 16) * w0 + ch(c1, 16) * w1 + ch(c2, 16) * w2
                val g = ch(c0, 8) * w0 + ch(c1, 8) * w1 + ch(c2, 8) * w2
                val b = ch(c0, 0) * w0 + ch(c1, 0) * w1 + ch(c2, 0) * w2
                val idx = y * width + x
                val d = px[idx]
                val nr = (r * a + ch(d, 16) * (1 - a)).toInt().coerceIn(0, 255)
                val ng = (g * a + ch(d, 8) * (1 - a)).toInt().coerceIn(0, 255)
                val nb = (b * a + ch(d, 0) * (1 - a)).toInt().coerceIn(0, 255)
                px[idx] = (0xff shl 24) or (nr shl 16) or (ng shl 8) or nb
            }
        }
    }

    override fun lines(xy: FloatArray, floatCount: Int, color: Int, width: Float) {
        g.color = c(color); g.stroke = BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND)
        var i = 0
        val line = Line2D.Float()
        while (i + 3 < floatCount) {
            line.setLine(xy[i], xy[i + 1], xy[i + 2], xy[i + 3]); g.draw(line); i += 4
        }
    }

    override fun points(xy: FloatArray, pointCount: Int, diameter: Float, color: Int) {
        g.color = c(color)
        val e = Ellipse2D.Float()
        for (k in 0 until pointCount) {
            e.setFrame(xy[k * 2] - diameter / 2, xy[k * 2 + 1] - diameter / 2, diameter, diameter); g.fill(e)
        }
    }

    override fun glow(x: Float, y: Float, radius: Float, color: Int) {
        if (radius < 0.5f) return
        val col = c(color)
        val transparent = Color(col.red, col.green, col.blue, 0)
        val mid = Color(col.red, col.green, col.blue, col.alpha / 4)
        g.paint = RadialGradientPaint(x, y, radius, floatArrayOf(0f, 0.35f, 1f), arrayOf(col, mid, transparent),
            MultipleGradientPaint.CycleMethod.NO_CYCLE)
        g.fill(Ellipse2D.Float(x - radius, y - radius, radius * 2, radius * 2))
    }

    override fun circle(x: Float, y: Float, radius: Float, color: Int, fill: Boolean, strokeWidth: Float) {
        g.color = c(color)
        val e = Ellipse2D.Float(x - radius, y - radius, radius * 2, radius * 2)
        if (fill) g.fill(e) else { g.stroke = BasicStroke(strokeWidth); g.draw(e) }
    }

    override fun ellipse(x: Float, y: Float, rx: Float, ry: Float, rotationDeg: Float, color: Int, fill: Boolean, strokeWidth: Float) {
        val old = g.transform
        g.transform(AffineTransform.getRotateInstance(Math.toRadians(rotationDeg.toDouble()), x.toDouble(), y.toDouble()))
        g.color = c(color)
        val e = Ellipse2D.Float(x - rx, y - ry, rx * 2, ry * 2)
        if (fill) g.fill(e) else { g.stroke = BasicStroke(strokeWidth); g.draw(e) }
        g.transform = old
    }

    override fun polygon(xy: FloatArray, pointCount: Int, color: Int) {
        val path = GeneralPath()
        for (k in 0 until pointCount) if (k == 0) path.moveTo(xy[0], xy[1]) else path.lineTo(xy[k * 2], xy[k * 2 + 1])
        path.closePath()
        g.color = c(color); g.fill(path)
    }

    private fun font(size: Float, bold: Boolean) = Font(Font.SANS_SERIF, if (bold) Font.BOLD else Font.PLAIN, 1).deriveFont(size)

    override fun text(text: String, x: Float, y: Float, size: Float, color: Int, align: Int, bold: Boolean) {
        g.font = font(size, bold)
        val w = g.fontMetrics.stringWidth(text)
        val left = when (align) { 0 -> x - w / 2f; 1 -> x - w; else -> x }
        g.color = Color(0, 0, 0, 140)
        g.drawString(text, left + 1, y + 1)
        g.color = c(color)
        g.drawString(text, left, y)
    }

    override fun image(pixels: IntArray, size: Int, x: Float, y: Float, drawSize: Float, rotationDeg: Float, slot: Int, version: Int) {
        val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        img.setRGB(0, 0, size, size, pixels, 0, size)
        val old = g.transform
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.rotate(Math.toRadians(rotationDeg.toDouble()), x.toDouble(), y.toDouble())
        g.drawImage(img, java.awt.geom.AffineTransform().apply {
            translate((x - drawSize / 2).toDouble(), (y - drawSize / 2).toDouble())
            scale(drawSize.toDouble() / size, drawSize.toDouble() / size)
        }, null)
        g.transform = old
    }

    override fun textWidth(text: String, size: Float, bold: Boolean): Float {
        g.font = font(size, bold)
        return g.fontMetrics.stringWidth(text).toFloat()
    }
}
