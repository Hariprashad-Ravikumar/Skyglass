package io.github.hariprashadravikumar.skyglass

import io.github.hariprashadravikumar.skyglass.core.astro.Refraction
import io.github.hariprashadravikumar.skyglass.core.astro.SkySnapshot
import io.github.hariprashadravikumar.skyglass.core.render.Painter
import io.github.hariprashadravikumar.skyglass.core.render.SkyObjectRef
import io.github.hariprashadravikumar.skyglass.core.view.Projection
import kotlin.math.max
import kotlin.math.sqrt

/**
 * App-side drawing on top of the rendered sky: the selected constellation's figure,
 * the long-press marker and the equipment field-of-view circle. Runs on the main thread
 * right after the renderer, with the projection it just used.
 */
object SkyOverlays {
    private const val FIGURE_COLOR = 0xE6FFC857.toInt()
    private const val CIRCLE_COLOR = 0xD9FFC857.toInt()
    private const val MARKER_COLOR = 0xFFFFE2A0.toInt()
    private var buf = FloatArray(512)

    fun draw(p: Painter, c: SkyController, proj: Projection, snap: SkySnapshot) {
        val d = p.density
        (c.selection as? SkyObjectRef.ConstellationRef)?.let { drawFigure(p, proj, snap, it, d) }
        c.pointedAt?.let { pt ->
            val h = pt.hor
            if (proj.projectHor(h.x, h.y, h.z) && proj.depth > proj.cosLimit) {
                val x = proj.sx.toFloat(); val y = proj.sy.toFloat()
                val r = 7f * d; val g = 4f * d
                val l = floatArrayOf(
                    x - r - g, y, x - r + g, y, x + r - g, y, x + r + g, y,
                    x, y - r - g, x, y - r + g, x, y + r - g, x, y + r + g,
                )
                p.lines(l, l.size, MARKER_COLOR, 1.6f * d)
                p.circle(x, y, r, MARKER_COLOR, fill = false, strokeWidth = 1.2f * d)
            }
        }
        val fov = c.fovCircleDeg
        if (fov != null && fov > 0) {
            val cx = p.width / 2f; val cy = p.height / 2f
            val r = max((fov / 2.0 * proj.pixelsPerDegree).toFloat(), 2f * d)
            p.circle(cx, cy, r, CIRCLE_COLOR, fill = false, strokeWidth = 1.4f * d)
            val label = c.fovCircleLabel
            val labelY = cy - r - 7f * d
            if (labelY > 12f * d) p.text(label, cx, labelY, 11f * d, CIRCLE_COLOR, align = 0)
            else p.text(label, cx, cy + r + 16f * d, 11f * d, CIRCLE_COLOR, align = 0)
        }
    }

    /** Redraws the selected constellation's stick figure brighter, so it stands out. */
    private fun drawFigure(p: Painter, proj: Projection, snap: SkySnapshot, ref: SkyObjectRef.ConstellationRef, d: Float) {
        val m = snap.eqjToHor.m
        val ab = snap.aberration
        var n = 0
        for (line in ref.constellation.lines) {
            val pts = line.points
            var havePrev = false
            var px = 0f; var py = 0f; var pDepth = 0.0
            for (i in 0 until line.count) {
                // Same steps as the renderer's own lines: aberration, rotate to horizontal, refract.
                var x = pts[i * 3] + ab.x; var y = pts[i * 3 + 1] + ab.y; var z = pts[i * 3 + 2] + ab.z
                val inv = 1.0 / sqrt(x * x + y * y + z * z); x *= inv; y *= inv; z *= inv
                Refraction.apply(m[0] * x + m[1] * y + m[2] * z, m[3] * x + m[4] * y + m[5] * z, m[6] * x + m[7] * y + m[8] * z)
                val ok = proj.projectHor(Refraction.x, Refraction.y, Refraction.z) && proj.depth > -0.9
                val sx = proj.sx.toFloat(); val sy = proj.sy.toFloat(); val dep = proj.depth
                if (ok && havePrev && (dep > proj.cosLimit || pDepth > proj.cosLimit)) {
                    if (n + 4 > buf.size) buf = buf.copyOf(buf.size * 2)
                    buf[n++] = px; buf[n++] = py; buf[n++] = sx; buf[n++] = sy
                }
                havePrev = ok; px = sx; py = sy; pDepth = dep
            }
        }
        if (n >= 4) p.lines(buf, n, FIGURE_COLOR, 2.2f * d)
    }
}
