package io.github.hariprashadravikumar.skyglass.core.render

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The shapes of every landscape, as heights in degrees above the horizon by azimuth.
 * Everything here is fixed: the same azimuth always gives the same height, every noise
 * repeats exactly once around the circle (so there is no seam at north), and fine detail
 * keeps going down to a few arcseconds so a zoomed view of the horizon stays crisp.
 */
internal object Terrain {

    // ------------------------------------------------------------------ noise

    /** A repeatable pseudo-random number in [0, 1) for an integer and a seed. */
    fun hash(i: Int, seed: Int): Double {
        var h = i * 374761393 + seed * 668265263
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0xffffff) / 16777216.0
    }

    fun hash2(i: Int, j: Int, seed: Int): Double = hash(i * 7919 + j * 104729, seed)

    /** Value noise in [0, 1] with [cells] lattice cells around the circle. */
    fun value(azDeg: Double, cells: Int, seed: Int, smooth: Boolean = true): Double {
        val x = azDeg / 360.0 * cells
        val f = floor(x)
        val t = x - f
        val i = Math.floorMod(f.toInt(), cells)
        val a = hash(i, seed)
        val b = hash(if (i + 1 == cells) 0 else i + 1, seed)
        val u = if (smooth) t * t * (3 - 2 * t) else t
        return a + (b - a) * u
    }

    /** Fractal noise in [-1, 1]: [octaves] layers, each with twice the cells and [gain] times the amplitude. */
    fun fbm(azDeg: Double, cells: Int, octaves: Int, gain: Double, seed: Int, smoothOctaves: Int = 3): Double {
        var sum = 0.0; var amp = 1.0; var norm = 0.0; var c = cells
        for (o in 0 until octaves) {
            sum += amp * (value(azDeg, c, seed + o * 131, o < smoothOctaves) * 2 - 1)
            norm += amp; amp *= gain; c *= 2
        }
        return sum / norm
    }

    /**
     * Ridged noise in [0, 1]: sharp crests where the underlying noise crosses zero, with
     * finer octaves weighted by the coarser ones so peaks are rough and valleys smooth.
     */
    fun ridged(azDeg: Double, cells: Int, octaves: Int, gain: Double, seed: Int): Double {
        var sum = 0.0; var amp = 1.0; var norm = 0.0; var weight = 1.0; var c = cells
        for (o in 0 until octaves) {
            val n = value(azDeg, c, seed + o * 101, o < 2) * 2 - 1
            var r = 1 - abs(n)
            r *= r
            sum += r * amp * weight
            norm += amp
            weight = (r * 1.7).coerceIn(0.25, 1.0)
            amp *= gain; c *= 2
        }
        return sum / norm
    }

    fun smoothstep(e0: Double, e1: Double, x: Double): Double {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0.0, 1.0)
        return t * t * (3 - 2 * t)
    }

    /** Signed difference between two azimuths, in (-180, 180]. */
    fun azDiff(a: Double, b: Double): Double {
        var d = (a - b) % 360.0
        if (d > 180) d -= 360.0
        if (d <= -180) d += 360.0
        return d
    }

    private fun frac(v: Double) = v - floor(v)

    // ------------------------------------------------------------------ forest

    /** Distant rolling hills of the forest landscape. */
    fun forestHills(azDeg: Double): Double {
        val a = Math.toRadians(azDeg)
        val hills = 1.1 + 0.8 * sin(a * 2 + 0.7) + 0.55 * sin(a * 5 + 2.1) + 0.3 * sin(a * 11 + 0.4) + 0.12 * sin(a * 29 + 1.3)
        val trees = 0.35 * max(0.0, sin(a * 47 + 0.9)).pow(6.0) + 0.25 * max(0.0, sin(a * 83 + 2.4)).pow(8.0)
        // A faint rough edge, only visible when zoomed in.
        val rough = 0.025 * fbm(azDeg, 720, 5, 0.55, 17)
        return max(0.15, hills * 0.85 + trees + rough)
    }

    /** A far blue ridge that shows above the hills in a few directions. */
    fun forestRidge(azDeg: Double): Double {
        val env = value(azDeg, 5, 23)
        return 0.6 + 2.4 * env * env * ridged(azDeg, 18, 8, 0.5, 29)
    }

    private const val TREE_SLOTS = 520
    private const val TREE_SPACING = 360.0 / TREE_SLOTS

    /** The nearer tree line: trees in patches with open ground and low scrub between. */
    fun forestTrees(azDeg: Double): Double {
        val az = ((azDeg % 360.0) + 360.0) % 360.0
        val ar = Math.toRadians(az)
        val forest = 0.5 + 0.5 * sin(ar * 3 + 1.9) * sin(ar * 7 + 0.3)
        val scrub = 0.07 * max(0.0, fbm(az, 1440, 4, 0.55, 43))
        val ground = 0.24 + 0.03 * fbm(az, 360, 4, 0.5, 41) + scrub
        if (forest < 0.3) return ground
        val k0 = floor(az / TREE_SPACING).toInt()
        var h = ground
        val density = ((forest - 0.3) / 0.7).coerceIn(0.0, 1.0)
        for (k in k0 - 3..k0 + 3) {
            val seed = Math.floorMod(k, TREE_SLOTS)
            val r1 = hash(seed, 1); val r2 = hash(seed, 2); val r3 = hash(seed, 3); val r4 = hash(seed, 4)
            // Thin the edges of each patch.
            if (r4 > 0.25 + 0.75 * density) continue
            val center = (k + r1) * TREE_SPACING
            val height = (0.75 + 1.4 * r2) * (0.45 + 0.55 * density)
            val conifer = r3 > 0.45
            val width = if (conifer) 0.22 + 0.2 * r3 else 0.4 + 0.45 * r3
            val x = (az - center) / width
            if (abs(x) >= 1.15) continue
            val shape = if (conifer) conifer(abs(x), seed) else broadleaf(x, az, seed)
            h = max(h, 0.18 + height * shape)
        }
        return h
    }

    /** A spruce-like outline for half-width position [dx] (0 at the trunk): ragged tiers of branches and a fine tip. */
    private fun conifer(dx: Double, seed: Int): Double {
        if (dx >= 1) return 0.0
        val tiers = 6.0 + 4 * hash(seed, 5)
        val phase = hash(seed, 6) * 6.28
        val cone = 1 - dx
        // Branch tips droop below the cone line between tiers.
        val saw = frac(cone * tiers + phase / 6.28)
        val body = cone * (1 - 0.22 * saw * sqrt(dx))
        val tip = 1.06 - dx * 7
        return max(body, tip).coerceAtLeast(0.0)
    }

    /** A rounded crown built from three overlapping lobes with a leafy edge; [x] runs -1..1 across the tree. */
    private fun broadleaf(x: Double, az: Double, seed: Int): Double {
        var h = 0.0
        for (l in 0 until 3) {
            val cx = (l - 1) * (0.42 + 0.1 * hash(seed, 10 + l))
            val r = 0.5 + 0.18 * hash(seed, 20 + l)
            val cy = 0.42 + 0.2 * hash(seed, 30 + l) - 0.12 * abs(l - 1)
            val u = (x - cx) / r
            if (abs(u) < 1) h = max(h, cy + r * 0.95 * sqrt(1 - u * u))
        }
        if (h <= 0) return 0.0
        return h * (0.94 + 0.06 * fbm(az, 8192, 3, 0.6, seed + 7, 0)) / 1.05
    }

    // ------------------------------------------------------------------ mountains

    /** Farthest range: tall peaks. */
    fun mountainFar(azDeg: Double): Double {
        val env = value(azDeg, 6, 11)
        val r = ridged(azDeg, 22, 11, 0.52, 13)
        return 1.3 + (0.45 + 0.55 * env) * 14.0 * r.pow(1.7)
    }

    /** Middle range: lower ridges in front of the peaks. */
    fun mountainMid(azDeg: Double): Double {
        val env = value(azDeg, 9, 51)
        val r = ridged(azDeg, 36, 10, 0.5, 53)
        return 0.8 + (0.4 + 0.6 * env) * 7.0 * r.pow(1.7)
    }

    /** Nearest foothills, wooded along their crest. */
    fun mountainNear(azDeg: Double): Double {
        val base = 0.75 + 0.55 * fbm(azDeg, 14, 6, 0.5, 71)
        val trees = 0.07 * max(0.0, value(azDeg, 2880, 73, smooth = false) - 0.25) +
            0.04 * value(azDeg, 7200, 79, smooth = false)
        return max(0.35, base) + trees
    }

    /** Where the snow ends on each range, in degrees; it wanders so the edge looks natural. */
    fun snowLineFar(azDeg: Double) = 4.8 + 0.8 * fbm(azDeg, 90, 6, 0.6, 91)
    fun snowLineMid(azDeg: Double) = 3.4 + 0.5 * fbm(azDeg, 120, 6, 0.6, 93)

    // ------------------------------------------------------------------ desert

    /** Flat-topped rock buttes: centre azimuth, half-width of the top, height, width of the cliff and talus. */
    private val BUTTES = doubleArrayOf(
        36.0, 2.6, 1.55, 0.9,
        49.0, 0.7, 2.35, 0.5,
        141.0, 4.2, 1.05, 1.3,
        203.0, 1.4, 2.85, 0.7,
        212.0, 0.45, 2.15, 0.45,
        296.0, 3.3, 1.35, 1.0,
        331.0, 0.5, 1.9, 0.45,
    )

    /** Height of the buttes alone (zero away from them). */
    fun desertButtes(azDeg: Double): Double {
        var h = 0.0
        var k = 0
        while (k < BUTTES.size) {
            val dx = abs(azDiff(azDeg, BUTTES[k]))
            val hw = BUTTES[k + 1]; val top = BUTTES[k + 2]; val cliff = BUTTES[k + 3]
            k += 4
            if (dx >= hw + cliff) continue
            val v = if (dx <= hw) {
                top * (1 + 0.025 * fbm(azDeg, 2048, 4, 0.5, 101))
            } else {
                val t = (dx - hw) / cliff
                // A near-vertical cap rock, then a long slope of fallen rock.
                val rough = 1 + 0.08 * fbm(azDeg, 4096, 4, 0.55, 103)
                if (t < 0.22) top * (1 - 0.5 * (t / 0.22).pow(1.6)) * rough
                else top * 0.5 * (1 - (t - 0.22) / 0.78).pow(1.7) * rough
            }
            h = max(h, v)
        }
        return h
    }

    /** One family of dunes: a gentle windward rise and a steep slip face, [cells] dunes around the circle. */
    private fun dunes(azDeg: Double, cells: Int, seed: Int): Double {
        val x = azDeg / 360.0 * cells + 0.35 * fbm(azDeg, cells / 2, 3, 0.5, seed)
        val i = Math.floorMod(floor(x).toInt(), cells)
        val f = frac(x)
        val amp = 0.55 + 0.45 * hash(i, seed + 1)
        val crest = 0.72 + 0.12 * hash(i, seed + 2)
        val y = if (f < crest) {
            val t = f / crest
            sin(t * Math.PI / 2).pow(1.8)
        } else {
            val t = (f - crest) / (1 - crest)
            1 - smoothstep(0.0, 1.0, t)
        }
        return amp * y
    }

    /** Far desert: a low plain broken by buttes. */
    fun desertFar(azDeg: Double): Double {
        val plain = 0.32 + 0.14 * fbm(azDeg, 24, 6, 0.5, 111)
        return max(plain, desertButtes(azDeg))
    }

    fun desertMid(azDeg: Double): Double =
        0.12 + 0.42 * dunes(azDeg, 40, 121) * (0.6 + 0.4 * value(azDeg, 7, 125)) + 0.006 * fbm(azDeg, 4096, 3, 0.5, 127)

    fun desertNear(azDeg: Double): Double =
        -0.6 + 0.75 * dunes(azDeg, 17, 131) * (0.5 + 0.5 * value(azDeg, 5, 135)) + 0.004 * fbm(azDeg, 8192, 3, 0.5, 137)

    // ------------------------------------------------------------------ city

    /**
     * One row of buildings around the horizon, built once from a fixed seed. Pieces are
     * contiguous: piece k spans [start(k), start(k + 1)], the last ending at 360.
     */
    class Skyline(
        val start: DoubleArray,
        val height: DoubleArray,
        /** Index of the building a piece belongs to (pieces of one building share windows' seed). */
        val building: IntArray,
        /** Brightness tint of the facade, about 0.8..1.2. */
        val tint: FloatArray,
        /** Fraction of windows lit at night; zero for spires, parks and other unlit pieces. */
        val lit: FloatArray,
        /** True for a mast or spire top that carries a red warning light. */
        val beacon: BooleanArray,
        /** Angular height of one storey and width of one window bay, degrees. */
        val storey: Double,
        val bay: Double,
    ) {
        val size get() = start.size
        fun end(k: Int) = if (k + 1 < start.size) start[k + 1] else 360.0

        /** Index of the piece covering [azDeg]. */
        fun pieceAt(azDeg: Double): Int {
            val a = ((azDeg % 360.0) + 360.0) % 360.0
            var lo = 0; var hi = start.size - 1
            while (lo < hi) {
                val mid = (lo + hi + 1) / 2
                if (start[mid] <= a) lo = mid else hi = mid - 1
            }
            return lo
        }

        fun heightAt(azDeg: Double) = height[pieceAt(azDeg)]
    }

    /** How built-up the city is toward an azimuth: a downtown to the south-southwest, a second cluster to the east. */
    fun cityDensity(azDeg: Double): Double {
        val down = Math.exp(-(azDiff(azDeg, 204.0) / 16.0).pow(2))
        val east = 0.55 * Math.exp(-(azDiff(azDeg, 112.0) / 9.0).pow(2))
        val suburbs = 0.12 + 0.1 * value(azDeg, 8, 141)
        return min(1.0, down + east + suburbs)
    }

    private class Builder {
        val start = ArrayList<Double>(); val height = ArrayList<Double>(); val building = ArrayList<Int>()
        val tint = ArrayList<Float>(); val lit = ArrayList<Float>(); val beacon = ArrayList<Boolean>()
        fun add(s: Double, h: Double, b: Int, t: Float, l: Float, beaconTop: Boolean = false) {
            start += s; height += h; building += b; tint += t; lit += l; beacon += beaconTop
        }
        fun build(storey: Double, bay: Double) = Skyline(start.toDoubleArray(), height.toDoubleArray(), building.toIntArray(),
            tint.toFloatArray(), lit.toFloatArray(), beacon.toBooleanArray(), storey, bay)
    }

    private fun makeSkyline(seed: Int, far: Boolean): Skyline {
        val b = Builder()
        var rng = seed.toLong()
        fun rnd(): Double {
            rng = (rng * 6364136223846793005L + 1442695040888963407L)
            return ((rng ushr 11) and 0xFFFFFFFFFFFFFL).toDouble() / (1L shl 52).toDouble()
        }
        var az = 0.0
        var id = 0
        while (az < 360.0) {
            val dens = cityDensity(az)
            id++
            val t = (0.82 + 0.36 * rnd()).toFloat()
            // Open ground, a park or a low row of houses between blocks.
            if (rnd() > 0.35 + 0.65 * dens) {
                val w = (if (far) 0.4 else 0.8) + 2.5 * rnd() * (1 - dens)
                val h = if (far) 0.12 + 0.08 * rnd() else 0.08 + 0.1 * rnd()
                b.add(az, h, id, t * 0.8f, if (rnd() < 0.5) 0.06f else 0f)
                az += w
                continue
            }
            val tall = dens * dens
            val h = if (far) 0.25 + (0.25 + 1.1 * tall) * (0.3 + 0.7 * rnd())
            else 0.2 + (0.25 + 2.9 * tall) * rnd().pow(1.6)
            val w = (if (far) 0.25 else 0.35) + (if (far) 0.7 else 1.3) * rnd() * (0.4 + 0.6 * (1 - tall))
            val lit = (0.12 + 0.3 * rnd()).toFloat()
            if (!far && h > 1.6 && w > 0.6 && rnd() < 0.8) {
                // A tower with set-backs, and on some a mast with a warning light.
                val s1 = w * (0.15 + 0.1 * rnd()); val s2 = w * (0.15 + 0.1 * rnd())
                b.add(az, h * 0.78, id, t * 0.92f, lit)
                b.add(az + s1, h, id, t, lit)
                if (rnd() < 0.6) {
                    val mid = az + s1 + (w - s1 - s2) * (0.3 + 0.4 * rnd())
                    val mw = 0.018 + 0.012 * rnd()
                    b.add(mid - mw, h + 0.25 + 0.5 * rnd(), id, t, 0f, beaconTop = true)
                    b.add(mid + mw, h, id, t, lit)
                }
                b.add(az + w - s2, h * 0.86, id, t * 0.95f, lit)
            } else {
                b.add(az, h, id, t, lit, beaconTop = !far && h > 1.4 && rnd() < 0.5)
            }
            az += w
        }
        // The last piece is cut off at 360 by Skyline.end, so the ring closes at north.
        return b.build(if (far) 0.034 else 0.05, if (far) 0.03 else 0.042)
    }

    val cityFar: Skyline by lazy { makeSkyline(9001, far = true) }
    val cityNear: Skyline by lazy { makeSkyline(4242, far = false) }

    // ------------------------------------------------------------------ tables

    /**
     * A silhouette function with a table of it at 0.05-degree steps, built on first use. Columns
     * coarser than the table read it instead of evaluating the function, which keeps wide views
     * cheap; zoomed-in views evaluate the function for full detail.
     */
    class Layer(private val f: (Double) -> Double) {
        @Volatile private var table: FloatArray? = null

        fun exact(azDeg: Double) = f(azDeg)

        fun at(azDeg: Double, step: Double): Double {
            if (step < TABLE_STEP * 2) return f(azDeg)
            val t = table ?: FloatArray(TABLE_N + 1) { f(it * TABLE_STEP).toFloat() }.also { table = it }
            val x = (((azDeg % 360.0) + 360.0) % 360.0) / TABLE_STEP
            val i = x.toInt().coerceIn(0, TABLE_N - 1)
            val u = (x - i).toFloat()
            return (t[i] + (t[i + 1] - t[i]) * u).toDouble()
        }
    }

    private const val TABLE_N = 7200
    private const val TABLE_STEP = 360.0 / TABLE_N

    val FOREST_RIDGE = Layer(::forestRidge)
    val FOREST_HILLS = Layer(::forestHills)
    val FOREST_TREES = Layer(::forestTrees)
    val MOUNTAIN_FAR = Layer(::mountainFar)
    val MOUNTAIN_MID = Layer(::mountainMid)
    val MOUNTAIN_NEAR = Layer(::mountainNear)
    val DESERT_FAR = Layer(::desertFar)
    val DESERT_MID = Layer(::desertMid)
    val DESERT_NEAR = Layer(::desertNear)

    // ------------------------------------------------------------------ summary

    private val tables = arrayOfNulls<FloatArray>(Landscape.entries.size)

    /**
     * The skyline from a table at 0.05-degree steps, built on first use: cheap enough to test
     * thousands of stars a frame against the scenery.
     */
    fun skylineFast(kind: Landscape, azDeg: Double): Double {
        val t = tables[kind.ordinal] ?: FloatArray(TABLE_N + 1) { skyline(kind, it * 360.0 / TABLE_N).toFloat() }
            .also { tables[kind.ordinal] = it }
        val x = (((azDeg % 360.0) + 360.0) % 360.0) * (TABLE_N / 360.0)
        val i = x.toInt().coerceIn(0, TABLE_N - 1)
        val f = (x - i).toFloat()
        return (t[i] + (t[i + 1] - t[i]) * f).toDouble()
    }

    /** Highest point of a landscape's skyline, degrees (a safe upper bound). */
    fun maxHeight(kind: Landscape): Double = when (kind) {
        Landscape.FOREST -> 3.8
        Landscape.MOUNTAINS -> 12.0
        Landscape.DESERT -> 3.2
        Landscape.CITY -> 4.6
        Landscape.OCEAN, Landscape.NONE_TRANSPARENT -> 0.0
    }

    fun skyline(kind: Landscape, azDeg: Double): Double = when (kind) {
        Landscape.FOREST -> max(max(forestHills(azDeg), forestTrees(azDeg)), forestRidge(azDeg))
        Landscape.MOUNTAINS -> max(max(mountainFar(azDeg), mountainMid(azDeg)), mountainNear(azDeg))
        Landscape.DESERT -> max(max(desertFar(azDeg), desertMid(azDeg)), desertNear(azDeg))
        Landscape.CITY -> max(cityFar.heightAt(azDeg), cityNear.heightAt(azDeg))
        Landscape.OCEAN, Landscape.NONE_TRANSPARENT -> 0.0
    }
}
