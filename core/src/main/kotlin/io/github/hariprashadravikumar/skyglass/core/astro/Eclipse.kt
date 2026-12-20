package io.github.hariprashadravikumar.skyglass.core.astro

import io.github.cosinekitty.astronomy.Aberration
import io.github.cosinekitty.astronomy.Body
import io.github.cosinekitty.astronomy.Time
import io.github.cosinekitty.astronomy.geoVector
import io.github.hariprashadravikumar.skyglass.core.math.Vec3
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Earth's equatorial radius, the radius used for the horizontal parallax in eclipse work. */
private const val EARTH_RADIUS_KM = 6378.137

/**
 * Where the Moon sits relative to the Earth's shadow, seen from the Earth's centre.
 *
 * Angles are in degrees on the sky at the Moon's distance. The shadow radii follow the
 * classical formulas with the Danjon-style 2% enlargement for the atmosphere:
 * umbra = 1.02 (0.998340 pi_moon - s_sun + pi_sun) and
 * penumbra = 1.02 (0.998340 pi_moon + s_sun + pi_sun),
 * where pi is a horizontal parallax and s_sun the Sun's semi-diameter.
 */
class LunarShadow(
    /** Angle from the shadow axis (the antisolar point) to the Moon's centre. */
    val separationDeg: Double,
    val umbraRadiusDeg: Double,
    val penumbraRadiusDeg: Double,
    /** The Moon's geocentric semi-diameter. */
    val moonRadiusDeg: Double,
    /** J2000 unit vector tangent to the sky at the Moon, pointing toward the shadow centre. */
    val towardShadow: Vec3,
) {
    /** True when any part of the Moon is in the penumbra. */
    val active: Boolean get() = separationDeg < penumbraRadiusDeg + moonRadiusDeg

    /** Fraction of the Moon's diameter inside the umbra (above 1 during totality). */
    val umbralMagnitude: Double get() = (umbraRadiusDeg + moonRadiusDeg - separationDeg) / (2 * moonRadiusDeg)

    val penumbralMagnitude: Double get() = (penumbraRadiusDeg + moonRadiusDeg - separationDeg) / (2 * moonRadiusDeg)

    /** True when the whole Moon is inside the umbra. */
    val total: Boolean get() = separationDeg + moonRadiusDeg < umbraRadiusDeg

    /**
     * Direct sunlight reaching a point [distanceDeg] from the shadow axis, as a fraction of full
     * sunlight (linear). 0 inside the umbra, rising through the penumbra as more of the Sun's disk
     * shows past the Earth's limb.
     */
    fun sunlightAt(distanceDeg: Double): Double = penumbraLight((distanceDeg - umbraRadiusDeg) / (penumbraRadiusDeg - umbraRadiusDeg))

    /**
     * The Moon's total brightness as a fraction of its uneclipsed brightness (linear), averaged
     * over the disk on a coarse grid. Includes the faint red light refracted into the umbra.
     */
    val moonLightFactor: Double by lazy {
        if (!active) return@lazy 1.0
        val n = 9
        var sum = 0.0; var count = 0
        for (j in 0 until n) for (i in 0 until n) {
            val ex = (i + 0.5) / n * 2 - 1; val ey = (j + 0.5) / n * 2 - 1
            if (ex * ex + ey * ey > 1) continue
            // Shadow centre lies along +x at the separation.
            val dx = ex * moonRadiusDeg - separationDeg; val dy = ey * moonRadiusDeg
            val d = sqrt(dx * dx + dy * dy)
            sum += sunlightAt(d) + UMBRA_LIGHT * umbraGlow(d / umbraRadiusDeg)
            count++
        }
        sum / count
    }

    companion object {
        /** Brightness of the umbra's edge relative to full sunlight (linear), from refraction. */
        const val UMBRA_LIGHT = 2.0e-4

        /**
         * Visible fraction of the Sun's disk at fractional position [x] across the penumbra
         * (0 at the umbra's edge, 1 at the penumbra's edge), treating the Earth's limb as straight.
         */
        fun penumbraLight(x: Double): Double {
            if (x <= 0.0) return 0.0
            if (x >= 1.0) return 1.0
            val t = 1.0 - 2.0 * x
            return (acos(t) - t * sqrt(1.0 - t * t)) / PI
        }

        /** Relative strength of refracted light at [rho] = distance / umbra radius (1 at the edge). */
        fun umbraGlow(rho: Double): Double {
            if (rho >= 1.0) return 1.0
            val r = max(rho, 0.0)
            return 0.18 + 0.82 * r * r * r
        }

        fun compute(time: Time): LunarShadow {
            val m = geoVector(Body.Moon, time, Aberration.None)
            val s = geoVector(Body.Sun, time, Aberration.Corrected)
            val moonKm = m.length() * AU_KM
            val sunKm = s.length() * AU_KM
            val moon = Vec3(m.x, m.y, m.z).normalized()
            val anti = Vec3(-s.x, -s.y, -s.z).normalized()
            val piMoon = Math.toDegrees(asin(EARTH_RADIUS_KM / moonKm))
            val piSun = Math.toDegrees(asin(EARTH_RADIUS_KM / sunKm))
            val sSun = Math.toDegrees(asin(SolarBody.SUN.radiusKm / sunKm))
            val umbra = 1.02 * (0.998340 * piMoon - sSun + piSun)
            val penumbra = 1.02 * (0.998340 * piMoon + sSun + piSun)
            val moonR = Math.toDegrees(asin(SolarBody.MOON.radiusKm / moonKm))
            val sep = Math.toDegrees(acos((moon dot anti).coerceIn(-1.0, 1.0)))
            val t = anti - moon * (anti dot moon)
            val toward = if (t.length() > 1e-12) t.normalized() else Vec3(0.0, 0.0, 1.0)
            return LunarShadow(sep, umbra, penumbra, moonR, toward)
        }
    }
}

/**
 * Fraction of the area of a disk of radius [rSun] covered by a disk of radius [rMoon] whose
 * centre is [sep] away (all in the same angular unit). 0 with no contact, 1 when fully covered.
 */
fun diskObscuration(sep: Double, rSun: Double, rMoon: Double): Double {
    if (rSun <= 0.0) return 0.0
    if (sep >= rSun + rMoon) return 0.0
    if (sep <= rMoon - rSun) return 1.0                     // total
    val sunArea = PI * rSun * rSun
    if (sep <= rSun - rMoon) return min(1.0, PI * rMoon * rMoon / sunArea) // annular
    val a = ((sep * sep + rSun * rSun - rMoon * rMoon) / (2 * sep * rSun)).coerceIn(-1.0, 1.0)
    val b = ((sep * sep + rMoon * rMoon - rSun * rSun) / (2 * sep * rMoon)).coerceIn(-1.0, 1.0)
    val k = (-sep + rSun + rMoon) * (sep + rSun - rMoon) * (sep - rSun + rMoon) * (sep + rSun + rMoon)
    val lens = rSun * rSun * acos(a) + rMoon * rMoon * acos(b) - 0.5 * sqrt(max(k, 0.0))
    return (lens / sunArea).coerceIn(0.0, 1.0)
}
