package io.github.hariprashadravikumar.skyglass

import io.github.hariprashadravikumar.skyglass.core.astro.Refraction
import io.github.hariprashadravikumar.skyglass.core.astro.SkySnapshot
import io.github.hariprashadravikumar.skyglass.core.render.Painter
import io.github.hariprashadravikumar.skyglass.core.render.SkyObjectRef
import io.github.hariprashadravikumar.skyglass.core.view.Projection
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * App-side drawing on top of the rendered sky: the selected constellation's figure,
 * the long-press marker, the equipment field-of-view circle and, when the horizon is out of
 * sight, arrows at the screen edge toward the horizon and north. Runs on the main thread
 * right after the renderer, with the projection it just used.
 */
object SkyOverlays {
    private const val FIGURE_COLOR = 0xE6FFC857.toInt()
    private const val CIRCLE_COLOR = 0xD9FFC857.toInt()
    private const val MARKER_COLOR = 0xFFFFE2A0.toInt()
    private const val HINT_COLOR = 0xE6FFC857.toInt()
    private const val NORTH_COLOR = 0xE6FF8A80.toInt()
    private const val HINT_BACK = 0xB30E1426.toInt()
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
        drawHorizonHints(p, proj, d)
    }

    /**
     * When no part of the horizon is on screen, as when looking high up or zoomed in, draws a
     * small arrow at the edge toward the nearest horizon and another toward north, so the
     * user keeps their bearings.
     */
    private fun drawHorizonHints(p: Painter, proj: Projection, d: Float) {
        // The area not covered by the top and bottom bars.
        val left = 22f * d; val right = p.width - 22f * d
        val top = 126f * d; val bottom = p.height - 160f * d
        if (right - left < 80f * d || bottom - top < 80f * d) return
        val f = proj.forward
        // Nearest horizon point: straight below (or above) the view centre. Looking near the
        // zenith or nadir every direction is as near, so use the screen's down (or up) direction.
        var hx = f.x; var hy = f.y
        if (hx * hx + hy * hy < 1e-6) {
            val s = if (f.z > 0) -1.0 else 1.0
            hx = proj.up.x * s; hy = proj.up.y * s
        }
        // Is any of the horizon in that area? Try the nearest point first (it is the one in view
        // when zoomed in), then points all round.
        val hl = sqrt(hx * hx + hy * hy)
        if (inArea(proj, hx / hl, hy / hl, left, right, top, bottom)) return
        for (k in 0 until 120) {
            val a = Math.toRadians(k * 3.0)
            if (inArea(proj, cos(a), -sin(a), left, right, top, bottom)) return
        }
        val horizon = screenDirection(proj, hx, hy, 0.0)
        val north = screenDirection(proj, 1.0, 0.0, 0.0)
        val cx = p.width / 2f; val cy = p.height / 2f
        if (horizon != null && north != null && horizon.first * north.first + horizon.second * north.second > 0.94f) {
            // Both point the same way: one arrow is enough.
            drawEdgeArrow(p, cx, cy, horizon, left, right, top, bottom, "Horizon, N", NORTH_COLOR, d)
            return
        }
        horizon?.let { drawEdgeArrow(p, cx, cy, it, left, right, top, bottom, "Horizon", HINT_COLOR, d) }
        north?.let { drawEdgeArrow(p, cx, cy, it, left, right, top, bottom, "N", NORTH_COLOR, d) }
    }

    private fun inArea(proj: Projection, x: Double, y: Double, left: Float, right: Float, top: Float, bottom: Float): Boolean {
        if (!proj.projectHor(x, y, 0.0) || proj.depth <= proj.cosLimit) return false
        return proj.sx >= left && proj.sx <= right && proj.sy >= top && proj.sy <= bottom
    }

    /**
     * Unit screen direction (x right, y down) from the view centre toward a horizontal
     * direction. The stereographic projection is radial, so this holds even for points behind
     * the viewer. Null when the point is straight ahead or behind.
     */
    private fun screenDirection(proj: Projection, x: Double, y: Double, z: Double): Pair<Float, Float>? {
        val lx = proj.r0 * x + proj.r1 * y + proj.r2 * z
        val ly = proj.u0 * x + proj.u1 * y + proj.u2 * z
        val len = sqrt(lx * lx + ly * ly)
        if (len < 1e-6) return null
        return (lx / len).toFloat() to (-ly / len).toFloat()
    }

    private fun drawEdgeArrow(
        p: Painter, cx: Float, cy: Float, dir: Pair<Float, Float>,
        left: Float, right: Float, top: Float, bottom: Float, label: String, color: Int, d: Float,
    ) {
        val (ux, uy) = dir
        // Walk from the centre along the direction to the edge of the free area.
        var t = Float.MAX_VALUE
        if (ux > 1e-4f) t = min(t, (right - cx) / ux) else if (ux < -1e-4f) t = min(t, (left - cx) / ux)
        if (uy > 1e-4f) t = min(t, (bottom - cy) / uy) else if (uy < -1e-4f) t = min(t, (top - cy) / uy)
        if (t == Float.MAX_VALUE || t <= 0f) return
        val x = cx + ux * t; val y = cy + uy * t
        val r = 13f * d
        p.circle(x, y, r, HINT_BACK, fill = true)
        p.circle(x, y, r, color, fill = false, strokeWidth = 1.2f * d)
        // A small triangle pointing along the direction.
        val px = -uy; val py = ux
        val tip = 7f * d; val back = 4f * d; val half = 5f * d
        val tri = floatArrayOf(
            x + ux * tip, y + uy * tip,
            x - ux * back + px * half, y - uy * back + py * half,
            x - ux * back - px * half, y - uy * back - py * half,
        )
        p.polygon(tri, 3, color)
        // Label on the inner side of the arrow, so it stays on screen.
        val size = 11f * d
        val tw = p.textWidth(label, size, bold = true)
        val off = r + 6f * d + kotlin.math.abs(ux) * tw / 2f + kotlin.math.abs(uy) * 7f * d
        p.text(label, x - ux * off, y - uy * off + 4f * d, size, color, align = 0, bold = true)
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
