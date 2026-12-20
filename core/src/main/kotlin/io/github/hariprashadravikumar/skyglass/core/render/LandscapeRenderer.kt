package io.github.hariprashadravikumar.skyglass.core.render

import io.github.hariprashadravikumar.skyglass.core.view.Projection
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/** What the landscape needs to know about the sky for one frame. Filled by [SkyRenderer] and reused. */
internal class GroundLight {
    /** Altitude that sets the daylight, degrees: the Sun's, lowered during a solar eclipse. */
    var daylightAlt = 0.0
    /** True altitude and azimuth of the Sun, degrees. */
    var sunAlt = 0.0
    var sunAz = 0.0
    var moonAlt = -90.0
    var moonAz = 0.0
    /** Lit fraction of the Moon times what an eclipse leaves of its light, 0..1. */
    var moonBrightness = 0.0
    var atmosphere = true
    /** Sky colour just above the horizon every [HAZE_STEP] degrees of azimuth. */
    val haze = IntArray(HAZE_COLS)

    companion object {
        const val HAZE_COLS = 36
        const val HAZE_STEP = 360.0 / HAZE_COLS
    }
}

/**
 * Draws the landscape chosen in the settings. Each scene is a few bands seen from the front:
 * a silhouette by azimuth filled down to the ground, far bands first. Columns are laid only
 * over the azimuths that can be on screen, at a spacing tied to the zoom and snapped to a
 * fixed grid, so the outline stays crisp and steady when the view pans or zooms.
 * Holds reusable buffers: one instance per renderer, one thread.
 */
internal class LandscapeRenderer {
    private lateinit var proj: Projection
    private lateinit var light: GroundLight
    private var density = 1f
    private var viewAz = 0.0

    // Lighting for this frame.
    private var tTwi = 0f
    private var tDay = 0f
    private var night = 0f
    private var moonK = 0f
    private var sunDirect = 0f
    private var alpenglow = 0f
    private var shadeAz = 0.0
    private var shadeK = 0f
    private var hazeK = 1f

    // Columns of the band being drawn.
    private var colAz = DoubleArray(1024)
    private var colCos = DoubleArray(1024)
    private var colSin = DoubleArray(1024)
    private var colTop = DoubleArray(1024)
    private var colHaze = IntArray(1024)
    private var colPiece = IntArray(1024)
    private var nCols = 0
    private var colStep = 1.5

    // Grid of projected vertices, rows x columns.
    private var gx = FloatArray(8192)
    private var gy = FloatArray(8192)
    private var gd = FloatArray(8192)
    private var gc = IntArray(8192)
    private var gok = BooleanArray(8192)
    private var rows = 0

    // Triangle batch.
    private var tXY = FloatArray(16384)
    private var tC = IntArray(8192)
    private var tN = 0

    // Dots (sea glints, warning lights) in a few brightness buckets.
    private val dotXY = Array(DOT_BUCKETS) { FloatArray(256) }
    private val dotN = IntArray(DOT_BUCKETS)

    // Pieces of a city skyline on screen: index and the multiple of 360 added to its azimuths.
    private var visPiece = IntArray(256)
    private var visOff = DoubleArray(256)
    private var nVis = 0

    private var lineXY = FloatArray(2048)

    fun draw(p: Painter, proj: Projection, kind: Landscape, light: GroundLight, density: Float) {
        this.proj = proj
        this.light = light
        this.density = density
        val f = proj.forward
        viewAz = Math.toDegrees(atan2(-f.y, f.x))
        setupLighting()
        when (kind) {
            Landscape.FOREST -> forest(p)
            Landscape.MOUNTAINS -> mountains(p)
            Landscape.OCEAN -> ocean(p)
            Landscape.DESERT -> desert(p)
            Landscape.CITY -> city(p)
            Landscape.NONE_TRANSPARENT -> transparent(p)
        }
    }

    // ------------------------------------------------------------------ lighting

    private fun setupLighting() {
        val s = light.daylightAlt
        tTwi = smooth(-15.0, -4.0, s)
        tDay = smooth(-4.0, 9.0, s)
        night = 1f - smooth(-16.0, -6.0, s)
        moonK = if (light.moonAlt > 0.0) {
            (light.moonBrightness * sqrt(sin(Math.toRadians(light.moonAlt)))).toFloat() * night
        } else 0f
        sunDirect = if (light.atmosphere) smooth(-1.5, 6.0, s) else 0f
        // Pink-orange light on high snow and rock just before sunset and after sunrise.
        hazeK = 0.6f + 0.4f * tTwi
        alpenglow = if (light.atmosphere) smooth(-3.5, -0.3, s) * (1f - smooth(4.0, 12.0, s)) else 0f
        if (sunDirect > 0.05f || moonK < 0.05f) {
            shadeAz = light.sunAz; shadeK = sunDirect
        } else {
            shadeAz = light.moonAz; shadeK = moonK
        }
    }

    /** A material seen at night, in twilight, in daylight and under a bright Moon. */
    private fun mat(n: Int, t: Int, d: Int, moon: Int): Int =
        Colors.mix(Colors.mix(Colors.mix(n, t, tTwi), d, tDay), moon, moonK)

    private fun hazeAt(az: Double): Int {
        val x = ((az % 360.0) + 360.0) % 360.0 / GroundLight.HAZE_STEP
        val i = x.toInt() % GroundLight.HAZE_COLS
        val j = (i + 1) % GroundLight.HAZE_COLS
        return Colors.mix(light.haze[i], light.haze[j], (x - floor(x)).toFloat())
    }

    /** Blends a colour toward the sky's horizon colour at column [c]; the haze is thinner by night. */
    private fun hz(color: Int, c: Int, amount: Float): Int =
        if (light.atmosphere) Colors.mix(color, colHaze[c], amount * hazeK) else color

    // Colour stops of the band being drawn: altitudes (descending), colours and haze amounts.
    private var stops = DoubleArray(0)
    private val stopColor = IntArray(8)
    private val stopHaze = FloatArray(8)

    private fun setStops(alts: DoubleArray, vararg pairs: Pair<Int, Float>) {
        stops = alts
        for (k in pairs.indices) { stopColor[k] = pairs[k].first; stopHaze[k] = pairs[k].second }
    }

    /**
     * Colour at [alt] in column [c] from the current stops. Colour depends on altitude alone, and
     * each band has a grid row at every stop, so neighbouring columns of different heights shade alike.
     */
    private fun gradient(c: Int, alt: Double): Int {
        val st = stops
        if (alt >= st[0]) return hz(stopColor[0], c, stopHaze[0])
        for (k in 0 until st.size - 1) {
            if (alt >= st[k + 1]) {
                val t = ((st[k] - alt) / (st[k] - st[k + 1])).toFloat()
                return Colors.mix(hz(stopColor[k], c, stopHaze[k]), hz(stopColor[k + 1], c, stopHaze[k + 1]), t)
            }
        }
        val l = st.size - 1
        return hz(stopColor[l], c, stopHaze[l])
    }

    /** Column [c] of a band: the silhouette [top] in row [row0], then one row per stop below it. */
    private fun bandColumn(c: Int, top: Double, topColor: Int = gradient(c, top), row0: Int = 0) {
        vertex(row0, c, top, topColor)
        for (k in stops.indices) {
            val a = min(stops[k], top - 0.002 * (k + 1))
            vertex(row0 + k + 1, c, a, gradient(c, a))
        }
    }

    /**
     * How much a slope faces the light, -1..1, from the silhouette's [slope] (degrees up per degree
     * of azimuth) at [az]: faces turned toward the viewer catch a light behind the viewer, and the
     * side of a peak turned toward the light's azimuth catches it too.
     */
    private fun facing(az: Double, slope: Double): Float {
        val rel = Math.toRadians(shadeAz - az)
        val front = -cos(rel)
        val side = tanh(-2.5 * slope) * sin(rel)
        return (0.4 * front + 0.6 * side).toFloat()
    }

    private fun slopeAt(c: Int): Double {
        val a = if (c > 0) c - 1 else c
        val b = if (c < nCols - 1) c + 1 else c
        val da = colAz[b] - colAz[a]
        return if (da > 1e-9) (colTop[b] - colTop[a]) / da else 0.0
    }

    // ------------------------------------------------------------------ columns

    /**
     * Half-width in degrees of the azimuths around the view centre where a band between [minAlt]
     * and [maxAlt] can be on screen: 180 for the whole circle, negative when none of it can.
     */
    private fun visibleHalfWidth(minAlt: Double, maxAlt: Double): Double {
        val limit = proj.cosLimit - 0.06
        val fz = proj.forward.z.coerceIn(-1.0, 1.0)
        val cf = sqrt(1 - fz * fz)
        var best = -1.0
        for (k in 0..6) {
            val a = Math.toRadians(minAlt + (maxAlt - minAlt) * k / 6.0)
            val den = cf * cos(a)
            val num = limit - fz * sin(a)
            if (den < 1e-9) {
                if (num < 0) return 180.0
                continue
            }
            val ratio = num / den
            if (ratio <= -1) return 180.0
            if (ratio < 1) best = max(best, Math.toDegrees(acos(ratio)))
        }
        return if (best < 0) -1.0 else min(180.0, best + min(1.0, 0.05 * proj.fovDeg))
    }

    /**
     * Lays columns about [targetPx] density-independent pixels apart over the visible azimuths of a
     * band between [minAlt] and [maxAlt]. Spacing is 1.5 degrees halved as often as needed, and every
     * column sits on a multiple of it, so panning never moves the samples along the outline. Near
     * [refineAz] (within [refineHalf] degrees) columns are four times closer. False when nothing shows.
     */
    private fun columns(minAlt: Double, maxAlt: Double, targetPx: Double, refineAz: Double = 0.0, refineHalf: Double = 0.0): Boolean {
        val half = visibleHalfWidth(minAlt, maxAlt)
        nCols = 0
        if (half < 0) return false
        val raw = targetPx * density / proj.pixelsPerDegree
        var step = 1.5
        while (step * 0.5 >= raw && step > MIN_STEP) step *= 0.5
        val full = half >= 180.0
        var start: Double; var end: Double; var count: Int
        while (true) {
            start = if (full) 0.0 else floor((viewAz - half) / step) * step
            end = if (full) 360.0 else ceil((viewAz + half) / step) * step
            count = ((end - start) / step).roundToInt() + 1
            if (refineHalf > 0) count += 3 * (ceil(2 * refineHalf / step).toInt() + 2)
            if (count <= MAX_COLS || step >= 6.0) break
            step *= 2
        }
        colStep = step
        ensureColumns(count + 8)
        val n = ((end - start) / step).roundToInt()
        for (i in 0..n) {
            val az = start + i * step
            addColumn(az)
            if (i < n && refineHalf > 0 && abs(Terrain.azDiff(az + step * 0.5, refineAz)) < refineHalf + step) {
                for (q in 1..3) addColumn(az + step * q / 4.0)
            }
        }
        return nCols >= 2
    }

    private fun ensureColumns(n: Int) {
        if (colAz.size >= n) return
        val m = max(n, colAz.size * 2)
        colAz = colAz.copyOf(m); colCos = colCos.copyOf(m); colSin = colSin.copyOf(m)
        colTop = colTop.copyOf(m); colHaze = colHaze.copyOf(m); colPiece = colPiece.copyOf(m)
    }

    private fun addColumn(az: Double) {
        if (nCols >= colAz.size) ensureColumns(nCols + 1)
        val c = nCols++
        val a = Math.toRadians(az)
        colAz[c] = az; colCos[c] = cos(a); colSin[c] = sin(a)
        colHaze[c] = hazeAt(az)
        colPiece[c] = -1
    }

    // ------------------------------------------------------------------ grid

    private fun beginGrid(rowCount: Int) {
        rows = rowCount
        val n = rowCount * nCols
        if (gx.size < n) {
            val m = max(n, gx.size * 2)
            gx = FloatArray(m); gy = FloatArray(m); gd = FloatArray(m); gc = IntArray(m); gok = BooleanArray(m)
        }
    }

    private fun vertex(r: Int, c: Int, altDeg: Double, color: Int) {
        val i = r * nCols + c
        val a = Math.toRadians(altDeg)
        val ca = cos(a)
        gok[i] = proj.projectHor(ca * colCos[c], -ca * colSin[c], sin(a))
        gx[i] = proj.sx.toFloat(); gy[i] = proj.sy.toFloat(); gd[i] = proj.depth.toFloat()
        gc[i] = color
    }

    /** Adds the quads between neighbouring rows and columns, skipping those off screen or behind. */
    private fun emitGrid() {
        val far = (proj.cosLimit - 0.15).toFloat()
        val w = proj.width.toFloat(); val h = proj.height.toFloat()
        for (r in 0 until rows - 1) {
            val o0 = r * nCols; val o1 = o0 + nCols
            for (c in 0 until nCols - 1) {
                val a = o0 + c; val b = a + 1; val f = o1 + c; val e = f + 1
                if (!(gok[a] && gok[b] && gok[e] && gok[f])) continue
                if (max(max(gd[a], gd[b]), max(gd[e], gd[f])) < far) continue
                if (min(min(gd[a], gd[b]), min(gd[e], gd[f])) < -0.9f) continue
                // Wholly off one side of the screen.
                if (max(max(gx[a], gx[b]), max(gx[e], gx[f])) < 0f || min(min(gx[a], gx[b]), min(gx[e], gx[f])) > w) continue
                if (max(max(gy[a], gy[b]), max(gy[e], gy[f])) < 0f || min(min(gy[a], gy[b]), min(gy[e], gy[f])) > h) continue
                tri(gx[a], gy[a], gc[a], gx[b], gy[b], gc[b], gx[e], gy[e], gc[e])
                tri(gx[a], gy[a], gc[a], gx[e], gy[e], gc[e], gx[f], gy[f], gc[f])
            }
        }
    }

    private fun tri(x0: Float, y0: Float, c0: Int, x1: Float, y1: Float, c1: Int, x2: Float, y2: Float, c2: Int) {
        if (tN + 3 > tC.size) {
            tC = tC.copyOf(tC.size * 2)
            tXY = tXY.copyOf(tC.size * 2)
        }
        val k = tN
        tXY[k * 2] = x0; tXY[k * 2 + 1] = y0; tC[k] = c0
        tXY[k * 2 + 2] = x1; tXY[k * 2 + 3] = y1; tC[k + 1] = c1
        tXY[k * 2 + 4] = x2; tXY[k * 2 + 5] = y2; tC[k + 2] = c2
        tN += 3
    }

    private fun flush(p: Painter) {
        if (tN > 0) p.triangles(tXY, tC, tN)
        tN = 0
    }

    /**
     * The ground in front of the viewer, from [fromAlt] down to the nadir: a plain gradient, so
     * coarse columns do. [top] is the colour at [fromAlt], [mid] lower down, [low] underfoot.
     */
    private fun foreground(p: Painter, top: Int, mid: Int, low: Int, fromAlt: Double = -3.0) {
        val half = visibleHalfWidth(-89.9, fromAlt)
        if (half < 0) return
        nCols = 0
        val step = 5.0
        val full = half >= 180
        val start = if (full) 0.0 else floor((viewAz - half) / step) * step
        val end = if (full) 360.0 else ceil((viewAz + half) / step) * step
        val n = ((end - start) / step).roundToInt()
        ensureColumns(n + 2)
        for (i in 0..n) addColumn(start + i * step)
        val alts = FG_ALTS
        beginGrid(alts.size)
        for (c in 0 until nCols) {
            for (r in alts.indices) {
                // The stops are laid out for -3 degrees; squeeze them below a lower start.
                val alt = fromAlt + (alts[r] - alts[0]) * (89.9 + fromAlt) / (89.9 + alts[0])
                val t = FG_MIX[r]
                val color = if (t <= 1f) Colors.mix(top, mid, t) else Colors.mix(mid, low, t - 1f)
                vertex(r, c, alt, color)
            }
        }
        emitGrid()
        flush(p)
    }

    // ------------------------------------------------------------------ forest

    private fun forest(p: Painter) {
        val far = mat(rgb(20, 25, 32), rgb(52, 60, 66), rgb(96, 112, 108), rgb(34, 40, 52))
        val mid = mat(rgb(10, 13, 15), rgb(28, 36, 34), rgb(52, 68, 50), rgb(19, 23, 29))
        val near = mat(rgb(4, 5, 6), rgb(15, 20, 16), rgb(30, 42, 28), rgb(8, 10, 13))
        val ground = Colors.mix(mid, near, 0.25f)
        foreground(p, ground, Colors.mix(mid, near, 0.7f), near)

        // A far blue ridge, mostly lost in the haze.
        if (columns(-0.5, 3.5, 6.0)) {
            setStops(FOREST_RIDGE, far to 0.66f, far to 0.8f)
            beginGrid(stops.size + 1)
            for (c in 0 until nCols) bandColumn(c, Terrain.FOREST_RIDGE.at(colAz[c], colStep))
            emitGrid(); flush(p)
        }
        // Rolling hills.
        if (columns(-4.0, 3.5, 4.0)) {
            setStops(FOREST_HILLS, far to 0.42f, far to 0.1f, mid to 0f)
            beginGrid(stops.size + 1)
            for (c in 0 until nCols) bandColumn(c, Terrain.FOREST_HILLS.at(colAz[c], colStep))
            emitGrid(); flush(p)
        }
        // The tree line, crisp at any zoom.
        if (columns(-4.0, 2.6, 2.0)) {
            setStops(FOREST_TREES, mid to 0.06f, mid to 0f, Colors.mix(mid, ground, 0.6f) to 0f, ground to 0f)
            beginGrid(stops.size + 1)
            for (c in 0 until nCols) bandColumn(c, Terrain.FOREST_TREES.at(colAz[c], colStep))
            emitGrid(); flush(p)
        }
    }

    // ------------------------------------------------------------------ mountains

    private fun mountains(p: Painter) {
        val rockFar = mat(rgb(9, 11, 17), rgb(44, 50, 66), rgb(104, 114, 134), rgb(22, 27, 38))
        val rockMid = mat(rgb(6, 8, 12), rgb(32, 36, 48), rgb(80, 88, 100), rgb(14, 17, 24))
        val woods = mat(rgb(5, 6, 8), rgb(17, 22, 23), rgb(38, 54, 42), rgb(10, 13, 17))
        val near = mat(rgb(3, 4, 5), rgb(12, 15, 14), rgb(30, 42, 30), rgb(7, 9, 12))
        val snow = mat(rgb(30, 34, 46), rgb(120, 126, 152), rgb(236, 240, 248), rgb(140, 150, 176))
        val glow = rgb(255, 146, 118)
        foreground(p, Colors.mix(woods, near, 0.4f), Colors.mix(woods, near, 0.8f), near)

        mountainRange(p, 11.5, rockFar, snow, glow, 0.4f, 0.66f, far = true)
        mountainRange(p, 6.0, rockMid, snow, glow, 0.22f, 0.44f, far = false)

        // Wooded foothills close by.
        if (columns(-4.0, 2.2, 3.0)) {
            val g = Colors.mix(woods, near, 0.4f)
            setStops(MOUNTAIN_NEAR, woods to 0.08f, woods to 0.14f, Colors.mix(woods, g, 0.6f) to 0f, g to 0f)
            beginGrid(stops.size + 1)
            for (c in 0 until nCols) colTop[c] = Terrain.MOUNTAIN_NEAR.at(colAz[c], colStep)
            for (c in 0 until nCols) {
                val t = colTop[c]
                val lit = 1f + 0.18f * shadeK * facing(colAz[c], slopeAt(c))
                bandColumn(c, t, scale(gradient(c, t), lit))
            }
            emitGrid(); flush(p)
        }
    }

    /**
     * One mountain range: rock below a wandering snow line, lit on the faces turned to the Sun
     * or the Moon, flushed pink at sunset, with haze thickening toward the valley floor.
     */
    private fun mountainRange(p: Painter, maxAlt: Double, rock: Int, snow: Int, glow: Int, hazeTop: Float, hazeLow: Float, far: Boolean) {
        if (!columns(-0.5, maxAlt, if (far) 3.0 else 3.5)) return
        for (c in 0 until nCols) colTop[c] = (if (far) Terrain.MOUNTAIN_FAR else Terrain.MOUNTAIN_MID).at(colAz[c], colStep)
        setStops(if (far) MOUNTAIN_FAR else MOUNTAIN_MID, rock to hazeTop, rock to (hazeTop + hazeLow) * 0.5f, rock to hazeLow)
        beginGrid(stops.size + 3)
        for (c in 0 until nCols) {
            val az = colAz[c]
            val t = colTop[c]
            val face = facing(az, slopeAt(c))
            val line = if (far) Terrain.snowLineFar(az) else Terrain.snowLineMid(az)
            // Light on the faces: strong in daylight, soft under the Moon.
            // Gullies and buttresses: a fixed pattern of lighter and darker streaks down the faces.
            val streak = Terrain.fbm(az, 360, 6, 0.65, if (far) 401 else 409).toFloat()
            val lit = (1f + 0.32f * shadeK * face) * (1f + 0.07f * streak * (0.4f + 0.6f * shadeK))
            var snowLit = scale(snow, 0.88f + 0.22f * shadeK * face)
            if (alpenglow > 0f) snowLit = Colors.mix(snowLit, glow, alpenglow * (0.45f + 0.25f * face))
            val snowy = t > line
            val edge = if (snowy) line else t
            val rockEdge = gradient(c, edge)
            var rockTop = scale(rockEdge, lit)
            if (alpenglow > 0f) rockTop = Colors.mix(rockTop, hz(glow, c, hazeTop), alpenglow * 0.2f)
            val snowTop = hz(snowLit, c, hazeTop * 0.8f)
            vertex(0, c, t, if (snowy) snowTop else rockTop)
            vertex(1, c, edge, if (snowy) Colors.mix(snowTop, rockTop, 0.2f) else rockTop)
            bandColumn(c, edge, rockTop, row0 = 2)
        }
        emitGrid(); flush(p)
    }

    // ------------------------------------------------------------------ ocean

    private fun ocean(p: Painter) {
        val deep = mat(rgb(3, 5, 9), rgb(12, 20, 34), rgb(22, 60, 94), rgb(10, 16, 28))
        val shore = mat(rgb(2, 3, 5), rgb(8, 13, 22), rgb(14, 40, 66), rgb(6, 10, 18))

        // Which light, if any, lays a path of glints on the water.
        val sunPath = (smooth(-1.2, 0.6, light.sunAlt) * (1f - smooth(14.0, 40.0, light.sunAlt)) *
            smooth(-8.0, -1.0, light.daylightAlt)).toFloat()
        val moonPath = (light.moonBrightness * night * smooth(-0.8, 0.8, light.moonAlt) * (1f - smooth(30.0, 55.0, light.moonAlt))).toFloat() * 0.75f
        val useSun = sunPath >= moonPath
        val pathK = if (useSun) sunPath else moonPath
        val srcAlt = (if (useSun) light.sunAlt else light.moonAlt).coerceAtLeast(0.0)
        val srcAz = if (useSun) light.sunAz else light.moonAz
        val glint = if (useSun) Colors.mix(rgb(255, 128, 54), rgb(255, 238, 210), smooth(0.0, 16.0, srcAlt))
        else rgb(214, 222, 240)
        val pathHalf = if (pathK > 0.01f) (Math.toDegrees(SEA_SIGMA * Math.toRadians(srcAlt + 14.0)) * 3.0).coerceIn(1.0, 40.0) else 0.0

        foreground(p, deep, shore, shore, fromAlt = -34.0)
        if (!columns(-36.0, 0.0, 6.0, srcAz, pathHalf)) return
        val alts = SEA_ALTS
        beginGrid(alts.size)
        for (c in 0 until nCols) {
            val az = colAz[c]
            val sky = scale(colHaze[c], 0.74f)
            val dAz = Terrain.azDiff(az, srcAz)
            for (r in alts.indices) {
                val d = -alts[r]
                // Grazing water mirrors the sky; steeper down the sea shows its own colour.
                val fresnel = (0.04 * (1 - d / 36.0) + 0.7 * exp(-d / 2.4)).toFloat()
                var color = if (light.atmosphere) Colors.mix(deep, sky, fresnel) else deep
                if (r > 0 && r < alts.size - 1) {
                    // Long swells: slight light and dark streaks along the waves.
                    val cells = if (d < 1.0) 720 else if (d < 5.0) 180 else 45
                    val n = Terrain.value(az, cells, 300 + r) * 2 - 1
                    color = scale(color, 1f + 0.04f * n.toFloat() * (0.4f + 0.6f * fresnel))
                }
                if (pathK > 0.01f && abs(dAz) < pathHalf + 2) {
                    val g = glitter(d, dAz, srcAlt) * pathK * (1 - Terrain.smoothstep(14.0, 33.0, d))
                    if (g > 0.003) color = addScaled(color, glint, (g * 0.85).toFloat())
                }
                vertex(r, c, alts[r], color)
            }
        }
        emitGrid(); flush(p)
        if (pathK > 0.02f) glints(p, srcAz, srcAlt, pathK, glint, pathHalf)
    }

    /**
     * Brightness 0..1 of sunlight or moonlight glinting off wave facets at depression [d] below the
     * horizon and [dAz] degrees beside a light at altitude [h]: a facet there must tilt by about
     * dAz/(h+d) sideways and (d-h)/2 forward to mirror the light, and wave slopes rarely exceed a
     * few tenths, which makes the path narrow near the horizon and wider below a higher light.
     */
    private fun glitter(d: Double, dAz: Double, h: Double): Double {
        val hd = Math.toRadians(h + d).coerceAtLeast(0.004)
        val ax = Math.toRadians(dAz)
        val tx = ax / hd
        val ty = Math.toRadians(d - h) * 0.5 + ax * ax / (2 * hd)
        return exp(-(tx * tx + ty * ty) / (2 * SEA_SIGMA * SEA_SIGMA))
    }

    /** Individual glints along the path, fixed to the water so they hold still as the view moves. */
    private fun glints(p: Painter, srcAz: Double, h: Double, k: Float, color: Int, pathHalf: Double) {
        for (b in 0 until DOT_BUCKETS) dotN[b] = 0
        var d = 0.04
        var row = 0
        val maxD = 34.0
        val limit = proj.cosLimit.toFloat()
        while (d < maxD) {
            val rowH = d * 0.09 + 0.01
            val width = (Math.toDegrees(SEA_SIGMA * Math.toRadians(h + d)) * 0.35).coerceIn(0.012, 4.0)
            val half = min(pathHalf, Math.toDegrees(SEA_SIGMA * Math.toRadians(h + d)) * 2.6)
            val n = ceil(half / width).toInt()
            for (j in -n..n) {
                val u = Terrain.hash2(row, j, 811)
                val v = Terrain.hash2(row, j, 977)
                val dAz = (j + u - 0.5) * width
                val dd = d + v * rowH
                val g = glitter(dd, dAz, h) * k * (1 - Terrain.smoothstep(14.0, 33.0, dd))
                val w = Terrain.hash2(row, j, 433)
                if (w > g * 0.9) continue
                val az = Math.toRadians(srcAz + dAz)
                val alt = Math.toRadians(-dd)
                if (!proj.projectHor(cos(alt) * cos(az), -cos(alt) * sin(az), sin(alt)) || proj.depth < limit) continue
                if (!proj.isOnScreen(proj.sx, proj.sy, 4.0)) continue
                val bright = (g * (0.55 + 0.45 * Terrain.hash2(row, j, 59))).coerceIn(0.0, 1.0)
                val bucket = (bright * DOT_BUCKETS).toInt().coerceIn(0, DOT_BUCKETS - 1)
                addDot(bucket, proj.sx.toFloat(), proj.sy.toFloat())
            }
            d += rowH
            row++
        }
        val size = (1.3f * density).coerceAtLeast(1.2f) * (1f + 0.5f * smooth(20.0, 4.0, proj.fovDeg))
        for (b in 0 until DOT_BUCKETS) {
            if (dotN[b] == 0) continue
            val a = (0.35f + 0.65f * (b + 1f) / DOT_BUCKETS)
            p.points(dotXY[b], dotN[b], size, Colors.withAlpha(Colors.mix(color, rgb(255, 255, 255), 0.35f), a))
        }
    }

    private fun addDot(bucket: Int, x: Float, y: Float) {
        var buf = dotXY[bucket]
        val n = dotN[bucket]
        if (n >= MAX_DOTS) return
        if (n * 2 + 2 > buf.size) { buf = buf.copyOf(buf.size * 2); dotXY[bucket] = buf }
        buf[n * 2] = x; buf[n * 2 + 1] = y
        dotN[bucket] = n + 1
    }

    // ------------------------------------------------------------------ desert

    private fun desert(p: Painter) {
        val sandFar = mat(rgb(15, 14, 16), rgb(68, 50, 48), rgb(200, 166, 128), rgb(50, 50, 58))
        val butte = mat(rgb(13, 11, 12), rgb(62, 38, 34), rgb(162, 94, 62), rgb(40, 37, 44))
        val sandMid = mat(rgb(11, 10, 10), rgb(62, 42, 34), rgb(210, 160, 108), rgb(52, 50, 56))
        val sandNear = mat(rgb(8, 7, 7), rgb(52, 34, 26), rgb(200, 148, 96), rgb(44, 42, 48))
        val ground = mat(rgb(6, 6, 6), rgb(40, 27, 21), rgb(176, 128, 84), rgb(32, 31, 36))
        val warm = rgb(255, 170, 110)
        foreground(p, Colors.mix(sandNear, ground, 0.5f), ground, Colors.mix(ground, rgb(0, 0, 0), 0.25f))

        // The far plain with its buttes.
        if (columns(-0.5, 3.2, 3.0)) {
            setStops(DESERT_FAR, butte to 0.42f, sandFar to 0.5f, sandFar to 0.6f)
            beginGrid(stops.size + 1)
            for (c in 0 until nCols) colTop[c] = Terrain.DESERT_FAR.at(colAz[c], colStep)
            for (c in 0 until nCols) {
                val az = colAz[c]; val t = colTop[c]
                val rocky = smooth(0.05, 0.25, Terrain.desertButtes(az) - 0.33)
                val base = hz(Colors.mix(sandFar, butte, rocky), c, 0.44f)
                var top = scale(base, 1f + 0.3f * shadeK * facing(az, slopeAt(c)))
                if (alpenglow > 0f) top = Colors.mix(top, warm, alpenglow * 0.25f * rocky)
                bandColumn(c, t, top)
            }
            emitGrid(); flush(p)
        }
        dunesBand(p, 1.0, -1.5, sandMid, warm, 0.2f, near = false)
        dunesBand(p, 0.4, -4.0, sandNear, warm, 0.05f, near = true)
    }

    /** A band of dunes with lit windward slopes and shaded slip faces. */
    private fun dunesBand(p: Painter, maxAlt: Double, bottom: Double, sand: Int, warm: Int, haze: Float, near: Boolean) {
        if (!columns(bottom, maxAlt, if (near) 3.0 else 3.5)) return
        for (c in 0 until nCols) colTop[c] = (if (near) Terrain.DESERT_NEAR else Terrain.DESERT_MID).at(colAz[c], colStep)
        val dark = scale(sand, 0.8f)
        setStops(if (near) DUNES_NEAR else DUNES_MID, sand to haze, dark to haze * 1.4f)
        beginGrid(stops.size + 2)
        for (c in 0 until nCols) {
            val az = colAz[c]; val t = colTop[c]
            val face = facing(az, slopeAt(c) * 4)
            val base = gradient(c, t)
            var top = scale(base, 1f + 0.45f * shadeK * face)
            if (sunDirect > 0f) top = Colors.mix(top, warm, 0.25f * sunDirect * (1f - tDay * 0.7f) * max(0f, face))
            // The lit or shaded face reaches a little way down from the crest.
            val under = t - (if (near) 0.5 else 0.2)
            vertex(0, c, t, top)
            vertex(1, c, under, scale(gradient(c, under), 1f + 0.18f * shadeK * face))
            for (k in stops.indices) {
                val a = min(stops[k], under - 0.002 * (k + 1))
                vertex(k + 2, c, a, gradient(c, a))
            }
        }
        emitGrid(); flush(p)
    }

    // ------------------------------------------------------------------ city

    private fun city(p: Painter) {
        val bldFar = mat(rgb(10, 11, 15), rgb(30, 32, 44), rgb(122, 130, 146), rgb(17, 19, 26))
        val bldNear = mat(rgb(6, 7, 9), rgb(19, 21, 29), rgb(82, 88, 102), rgb(11, 12, 17))
        val ground = mat(rgb(5, 5, 6), rgb(15, 16, 18), rgb(52, 58, 52), rgb(9, 10, 12))
        // Lights come on as dusk falls.
        val lightsOn = 1f - smooth(-7.0, 1.0, light.daylightAlt)
        foreground(p, Colors.mix(bldNear, ground, 0.6f), ground, Colors.mix(ground, rgb(0, 0, 0), 0.3f))
        if (lightsOn > 0.01f && light.atmosphere) cityGlow(p, lightsOn)
        skylineBand(p, Terrain.cityFar, bldFar, 0.5f, 0.66f, -0.5, lightsOn * 0.7f, bldFar)
        skylineBand(p, Terrain.cityNear, bldNear, 0.16f, 0.3f, -4.0, lightsOn, Colors.mix(bldNear, ground, 0.6f))
    }

    /** City light scattered in the air above the skyline, strongest over downtown. */
    private fun cityGlow(p: Painter, on: Float) {
        if (!columns(-0.5, 16.0, 14.0)) return
        val alts = GLOW_ALTS
        beginGrid(alts.size)
        for (c in 0 until nCols) {
            val dens = Terrain.cityDensity(colAz[c])
            val a0 = (0.42 * dens.pow(0.6)).toFloat() * on
            for (r in alts.indices) {
                val a = a0 * GLOW_PROFILE[r]
                vertex(r, c, alts[r], Colors.withAlpha(Colors.mix(GLOW_LOW, GLOW_HIGH, r / (alts.size - 1f)), a))
            }
        }
        emitGrid(); flush(p)
    }

    /**
     * Lays one column at each end of every building in view (two at a shared edge, one per
     * height) so walls stay vertical at any zoom, and splits long roofs and parks into 1-degree steps.
     */
    private fun skylineColumns(sk: Terrain.Skyline, minAlt: Double, maxAlt: Double): Boolean {
        nCols = 0; nVis = 0
        val half = visibleHalfWidth(minAlt, maxAlt)
        if (half < 0) return false
        val lo = if (half >= 180) 0.0 else viewAz - half
        val hi = if (half >= 180) 360.0 else viewAz + half
        val wrapped = ((lo % 360.0) + 360.0) % 360.0
        var off = lo - wrapped
        var k = sk.pieceAt(wrapped)
        while (true) {
            val s = sk.start[k] + off
            if (s >= hi) break
            val e = sk.end(k) + off
            val a = max(s, lo); val b = min(e, hi)
            if (b > a) {
                if (nVis >= visPiece.size) { visPiece = visPiece.copyOf(nVis * 2); visOff = visOff.copyOf(nVis * 2) }
                visPiece[nVis] = k; visOff[nVis] = off; nVis++
                val parts = max(1, ceil((b - a) / 1.0).toInt())
                for (q in 0..parts) {
                    addColumn(a + (b - a) * q / parts)
                    colPiece[nCols - 1] = k; colTop[nCols - 1] = sk.height[k]
                }
            }
            k++
            if (k == sk.size) { k = 0; off += 360.0 }
            if (nCols > MAX_COLS * 2) break
        }
        return nCols >= 2
    }

    private fun skylineBand(p: Painter, sk: Terrain.Skyline, facade: Int, hazeTop: Float, hazeLow: Float, bottom: Double, lightsOn: Float, base: Int) {
        if (!skylineColumns(sk, bottom, 4.5)) return
        beginGrid(3)
        for (c in 0 until nCols) {
            val k = colPiece[c]
            val front = (-cos(Math.toRadians(light.sunAz - colAz[c]))).toFloat()
            val f = scale(facade, sk.tint[k] * (1f + 0.22f * sunDirect * front))
            // Haze by altitude, so tall and short neighbours meet at the same shade.
            val t = colTop[c]
            vertex(0, c, t, hz(f, c, hazeTop))
            // Below the horizon the blocks merge into one even ground.
            val mid = min(0.0, t - 0.01)
            vertex(1, c, mid, hz(facade, c, hazeTop + (hazeLow - hazeTop) * 0.5f))
            vertex(2, c, bottom, hz(base, c, hazeLow))
        }
        emitGrid()
        if (lightsOn > 0.01f) windows(sk, lightsOn, hazeTop)
        flush(p)
        if (lightsOn > 0.01f) beacons(p, sk, lightsOn)
    }

    /**
     * Lit windows on the buildings in view. Where a window would be smaller than a pixel or so,
     * windows are pooled into blocks of 2, 4, 8... so the count stays bounded and the city
     * still sparkles when seen whole.
     */
    private fun windows(sk: Terrain.Skyline, on: Float, haze: Float) {
        var drawn = 0
        val minPx = 1.25f * density
        for (v in 0 until nVis) {
            val k = visPiece[v]
            val lit = sk.lit[k]
            if (lit <= 0f) continue
            val off = visOff[v]
            val a0 = sk.start[k] + off; val a1 = sk.end(k) + off; val h = sk.height[k]
            if (!corner(a0, 0.0, 0) || !corner(a1, 0.0, 1) || !corner(a0, h, 2) || !corner(a1, h, 3)) continue
            val du = (cx[1] + cx[3] - cx[0] - cx[2]) * 0.5f; val duy = (cy[1] + cy[3] - cy[0] - cy[2]) * 0.5f
            val dv = (cx[2] + cx[3] - cx[0] - cx[1]) * 0.5f; val dvy = (cy[2] + cy[3] - cy[0] - cy[1]) * 0.5f
            val wPx = sqrt(du * du + duy * duy); val hPx = sqrt(dv * dv + dvy * dvy)
            if (wPx < 0.5f || hPx < 0.5f) continue
            val width = a1 - a0
            val storeyPx = (sk.storey / h * hPx).toFloat()
            val bayPx = (sk.bay / width * wPx).toFloat()
            var g = 1
            while (g * min(storeyPx, bayPx) < minPx && g < 64) g *= 2
            val floors = ((h - sk.storey * 0.8) / (sk.storey * g)).toInt()
            val bays = ((width - sk.bay * 0.5) / (sk.bay * g)).toInt()
            if (floors <= 0 || bays <= 0) continue
            // Half-size of one window, in the facade's 0..1 units.
            val hu = max(0.3f * bayPx * g, 0.55f * density) / wPx
            val hv = max(0.27f * storeyPx * g, 0.5f * density) / hPx
            val u0 = (sk.bay * 0.25 + 0.5 * sk.bay * g) / width; val uStep = sk.bay * g / width
            val v0 = (sk.storey * 0.6 + 0.5 * sk.storey * g) / h; val vStep = sk.storey * g / h
            val seed = sk.building[k] * 31 + g
            for (fl in 0 until floors) {
                val vv = (v0 + fl * vStep).toFloat()
                // Some whole floors are dark (offices at night), some mostly lit.
                val floorK = Terrain.hash2(seed, fl, 61)
                // A pooled block shows if any of its windows is lit, so a distant city still sparkles.
                val pooled = if (g == 1) lit else min(0.6f, 1f - (1f - lit).pow(g.toFloat()))
                val floorLit = pooled * (if (floorK < 0.25) 0.2f else if (floorK > 0.85) 2.2f else 1f)
                for (b in 0 until bays) {
                    val r = Terrain.hash2(seed * 977 + fl, b, 17)
                    if (r >= floorLit) continue
                    if (drawn >= MAX_WINDOWS) return
                    val uu = (u0 + b * uStep).toFloat()
                    val pick = Terrain.hash2(seed + fl, b, 5)
                    val tone = if (pick < 0.62) WIN_WARM else if (pick < 0.86) WIN_COOL else WIN_SODIUM
                    val a = on * (0.5f + 0.5f * (r / floorLit).toFloat()) * (if (g == 1) 1f else 0.9f) * (1f - 0.6f * haze)
                    val color = Colors.withAlpha(tone, a)
                    val x = cx[0] + du * uu + dv * vv; val y = cy[0] + duy * uu + dvy * vv
                    val ex = du * hu; val ey = duy * hu; val fx = dv * hv; val fy = dvy * hv
                    tri(x - ex - fx, y - ey - fy, color, x + ex - fx, y + ey - fy, color, x + ex + fx, y + ey + fy, color)
                    tri(x - ex - fx, y - ey - fy, color, x + ex + fx, y + ey + fy, color, x - ex + fx, y - ey + fy, color)
                    drawn++
                }
            }
        }
    }

    private val cx = FloatArray(4)
    private val cy = FloatArray(4)

    private fun corner(az: Double, alt: Double, i: Int): Boolean {
        val a = Math.toRadians(az); val h = Math.toRadians(alt)
        val ok = proj.projectHor(cos(h) * cos(a), -cos(h) * sin(a), sin(h)) && proj.depth > proj.cosLimit - 0.05
        cx[i] = proj.sx.toFloat(); cy[i] = proj.sy.toFloat()
        return ok
    }

    /** Red warning lights on masts and the tallest roofs. */
    private fun beacons(p: Painter, sk: Terrain.Skyline, on: Float) {
        dotN[0] = 0
        for (v in 0 until nVis) {
            val k = visPiece[v]
            if (!sk.beacon[k]) continue
            val az = (sk.start[k] + sk.end(k)) * 0.5 + visOff[v]
            if (!corner(az, sk.height[k] + 0.01, 0)) continue
            addDot(0, cx[0], cy[0])
            p.glow(cx[0], cy[0], 3.5f * density, Colors.argb((70 * on).roundToInt(), 255, 40, 30))
        }
        if (dotN[0] > 0) p.points(dotXY[0], dotN[0], (if (proj.fovDeg < 20) 2f else 1.4f) * density, Colors.argb((235 * on).roundToInt(), 255, 70, 50))
    }

    // ------------------------------------------------------------------ transparent

    /** A faint earth-coloured veil below the horizon and a clear horizon line; stars below still show. */
    private fun transparent(p: Painter) {
        val tint = mat(rgb(34, 58, 44), rgb(60, 70, 56), rgb(92, 112, 78), rgb(44, 64, 58))
        val a0 = 0.2f + 0.22f * tDay
        nCols = 0
        val half = visibleHalfWidth(-89.9, 0.0)
        if (half < 0) return
        val step = if (proj.fovDeg < 30) 0.75 else 3.0
        val full = half >= 180
        val start = if (full) 0.0 else floor((viewAz - half) / step) * step
        val end = if (full) 360.0 else ceil((viewAz + half) / step) * step
        val n = ((end - start) / step).roundToInt()
        ensureColumns(n + 2)
        for (i in 0..n) addColumn(start + i * step)
        val alts = TINT_ALTS
        beginGrid(alts.size)
        for (c in 0 until nCols) for (r in alts.indices) {
            vertex(r, c, alts[r], Colors.withAlpha(tint, a0 * TINT_PROFILE[r]))
        }
        emitGrid(); flush(p)
        // Horizon line along row 0.
        var m = 0
        if (lineXY.size < nCols * 4) lineXY = FloatArray(nCols * 4)
        for (c in 0 until nCols - 1) {
            if (!(gok[c] && gok[c + 1])) continue
            if (max(gd[c], gd[c + 1]) < proj.cosLimit) continue
            lineXY[m++] = gx[c]; lineXY[m++] = gy[c]; lineXY[m++] = gx[c + 1]; lineXY[m++] = gy[c + 1]
        }
        if (m > 0) p.lines(lineXY, m, Colors.withAlpha(Colors.mix(tint, rgb(220, 230, 200), 0.5f), 0.55f), 1.3f * density)
    }

    // ------------------------------------------------------------------ helpers

    private fun rgb(r: Int, g: Int, b: Int) = Colors.rgb(r, g, b)

    private fun scale(c: Int, k: Float): Int = Colors.argb(Colors.alpha(c),
        (Colors.red(c) * k).roundToInt(), (Colors.green(c) * k).roundToInt(), (Colors.blue(c) * k).roundToInt())

    private fun addScaled(c: Int, add: Int, k: Float): Int = Colors.argb(Colors.alpha(c),
        (Colors.red(c) + Colors.red(add) * k).roundToInt(), (Colors.green(c) + Colors.green(add) * k).roundToInt(),
        (Colors.blue(c) + Colors.blue(add) * k).roundToInt())

    private fun smooth(e0: Double, e1: Double, x: Double): Float = Terrain.smoothstep(e0, e1, x).toFloat()

    companion object {
        private const val MAX_COLS = 1600
        private const val MIN_STEP = 1.5 / 4096
        private const val MAX_DOTS = 1500
        private const val MAX_WINDOWS = 3500
        private const val DOT_BUCKETS = 4
        /** Typical tilt of wave facets, radians. */
        private const val SEA_SIGMA = 0.16

        private val FOREST_RIDGE = doubleArrayOf(2.0, -0.4)
        private val FOREST_HILLS = doubleArrayOf(1.2, -1.0, -4.0)
        private val FOREST_TREES = doubleArrayOf(0.0, -1.0, -2.5, -4.0)
        private val MOUNTAIN_NEAR = doubleArrayOf(0.6, 0.0, -2.0, -4.0)
        private val MOUNTAIN_FAR = doubleArrayOf(3.5, 1.0, -0.5)
        private val MOUNTAIN_MID = doubleArrayOf(2.5, 0.8, -0.5)
        private val DESERT_FAR = doubleArrayOf(0.9, 0.25, -0.5)
        private val DUNES_MID = doubleArrayOf(0.0, -1.5)
        private val DUNES_NEAR = doubleArrayOf(-1.0, -4.0)
        private val FG_ALTS = doubleArrayOf(-3.0, -6.0, -14.0, -30.0, -55.0, -89.9)
        /** 0..1 blends top to mid, 1..2 mid to low. */
        private val FG_MIX = floatArrayOf(0f, 0.05f, 0.5f, 1f, 1.7f, 2f)
        private val SEA_ALTS = doubleArrayOf(0.0, -0.12, -0.32, -0.65, -1.1, -1.8, -2.8, -4.3, -6.5, -9.8, -14.5, -21.0, -30.0, -36.0)
        private val GLOW_ALTS = doubleArrayOf(-0.5, 0.0, 1.2, 3.0, 6.0, 10.0, 16.0)
        private val GLOW_PROFILE = floatArrayOf(1f, 1f, 0.78f, 0.5f, 0.24f, 0.08f, 0f)
        private val GLOW_LOW = Colors.rgb(255, 176, 104)
        private val GLOW_HIGH = Colors.rgb(220, 160, 130)
        private val TINT_ALTS = doubleArrayOf(0.0, -2.0, -10.0, -30.0, -60.0, -89.9)
        private val TINT_PROFILE = floatArrayOf(0.7f, 1f, 1.1f, 1.25f, 1.4f, 1.5f)
        private val WIN_WARM = Colors.rgb(255, 212, 140)
        private val WIN_COOL = Colors.rgb(214, 228, 255)
        private val WIN_SODIUM = Colors.rgb(255, 176, 92)

    }
}
