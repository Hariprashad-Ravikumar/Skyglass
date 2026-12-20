package io.github.hariprashadravikumar.skyglass.core.render

import io.github.hariprashadravikumar.skyglass.core.data.DeepSkyObject
import io.github.hariprashadravikumar.skyglass.core.data.DsoType
import io.github.hariprashadravikumar.skyglass.core.data.StarCatalog
import io.github.hariprashadravikumar.skyglass.core.math.toRad
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** How a deep sky object is drawn under its symbol. */
internal enum class LookKind { GALAXY, IRREGULAR, GLOBULAR, PLANETARY, EMISSION, REFLECTION, PLEIADES, CRAB, FILAMENTS, NONE }

/**
 * A procedural picture of one object, rendered once per resolution with north up and east to
 * the left, then turned on screen. The shape is kept as log2 intensity, normalised so the mean
 * over the catalogue outline is 1; [DeepSkyLook.tone] turns it into ARGB for a given gain without
 * any per-pixel maths beyond a table lookup, so twilight and zoom only re-tone, never re-render.
 */
internal class DsoImage(val obj: DeepSkyObject, val kind: LookKind, val seed: Int) {
    var res = 0
    var logI = FloatArray(0)
    var rgb = IntArray(0)
    var pixels = IntArray(0)
    /** log2 of the brightest pixel's intensity. */
    var logPeak = -100f
    var toneKey = Int.MIN_VALUE
    /** Set by the renderer from its own counter each time the pixels change. */
    var version = 0
    var lastUsed = 0L
    /** Stars that light a reflection nebula: x, y (image units) and weight per star. */
    var anchors: FloatArray? = null
}

/**
 * Stars of a cluster that the catalogue is too shallow to hold, in units of the semi-major axis
 * with north up (dy down is south, dx left is east), sorted from bright to faint.
 */
internal class ClusterStars(val dx: FloatArray, val dy: FloatArray, val mag: FloatArray, val color: ByteArray, val inner: FloatArray) {
    val size get() = mag.size
}

/** Effective shape of an object where the catalogue's outline would mislead a drawing. */
private class Shape(val major: Double, val minor: Double, val pa: Double)

internal object DeepSkyLook {
    /** Faintest magnitude in the bundled star catalogue; synthetic cluster stars start below it. */
    const val CATALOG_LIMIT = 8.0f

    private const val LOG_MIN = -18f
    private const val LOG_MAX = 10f
    private const val LUT_N = 2048
    private const val GAMMA = 0.62
    private const val PEAK_ALPHA = 0.9

    /** Tone curve: alpha (0..255) for log2(gain * intensity). Compresses bright cores softly. */
    private val lut = IntArray(LUT_N) { k ->
        val lg = LOG_MIN + (LOG_MAX - LOG_MIN) * k / (LUT_N - 1)
        val t = 2.0.pow(lg.toDouble())
        (PEAK_ALPHA * (1 - exp(-t.pow(GAMMA))) * 255).roundToInt()
    }

    fun alphaAt(log2t: Float): Float {
        val idx = ((log2t - LOG_MIN) * (LUT_N - 1) / (LOG_MAX - LOG_MIN)).toInt()
        if (idx < 0) return 0f
        return lut[min(idx, LUT_N - 1)] / 255f
    }

    // Reflection nebulae (blue starlight scattered by dust) among the catalogue's nebulae.
    private val reflection = setOf(
        "NGC 7023", "NGC 2068", "NGC 2071", "NGC 1999", "NGC 1973", "NGC 1975", "NGC 1977", "IC 4592",
        "IC 4604", "IC 4605", "IC 1287", "IC 444", "IC 447", "NGC 2247", "NGC 1555", "NGC 2182",
        "NGC 2282", "NGC 6590",
    )

    // Real sizes or orientations where the catalogue gives a default or a whole complex.
    private val shapes = mapOf(
        "NGC 6523" to Shape(45.0, 30.0, 90.0),   // Lagoon: long axis east-west
        "NGC 6611" to Shape(35.0, 28.0, 0.0),    // Eagle: the nebula, not the whole field
        "NGC 7000" to Shape(120.0, 100.0, 0.0),  // North America
        "NGC 6960" to Shape(70.0, 7.0, 12.0),    // Western Veil: one thin arc through 52 Cyg
        "NGC 6992" to Shape(60.0, 9.0, 160.0),   // Eastern Veil arc
    )

    fun kindOf(o: DeepSkyObject): LookKind = when (o.type) {
        DsoType.GALAXY -> if (o.id == "NGC 292") LookKind.IRREGULAR else LookKind.GALAXY
        DsoType.GLOBULAR_CLUSTER -> LookKind.GLOBULAR
        DsoType.PLANETARY_NEBULA -> LookKind.PLANETARY
        DsoType.NEBULA, DsoType.CLUSTER_NEBULA -> if (o.id in reflection) LookKind.REFLECTION else LookKind.EMISSION
        DsoType.SUPERNOVA_REMNANT -> if (o.majorArcmin > 30 || shapeOf(o).let { it.minor / it.major } < 0.3) LookKind.FILAMENTS else LookKind.CRAB
        DsoType.OPEN_CLUSTER -> if (o.id == "M45") LookKind.PLEIADES else LookKind.NONE
        else -> LookKind.NONE
    }

    private fun shapeOf(o: DeepSkyObject): Shape =
        shapes[o.id] ?: Shape(o.majorArcmin, if (o.minorArcmin > 0) o.minorArcmin else o.majorArcmin, o.positionAngle)

    /** Major axis in arcminutes as drawn (overrides included). */
    fun majorArcmin(o: DeepSkyObject) = shapes[o.id]?.major ?: o.majorArcmin

    /** Image half-width in units of the semi-major axis. */
    fun extent(kind: LookKind) = when (kind) {
        LookKind.GALAXY -> 1.3f
        LookKind.GLOBULAR -> 1.3f
        LookKind.PLANETARY -> 1.45f
        LookKind.FILAMENTS -> 1.15f
        else -> 1.2f
    }

    /**
     * Mean surface brightness over the catalogue outline in magnitudes per square arcsecond:
     * the object's light spread over its ellipse.
     */
    fun surfaceBrightness(o: DeepSkyObject): Double {
        val a = max(o.majorArcmin, 0.1)
        val b = if (o.minorArcmin > 0) o.minorArcmin else a
        return o.mag + 2.5 * log10(Math.PI / 4 * a * b * 3600.0)
    }

    /**
     * Magnitudes by which a cluster's catalogue brightness overstates its nebula: most of the
     * light of a cluster with nebula comes from its stars. The Orion Nebula is the exception.
     */
    fun nebulaOffset(o: DeepSkyObject) = if (o.type == DsoType.CLUSTER_NEBULA && o.id != "NGC 1976") 3.0 else 0.0

    /**
     * Surface brightness the picture is drawn at. For nebulae the catalogue magnitude often
     * belongs to the stars inside, so the result is held to the range real nebulae span.
     */
    fun drawnSurfaceBrightness(o: DeepSkyObject, kind: LookKind): Double {
        val sb = surfaceBrightness(o) + nebulaOffset(o)
        return when (kind) {
            // Hydrogen-alpha light records strongly in long exposures: half a magnitude of credit.
            LookKind.EMISSION -> sb.coerceIn(if (o.type == DsoType.CLUSTER_NEBULA && o.id != "NGC 1976") 22.5 else 20.0, 23.0) - 0.5
            LookKind.REFLECTION -> sb.coerceIn(22.0, 23.5)
            LookKind.PLEIADES -> 23.8
            LookKind.FILAMENTS -> sb.coerceIn(21.5, 23.5)
            else -> sb
        }
    }

    // ------------------------------------------------------------------ noise

    private fun hash(x: Int, y: Int, seed: Int): Int {
        var h = x * 374761393 + y * 668265263 + seed * 1442695041
        h = (h xor (h ushr 13)) * 1274126177
        return h xor (h ushr 16)
    }

    /** Smooth value noise in 0..1. Coordinates are offset so they stay positive. */
    fun noise(x0: Float, y0: Float, seed: Int): Float {
        val x = x0 + 4096f; val y = y0 + 4096f
        val xi = x.toInt(); val yi = y.toInt()
        val fx = x - xi; val fy = y - yi
        val ux = fx * fx * (3 - 2 * fx); val uy = fy * fy * (3 - 2 * fy)
        val a = (hash(xi, yi, seed) and 0xffff) / 65535f
        val b = (hash(xi + 1, yi, seed) and 0xffff) / 65535f
        val c = (hash(xi, yi + 1, seed) and 0xffff) / 65535f
        val d = (hash(xi + 1, yi + 1, seed) and 0xffff) / 65535f
        return (a + (b - a) * ux) + ((c + (d - c) * ux) - (a + (b - a) * ux)) * uy
    }

    /** Fractal sum of [octaves] noise layers, about 0..1 with mean 0.5. */
    fun fbm(x: Float, y: Float, seed: Int, octaves: Int = 5): Float {
        var sum = 0f; var amp = 0.5f; var norm = 0f
        var px = x; var py = y
        for (k in 0 until octaves) {
            sum += amp * noise(px, py, seed + k * 101)
            norm += amp
            // Rotate a little between octaves so the grid never lines up.
            val nx = px * 1.6f - py * 1.2f; val ny = px * 1.2f + py * 1.6f
            px = nx + 17.3f; py = ny + 5.1f
            amp *= 0.5f
        }
        return sum / norm
    }

    private fun smooth(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3 - 2 * t)
    }

    private fun mix(a: Int, b: Int, t: Float) = Colors.mix(a, b, t) and 0x00ffffff

    private class Rng(seed: Int) {
        private var s = seed.toLong() * 6364136223846793005L + 1442695040888963407L
        fun next(): Float {
            s = s * 6364136223846793005L + 1442695040888963407L
            return ((s ushr 40) and 0xffffff).toFloat() / 16777216f
        }
    }

    // ------------------------------------------------------------------ rendering

    /** Renders [img] at [res] x [res] pixels: fills its log intensity and colour per pixel. */
    fun render(img: DsoImage, res: Int) {
        val n = res * res
        if (img.logI.size < n) { img.logI = FloatArray(n); img.rgb = IntArray(n); img.pixels = IntArray(n) }
        val o = img.obj
        val shape = shapeOf(o)
        val q = (shape.minor / shape.major).toFloat().coerceIn(0.06f, 1f)
        val pa = shape.pa.toRad()
        // Unit vectors of the major and minor axes in image coordinates (north up, east left).
        val mx = -sin(pa).toFloat(); val my = -cos(pa).toFloat()
        val nx = -cos(pa).toFloat(); val ny = sin(pa).toFloat()
        val ext = extent(img.kind)
        val step = 2 * ext / res
        val inten = FloatArray(n)
        val rgb = img.rgb
        val shader = shaderFor(img, q, mx, my, nx, ny, step)
        var insideSum = 0.0; var insideN = 0; var allSum = 0.0
        var peak = 0f
        for (j in 0 until res) {
            val py = -ext + (j + 0.5f) * step
            for (i in 0 until res) {
                val px = -ext + (i + 0.5f) * step
                val k = j * res + i
                // Fade to nothing well inside the square so its edges never show.
                val v = shader.shade(px, py, k, rgb) * smooth(ext * 0.96f, ext * 0.74f, hypot(px, py))
                inten[k] = v
                val along = px * mx + py * my; val across = (px * nx + py * ny) / q
                if (along * along + across * across <= 1f) { insideSum += v; insideN++ }
                allSum += v
                if (v > peak) peak = v
            }
        }
        val mean = if (insideN > 8) insideSum / insideN else allSum / n
        val inv = if (mean > 0) (1.0 / mean).toFloat() else 1f
        val log2 = 1.0 / ln(2.0)
        for (k in 0 until n) {
            val v = inten[k] * inv
            img.logI[k] = if (v > 1e-6f) (ln(v.toDouble()) * log2).toFloat() else -100f
        }
        img.logPeak = if (peak > 0) (ln((peak * inv).toDouble()) * log2).toFloat() else -100f
        img.res = res
        img.toneKey = Int.MIN_VALUE
    }

    /** Writes ARGB pixels for the gain 2^[logGain]. */
    fun tone(img: DsoImage, logGain: Float) {
        val n = img.res * img.res
        val li = img.logI; val rgb = img.rgb; val px = img.pixels
        val scale = (LUT_N - 1) / (LOG_MAX - LOG_MIN)
        val off = (logGain - LOG_MIN) * scale
        for (k in 0 until n) {
            val idx = (li[k] * scale + off).toInt()
            val a = if (idx <= 0) 0 else lut[min(idx, LUT_N - 1)]
            px[k] = (a shl 24) or (rgb[k] and 0xffffff)
        }
    }

    private fun interface Shader {
        /** Intensity at image point (px, py) in semi-major units; writes the colour to rgb[k]. */
        fun shade(px: Float, py: Float, k: Int, rgb: IntArray): Float
    }

    private fun shaderFor(img: DsoImage, q: Float, mx: Float, my: Float, nx: Float, ny: Float, step: Float): Shader {
        val o = img.obj
        val r = Rng(img.seed)
        val seed = img.seed
        return when (img.kind) {
            LookKind.GALAXY -> galaxy(o, q, mx, my, nx, ny, step, r, seed)
            LookKind.IRREGULAR -> irregular(q, mx, my, nx, ny, seed)
            LookKind.GLOBULAR -> globular(q, mx, my, nx, ny, step, r, seed)
            LookKind.PLANETARY -> planetary(o, q, mx, my, nx, ny, r, seed)
            LookKind.EMISSION, LookKind.REFLECTION -> nebula(o, img.kind == LookKind.REFLECTION, q, mx, my, nx, ny, r, seed)
            LookKind.PLEIADES -> pleiades(img.anchors ?: FloatArray(0), seed)
            LookKind.CRAB -> crab(q, mx, my, nx, ny, seed)
            LookKind.FILAMENTS -> filaments(q, mx, my, nx, ny, seed)
            LookKind.NONE -> Shader { _, _, k, c -> c[k] = 0; 0f }
        }
    }

    // Elliptical and lenticular galaxies: smooth light with no disc structure.
    private val ellipticals = setOf(
        "NGC 221", "NGC 205", "NGC 4486", "NGC 4472", "NGC 4621", "NGC 4649", "NGC 4374", "NGC 4406",
        "NGC 4552", "NGC 3379", "NGC 4382", "NGC 3115", "NGC 185", "NGC 147",
        "NGC 5128", "NGC 1316", "NGC 4636", "NGC 1399", "NGC 3384", "NGC 5866",
    )

    private val GAL_CORE = Colors.rgb(255, 234, 204)
    private val GAL_DISK = Colors.rgb(206, 216, 255)
    private val GAL_LANE = Colors.rgb(196, 160, 132)
    private val GAL_KNOT = Colors.rgb(255, 150, 190)

    private fun galaxy(o: DeepSkyObject, q: Float, mx: Float, my: Float, nx: Float, ny: Float, step: Float, r: Rng, seed: Int): Shader {
        val sombrero = o.id == "NGC 4594"
        val elliptical = o.id in ellipticals
        val qd = if (sombrero) 0.13f else q
        val qb = if (sombrero) 0.64f else if (elliptical) q else min(1f, max(q * 1.35f, 0.6f))
        val h = if (elliptical) 0.16f else 0.25f + 0.04f * r.next()
        val bw = if (sombrero) 3.2f else if (elliptical) 1.6f else 0.6f + 0.7f * r.next()
        val bs = if (sombrero) 0.11f else if (elliptical) 0.06f else 0.045f
        // Spiral structure shows best face-on and fades as the disc tilts toward edge-on.
        val armAmp = if (sombrero || elliptical) 0f else 0.55f * smooth(0.3f, 0.75f, q)
        val pitch = (12f + 14f * r.next()).toDouble().toRad().let { 1f / kotlin.math.tan(it).toFloat() }
        val phase = r.next() * 6.283f
        // A dust lane along the major axis of edge-on discs, a little off centre toward the near side.
        val laneK = if (sombrero) 0.82f else if (o.id == "NGC 5128") 0.7f else if (elliptical) 0f else 0.6f * smooth(0.34f, 0.17f, q)
        val laneW = if (sombrero) 0.05f else max(0.022f, 0.2f * qd)
        val south = if (ny >= 0f) 1f else -1f
        val laneOff = if (sombrero) 0.045f * south else 0.12f * qd * south
        val minR = step * 0.5f
        val arcK = if (sombrero || elliptical) 0f else 0.38f * smooth(0.2f, 0.3f, q) * smooth(0.65f, 0.45f, q)
        val arcRadii = floatArrayOf(0.3f + 0.05f * r.next(), 0.5f + 0.05f * r.next(), 0.7f + 0.05f * r.next())
        val nearSign = if (r.next() < 0.5f) -1f else 1f
        return Shader { px, py, k, c ->
            val along = px * mx + py * my
            val across = px * nx + py * ny
            val rd = max(hypot(along, across / qd), minR)
            var disk = exp(-rd / h)
            var knots = 0f
            if (armAmp > 0f) {
                // Two logarithmic arms with narrow crests and dark gaps between them.
                val th = atan2(across / qd, along)
                val a = 0.5f + 0.5f * cos(2f * th - 2f * ln(rd + 0.05f) * pitch + phase + 0.6f * fbm(px * 3f, py * 3f, seed + 2, 2))
                val crest = a * a * a
                val amp = armAmp * smooth(0.1f, 0.3f, rd)
                disk *= (1f - amp) + amp * 2.6f * crest
                disk *= 0.78f + 0.44f * fbm(px * 8f, py * 8f, seed, 3)
                // Star-forming knots strung along the arms.
                knots = amp * crest * smooth(0.6f, 0.78f, fbm(px * 16f, py * 16f, seed + 9, 3))
                disk *= 1f + 0.8f * knots
            }
            val rb = max(hypot(along, across / qb), minR)
            val bulge = if (sombrero) 3.2f * exp(-rb / 0.08f) + 0.55f * exp(-rb / 0.2f)
                else bw * (exp(-rb / bs) + 0.3f * exp(-rb / (bs * 3.2f)))
            var v = disk + bulge
            if (arcK > 0f) {
                // Dust rings of a tilted disc show as dark arcs on its near side only.
                val near = smooth(0.0f, 0.25f * qd, across * nearSign)
                var ring = 0f
                val rw = rd + 0.08f * (fbm(px * 2.5f, py * 2.5f, seed + 6, 3) - 0.5f)
                for (rk in arcRadii) ring += exp(-((rw - rk) / 0.028f) * ((rw - rk) / 0.028f))
                v *= 1f - arcK * near * min(ring, 1f) * (0.5f + fbm(px * 5f, py * 5f, seed + 4, 3))
            }
            if (laneK > 0f) {
                val d = (across - laneOff) / laneW
                val lane = laneK * exp(-d * d) * smooth(1.05f, 0.45f, abs(along))
                v *= 1f - lane
                c[k] = mix(mix(GAL_DISK, GAL_CORE, bulge / (disk + bulge)), GAL_LANE, lane * 0.6f)
            } else {
                c[k] = mix(mix(GAL_DISK, GAL_CORE, (bulge / (disk + bulge)).pow(0.7f)), GAL_KNOT, min(0.6f, knots * 2f))
            }
            v
        }
    }

    private fun irregular(q: Float, mx: Float, my: Float, nx: Float, ny: Float, seed: Int): Shader {
        val base = Colors.rgb(226, 230, 250); val knot = Colors.rgb(255, 170, 190)
        return Shader { px, py, k, c ->
            val along = px * mx + py * my; val across = (px * nx + py * ny) / q
            val w = fbm(px * 1.7f, py * 1.7f, seed + 7, 4)
            val rr = hypot(along, across) * (0.75f + 0.55f * w)
            val env = smooth(1.05f, 0.15f, rr)
            val n = fbm(px * 4f, py * 4f, seed, 5)
            val knots = smooth(0.72f, 0.85f, fbm(px * 9f, py * 9f, seed + 3, 3))
            c[k] = mix(base, knot, knots * 0.5f)
            env * (0.25f + 1.4f * n * n) * (1f + 0.6f * exp(-rr * rr / 0.12f))
        }
    }

    private fun globular(q: Float, mx: Float, my: Float, nx: Float, ny: Float, step: Float, r: Rng, seed: Int): Shader {
        val rc = 0.07f + 0.08f * r.next()
        val rt = 1.2f
        val edge = 1f / sqrt(1f + (rt / rc) * (rt / rc))
        val core = Colors.rgb(255, 236, 204); val halo = Colors.rgb(224, 228, 246)
        val kq = max(q, 0.85f)
        val minR = step * 0.4f
        val maxK = (1f - edge) * (1f - edge)
        return Shader { px, py, k, c ->
            val along = px * mx + py * my; val across = (px * nx + py * ny) / kq
            val rr = max(hypot(along, across), minR)
            if (rr >= rt) { c[k] = halo; return@Shader 0f }
            val king = (1f / sqrt(1f + (rr / rc) * (rr / rc)) - edge).let { it * it }
            // Unresolved stars give the glow a fine grain.
            val grain = 0.78f + 0.44f * noise(px * 22f, py * 22f, seed)
            c[k] = mix(halo, core, (king / maxK).pow(0.35f))
            king * grain
        }
    }

    private val PN_INNER = Colors.rgb(118, 226, 214)
    private val PN_BLUE = Colors.rgb(150, 205, 255)
    private val PN_RIM = Colors.rgb(255, 112, 136)

    private fun planetary(o: DeepSkyObject, q0: Float, mx0: Float, my0: Float, nx0: Float, ny0: Float, r: Rng, seed: Int): Shader {
        // Most catalogue entries are round with no angle: give each a slight, fixed elongation.
        val tilt = r.next() * Math.PI.toFloat()
        val round = q0 > 0.97f
        val q = if (round) 0.8f + 0.17f * r.next() else q0
        val mx = if (round) -sin(tilt) else mx0; val my = if (round) -cos(tilt) else my0
        val nx = if (round) -cos(tilt) else nx0; val ny = if (round) sin(tilt) else ny0
        val rin = when (o.id) {
            "NGC 6720" -> 0.6f            // Ring Nebula
            "NGC 7293" -> 0.55f           // Helix
            "NGC 6853", "NGC 3587" -> 0f  // Dumbbell and Owl are filled
            else -> 0.25f + 0.35f * r.next()
        }
        val dumbbell = o.id == "NGC 6853"
        val owl = o.id == "NGC 3587"
        val blue = r.next() < 0.4f
        return Shader { px, py, k, c ->
            val along = px * mx + py * my; val across = (px * nx + py * ny) / q
            val rr = hypot(along, across)
            var lobe = 0f
            // Path length through a glowing shell between rin and 1; the hollow inside is dimmer
            // still, as the gas there is thinner.
            var v = sqrt(max(0f, 1f - rr * rr)) - sqrt(max(0f, rin * rin - rr * rr)) * 1.5f
            v = max(v, 0.12f * sqrt(max(0f, 1f - rr * rr)))
            v += 0.06f * exp(-((rr - 1f) / 0.2f).let { it * it })
            v *= 0.82f + 0.36f * fbm(px * 5f, py * 5f, seed, 4)
            if (dumbbell) {
                // The "apple core": a bright band across the middle, widening toward its ends.
                val wdt = 0.2f + 0.55f * abs(along)
                val band = exp(-(across / wdt) * (across / wdt))
                v *= 0.03f + band
                lobe = 1f - band
            }
            if (owl) {
                val e1 = (along - 0.3f) * (along - 0.3f) + across * across
                val e2 = (along + 0.3f) * (along + 0.3f) + across * across
                v *= 1f - 0.55f * (exp(-e1 / 0.025f) + exp(-e2 / 0.025f))
            }
            val inner = if (blue) PN_BLUE else PN_INNER
            c[k] = mix(inner, PN_RIM, max(0.75f * smooth(0.78f, 1.05f, rr), 0.55f * lobe))
            v
        }
    }

    private val HA_DEEP = Colors.rgb(226, 92, 122)
    private val HA_PINK = Colors.rgb(255, 158, 178)
    private val OIII = Colors.rgb(156, 214, 220)
    private val HOT_CORE = Colors.rgb(240, 236, 232)
    private val REF_DEEP = Colors.rgb(118, 148, 238)
    private val REF_LIGHT = Colors.rgb(188, 204, 250)

    private fun nebula(o: DeepSkyObject, refl: Boolean, q: Float, mx: Float, my: Float, nx: Float, ny: Float, r: Rng, seed: Int): Shader {
        val orion = o.id == "NGC 1976"
        val withCluster = o.type == DsoType.CLUSTER_NEBULA
        val coreW = if (orion) 2.6f else if (refl) 1.2f else if (withCluster) 0.8f else 0.5f + 0.4f * r.next()
        val coreS = if (orion) 0.17f else if (refl) 0.28f else 0.3f
        val lanes = if (refl) 0.3f else 0.7f
        val trifid = o.id == "NGC 6514"
        val rosette = o.id == "NGC 2238"
        val lagoon = o.id == "NGC 6523"
        val warp = 0.6f + 0.4f * r.next()
        // Where the light is centred: a little off the catalogue position, as real nebulae are.
        val cx = (r.next() - 0.5f) * 0.2f; val cy = (r.next() - 0.5f) * 0.2f
        return Shader { px, py, k, c ->
            val along = px * mx + py * my; val across = (px * nx + py * ny) / q
            val w1 = fbm(px * 1.4f, py * 1.4f, seed + 11, 4)
            val w2 = fbm(px * 1.4f + 5.2f, py * 1.4f + 1.3f, seed + 13, 4)
            val nn = fbm((px + warp * w1) * 2.4f, (py + warp * w2) * 2.4f, seed, 5)
            var rr = hypot(along, across)
            if (trifid) rr = hypot(px, py - 0.15f) / 0.62f
            val rc = hypot(px - cx, py - cy)
            // Irregular outline: the distance is stretched by a slow noise field.
            val edge = rr * (0.7f + 0.65f * w1)
            val env = exp(-(edge / 0.62f) * (edge / 0.62f)) * smooth(1.15f, 0.7f, edge)
            var v = env * (0.3f + 2.2f * nn * nn * nn) + coreW * exp(-(rc / coreS) * (rc / coreS)) * (0.55f + nn) * smooth(1f, 0.3f, edge)
            // Dust in front of the glow: soft dark patches, stretched by the same warp so they
            // follow the nebula's streams instead of tracing contour lines.
            val dust = fbm((px + 0.8f * w2) * 3.2f, (py - 0.8f * w1) * 3.2f, seed + 29, 4)
            v *= 1f - lanes * smooth(0.56f, 0.72f, dust)
            var ref = 0f
            if (orion) {
                // The dark bay north-east of the Trapezium that splits off M43.
                val bx = px + 0.07f; val by = py + 0.16f
                v *= 1f - 0.65f * exp(-(bx * bx * 2.2f + by * by * 6f) / 0.01f)
            }
            if (trifid) {
                // Three dark lanes meeting near the centre, and the blue reflection lobe to the north.
                val th = atan2(py - 0.15f, px)
                var dark = 0f
                for (a in floatArrayOf(-1.75f, 0.35f, 2.45f)) {
                    var dth = abs(th - a); if (dth > Math.PI.toFloat()) dth = 2 * Math.PI.toFloat() - dth
                    val dist = dth * rr * 0.62f
                    dark = max(dark, exp(-(dist / 0.045f) * (dist / 0.045f)) * smooth(0.03f, 0.2f, rr))
                }
                v *= 1f - 0.8f * dark
                val nr = hypot(px * 1.1f, py + 0.62f) / 0.45f
                ref = 0.3f * exp(-nr * nr * (0.8f + 0.5f * w2)) * (0.5f + nn)
                v += ref
            }
            if (rosette) v *= smooth(0.15f, 0.45f, rr)
            if (lagoon) {
                // The lagoon itself: a dark channel curving across the brighter western half.
                val d = (px * 0.35f + py + 0.06f - 0.25f * px * px) / 0.06f
                v *= 1f - 0.6f * exp(-d * d) * smooth(0.9f, 0.3f, abs(px + 0.15f))
            }
            c[k] = if (refl) {
                mix(REF_DEEP, REF_LIGHT, smooth(0.3f, 2.5f, v))
            } else {
                val oiii = smooth(0.58f, 0.8f, w2) * 0.3f
                var col = mix(mix(HA_DEEP, HA_PINK, smooth(0.2f, 2.5f, v)), OIII, oiii)
                if (orion) col = mix(col, HOT_CORE, smooth(1.0f, 3.0f, v) * 0.8f)
                if (ref > 0f) col = mix(col, REF_DEEP, (ref / (v + 1e-4f)).coerceIn(0f, 1f))
                col
            }
            v
        }
    }

    /**
     * Catalogue stars brighter than [maxMag] within the object's outline, as offsets in units of
     * the semi-major axis with north up and east left, each with a weight from its brightness.
     */
    fun anchorsFor(o: DeepSkyObject, stars: StarCatalog, maxMag: Float): FloatArray {
        val a = shapeOf(o).major / 2 / 60 * Math.PI / 180
        val ra = o.raDeg.toRad(); val dec = o.decDeg.toRad()
        val ex = -sin(ra); val ey = cos(ra)
        val nx = -sin(dec) * cos(ra); val ny = -sin(dec) * sin(ra); val nz = cos(dec)
        val cx = cos(dec) * cos(ra); val cy = cos(dec) * sin(ra); val cz = sin(dec)
        val xyz = stars.xyz
        val out = ArrayList<Float>()
        val r = Rng(o.id.hashCode())
        for (i in 0 until stars.size) {
            val m = stars.mag[i]
            if (m > maxMag) break
            val x = xyz[i * 3].toDouble(); val y = xyz[i * 3 + 1].toDouble(); val z = xyz[i * 3 + 2].toDouble()
            if (x * cx + y * cy + z * cz < cos(a * 1.3)) continue
            val xi = (x * ex + y * ey) / a
            val eta = (x * nx + y * ny + z * nz) / a
            out += (-xi).toFloat(); out += (-eta).toFloat()
            out += (10.0.pow(-0.4 * (m - 4.0)) * (0.4 + 1.2 * r.next())).toFloat()
        }
        return out.toFloatArray()
    }

    private fun pleiades(anchors: FloatArray, seed: Int): Shader {
        // Dust drifting through the cluster: streaks run along one direction across the field.
        val ang = 0.65f
        val ca = cos(ang); val sa = sin(ang)
        val n = anchors.size / 3
        return Shader { px, py, k, c ->
            var v = 0f
            for (i in 0 until n) {
                val dx = px - anchors[i * 3]; val dy = py - anchors[i * 3 + 1]
                val d2 = dx * dx + dy * dy
                if (d2 > 0.16f) continue
                v += anchors[i * 3 + 2] * exp(-sqrt(d2) / 0.07f)
            }
            if (v > 0f) {
                val u = px * ca + py * sa; val w = -px * sa + py * ca
                val streak = fbm(u * 2.2f, w * 11f, seed, 4)
                val clump = fbm(px * 3f, py * 3f, seed + 5, 3)
                v *= (0.25f + 1.6f * streak * streak) * (0.5f + clump)
            }
            c[k] = mix(REF_DEEP, REF_LIGHT, smooth(0.3f, 3f, v))
            v
        }
    }

    private fun crab(q: Float, mx: Float, my: Float, nx: Float, ny: Float, seed: Int): Shader {
        val synch = Colors.rgb(206, 216, 255); val fil = Colors.rgb(250, 136, 104)
        return Shader { px, py, k, c ->
            val along = px * mx + py * my; val across = (px * nx + py * ny) / q
            val w = fbm(px * 2.5f, py * 2.5f, seed + 5, 3)
            val rr = hypot(along, across) * (0.8f + 0.4f * w)
            val env = smooth(1.02f, 0.6f, rr)
            val s = max(0f, 1f - rr * rr) * 1.0f
            val f = (1f - abs(2f * fbm(px * 4.5f + w, py * 4.5f, seed, 4) - 1f)).pow(4f) * (0.4f + rr)
            c[k] = mix(synch, fil, (f / (f + s + 1e-4f)).coerceIn(0f, 1f))
            env * (0.7f * s + 1.3f * f)
        }
    }

    private fun filaments(q: Float, mx: Float, my: Float, nx: Float, ny: Float, seed: Int): Shader {
        val red = Colors.rgb(255, 104, 116); val teal = Colors.rgb(124, 220, 232)
        val ring = q > 0.5f
        return Shader { px, py, k, c ->
            val along = px * mx + py * my; val across0 = px * nx + py * ny
            val band = if (ring) {
                val rr = hypot(along, across0 / q)
                exp(-((rr - 0.85f) / 0.12f).let { it * it }) * 0.7f + 0.15f * smooth(1f, 0.6f, rr)
            } else {
                // A thin arc bowed a little to one side.
                val across = (across0 - 1.6f * q * along * along) / q
                exp(-(across / 0.55f) * (across / 0.55f)) * smooth(1.02f, 0.7f, abs(along))
            }
            val f = (1f - abs(2f * fbm(px * 6f, py * 6f, seed, 5) - 1f)).pow(5f)
            val g = (1f - abs(2f * fbm(px * 3f + 9f, py * 3f, seed + 3, 4) - 1f)).pow(3f)
            c[k] = mix(red, teal, smooth(0.45f, 0.65f, fbm(px * 2f, py * 2f, seed + 8, 3)))
            band * (0.15f + 1.2f * f + 0.6f * g)
        }
    }

    // ------------------------------------------------------------------ cluster stars

    /** Faint members of a cluster, deterministic per object, or null for other kinds. */
    fun clusterStars(o: DeepSkyObject, seed: Int): ClusterStars? {
        val r = Rng(seed * 31 + 7)
        val shape = shapeOf(o)
        val q = (shape.minor / shape.major).toFloat().coerceIn(0.5f, 1f)
        val pa = shape.pa.toRad()
        val mx = -sin(pa).toFloat(); val my = -cos(pa).toFloat()
        val nx = -cos(pa).toFloat(); val ny = sin(pa).toFloat()
        val glob = o.type == DsoType.GLOBULAR_CLUSTER
        val n: Int; val m0: Float; val mEnd: Float; val beta: Float
        when (o.type) {
            DsoType.GLOBULAR_CLUSTER -> {
                // The brightest giants of a globular sit about six magnitudes below its total.
                m0 = max(CATALOG_LIMIT, o.mag.toFloat() + 6f); mEnd = m0 + 3.5f; beta = 0.3f
                n = (300 * 10.0.pow(0.2 * (6.5 - o.mag)) * sqrt(o.majorArcmin / 10)).roundToInt().coerceIn(120, 1000)
            }
            DsoType.OPEN_CLUSTER, DsoType.CLUSTER_NEBULA -> {
                if (o.majorArcmin > 60 || o.majorArcmin <= 0) return null
                m0 = max(CATALOG_LIMIT, o.mag.toFloat() + 1f); mEnd = 15f; beta = 0.2f
                // Bright clusters owe much of their light to a few stars the catalogue already has.
                val k = if (o.type == DsoType.CLUSTER_NEBULA) 0.35 else 1.0
                n = (k * 40 * 10.0.pow(0.2 * (10 - max(o.mag, 5.5))) * sqrt(o.majorArcmin / 10)).roundToInt().coerceIn(12, 600)
            }
            else -> return null
        }
        val span = 10f.pow(beta * (mEnd - m0)) - 1f
        val dx = FloatArray(n); val dy = FloatArray(n); val mag = FloatArray(n); val col = ByteArray(n); val inner = FloatArray(n)
        for (i in 0 until n) {
            val u = (i + r.next()) / n
            mag[i] = m0 + log10(1f + u * span) / beta
            val rad = if (glob) {
                // Plummer sphere, cut at the tidal edge.
                var x = 2f
                var tries = 0
                while (x > 1.15f && tries < 6) {
                    val v = max(r.next(), 1e-3f)
                    x = 0.3f / sqrt(max(v.pow(-2f / 3f) - 1f, 1e-4f))
                    tries++
                }
                min(x, 1.15f)
            } else 0.97f * r.next().pow(0.8f)
            val t = r.next() * 6.2832f
            val along = rad * cos(t); val across = rad * sin(t) * q
            dx[i] = along * mx + across * nx; dy[i] = along * my + across * ny
            inner[i] = rad
            col[i] = if (glob) (if (r.next() < 0.6f) 2 else 1).toByte() else (if (r.next() < 0.2f) 1 else 0).toByte()
        }
        return ClusterStars(dx, dy, mag, col, inner)
    }
}
