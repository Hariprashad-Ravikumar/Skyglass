package io.github.hariprashadravikumar.skyglass.core.render

import io.github.hariprashadravikumar.skyglass.core.astro.SolarBody
import io.github.hariprashadravikumar.skyglass.core.math.Vec3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The planets that [BodySurface.renderPlanet] can draw, with the numbers the sphere renderer needs.
 *
 * Pole directions are the IAU J2000 values (rounded), so the renderer can find where the north pole
 * points on screen. Flattening is (equatorial - polar) / equatorial radius.
 */
enum class PlanetKind(
    val poleRaDeg: Double,
    val poleDecDeg: Double,
    val flattening: Double,
    /** Minnaert exponent: 1 is a plain Lambert sphere, smaller values give a flatter looking disk. */
    internal val minnaertK: Double,
) {
    MERCURY(281.01, 61.42, 0.0, 1.0),
    VENUS(272.76, 67.16, 0.0, 0.62),
    MARS(317.68, 52.89, 0.0059, 0.74),
    JUPITER(268.06, 64.50, 0.0649, 0.88),
    SATURN(40.59, 83.54, 0.0980, 0.90),
    URANUS(257.31, -15.18, 0.0229, 0.98),
    NEPTUNE(299.36, 43.46, 0.0171, 0.95);

    companion object {
        fun of(body: SolarBody): PlanetKind? = when (body) {
            SolarBody.MERCURY -> MERCURY
            SolarBody.VENUS -> VENUS
            SolarBody.MARS -> MARS
            SolarBody.JUPITER -> JUPITER
            SolarBody.SATURN -> SATURN
            SolarBody.URANUS -> URANUS
            SolarBody.NEPTUNE -> NEPTUNE
            else -> null
        }
    }
}

/**
 * Renders the Moon and the planets as small shaded spheres into ARGB pixel arrays.
 *
 * Every surface comes from an original, procedurally generated map in body coordinates
 * (latitude and east longitude). The maps are made once, lazily, from fixed seeds, so the
 * pictures are the same on every run. After that a frame only costs one pass over the output
 * pixels.
 *
 * Image frame used by every parameter here: x to the right, y down, z toward the viewer.
 * Screen angles follow atan2(dy, dx) in that frame, so an angle of -PI/2 points straight up.
 *
 * Output pixels are plain (not premultiplied) ARGB. Alpha is 0 outside the disk and fades over
 * one pixel at the limb so the edge is smooth.
 */
object BodySurface {

    /** System II longitude (degrees west) of the Great Red Spot. It drifts; this is a 2026 estimate. */
    const val GREAT_RED_SPOT_SYSTEM_II_DEG = 70.0

    private const val MOON_RADIUS_KM = 1737.4
    private const val MERCURY_RADIUS_KM = 2439.7

    private val moonMap by lazy { MoonMapBuilder.build() }
    private val planetMaps = PlanetKind.entries.map { kind -> lazy { PlanetMapBuilder.build(kind) } }

    /** Builds every surface map now. Call it once from a background thread to avoid a first-frame stall. */
    /** True once every surface map exists, so drawing a body never has to build one. */
    @Volatile var isReady = false
        private set

    fun warmUp() {
        moonMap
        for (k in PlanetKind.entries) planetMap(k)
        isReady = true
    }

    private fun planetMap(kind: PlanetKind): SurfaceMap = planetMaps[kind.ordinal].value

    /**
     * Light direction in the image frame for a body whose Sun lies toward screen angle
     * [screenAngleRad] (atan2 of the on-screen offset from the body toward the Sun) and whose
     * Sun-body-observer angle is [phaseAngleDeg] (0 at full, 180 at new).
     */
    fun sunDirection(screenAngleRad: Double, phaseAngleDeg: Double): Vec3 {
        val g = Math.toRadians(phaseAngleDeg)
        return Vec3(sin(g) * cos(screenAngleRad), sin(g) * sin(screenAngleRad), cos(g))
    }

    /**
     * Sub-observer point of a rotating body, from its IAU rotation elements.
     *
     * [towardObserver] is the J2000 unit vector from the body to the observer, [spinDeg] the IAU
     * prime meridian angle W. Returns latitude and west longitude in degrees, which is what
     * [renderPlanet] takes as subObserverLatDeg and centralMeridianDeg.
     */
    fun subObserverPoint(poleRaDeg: Double, poleDecDeg: Double, spinDeg: Double, towardObserver: Vec3): DoubleArray {
        val a = Math.toRadians(poleRaDeg); val d = Math.toRadians(poleDecDeg)
        val px = cos(d) * cos(a); val py = cos(d) * sin(a); val pz = sin(d)
        // Ascending node of the body's equator on the J2000 equator.
        val nx = -sin(a); val ny = cos(a); val nz = 0.0
        // Completes the right-handed frame (node, q, pole).
        val qx = py * nz - pz * ny; val qy = pz * nx - px * nz; val qz = px * ny - py * nx
        val o = towardObserver
        val lat = Math.toDegrees(kotlin.math.asin((o.x * px + o.y * py + o.z * pz).coerceIn(-1.0, 1.0)))
        val phi = Math.toDegrees(atan2(o.x * qx + o.y * qy + o.z * qz, o.x * nx + o.y * ny + o.z * nz))
        var west = (spinDeg - phi) % 360.0
        if (west < 0) west += 360.0
        return doubleArrayOf(lat, west)
    }

    /** Jupiter's System II prime meridian angle W (IAU) for [daysSinceJ2000] (TT days from J2000.0). */
    fun jupiterSystemIISpinDeg(daysSinceJ2000: Double): Double = (43.3 + 870.270 * daysSinceJ2000) % 360.0

    /**
     * Renders the Moon.
     *
     * @param size output width and height in pixels; the disk fills the square.
     * @param sunDirection unit vector toward the Sun in the image frame (see [sunDirection]).
     * @param librationLatDeg selenographic latitude of the sub-Earth point (Astronomy Engine elat).
     * @param librationLonDeg selenographic east longitude of the sub-Earth point (Astronomy Engine elon).
     * @param northAngleRad screen angle toward lunar north; -PI/2 means north is straight up.
     * @param earthshine 0 for none, 1 for the strongest (thin crescent on a dark sky).
     * @param darkSideAlpha alpha of the unlit part; 1 keeps it opaque, 0 lets a daytime sky show through.
     * @param out optional array of size*size to reuse.
     */
    fun renderMoon(
        size: Int,
        sunDirection: Vec3,
        librationLatDeg: Double,
        librationLonDeg: Double,
        northAngleRad: Double,
        earthshine: Float,
        darkSideAlpha: Float = 1f,
        out: IntArray? = null,
    ): IntArray {
        require(size > 0) { "size must be positive" }
        val dst = if (out != null && out.size >= size * size) out else IntArray(size * size)
        val g = acos(sunDirection.z.coerceIn(-1.0, 1.0))
        // Mild phase law: brightness per lit area falls slowly away from full, with a small opposition surge.
        val gain = (1.0 - 0.30 * g / PI) * (1.0 + 0.05 * exp(-g / 0.08)) * 1.02
        val es = earthshine.toDouble().coerceIn(0.0, 1.0) * 0.022
        // Near full the Moon shows almost no relief (Lommel-Seeliger dominates); toward the
        // quarters the Lambert part and the grazing light bring craters and mountains out.
        val lw = 0.97 - 0.30 * g / PI
        val relief = 1.7 * (0.15 + 0.85 * sstep(0.08, 1.0, g))
        renderSphere(
            moonMap, size, dst, sunDirection.x, sunDirection.y, sunDirection.z,
            northAngleRad, librationLatDeg, librationLonDeg, 0.0,
            lunar = true, minnaertK = 1.0, lunarWeight = lw, gain = gain, relief = relief, limbDark = 0.16,
            earthshine = es, esR = 0.80, esG = 0.88, esB = 1.0,
            haze = 0.0, hzR = 0.0, hzG = 0.0, hzB = 0.0,
            darkSideAlpha = darkSideAlpha.toDouble().coerceIn(0.0, 1.0),
        )
        return dst
    }

    /**
     * Darkens a rendered Moon image ([pixels], [size] square, as from [renderMoon]) for a lunar
     * eclipse. Lengths are in Moon radii in the image frame (x right, y down): the shadow centre
     * sits at ([shadowX], [shadowY]) from the disk centre, with umbra radius [umbra] and penumbra
     * radius [penumbra].
     *
     * In the penumbra each point keeps the fraction of the Sun's disk it still sees, compressed
     * the way the eye sees it, so the darkening is gentle at first and deep near the umbra. Inside the umbra
     * only sunlight bent through the Earth's atmosphere arrives: a copper red that is brightest at
     * the umbra's edge, darker toward its centre, with a faint blue fringe from ozone at the edge.
     * [umbraGain] scales that red light (1 in totality; lower while part of the Moon is sunlit, as
     * the eye then sees the umbra as much darker).
     */
    fun shadeLunarEclipse(pixels: IntArray, size: Int, shadowX: Double, shadowY: Double, umbra: Double, penumbra: Double, umbraGain: Double) {
        if (penumbra <= umbra || umbra <= 0.0) return
        val center = size * 0.5
        val inv = 1.0 / max(0.5, size * 0.5 - 0.5)
        val width = penumbra - umbra
        val g = umbraGain
        for (py in 0 until size) {
            val ey = (py + 0.5 - center) * inv - shadowY
            val row = py * size
            for (px in 0 until size) {
                val c = pixels[row + px]
                if (c ushr 24 == 0) continue
                val ex = (px + 0.5 - center) * inv - shadowX
                val dist = sqrt(ex * ex + ey * ey)
                if (dist >= penumbra) continue
                val sun = io.github.hariprashadravikumar.skyglass.core.astro.LunarShadow.penumbraLight((dist - umbra) / width)
                val lit = sun.pow(1.0 / 3.0)
                val rho = min(dist / umbra, 1.0)
                // Copper red, from a dark core to a brighter, more orange edge.
                val k = rho * rho * rho
                var ur = (0.12 + 0.52 * k) * g
                var ug = (0.028 + 0.20 * k) * g
                var ub = (0.014 + 0.07 * k) * g
                val fringe = exp(-((rho - 0.975) / 0.035).let { it * it }) * g
                ug += 0.035 * fringe; ub += 0.05 * fringe
                ur = lit + (1 - lit) * ur
                ug = lit + (1 - lit) * ug
                ub = lit + (1 - lit) * ub
                val r = ((c shr 16) and 255) * ur
                val gg = ((c shr 8) and 255) * ug
                val b = (c and 255) * ub
                pixels[row + px] = (c and -0x1000000) or
                    (min(255, (r + 0.5).toInt()) shl 16) or (min(255, (gg + 0.5).toInt()) shl 8) or min(255, (b + 0.5).toInt())
            }
        }
    }

    /**
     * Renders a planet globe (Saturn without its rings).
     *
     * @param kind which planet.
     * @param size output width and height in pixels; the equatorial diameter fills the square.
     * @param sunDirection unit vector toward the Sun in the image frame (see [sunDirection]).
     * @param northAngleRad screen angle toward the planet's north pole; -PI/2 means up.
     * @param phaseAware when false the globe is lit from the viewer (fully lit, limb darkening only).
     * @param centralMeridianDeg west longitude of the disk centre (System II for Jupiter).
     * @param subObserverLatDeg planetographic latitude of the disk centre (for Saturn this is the ring tilt).
     * @param greatRedSpotLonDeg System II longitude of the Great Red Spot, Jupiter only.
     * @param darkSideAlpha alpha of the unlit part; 1 keeps it opaque.
     * @param out optional array of size*size to reuse.
     */
    fun renderPlanet(
        kind: PlanetKind,
        size: Int,
        sunDirection: Vec3,
        northAngleRad: Double,
        phaseAware: Boolean = true,
        centralMeridianDeg: Double = 0.0,
        subObserverLatDeg: Double = 0.0,
        greatRedSpotLonDeg: Double = GREAT_RED_SPOT_SYSTEM_II_DEG,
        darkSideAlpha: Float = 1f,
        out: IntArray? = null,
    ): IntArray {
        require(size > 0) { "size must be positive" }
        val dst = if (out != null && out.size >= size * size) out else IntArray(size * size)
        val lx = if (phaseAware) sunDirection.x else 0.0
        val ly = if (phaseAware) sunDirection.y else 0.0
        val lz = if (phaseAware) sunDirection.z else 1.0
        // Texture longitudes are east longitudes; the Jupiter map is built with the Red Spot at 0.
        var centerEast = -centralMeridianDeg
        if (kind == PlanetKind.JUPITER) centerEast += greatRedSpotLonDeg
        val map = planetMap(kind)
        val (haze, hr, hg, hb) = when (kind) {
            PlanetKind.MARS -> Haze(0.10, 0.75, 0.82, 1.0)
            PlanetKind.VENUS -> Haze(0.05, 1.0, 0.97, 0.9)
            else -> Haze(0.0, 0.0, 0.0, 0.0)
        }
        renderSphere(
            map, size, dst, lx, ly, lz,
            northAngleRad, subObserverLatDeg, centerEast, kind.flattening,
            lunar = kind == PlanetKind.MERCURY, minnaertK = kind.minnaertK, lunarWeight = 0.75, limbDark = 0.1,
            gain = if (kind == PlanetKind.MERCURY) 1.05 else 1.0,
            relief = if (kind == PlanetKind.MERCURY) 2.0 else 0.0,
            earthshine = 0.0, esR = 0.0, esG = 0.0, esB = 0.0,
            haze = haze, hzR = hr, hzG = hg, hzB = hb,
            darkSideAlpha = darkSideAlpha.toDouble().coerceIn(0.0, 1.0),
        )
        return dst
    }

    private data class Haze(val s: Double, val r: Double, val g: Double, val b: Double)

    // ------------------------------------------------------------------ sphere sampler

    private fun renderSphere(
        map: SurfaceMap, size: Int, out: IntArray,
        lightX: Double, lightY: Double, lightZ: Double,
        northAngle: Double, subLatDeg: Double, centerLonDeg: Double, flattening: Double,
        lunar: Boolean, minnaertK: Double, lunarWeight: Double, gain: Double, relief: Double, limbDark: Double,
        earthshine: Double, esR: Double, esG: Double, esB: Double,
        haze: Double, hzR: Double, hzG: Double, hzB: Double,
        darkSideAlpha: Double,
    ) {
        val w = map.w; val h = map.h
        val rgb = map.rgb
        val gE = map.gradE; val gN = map.gradN
        val useRelief = relief > 0.0 && gE != null && gN != null

        val center = size * 0.5
        val radius = max(0.5, size * 0.5 - 0.5)
        val inv = 1.0 / radius

        // Work in a right-handed frame (x right, y up, z toward the viewer).
        var lx = lightX; var ly = -lightY; var lz = lightZ
        val ll = sqrt(lx * lx + ly * ly + lz * lz)
        if (ll > 1e-12) { lx /= ll; ly /= ll; lz /= ll } else { lx = 0.0; ly = 0.0; lz = 1.0 }

        val ca = cos(northAngle); val sa = sin(northAngle)
        val upX = ca; val upY = -sa                     // projected north on screen
        val b = Math.toRadians(subLatDeg)
        val cb = cos(b); val sb = sin(b)
        val pX = upX * cb; val pY = upY * cb; val pZ = sb            // rotation axis
        val xX = -upX * sb; val xY = -upY * sb; val xZ = cb          // body x axis at the central meridian
        val yX = pY * xZ - pZ * xY; val yY = pZ * xX - pX * xZ; val yZ = pX * xY - pY * xX // east
        val lon0 = Math.toRadians(centerLonDeg)

        val oblate = flattening > 0.0
        val q = if (oblate) sqrt((1 - flattening) * (1 - flattening) * cb * cb + sb * sb) else 1.0
        val invQ = 1.0 / q

        val twoPi = 2.0 * PI
        val k = minnaertK
        val kMinus = k - 1.0
        val lw = lunarWeight

        var idx = 0
        for (py in 0 until size) {
            val ey = (py + 0.5 - center) * inv
            for (px in 0 until size) {
                val ex = (px + 0.5 - center) * inv
                var dx = ex; var dy = ey
                if (oblate) {
                    val t = (ex * ca + ey * sa) * invQ
                    val s = -ex * sa + ey * ca
                    dx = -s * sa + t * ca
                    dy = s * ca + t * sa
                }
                val rr = dx * dx + dy * dy
                val rho = sqrt(rr)
                val edgePx = if (oblate) {
                    if (rho > 1e-9) (1.0 / rho - 1.0) * sqrt(ex * ex + ey * ey) * radius else radius
                } else (1.0 - rho) * radius
                val cov = edgePx + 0.5
                if (cov <= 0.0) { out[idx++] = 0; continue }
                val coverage = if (cov > 1.0) 1.0 else cov

                var ux = dx; var uy = dy; var r2 = rr
                if (r2 > 0.9995) { val f = sqrt(0.9995 / r2); ux *= f; uy *= f; r2 = 0.9995 }
                val sx = ux; val sy = -uy; val sz = sqrt(1.0 - r2)

                // Body coordinates of the surface point.
                val zb = sx * pX + sy * pY + sz * pZ
                val xb = sx * xX + sy * xY + sz * xZ
                val yb = sx * yX + sy * yY + sz * yZ
                val lat = fastAtan2(zb, sqrt(xb * xb + yb * yb))
                var u = (lon0 + fastAtan2(yb, xb)) / twoPi + 0.5
                u -= floor(u)

                // Bilinear texture lookup with wrap in longitude.
                val fu = u * w - 0.5
                var i0 = floor(fu).toInt()
                val tx = fu - i0
                if (i0 < 0) i0 += w
                var i1 = i0 + 1
                if (i1 >= w) i1 -= w
                val fv = (0.5 - lat / PI) * h - 0.5
                var j0 = floor(fv).toInt()
                var ty = fv - j0
                if (j0 < 0) { j0 = 0; ty = 0.0 }
                var j1 = j0 + 1
                if (j1 >= h) { j1 = h - 1; if (j0 > h - 1) j0 = h - 1 }
                val a00 = j0 * w + i0; val a10 = j0 * w + i1; val a01 = j1 * w + i0; val a11 = j1 * w + i1
                val c00 = rgb[a00]; val c10 = rgb[a10]; val c01 = rgb[a01]; val c11 = rgb[a11]
                val w00 = (1 - tx) * (1 - ty); val w10 = tx * (1 - ty); val w01 = (1 - tx) * ty; val w11 = tx * ty
                val ar = (((c00 shr 16) and 255) * w00 + ((c10 shr 16) and 255) * w10 +
                    ((c01 shr 16) and 255) * w01 + ((c11 shr 16) and 255) * w11) * (1.0 / 255.0)
                val ag = (((c00 shr 8) and 255) * w00 + ((c10 shr 8) and 255) * w10 +
                    ((c01 shr 8) and 255) * w01 + ((c11 shr 8) and 255) * w11) * (1.0 / 255.0)
                val ab = ((c00 and 255) * w00 + (c10 and 255) * w10 +
                    (c01 and 255) * w01 + (c11 and 255) * w11) * (1.0 / 255.0)

                // Surface normal, tilted by the height map where there is one.
                var nx = sx; var ny = sy; var nz = sz
                if (useRelief) {
                    var ge = gE!![a00] * w00 + gE[a10] * w10 + gE[a01] * w01 + gE[a11] * w11
                    var gn = gN!![a00] * w00 + gN[a10] * w10 + gN[a01] * w01 + gN[a11] * w11
                    // Cap the tilt so steep spots shade dark without flipping to black speckles.
                    val gm = sqrt(ge * ge + gn * gn) * relief
                    if (gm > 0.7) { val f = 0.7 / gm; ge *= f; gn *= f }
                    // East tangent = axis x point; north tangent = point x east.
                    var etx = pY * sz - pZ * sy; var ety = pZ * sx - pX * sz; var etz = pX * sy - pY * sx
                    val el = sqrt(etx * etx + ety * ety + etz * etz)
                    if (el > 1e-6) {
                        etx /= el; ety /= el; etz /= el
                        val ntx = sy * etz - sz * ety; val nty = sz * etx - sx * etz; val ntz = sx * ety - sy * etx
                        // Fade the relief out at the limb, where it would only add noise.
                        val rs = relief * smooth01((sz - 0.06) * 3.5)
                        nx = sx - rs * (ge * etx + gn * ntx)
                        ny = sy - rs * (ge * ety + gn * nty)
                        nz = sz - rs * (ge * etz + gn * ntz)
                        val nl = 1.0 / sqrt(nx * nx + ny * ny + nz * nz)
                        nx *= nl; ny *= nl; nz *= nl
                    }
                }
                val mu0 = nx * lx + ny * ly + nz * lz
                val mu = if (nz > 0.03) nz else 0.03
                var shade = 0.0
                if (mu0 > 0.0) {
                    shade = if (lunar) {
                        (lw * 2.0 * mu0 / (mu0 + mu) + (1.0 - lw) * mu0) * (1.0 - limbDark * (1.0 - sz) * (1.0 - sz))
                    } else {
                        mu0.pow(k) * mu.pow(kMinus)
                    }
                    shade *= gain
                    if (shade > 1.8) shade = 1.8
                }

                var lr = ar * ar * (shade + earthshine * esR)
                var lg = ag * ag * (shade + earthshine * esG)
                var lb = ab * ab * (shade + earthshine * esB)
                if (haze > 0.0) {
                    val geo = sx * lx + sy * ly + sz * lz
                    val limb = (1.0 - sz)
                    val hz = haze * limb * limb * limb * smooth01((geo + 0.12) * 3.5)
                    lr += hz * hzR; lg += hz * hzG; lb += hz * hzB
                }
                val r8 = toByte(shoulder(sqrt(lr)))
                val g8 = toByte(shoulder(sqrt(lg)))
                val b8 = toByte(shoulder(sqrt(lb)))
                var alpha = coverage
                if (darkSideAlpha < 1.0) {
                    // Opacity follows how strongly the spot is lit, not its albedo, so dark maria stay solid.
                    val lit = sqrt(shade + earthshine)
                    alpha *= darkSideAlpha + (1.0 - darkSideAlpha) * min(1.0, lit * 3.0)
                }
                val a8 = (alpha * 255.0 + 0.5).toInt()
                out[idx++] = (a8 shl 24) or (r8 shl 16) or (g8 shl 8) or b8
            }
        }
    }

    /** Keeps highlights from clipping hard: linear up to 0.8, then rolls off toward 1. */
    private fun shoulder(v: Double): Double =
        if (v <= 0.8) v else 0.8 + 0.2 * (1.0 - exp(-(v - 0.8) / 0.2))

    private fun toByte(v: Double): Int {
        val i = (v * 255.0 + 0.5).toInt()
        return if (i < 0) 0 else if (i > 255) 255 else i
    }

    private fun smooth01(x: Double): Double {
        val t = if (x < 0.0) 0.0 else if (x > 1.0) 1.0 else x
        return t * t * (3.0 - 2.0 * t)
    }

    /** atan2 with a polynomial core; error under 1e-5 rad, which is far below a texel. */
    internal fun fastAtan2(y: Double, x: Double): Double {
        val ax = abs(x); val ay = abs(y)
        val mx = max(ax, ay)
        if (mx == 0.0) return 0.0
        val a = min(ax, ay) / mx
        val s = a * a
        var r = ((((-0.01348047 * s + 0.05747318) * s - 0.12123582) * s + 0.19563307) * s - 0.33299461) * s * a + 0.99999755 * a
        if (ay > ax) r = PI / 2 - r
        if (x < 0) r = PI - r
        return if (y < 0) -r else r
    }

    internal val moonRadiusKm get() = MOON_RADIUS_KM
    internal val mercuryRadiusKm get() = MERCURY_RADIUS_KM
}

// ====================================================================== maps

/** An equirectangular map: column 0 starts at longitude -180, row 0 at the north pole. */
internal class SurfaceMap(val w: Int, val h: Int) {
    /** Albedo colour per texel, 0xRRGGBB, in display (gamma) space. */
    val rgb = IntArray(w * h)
    /** Height slope toward east and toward north (dimensionless), or null for smooth bodies. */
    var gradE: FloatArray? = null
    var gradN: FloatArray? = null
}

/** Sine and cosine tables for the texel centres of a map, plus helpers shared by the builders. */
internal class MapGrid(val w: Int, val h: Int) {
    val cosLat = DoubleArray(h); val sinLat = DoubleArray(h); val latDeg = DoubleArray(h)
    val cosLon = DoubleArray(w); val sinLon = DoubleArray(w); val lonDeg = DoubleArray(w)

    init {
        for (j in 0 until h) {
            val lat = 90.0 - (j + 0.5) * 180.0 / h
            latDeg[j] = lat
            cosLat[j] = cos(Math.toRadians(lat)); sinLat[j] = sin(Math.toRadians(lat))
        }
        for (i in 0 until w) {
            val lon = -180.0 + (i + 0.5) * 360.0 / w
            lonDeg[i] = lon
            cosLon[i] = cos(Math.toRadians(lon)); sinLon[i] = sin(Math.toRadians(lon))
        }
    }

    /** A 3 by 3 box blur that wraps in longitude, to keep single-texel spikes out of the shading. */
    fun blur(src: FloatArray): FloatArray {
        val dst = FloatArray(w * h)
        for (j in 0 until h) {
            val jn = max(j - 1, 0); val js = min(j + 1, h - 1)
            for (i in 0 until w) {
                val ie = if (i + 1 == w) 0 else i + 1
                val iw = if (i == 0) w - 1 else i - 1
                val sum = src[jn * w + iw] + src[jn * w + i] + src[jn * w + ie] +
                    src[j * w + iw] + src[j * w + i] + src[j * w + ie] +
                    src[js * w + iw] + src[js * w + i] + src[js * w + ie]
                dst[j * w + i] = sum / 9f
            }
        }
        return dst
    }

    /** Fills the gradient arrays from a height field given in km. */
    fun gradients(height: FloatArray, bodyRadiusKm: Double, map: SurfaceMap) {
        val ge = FloatArray(w * h); val gn = FloatArray(w * h)
        val dyKm = PI * bodyRadiusKm / h
        for (j in 0 until h) {
            val dxKm = 2.0 * PI * bodyRadiusKm / w * max(cosLat[j], 0.08)
            val jn = max(j - 1, 0); val js = min(j + 1, h - 1)
            for (i in 0 until w) {
                val ie = if (i + 1 == w) 0 else i + 1
                val iw = if (i == 0) w - 1 else i - 1
                ge[j * w + i] = ((height[j * w + ie] - height[j * w + iw]) / (2.0 * dxKm)).toFloat()
                gn[j * w + i] = ((height[jn * w + i] - height[js * w + i]) / ((js - jn) * dyKm)).toFloat()
            }
        }
        map.gradE = ge; map.gradN = gn
    }
}

/** A point on the unit sphere with its local east and north directions. */
internal open class SpherePoint(latDeg: Double, lonEastDeg: Double) {
    val cx: Double; val cy: Double; val cz: Double
    val ex: Double; val ey: Double; val ez: Double
    val nx: Double; val ny: Double; val nz: Double

    init {
        val la = Math.toRadians(latDeg); val lo = Math.toRadians(lonEastDeg)
        cx = cos(la) * cos(lo); cy = cos(la) * sin(lo); cz = sin(la)
        ex = -sin(lo); ey = cos(lo); ez = 0.0
        nx = -sin(la) * cos(lo); ny = -sin(la) * sin(lo); nz = cos(la)
    }
}

/**
 * An elliptical patch on the sphere (a mare, a dark Martian region, a bright basin).
 * [aDeg] is the east-west semi-axis and [bDeg] the north-south one, both in degrees of arc.
 */
internal class Blob(
    latDeg: Double, lonEastDeg: Double,
    val aDeg: Double, val bDeg: Double,
    val value: Double,
    val tint: Double = 0.0,
    val edge: Double = 1.0,
    val patchy: Double = 0.0,
    val ringDark: Double = 0.0,
    val weight: Double = 1.0,
    rotDeg: Double = 0.0,
) : SpherePoint(latDeg, lonEastDeg) {
    /** Strength of fine shoreline noise; small patches need relatively more of it to lose their round look. */
    val fine = (1.8 / max(aDeg, bDeg)).coerceIn(0.08, 0.5)
    private val cosReach = cos(Math.toRadians(min(179.0, max(aDeg, bDeg) * 1.9)))
    private val cr = cos(Math.toRadians(rotDeg)); private val sr = sin(Math.toRadians(rotDeg))

    /** Elliptical distance: 1 on the nominal outline, larger outside, 9 when far away. */
    fun rho(px: Double, py: Double, pz: Double): Double {
        val dot = px * cx + py * cy + pz * cz
        if (dot < cosReach) return 9.0
        val tx = px * ex + py * ey + pz * ez
        val ty = px * nx + py * ny + pz * nz
        val s = sqrt(tx * tx + ty * ty)
        if (s < 1e-12) return 0.0
        val d = Math.toDegrees(acos(dot.coerceIn(-1.0, 1.0)))
        val ux = tx / s * d; val uy = ty / s * d
        val rx = ux * cr + uy * sr; val ry = -ux * sr + uy * cr
        val qx = rx / aDeg; val qy = ry / bDeg
        return sqrt(qx * qx + qy * qy)
    }
}

/** A young crater with bright rays. Angles in radians of arc on the unit sphere. */
internal class RaySystem(
    latDeg: Double, lonEastDeg: Double,
    radiusKm: Double, bodyRadiusKm: Double,
    rayCount: Int, maxLenRad: Double, val bright: Double,
    val halo: Double, val core: Double, val collar: Double,
    widthKmMin: Double, widthKmMax: Double, seed: Int,
    /** Rays are not placed in bearings (degrees from north toward east) inside this gap. */
    gapFromDeg: Double = 0.0, gapToDeg: Double = 0.0,
    extraRays: List<DoubleArray> = emptyList(),
) : SpherePoint(latDeg, lonEastDeg) {
    val r0 = radiusKm / bodyRadiusKm
    val cosMax = cos(maxLenRad)
    val theta: DoubleArray; val amp: DoubleArray; val width: DoubleArray; val len: DoubleArray

    init {
        val rnd = Random(seed)
        val n = rayCount + extraRays.size
        theta = DoubleArray(n); amp = DoubleArray(n); width = DoubleArray(n); len = DoubleArray(n)
        var i = 0
        while (i < rayCount) {
            val tDeg = rnd.nextDouble() * 360.0
            val inGap = gapToDeg > gapFromDeg && tDeg in gapFromDeg..gapToDeg
            if (inGap) continue
            theta[i] = Math.toRadians(tDeg)
            amp[i] = 0.45 + 0.55 * rnd.nextDouble()
            width[i] = (widthKmMin + (widthKmMax - widthKmMin) * rnd.nextDouble()) / bodyRadiusKm
            len[i] = maxLenRad * (0.18 + 0.32 * rnd.nextDouble())
            i++
        }
        // Each extra ray: bearing degrees, amplitude, width km, length (fraction of the max).
        for (e in extraRays) {
            theta[i] = Math.toRadians(e[0]); amp[i] = e[1]; width[i] = e[2] / bodyRadiusKm; len[i] = maxLenRad * e[3]
            i++
        }
    }

    /** Brightness added at the point, given a streak noise value of about -0.5..0.5. */
    fun brightness(px: Double, py: Double, pz: Double, streak: Double): Double {
        val dot = px * cx + py * cy + pz * cz
        if (dot < cosMax) return 0.0
        val d = acos(dot.coerceIn(-1.0, 1.0))
        var add = halo * exp(-(d / (r0 * 2.4)).let { it * it }) + core * exp(-(d / (r0 * 0.9)).let { it * it })
        if (collar > 0.0) {
            val c = (d - r0 * 1.7) / (r0 * 0.55)
            add -= collar * exp(-c * c)
        }
        if (theta.isEmpty() || d < r0) return add
        val tx = px * ex + py * ey + pz * ez
        val ty = px * nx + py * ny + pz * nz
        val bearing = atan2(tx, ty)
        val sd = sin(d)
        var sum = 0.0
        for (k in theta.indices) {
            var diff = bearing - theta[k]
            if (diff > PI) diff -= 2 * PI else if (diff < -PI) diff += 2 * PI
            val arg = diff * sd / width[k]
            if (arg > 3.0 || arg < -3.0) continue
            sum += amp[k] * exp(-arg * arg) * exp(-d / len[k])
        }
        val start = ((d - r0) / (r0 * 1.8)).coerceIn(0.0, 1.0)
        val streaky = (0.55 + 1.1 * streak).coerceIn(0.0, 1.6)
        return add + bright * min(sum, 1.6) * start * streaky
    }
}

/** Gradient noise in three dimensions, written for this project. Output is roughly -1..1. */
internal object SurfaceNoise {
    private fun hash(x: Int, y: Int, z: Int, seed: Int): Int {
        var h = seed * 0x27d4eb2d + x * 0x165667b1 + y * -0x3d4d51c3 + z * 0x1b873593
        h = (h xor (h ushr 15)) * -0x7a143595
        h = (h xor (h ushr 13)) * -0x3d4d51cb
        return h xor (h ushr 16)
    }

    private fun grad(hash: Int, x: Double, y: Double, z: Double): Double {
        val hh = hash and 15
        val u = if (hh < 8) x else y
        val v = if (hh < 4) y else if (hh == 12 || hh == 14) x else z
        return (if (hh and 1 == 0) u else -u) + (if (hh and 2 == 0) v else -v)
    }

    private fun fade(t: Double) = t * t * t * (t * (t * 6 - 15) + 10)

    fun noise(x: Double, y: Double, z: Double, seed: Int): Double {
        val fx = floor(x); val fy = floor(y); val fz = floor(z)
        val ix = fx.toInt(); val iy = fy.toInt(); val iz = fz.toInt()
        val dx = x - fx; val dy = y - fy; val dz = z - fz
        val u = fade(dx); val v = fade(dy); val w = fade(dz)
        val n000 = grad(hash(ix, iy, iz, seed), dx, dy, dz)
        val n100 = grad(hash(ix + 1, iy, iz, seed), dx - 1, dy, dz)
        val n010 = grad(hash(ix, iy + 1, iz, seed), dx, dy - 1, dz)
        val n110 = grad(hash(ix + 1, iy + 1, iz, seed), dx - 1, dy - 1, dz)
        val n001 = grad(hash(ix, iy, iz + 1, seed), dx, dy, dz - 1)
        val n101 = grad(hash(ix + 1, iy, iz + 1, seed), dx - 1, dy, dz - 1)
        val n011 = grad(hash(ix, iy + 1, iz + 1, seed), dx, dy - 1, dz - 1)
        val n111 = grad(hash(ix + 1, iy + 1, iz + 1, seed), dx - 1, dy - 1, dz - 1)
        val x00 = n000 + u * (n100 - n000); val x10 = n010 + u * (n110 - n010)
        val x01 = n001 + u * (n101 - n001); val x11 = n011 + u * (n111 - n011)
        val y0 = x00 + v * (x10 - x00); val y1 = x01 + v * (x11 - x01)
        return y0 + w * (y1 - y0)
    }

    /** Fractal sum of [octaves] noise layers, normalised so the result stays near -1..1. */
    fun fbm(x: Double, y: Double, z: Double, octaves: Int, seed: Int, gain: Double = 0.5): Double {
        var sum = 0.0; var amp = 1.0; var norm = 0.0; var f = 1.0
        for (o in 0 until octaves) {
            // Offset each octave so lattice points never line up.
            sum += amp * noise(x * f + o * 17.31, y * f - o * 9.17, z * f + o * 5.73, seed + o * 1013)
            norm += amp; amp *= gain; f *= 2.03
        }
        return sum / norm
    }
}

private fun sstep(e0: Double, e1: Double, x: Double): Double {
    val t = ((x - e0) / (e1 - e0)).coerceIn(0.0, 1.0)
    return t * t * (3 - 2 * t)
}

private fun lerp(a: Double, b: Double, t: Double) = a + (b - a) * t

private fun packRgb(r: Double, g: Double, b: Double): Int {
    fun c(v: Double) = (v.coerceIn(0.0, 1.0) * 255.0 + 0.5).toInt()
    return (c(r) shl 16) or (c(g) shl 8) or c(b)
}

/** Bowl-shaped craters with raised rims, rasterised into a height field (km) and optional albedo. */
internal object CraterRaster {
    /**
     * Adds one crater. [diameterKm] sets depth and rim height from typical lunar proportions.
     * [freshBright] brightens the crater and its ejecta in [albedo] (young craters look bright).
     */
    fun add(
        grid: MapGrid, height: FloatArray, albedo: FloatArray?,
        latDeg: Double, lonEastDeg: Double, diameterKm: Double, bodyRadiusKm: Double,
        freshBright: Double, depthScale: Double = 1.0,
    ) {
        val w = grid.w; val h = grid.h
        val rKm = diameterKm / 2.0
        val rRad = rKm / bodyRadiusKm
        val complex = diameterKm > 18.0
        val depth = depthScale * (if (complex) 1.044 * diameterKm.pow(0.301) else 0.2 * diameterKm)
        val rim = depth * 0.32
        val floorFrac = if (complex) min(0.55, 0.25 + diameterKm / 400.0) else 0.0
        val peak = if (diameterKm > 30.0) depth * 0.35 else 0.0
        val reach = rRad * 2.6
        val la = Math.toRadians(latDeg); val lo = Math.toRadians(lonEastDeg)
        val cla = cos(la); val sla = sin(la)
        val j0 = max(0, floor((90.0 - Math.toDegrees(la + reach)) / 180.0 * h).toInt())
        val j1 = min(h - 1, floor((90.0 - Math.toDegrees(la - reach)) / 180.0 * h).toInt())
        val cosReach = cos(reach)
        for (j in j0..j1) {
            val cl = grid.cosLat[j]
            val halfLon = if (cl < 1e-3) PI else min(PI, reach / max(cl * 0.999, 1e-3) * 1.05)
            val iCenter = ((Math.toDegrees(lo) + 180.0) / 360.0 * w)
            val span = (Math.toDegrees(halfLon) / 360.0 * w).toInt() + 1
            val iStart = if (span * 2 >= w) 0 else floor(iCenter).toInt() - span
            val iEnd = if (span * 2 >= w) w - 1 else floor(iCenter).toInt() + span
            for (ii in iStart..iEnd) {
                var i = ii % w; if (i < 0) i += w
                val dLon = Math.toRadians(grid.lonDeg[i]) - lo
                val dot = grid.sinLat[j] * sla + cl * cla * cos(dLon)
                if (dot < cosReach) continue
                val d = acos(dot.coerceIn(-1.0, 1.0))
                val x = d / rRad
                var hk: Double
                if (x < 1.0) {
                    val t = if (floorFrac > 0) ((x - floorFrac) / (1.0 - floorFrac)).coerceIn(0.0, 1.0) else x
                    hk = -depth + (depth + rim) * t * t
                    if (peak > 0) hk += peak * exp(-(x / 0.13) * (x / 0.13))
                } else {
                    val fall = 1.0 / (x * x * x * x)
                    hk = rim * fall * (1.0 - sstep(2.0, 2.6, x))
                }
                height[j * w + i] += hk.toFloat()
                if (albedo != null && freshBright != 0.0) {
                    albedo[j * w + i] += (freshBright * exp(-(x / 1.25) * (x / 1.25))).toFloat()
                }
            }
        }
    }
}

// ====================================================================== Moon

internal object MoonMapBuilder {
    private const val W = 1024
    private const val H = 512

    /**
     * Maria and dark crater floors: latitude, east longitude, semi-axes (deg), albedo, tint.
     * Patches add up into one field, so neighbouring patches merge into connected seas.
     */
    private fun maria(): List<Blob> = listOf(
        // Oceanus Procellarum, built from overlapping patches.
        Blob(32.0, -55.0, 12.0, 11.0, 0.47, -0.2),
        Blob(18.0, -60.0, 11.0, 11.0, 0.44, -0.6),
        Blob(4.0, -56.0, 10.0, 10.0, 0.45, -0.5),
        Blob(-6.0, -47.0, 8.0, 7.0, 0.47, -0.2),
        Blob(45.0, -50.0, 10.0, 6.0, 0.48, 0.0),
        Blob(10.0, -44.0, 8.0, 8.0, 0.46, -0.4),
        Blob(24.0, -42.0, 7.0, 7.0, 0.46, -0.3),
        Blob(28.0, -72.0, 7.0, 11.0, 0.45, -0.3),
        Blob(5.0, -70.0, 5.0, 8.0, 0.46, -0.3),
        Blob(-12.0, -56.0, 5.0, 4.0, 0.48, -0.1),
        // Mare Imbrium and Sinus Iridum.
        Blob(32.0, -17.0, 16.0, 12.5, 0.47, 0.3, edge = 0.35),
        Blob(37.0, -27.0, 9.0, 6.5, 0.48, 0.2),
        Blob(44.5, -31.0, 4.5, 3.6, 0.49, 0.2),
        Blob(25.0, -24.0, 8.0, 6.0, 0.47, 0.1),
        Blob(26.0, -3.0, 3.5, 2.6, 0.50, 0.3, edge = 1.5, weight = 0.7), // Palus Putredinis
        Blob(28.0, 17.5, 10.0, 9.5, 0.49, 0.45, edge = 0.3, ringDark = 0.05),   // Serenitatis
        Blob(8.5, 31.0, 12.0, 9.0, 0.40, -0.8, weight = 1.2),           // Tranquillitatis
        Blob(15.0, 24.0, 6.0, 5.0, 0.42, -0.6),
        Blob(1.0, 38.0, 6.0, 6.0, 0.42, -0.7),
        Blob(4.0, 23.0, 5.0, 4.0, 0.43, -0.5),
        Blob(19.0, 29.0, 3.5, 3.0, 0.44, -0.3, weight = 0.8),
        Blob(-5.0, 31.0, 4.0, 3.5, 0.45, -0.3),
        Blob(17.0, 59.1, 8.8, 7.0, 0.42, -0.1, edge = 0.3), // Crisium
        Blob(-7.8, 51.3, 6.5, 11.0, 0.47, 0.0),           // Fecunditatis
        Blob(-1.0, 46.0, 5.5, 5.5, 0.46, -0.1),
        Blob(-15.0, 53.0, 5.0, 5.0, 0.47, 0.0),
        Blob(-15.2, 35.5, 5.0, 5.0, 0.49, 0.2, edge = 0.4), // Nectaris
        Blob(-21.3, -16.6, 9.5, 8.0, 0.54, 0.2),          // Nubium
        Blob(-17.0, -8.0, 5.0, 5.0, 0.55, 0.1),
        Blob(-24.4, -38.6, 6.0, 6.0, 0.46, 0.0, edge = 0.35), // Humorum
        // Mare Frigoris, a long band in the north.
        Blob(50.0, -46.0, 7.0, 3.2, 0.56, 0.2, edge = 1.4),
        Blob(54.5, -31.0, 8.0, 3.0, 0.57, 0.2, edge = 1.4),
        Blob(56.0, -15.0, 8.0, 3.0, 0.58, 0.2, edge = 1.4),
        Blob(56.5, 1.0, 8.0, 3.0, 0.58, 0.2, edge = 1.4),
        Blob(57.0, 17.0, 7.0, 2.8, 0.57, 0.2, edge = 1.4),
        Blob(58.0, 32.0, 6.0, 2.6, 0.58, 0.1, edge = 1.4),
        Blob(13.3, 3.6, 4.6, 4.0, 0.49, 0.1, edge = 1.6, weight = 0.75),             // Vaporum
        Blob(2.4, 1.7, 3.6, 3.0, 0.58, 0.0, edge = 1.8, weight = 0.6),              // Sinus Medii
        Blob(11.0, -8.8, 4.0, 3.2, 0.47, -0.2, edge = 1.6, weight = 0.75),           // Sinus Aestuum
        Blob(-10.0, -23.1, 5.5, 5.0, 0.49, 0.0),          // Cognitum
        Blob(7.5, -30.9, 7.0, 6.0, 0.48, -0.2),           // Insularum
        Blob(1.3, 87.5, 5.5, 5.5, 0.45, 0.0, patchy = 0.4), // Smythii
        Blob(13.3, 86.1, 6.0, 6.0, 0.50, 0.0, patchy = 0.8), // Marginis
        Blob(-38.9, 93.0, 10.0, 9.0, 0.51, 0.0, patchy = 1.0), // Australe
        Blob(6.8, 68.4, 3.5, 2.5, 0.47, 0.0, patchy = 0.4), // Undarum
        Blob(1.1, 65.1, 2.3, 2.0, 0.48, 0.0),             // Spumans
        Blob(38.0, 29.0, 6.0, 4.0, 0.58, 0.2, patchy = 0.5), // Lacus Somniorum
        Blob(56.8, 81.5, 4.0, 3.5, 0.49, 0.0),            // Humboldtianum
        Blob(-19.4, -92.8, 5.0, 5.0, 0.47, 0.0),          // Orientale
        Blob(-5.2, -68.6, 2.6, 2.6, 0.33, 0.0, edge = 0.3, weight = 1.6), // Grimaldi floor
        Blob(51.6, -9.4, 1.6, 1.5, 0.37, 0.0, edge = 0.2, weight = 1.6),  // Plato floor
    )

    /** Raised rings around the large basins: latitude, east longitude, radius deg, width deg, height km. */
    private val rings = arrayOf(
        doubleArrayOf(33.0, -16.0, 20.5, 1.6, 3.5),
        doubleArrayOf(28.0, 17.5, 12.8, 1.3, 2.0),
        doubleArrayOf(17.0, 59.1, 10.6, 1.2, 2.2),
        doubleArrayOf(-15.2, 35.5, 7.2, 1.0, 1.6),
        doubleArrayOf(-15.2, 35.5, 14.5, 0.9, 1.4),
        doubleArrayOf(-24.4, -38.6, 7.6, 1.0, 1.5),
        doubleArrayOf(-19.4, -92.8, 15.5, 1.2, 2.5),
        doubleArrayOf(-19.4, -92.8, 10.5, 1.0, 1.8),
    )

    /** Named craters: latitude, east longitude, diameter km. */
    private val named = arrayOf(
        doubleArrayOf(-43.3, -11.2, 86.0), doubleArrayOf(9.6, -20.1, 93.0), doubleArrayOf(8.1, -38.0, 31.0),
        doubleArrayOf(23.7, -47.4, 40.0), doubleArrayOf(-58.4, -14.4, 231.0), doubleArrayOf(-9.3, -1.9, 153.0),
        doubleArrayOf(-13.4, -3.2, 119.0), doubleArrayOf(-18.2, -1.9, 97.0), doubleArrayOf(51.6, -9.4, 101.0),
        doubleArrayOf(29.7, -4.0, 81.0), doubleArrayOf(-11.4, 26.4, 100.0), doubleArrayOf(-13.2, 24.0, 98.0),
        doubleArrayOf(-18.1, 23.4, 100.0), doubleArrayOf(-50.5, -6.3, 194.0), doubleArrayOf(-49.6, -21.8, 145.0),
        doubleArrayOf(-11.7, 4.0, 114.0), doubleArrayOf(-5.1, 5.2, 138.0), doubleArrayOf(-17.6, -40.1, 110.0),
        doubleArrayOf(-44.4, -54.6, 206.0), doubleArrayOf(-25.1, 60.4, 177.0), doubleArrayOf(-8.9, 61.1, 132.0),
        doubleArrayOf(31.9, 29.9, 95.0), doubleArrayOf(14.5, -11.3, 58.0), doubleArrayOf(-5.2, -68.6, 173.0),
        doubleArrayOf(-45.4, 41.2, 190.0), doubleArrayOf(-33.1, 0.7, 132.0), doubleArrayOf(-33.1, -5.2, 227.0),
        doubleArrayOf(-66.5, -69.1, 301.0), doubleArrayOf(16.1, 46.8, 28.0), doubleArrayOf(-32.5, 54.2, 74.0),
        doubleArrayOf(73.4, -10.1, 51.0), doubleArrayOf(-27.0, -9.0, 60.0), doubleArrayOf(46.7, 26.3, 87.0),
        doubleArrayOf(41.0, 37.0, 87.0), doubleArrayOf(-62.0, 3.0, 140.0), doubleArrayOf(-36.0, 50.0, 130.0),
        doubleArrayOf(36.0, 47.0, 125.0), doubleArrayOf(-21.4, -10.5, 120.0), doubleArrayOf(2.6, 23.0, 39.0),
    )

    fun build(): SurfaceMap {
        val grid = MapGrid(W, H)
        val map = SurfaceMap(W, H)
        val alb = FloatArray(W * H)
        val tint = FloatArray(W * H)
        val height = FloatArray(W * H)
        val mareField = FloatArray(W * H)
        val maria = maria()
        val ringCenters = rings.map { SpherePoint(it[0], it[1]) }
        val r = BodySurface.moonRadiusKm
        val rays = listOf(
            RaySystem(-43.3, -11.2, 43.0, r, 34, 0.85, 0.18, 0.10, 0.16, 0.07, 16.0, 50.0, 101,
                extraRays = listOf(doubleArrayOf(14.0, 1.0, 22.0, 1.0), doubleArrayOf(-62.0, 0.8, 20.0, 0.6),
                    doubleArrayOf(195.0, 0.7, 24.0, 0.5))),
            RaySystem(9.6, -20.1, 46.0, r, 40, 0.36, 0.10, 0.12, 0.10, 0.0, 18.0, 48.0, 202),
            RaySystem(8.1, -38.0, 15.0, r, 22, 0.24, 0.10, 0.12, 0.18, 0.0, 12.0, 30.0, 303),
            RaySystem(23.7, -47.4, 20.0, r, 14, 0.15, 0.10, 0.16, 0.45, 0.0, 8.0, 16.0, 404),
            RaySystem(16.1, 46.8, 14.0, r, 12, 0.26, 0.10, 0.06, 0.28, 0.0, 10.0, 22.0, 505, gapFromDeg = 220.0, gapToDeg = 330.0),
            RaySystem(-8.9, 61.1, 66.0, r, 12, 0.22, 0.07, 0.05, 0.06, 0.0, 12.0, 26.0, 606),
            RaySystem(-32.5, 54.2, 20.0, r, 12, 0.22, 0.08, 0.06, 0.18, 0.0, 10.0, 22.0, 707),
            RaySystem(73.4, -10.1, 25.0, r, 12, 0.22, 0.08, 0.06, 0.14, 0.0, 10.0, 22.0, 808),
            RaySystem(-0.4, 32.7, 4.0, r, 0, 0.05, 0.0, 0.0, 0.20, 0.0, 1.0, 1.0, 909),   // Censorinus
            RaySystem(16.3, 16.0, 13.0, r, 0, 0.05, 0.0, 0.05, 0.18, 0.0, 1.0, 1.0, 910), // Menelaus
            RaySystem(4.4, 9.1, 19.0, r, 0, 0.05, 0.0, 0.04, 0.14, 0.0, 1.0, 1.0, 911),  // Manilius
            RaySystem(7.5, -59.0, 30.0, r, 0, 0.06, 0.0, 0.10, 0.05, 0.0, 1.0, 1.0, 912), // Reiner Gamma
        )

        for (j in 0 until H) {
            val cl = grid.cosLat[j]; val sl = grid.sinLat[j]
            for (i in 0 until W) {
                val x = cl * grid.cosLon[i]; val y = cl * grid.sinLon[i]; val z = sl
                val n1 = SurfaceNoise.fbm(x * 2.5 + 11.0, y * 2.5, z * 2.5, 4, 1)
                val n2 = SurfaceNoise.fbm(x * 14.0, y * 14.0, z * 14.0, 4, 2, 0.55)
                val n3 = SurfaceNoise.fbm(x * 6.0 + 5.0, y * 6.0, z * 6.0, 4, 3)

                val nE = SurfaceNoise.fbm(x * 9.0 - 3.0, y * 9.0, z * 9.0, 5, 4, 0.6)
                val nF = SurfaceNoise.fbm(x * 28.0, y * 28.0, z * 28.0, 3, 6, 0.6)
                var field = 0.0; var wSum = 0.0; var vSum = 0.0; var tSum = 0.0; var ringDark = 0.0
                for (bl in maria) {
                    val rho = bl.rho(x, y, z)
                    if (rho > 1.9) continue
                    // Each patch gets its own ragged shoreline; smooth seas use a small edge value.
                    val rr = rho * (1.0 + bl.edge * (0.30 * nE + 0.12 * n3 + bl.fine * nF))
                    var f = bl.weight * exp(-1.5 * rr * rr)
                    if (bl.patchy > 0.0) {
                        val thr = bl.patchy * 0.30 - 0.12
                        f *= sstep(thr, thr + 0.12, n3 + 0.6 * n2)
                    }
                    if (f < 1e-4) continue
                    field += f; wSum += f; vSum += f * bl.value; tSum += f * bl.tint
                    if (bl.ringDark > 0) {
                        val rd = (rho - 0.85) / 0.2
                        ringDark = max(ringDark, bl.ringDark * exp(-rd * rd))
                    }
                }
                // Fractal noise moves the shoreline in and out, so edges are ragged, not round.
                val fe = field * (1.0 + 0.25 * nE)
                val mMax = sstep(0.11, 0.32, fe)
                val mareA = if (wSum > 0) vSum / wSum else 0.5
                val mareT = if (wSum > 0) tSum / wSum else 0.0
                val midN = SurfaceNoise.fbm(x * 5.0 + 2.0, y * 5.0, z * 5.0, 3, 5)
                // Highlands: bright, mottled, a little brighter in the south.
                val highland = 0.80 + 0.07 * n1 + 0.05 * n2 + 0.05 * midN - 0.03 * z
                // Mare floors: darker toward their middles, with broad tonal patches.
                val mareAlb = mareA + 0.05 * n1 + 0.08 * midN + 0.04 * nE + 0.03 * n2 - 0.04 * sstep(0.3, 0.9, field) - ringDark
                var a = lerp(highland, mareAlb, mMax)
                val streak = SurfaceNoise.fbm(x * 22.0, y * 22.0, z * 22.0, 2, 7) * 0.8 + 0.3 * n2
                for (rs in rays) a += rs.brightness(x, y, z, streak)

                var hk = (1.0 - mMax) * (2.2 * n1 + 0.5 * n2 + 0.8 * n3 + 0.8 * midN) - 1.2 * mMax
                for ((ri, rc) in ringCenters.withIndex()) {
                    val ring = rings[ri]
                    val dot = x * rc.cx + y * rc.cy + z * rc.cz
                    val dDeg = Math.toDegrees(acos(dot.coerceIn(-1.0, 1.0)))
                    val t = (dDeg - ring[2]) / ring[3]
                    if (t > 3.5 || t < -3.5) continue
                    val rugged = (0.35 + 1.4 * (n3 + 0.6 * n2)).coerceIn(0.0, 1.4)
                    hk += ring[4] * exp(-t * t) * rugged
                }
                val k = j * W + i
                alb[k] = a.toFloat(); tint[k] = lerp(0.3, mareT, mMax).toFloat()
                height[k] = hk.toFloat(); mareField[k] = mMax.toFloat()
            }
        }

        for (c in named) CraterRaster.add(grid, height, null, c[0], c[1], c[2], r, 0.0, depthScale = 0.8)

        // Random craters with a steep size distribution, mostly in the highlands.
        val rnd = Random(4242)
        var placed = 0
        var tries = 0
        while (placed < 1700 && tries < 20000) {
            tries++
            val zz = rnd.nextDouble() * 2 - 1
            val lon = rnd.nextDouble() * 360.0 - 180.0
            val lat = Math.toDegrees(kotlin.math.asin(zz))
            val d = min(170.0, 22.0 * (1.0 - rnd.nextDouble()).pow(-0.55))
            val jj = ((90.0 - lat) / 180.0 * H).toInt().coerceIn(0, H - 1)
            val ii = ((lon + 180.0) / 360.0 * W).toInt().coerceIn(0, W - 1)
            val m = mareField[jj * W + ii]
            if (rnd.nextDouble() < m * 0.9) continue
            val fresh = if (rnd.nextDouble() < 0.07) 0.10 + 0.08 * rnd.nextDouble() else 0.0
            CraterRaster.add(grid, height, alb, lat, lon, d, r, fresh, depthScale = 0.7 + 0.5 * rnd.nextDouble())
            placed++
        }

        for (k in 0 until W * H) {
            val a = alb[k].toDouble().coerceIn(0.05, 1.0)
            val t = tint[k].toDouble()
            // Positive tint is warm brown-grey, negative is the bluish grey of titanium-rich maria.
            map.rgb[k] = packRgb(a * (1.0 + 0.025 * t), a * (0.985 + 0.004 * t), a * (0.955 - 0.05 * t))
        }
        grid.gradients(grid.blur(height), r, map)
        return map
    }
}

// ====================================================================== planets

internal object PlanetMapBuilder {
    private const val W = 512
    private const val H = 256

    fun build(kind: PlanetKind): SurfaceMap = when (kind) {
        PlanetKind.JUPITER -> jupiter()
        PlanetKind.SATURN -> saturn()
        PlanetKind.MARS -> mars()
        PlanetKind.VENUS -> venus()
        PlanetKind.MERCURY -> mercury()
        PlanetKind.URANUS -> uranus()
        PlanetKind.NEPTUNE -> neptune()
    }

    /** Colour profile by latitude: rows of (latitude, r, g, b), sorted by latitude. */
    private class Profile(rows: Array<DoubleArray>) {
        val lat = DoubleArray(rows.size) { rows[it][0] }
        val r = DoubleArray(rows.size) { rows[it][1] }
        val g = DoubleArray(rows.size) { rows[it][2] }
        val b = DoubleArray(rows.size) { rows[it][3] }
        var outR = 0.0; var outG = 0.0; var outB = 0.0

        fun at(latDeg: Double) {
            val l = latDeg.coerceIn(lat.first(), lat.last())
            var k = 0
            while (k < lat.size - 2 && l > lat[k + 1]) k++
            val t0 = ((l - lat[k]) / (lat[k + 1] - lat[k])).coerceIn(0.0, 1.0)
            val t = t0 * t0 * (3 - 2 * t0)
            outR = lerp(r[k], r[k + 1], t); outG = lerp(g[k], g[k + 1], t); outB = lerp(b[k], b[k + 1], t)
        }
    }

    private inline fun eachTexel(grid: MapGrid, body: (i: Int, j: Int, x: Double, y: Double, z: Double) -> Unit) {
        for (j in 0 until grid.h) {
            val cl = grid.cosLat[j]; val sl = grid.sinLat[j]
            for (i in 0 until grid.w) body(i, j, cl * grid.cosLon[i], cl * grid.sinLon[i], sl)
        }
    }

    private fun wrap180(d: Double): Double {
        var v = (d + 180.0) % 360.0
        if (v < 0) v += 360.0
        return v - 180.0
    }

    /** Elliptical spot in latitude and longitude degrees; returns 0 at the centre, 1 on the outline. */
    private fun spot(latDeg: Double, lonDeg: Double, cLat: Double, cLon: Double, a: Double, b: Double): Double {
        val dl = wrap180(lonDeg - cLon) * cos(Math.toRadians(cLat))
        val dp = latDeg - cLat
        return sqrt((dl / a) * (dl / a) + (dp / b) * (dp / b))
    }

    private fun jupiter(): SurfaceMap {
        val grid = MapGrid(W, H); val map = SurfaceMap(W, H)
        val p = Profile(arrayOf(
            doubleArrayOf(-90.0, 0.50, 0.48, 0.47), doubleArrayOf(-62.0, 0.60, 0.57, 0.53),
            doubleArrayOf(-47.0, 0.73, 0.68, 0.61), doubleArrayOf(-42.0, 0.83, 0.78, 0.69),
            doubleArrayOf(-38.5, 0.68, 0.60, 0.52), doubleArrayOf(-35.0, 0.88, 0.84, 0.76),
            doubleArrayOf(-31.0, 0.89, 0.85, 0.77), doubleArrayOf(-29.0, 0.66, 0.56, 0.46),
            doubleArrayOf(-26.0, 0.72, 0.62, 0.52), doubleArrayOf(-24.0, 0.93, 0.90, 0.83),
            doubleArrayOf(-20.5, 0.91, 0.87, 0.79), doubleArrayOf(-19.0, 0.64, 0.49, 0.37),
            doubleArrayOf(-14.5, 0.76, 0.64, 0.52), doubleArrayOf(-10.0, 0.60, 0.46, 0.34),
            doubleArrayOf(-7.0, 0.94, 0.91, 0.84), doubleArrayOf(0.0, 0.91, 0.86, 0.75),
            doubleArrayOf(6.5, 0.94, 0.91, 0.84), doubleArrayOf(8.5, 0.56, 0.40, 0.29),
            doubleArrayOf(16.0, 0.61, 0.45, 0.33), doubleArrayOf(18.5, 0.92, 0.88, 0.80),
            doubleArrayOf(23.0, 0.90, 0.86, 0.78), doubleArrayOf(24.5, 0.65, 0.55, 0.45),
            doubleArrayOf(29.0, 0.70, 0.60, 0.50), doubleArrayOf(31.0, 0.88, 0.84, 0.76),
            doubleArrayOf(35.0, 0.84, 0.80, 0.72), doubleArrayOf(37.0, 0.67, 0.61, 0.53),
            doubleArrayOf(40.0, 0.79, 0.75, 0.68), doubleArrayOf(48.0, 0.70, 0.66, 0.60),
            doubleArrayOf(62.0, 0.60, 0.57, 0.53), doubleArrayOf(90.0, 0.50, 0.48, 0.47),
        ))
        // Festoons trailing from the north edge of the equatorial zone: start lon, jitter.
        val rnd = Random(77)
        val festoonLon = DoubleArray(11) { it * (360.0 / 11) + rnd.nextDouble() * 14.0 - 180.0 }
        val bargeLon = DoubleArray(4) { rnd.nextDouble() * 360.0 - 180.0 }
        val ovalLon = DoubleArray(5) { it * 72.0 + rnd.nextDouble() * 25.0 - 180.0 }
        eachTexel(grid) { i, j, x, y, z ->
            val lat = grid.latDeg[j]; val lon = grid.lonDeg[i]
            // Turbulence is stretched east-west: low frequency in x and y, high in z.
            val warp = 2.3 * SurfaceNoise.fbm(x * 3.0, y * 3.0, z * 14.0, 5, 11) +
                1.1 * SurfaceNoise.fbm(x * 10.0, y * 10.0, z * 42.0, 4, 12)
            // The bright hollow around the Red Spot pushes the belt edge away.
            val gr = spot(lat, lon, -22.5, 0.0, 6.0, 4.4)
            val hollowPush = 2.2 * exp(-((gr - 1.15) / 0.5).let { it * it }) * (if (lat > -22.5) 1.0 else -1.0)
            p.at(lat + warp + hollowPush)
            val streak = 1.0 + 0.09 * SurfaceNoise.fbm(x * 6.0, y * 6.0, z * 50.0, 4, 13)
            var r = p.outR * streak; var g = p.outG * streak; var b = p.outB * streak

            // Blue-grey festoons hanging from the NEB into the equatorial zone.
            if (lat > -1.0 && lat < 9.5) {
                for (fl in festoonLon) {
                    val along = (7.5 - lat) / 6.0                        // 0 at the belt edge, 1 at the tip
                    if (along < -0.2 || along > 1.2) continue
                    val cLon = fl - 14.0 * along * along + 2.0 * SurfaceNoise.noise(x * 8, y * 8, z * 8, 15)
                    val dl = wrap180(lon - cLon)
                    val wdt = 2.6 - 1.2 * along
                    val f = exp(-(dl / wdt) * (dl / wdt)) * sstep(1.2, 0.5, along) * sstep(-0.2, 0.15, along)
                    if (f > 0.01) {
                        r = lerp(r, 0.55, 0.45 * f); g = lerp(g, 0.55, 0.45 * f); b = lerp(b, 0.60, 0.45 * f)
                    }
                }
            }
            // Dark red-brown barges in the NEB.
            for (bl in bargeLon) {
                val s = spot(lat, lon, 15.0, bl, 2.6, 1.2)
                if (s < 1.3) { val f = sstep(1.3, 0.6, s); r = lerp(r, 0.42, f); g = lerp(g, 0.27, f); b = lerp(b, 0.22, f) }
            }
            // White ovals in the southern temperate region.
            for (ol in ovalLon) {
                val s = spot(lat, lon, -41.0, ol, 2.2, 1.5)
                if (s < 1.3) { val f = sstep(1.3, 0.6, s); r = lerp(r, 0.95, f); g = lerp(g, 0.93, f); b = lerp(b, 0.89, f) }
            }
            // Oval BA, pale orange with a white rim.
            val ba = spot(lat, lon, -33.5, -60.0, 3.0, 2.1)
            if (ba < 1.4) {
                val rim = sstep(1.4, 1.0, ba); val core = sstep(1.0, 0.5, ba)
                r = lerp(r, 0.95, rim); g = lerp(g, 0.93, rim); b = lerp(b, 0.88, rim)
                r = lerp(r, 0.86, core); g = lerp(g, 0.68, core); b = lerp(b, 0.55, core)
            }
            // The Great Red Spot at texture longitude 0, with a swirl inside and a pale hollow around it.
            if (gr < 1.8) {
                val hollow = sstep(1.75, 1.2, gr) * sstep(0.85, 1.05, gr)
                r = lerp(r, 0.93, hollow * 0.45); g = lerp(g, 0.90, hollow * 0.45); b = lerp(b, 0.83, hollow * 0.45)
                val inside = sstep(1.05, 0.88, gr)
                val ang = atan2((lat + 22.5) / 4.4, wrap180(lon) * cos(Math.toRadians(22.5)) / 6.0)
                val swirl = 0.03 * sin(2.0 * ang + 7.0 * gr) + 0.04 * SurfaceNoise.noise(x * 30, y * 30, z * 30, 14)
                val edgeDark = 0.04 * exp(-((gr - 0.85) / 0.15).let { it * it })
                val cr = 0.86 + swirl - edgeDark; val cg = 0.58 + swirl * 0.7 - edgeDark; val cb = 0.46 + swirl * 0.5 - edgeDark
                r = lerp(r, cr, inside); g = lerp(g, cg, inside); b = lerp(b, cb, inside)
            }
            map.rgb[j * W + i] = packRgb(r, g, b)
        }
        return map
    }

    private fun saturn(): SurfaceMap {
        val grid = MapGrid(W, H); val map = SurfaceMap(W, H)
        val p = Profile(arrayOf(
            doubleArrayOf(-90.0, 0.66, 0.63, 0.55), doubleArrayOf(-70.0, 0.72, 0.67, 0.56),
            doubleArrayOf(-55.0, 0.80, 0.74, 0.60), doubleArrayOf(-42.0, 0.86, 0.80, 0.64),
            doubleArrayOf(-33.0, 0.88, 0.82, 0.65), doubleArrayOf(-26.0, 0.76, 0.67, 0.50),
            doubleArrayOf(-19.0, 0.87, 0.80, 0.61), doubleArrayOf(-11.0, 0.95, 0.90, 0.72),
            doubleArrayOf(0.0, 0.97, 0.92, 0.74), doubleArrayOf(11.0, 0.95, 0.90, 0.72),
            doubleArrayOf(19.0, 0.77, 0.68, 0.50), doubleArrayOf(26.0, 0.88, 0.81, 0.62),
            doubleArrayOf(36.0, 0.90, 0.84, 0.66), doubleArrayOf(46.0, 0.83, 0.78, 0.63),
            doubleArrayOf(57.0, 0.77, 0.74, 0.63), doubleArrayOf(70.0, 0.66, 0.68, 0.66),
            doubleArrayOf(90.0, 0.58, 0.62, 0.64),
        ))
        eachTexel(grid) { i, j, x, y, z ->
            val lat = grid.latDeg[j]; val lon = grid.lonDeg[i]
            val warp = 0.7 * SurfaceNoise.fbm(x * 3.0, y * 3.0, z * 12.0, 4, 21)
            p.at(lat + warp)
            val streak = 1.0 + 0.03 * SurfaceNoise.fbm(x * 5.0, y * 5.0, z * 40.0, 3, 22)
            var r = p.outR * streak; var g = p.outG * streak; var b = p.outB * streak
            // The hexagon around the north pole: a six-sided outline near latitude 78.
            val hexLat = 78.0 + 1.3 * cos(Math.toRadians(lon) * 6.0)
            val inHex = sstep(hexLat - 0.8, hexLat + 0.8, lat)
            r = lerp(r, 0.60, inHex * 0.6); g = lerp(g, 0.64, inHex * 0.6); b = lerp(b, 0.66, inHex * 0.6)
            val edge = exp(-((lat - hexLat) / 0.8).let { it * it })
            r -= 0.05 * edge; g -= 0.05 * edge; b -= 0.04 * edge
            map.rgb[j * W + i] = packRgb(r, g, b)
        }
        return map
    }

    private fun mars(): SurfaceMap {
        val grid = MapGrid(W, H); val map = SurfaceMap(W, H)
        // Dark regions: latitude, WEST longitude, semi-axes (deg), darkness.
        val dark = arrayOf(
            doubleArrayOf(4.0, 292.0, 9.0, 8.0, 1.0), doubleArrayOf(13.0, 290.0, 5.5, 7.0, 0.95),   // Syrtis Major
            doubleArrayOf(20.0, 287.0, 3.0, 5.0, 0.7),
            doubleArrayOf(-8.0, 352.0, 9.0, 4.0, 0.85), doubleArrayOf(-8.0, 336.0, 9.0, 4.0, 0.85),  // Sinus Sabaeus
            doubleArrayOf(-6.0, 320.0, 9.0, 4.0, 0.85), doubleArrayOf(-3.0, 305.0, 8.0, 5.0, 0.85),
            doubleArrayOf(-2.0, 2.0, 7.0, 4.0, 0.9),                                                  // Sinus Meridiani
            doubleArrayOf(-20.0, 255.0, 14.0, 8.0, 0.85), doubleArrayOf(-21.0, 215.0, 14.0, 7.0, 0.85), // Tyrrhenum, Cimmerium
            doubleArrayOf(-25.0, 195.0, 10.0, 6.0, 0.8),
            doubleArrayOf(-32.0, 155.0, 14.0, 6.0, 0.85), doubleArrayOf(-30.0, 138.0, 8.0, 5.0, 0.75), // Sirenum
            doubleArrayOf(-25.0, 40.0, 14.0, 9.0, 0.75), doubleArrayOf(-20.0, 20.0, 10.0, 7.0, 0.7),   // Erythraeum
            doubleArrayOf(-15.0, 50.0, 6.0, 5.0, 0.8), doubleArrayOf(-10.0, 25.0, 5.0, 6.0, 0.75),     // Aurorae, Margaritifer
            doubleArrayOf(-27.0, 88.0, 5.0, 3.5, 0.75),                                               // Solis Lacus
            doubleArrayOf(45.0, 30.0, 12.0, 10.0, 0.9), doubleArrayOf(55.0, 20.0, 10.0, 5.0, 0.8),     // Acidalium
            doubleArrayOf(30.0, 30.0, 5.0, 4.0, 0.6),                                                 // Niliacus Lacus
            doubleArrayOf(45.0, 250.0, 15.0, 8.0, 0.55),                                              // Utopia
            doubleArrayOf(45.0, 185.0, 6.0, 4.0, 0.5), doubleArrayOf(20.0, 198.0, 5.0, 4.0, 0.5),      // Propontis, Trivium
            doubleArrayOf(-27.0, 330.0, 10.0, 4.0, 0.7), doubleArrayOf(-45.0, 325.0, 4.0, 10.0, 0.6),  // Pandorae, Hellespontus
            doubleArrayOf(-20.0, 295.0, 8.0, 5.0, 0.7),                                               // Iapygia
        )
        // Bright basins: latitude, west longitude, radius deg.
        val bright = arrayOf(doubleArrayOf(-42.0, 290.0, 13.0), doubleArrayOf(-50.0, 43.0, 7.0), doubleArrayOf(20.0, 120.0, 14.0))
        eachTexel(grid) { i, j, x, y, z ->
            val lat = grid.latDeg[j]; val lonE = grid.lonDeg[i]
            val n1 = SurfaceNoise.fbm(x * 3.0, y * 3.0, z * 3.0, 4, 31)
            val n2 = SurfaceNoise.fbm(x * 10.0, y * 10.0, z * 10.0, 4, 32, 0.55)
            // The patches add into one field so neighbouring dark areas join up.
            var field = 0.0
            for (f in dark) {
                val s = spot(lat, lonE, f[0], -f[1], f[2], f[3])
                if (s < 2.5) field += f[4] * exp(-1.3 * s * s)
            }
            var d = 0.85 * sstep(0.16, 0.75, field * (1.0 + 0.9 * n2 + 0.5 * n1))
            // Dark collars around both polar regions.
            d = max(d, 0.55 * sstep(55.0, 64.0, lat) * sstep(76.0, 68.0, lat) * (0.7 + n2))
            d = max(d, 0.45 * sstep(-52.0, -60.0, lat) * sstep(-74.0, -66.0, lat) * (0.7 + n2))
            d = (d + 0.13 * n1 + 0.07 * n2).coerceIn(0.0, 1.0)
            // Bright deserts range from ochre to a paler, yellower tan.
            val tan = 0.5 + n1
            var r = lerp(0.86 + 0.03 * tan, 0.52, d); var g = lerp(0.53 + 0.05 * tan, 0.36, d); var b = lerp(0.31 + 0.03 * tan, 0.27, d)
            for (bb in bright) {
                val s = spot(lat, lonE, bb[0], -bb[1], bb[2], bb[2]) + 0.2 * n2
                val f = sstep(1.1, 0.5, s) * 0.6
                r = lerp(r, 0.92, f); g = lerp(g, 0.66, f); b = lerp(b, 0.46, f)
            }
            // Polar caps with ragged edges.
            val north = sstep(77.0, 81.0, lat + 3.0 * n2)
            val south = sstep(-80.0, -84.0, lat - 3.0 * n2)
            val cap = max(north, south)
            r = lerp(r, 0.97, cap); g = lerp(g, 0.96, cap); b = lerp(b, 0.94, cap)
            map.rgb[j * W + i] = packRgb(r, g, b)
        }
        return map
    }

    private fun venus(): SurfaceMap {
        val grid = MapGrid(W, H); val map = SurfaceMap(W, H)
        eachTexel(grid) { i, j, x, y, z ->
            val lat = grid.latDeg[j]
            val warp = 4.0 * SurfaceNoise.fbm(x * 2.0, y * 2.0, z * 6.0, 3, 41)
            // Faint chevron bands, a few percent at most, as seen in visible light.
            val band = 0.018 * sin(Math.toRadians(lat + warp) * 7.0) + 0.015 * SurfaceNoise.fbm(x * 3.0, y * 3.0, z * 9.0, 3, 42)
            val polar = 0.03 * sstep(55.0, 80.0, abs(lat))
            map.rgb[j * W + i] = packRgb(0.98 + band - polar, 0.95 + band - polar, 0.84 + band * 0.8 - polar)
        }
        return map
    }

    private fun mercury(): SurfaceMap {
        val grid = MapGrid(W, H); val map = SurfaceMap(W, H)
        val alb = FloatArray(W * H); val height = FloatArray(W * H)
        val r = BodySurface.mercuryRadiusKm
        val rays = listOf(
            RaySystem(11.0, -31.5, 30.0, r, 16, 0.30, 0.12, 0.10, 0.20, 0.0, 15.0, 35.0, 51),
            RaySystem(58.0, 17.0, 50.0, r, 18, 0.45, 0.10, 0.08, 0.15, 0.0, 15.0, 35.0, 52),
            RaySystem(-20.0, 120.0, 30.0, r, 14, 0.30, 0.10, 0.08, 0.15, 0.0, 15.0, 30.0, 53),
            RaySystem(-35.0, -60.0, 25.0, r, 12, 0.25, 0.10, 0.08, 0.15, 0.0, 15.0, 30.0, 54),
        )
        eachTexel(grid) { i, j, x, y, z ->
            val n1 = SurfaceNoise.fbm(x * 2.5, y * 2.5, z * 2.5, 4, 61)
            val n2 = SurfaceNoise.fbm(x * 12.0, y * 12.0, z * 12.0, 4, 62, 0.55)
            var a = 0.66 + 0.07 * n1 + 0.06 * n2
            // Smooth plains (slightly brighter) and low-reflectance patches (darker).
            val plains = sstep(0.15, 0.3, SurfaceNoise.fbm(x * 4.0 + 3, y * 4.0, z * 4.0, 3, 63))
            a += 0.04 * plains - 0.08 * sstep(0.18, 0.32, SurfaceNoise.fbm(x * 3.0 - 7, y * 3.0, z * 3.0, 3, 64))
            val streak = SurfaceNoise.noise(x * 30.0, y * 30.0, z * 30.0, 65) * 0.5 + 0.3 * n2
            for (rs in rays) a += rs.brightness(x, y, z, streak)
            alb[j * W + i] = a.toFloat()
            height[j * W + i] = ((1.0 - 0.6 * plains) * (2.0 * n1 + 1.2 * n2)).toFloat()
        }
        val rnd = Random(9090)
        for (c in 0 until 900) {
            val lat = Math.toDegrees(kotlin.math.asin(rnd.nextDouble() * 2 - 1))
            val lon = rnd.nextDouble() * 360.0 - 180.0
            val d = min(400.0, 50.0 * (1.0 - rnd.nextDouble()).pow(-0.55))
            val fresh = if (rnd.nextDouble() < 0.08) 0.10 else 0.0
            CraterRaster.add(grid, height, alb, lat, lon, d, r, fresh, depthScale = 0.8)
        }
        CraterRaster.add(grid, height, alb, 30.0, 170.0, 1550.0, r, 0.0, depthScale = 0.5)   // Caloris
        for (k in 0 until W * H) {
            val a = alb[k].toDouble().coerceIn(0.05, 1.0)
            map.rgb[k] = packRgb(a * 1.0, a * 0.95, a * 0.89)
        }
        grid.gradients(height, r, map)
        return map
    }

    private fun uranus(): SurfaceMap {
        val grid = MapGrid(W, H); val map = SurfaceMap(W, H)
        eachTexel(grid) { i, j, x, y, z ->
            val lat = grid.latDeg[j]
            val band = 0.012 * sin(Math.toRadians(lat) * 9.0) + 0.008 * SurfaceNoise.fbm(x * 3.0, y * 3.0, z * 14.0, 3, 71)
            // Brighter polar hood around the north pole, a little darker in the south.
            val hood = 0.08 * sstep(40.0, 65.0, lat) - 0.03 * sstep(-20.0, -60.0, lat)
            map.rgb[j * W + i] = packRgb(0.66 + band + hood, 0.86 + band + hood * 0.7, 0.89 + band + hood * 0.5)
        }
        return map
    }

    private fun neptune(): SurfaceMap {
        val grid = MapGrid(W, H); val map = SurfaceMap(W, H)
        val p = Profile(arrayOf(
            doubleArrayOf(-90.0, 0.32, 0.47, 0.85), doubleArrayOf(-68.0, 0.35, 0.51, 0.89),
            doubleArrayOf(-58.0, 0.32, 0.47, 0.86), doubleArrayOf(-48.0, 0.36, 0.53, 0.92),
            doubleArrayOf(-20.0, 0.38, 0.55, 0.94), doubleArrayOf(0.0, 0.40, 0.57, 0.95),
            doubleArrayOf(25.0, 0.38, 0.55, 0.94), doubleArrayOf(60.0, 0.34, 0.50, 0.90),
            doubleArrayOf(90.0, 0.31, 0.46, 0.85),
        ))
        eachTexel(grid) { i, j, x, y, z ->
            val lat = grid.latDeg[j]; val lon = grid.lonDeg[i]
            p.at(lat + 2.0 * SurfaceNoise.fbm(x * 3.0, y * 3.0, z * 10.0, 3, 81))
            var r = p.outR; var g = p.outG; var b = p.outB
            // A dark oval with a bright companion cloud.
            val ds = spot(lat, lon, -20.0, 40.0, 7.0, 4.5)
            val dk = sstep(1.2, 0.6, ds)
            r = lerp(r, 0.18, dk * 0.7); g = lerp(g, 0.28, dk * 0.7); b = lerp(b, 0.62, dk * 0.7)
            val comp = sstep(1.2, 0.3, spot(lat, lon, -27.0, 32.0, 5.0, 1.4))
            // Bright streaky methane clouds.
            val cloudNoise = SurfaceNoise.fbm(x * 4.0, y * 4.0, z * 30.0, 4, 82)
            val streak1 = exp(-((lat + 44.0) / 2.0).let { it * it }) * sstep(0.12, 0.4, cloudNoise)
            val streak2 = exp(-((lat - 30.0) / 1.8).let { it * it }) * sstep(0.15, 0.45, cloudNoise)
            val white = min(1.0, comp + 0.6 * streak1 + 0.5 * streak2)
            r = lerp(r, 0.86, white * 0.7); g = lerp(g, 0.91, white * 0.7); b = lerp(b, 1.0, white * 0.7)
            map.rgb[j * W + i] = packRgb(r, g, b)
        }
        return map
    }
}
