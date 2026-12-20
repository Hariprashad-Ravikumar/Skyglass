package io.github.hariprashadravikumar.skyglass.core.astro

import io.github.cosinekitty.astronomy.Aberration
import io.github.cosinekitty.astronomy.Body
import io.github.cosinekitty.astronomy.EquatorEpoch
import io.github.cosinekitty.astronomy.Observer
import io.github.cosinekitty.astronomy.Refraction
import io.github.cosinekitty.astronomy.RotationMatrix
import io.github.cosinekitty.astronomy.Time
import io.github.cosinekitty.astronomy.equator
import io.github.cosinekitty.astronomy.illumination
import io.github.cosinekitty.astronomy.jupiterMoons
import io.github.cosinekitty.astronomy.moonPhase
import io.github.cosinekitty.astronomy.refractionAngle
import io.github.cosinekitty.astronomy.rotationEqjEqd
import io.github.cosinekitty.astronomy.rotationEqjHor
import io.github.hariprashadravikumar.skyglass.core.math.Mat3
import io.github.hariprashadravikumar.skyglass.core.math.Vec3
import io.github.hariprashadravikumar.skyglass.core.math.toDeg
import io.github.hariprashadravikumar.skyglass.core.math.toRad
import io.github.hariprashadravikumar.skyglass.core.math.wrap360
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class GeoLocation(
    val latitude: Double,
    val longitude: Double,
    val elevationMeters: Double = 0.0,
    val name: String = "",
) {
    val observer get() = Observer(latitude, longitude, elevationMeters)
}

const val AU_KM = 149_597_870.7

/** A Solar System body the app draws. Colours are ARGB. */
enum class SolarBody(val body: Body, val displayName: String, val radiusKm: Double, val color: Int) {
    SUN(Body.Sun, "Sun", 695_700.0, 0xFFFFF4DC.toInt()),
    MOON(Body.Moon, "Moon", 1_737.4, 0xFFF0EEE6.toInt()),
    MERCURY(Body.Mercury, "Mercury", 2_439.7, 0xFFD8CCBE.toInt()),
    VENUS(Body.Venus, "Venus", 6_051.8, 0xFFFFF8E0.toInt()),
    MARS(Body.Mars, "Mars", 3_396.2, 0xFFFF9A66.toInt()),
    JUPITER(Body.Jupiter, "Jupiter", 71_492.0, 0xFFF2DEC4.toInt()),
    SATURN(Body.Saturn, "Saturn", 60_268.0, 0xFFF0DCA8.toInt()),
    URANUS(Body.Uranus, "Uranus", 25_559.0, 0xFFB8E6F0.toInt()),
    NEPTUNE(Body.Neptune, "Neptune", 24_764.0, 0xFF8EAAFF.toInt()),
    PLUTO(Body.Pluto, "Pluto", 1_188.3, 0xFFD6C2AE.toInt());

    val isPlanet get() = this != SUN && this != MOON
}

/** Where a body is at one instant, as seen by the observer. */
class BodyState(
    val def: SolarBody,
    /** Topocentric J2000 equatorial unit vector. */
    val eqj: Vec3,
    /** Horizontal unit vector (x north, y west, z up), with refraction applied. */
    val hor: Vec3,
    val raOfDateHours: Double,
    val decOfDateDeg: Double,
    val distanceAu: Double,
    val magnitude: Double,
    val angularRadiusDeg: Double,
    /** Illuminated fraction 0..1. */
    val phaseFraction: Double,
    /** Sun-body-observer angle in degrees. */
    val phaseAngleDeg: Double,
    /** Saturn's ring tilt in degrees, 0 for other bodies. */
    val ringTiltDeg: Double,
) {
    val altitudeDeg get() = asin(hor.z.coerceIn(-1.0, 1.0)).toDeg()
    val azimuthDeg get() = horizontalAzimuth(hor)
}

/** Azimuth in degrees east of north for a horizontal vector (x north, y west). */
fun horizontalAzimuth(h: Vec3): Double = wrap360(atan2(-h.y, h.x).toDeg())

fun horizontalVector(azDeg: Double, altDeg: Double): Vec3 {
    val a = azDeg.toRad(); val h = altDeg.toRad()
    return Vec3(cos(h) * cos(a), -cos(h) * sin(a), sin(h))
}

fun RotationMatrix.toMat3(): Mat3 {
    // Astronomy Engine stores rot[i][j] so that v' = rot^T-style: x' = rot[0][0]*x + rot[1][0]*y + rot[2][0]*z
    val r = rot
    return Mat3(doubleArrayOf(
        r[0][0], r[1][0], r[2][0],
        r[0][1], r[1][1], r[2][1],
        r[0][2], r[1][2], r[2][2],
    ))
}

/** Lifts a horizontal vector by atmospheric refraction. */
fun refract(h: Vec3): Vec3 {
    val alt = asin(h.z.coerceIn(-1.0, 1.0)).toDeg()
    if (alt < -2.0) return h
    val r = refractionAngle(Refraction.Normal, alt)
    val newAlt = (alt + r).toRad()
    val horiz = sqrt(h.x * h.x + h.y * h.y)
    if (horiz < 1e-9) return h
    val k = cos(newAlt) / horiz
    return Vec3(h.x * k, h.y * k, sin(newAlt))
}

/** Galilean moon position relative to Jupiter. */
class JovianMoon(val name: String, val eqj: Vec3)

/**
 * A snapshot of the sky for one time and place: rotation matrices plus Sun, Moon and planets.
 * Building one costs a few milliseconds, so the view rebuilds it only when time or place changes.
 */
class SkySnapshot(val utcMillis: Long, val location: GeoLocation) {
    val time: Time = Time.fromMillisecondsSince1970(utcMillis)
    private val observer = location.observer

    /** J2000 equatorial to horizontal (x north, y west, z up). */
    val eqjToHor: Mat3 = rotationEqjHor(time, observer).toMat3()
    val horToEqj: Mat3 = eqjToHor.transposed()
    /** J2000 equatorial to equatorial of date. */
    val eqjToEqd: Mat3 = rotationEqjEqd(time).toMat3()

    /** Decimal year, used for stellar proper motion. */
    val year: Double = 2000.0 + time.tt / 365.25

    val bodies: List<BodyState> = SolarBody.entries.map { computeBody(it) }
    val sun: BodyState get() = bodies[0]
    val moon: BodyState get() = bodies[1]

    /** Moon's ecliptic phase angle from new (0) through full (180). */
    val moonPhaseDeg: Double = moonPhase(time)

    val jupiterMoons: List<JovianMoon> by lazy {
        val j = jupiterMoons(time)
        listOf("Io" to j.io, "Europa" to j.europa, "Ganymede" to j.ganymede, "Callisto" to j.callisto)
            .map { (n, s) -> JovianMoon(n, Vec3(s.x, s.y, s.z)) }
    }

    private fun computeBody(def: SolarBody): BodyState {
        val eqj = equator(def.body, time, observer, EquatorEpoch.J2000, Aberration.Corrected)
        val eqd = equator(def.body, time, observer, EquatorEpoch.OfDate, Aberration.Corrected)
        val v = Vec3(eqj.vec.x, eqj.vec.y, eqj.vec.z).normalized()
        val hor = refract(eqjToHor * v)
        val ill = runCatching { illumination(def.body, time) }.getOrNull()
        val mag = when (def) {
            SolarBody.SUN -> -26.74
            else -> ill?.mag ?: 0.0
        }
        return BodyState(
            def = def, eqj = v, hor = hor,
            raOfDateHours = eqd.ra, decOfDateDeg = eqd.dec,
            distanceAu = eqj.dist,
            magnitude = mag,
            angularRadiusDeg = Math.toDegrees(asin((def.radiusKm / (eqj.dist * AU_KM)).coerceAtMost(1.0))),
            phaseFraction = if (def == SolarBody.SUN) 1.0 else ill?.phaseFraction ?: 1.0,
            phaseAngleDeg = if (def == SolarBody.SUN) 0.0 else ill?.phaseAngle ?: 0.0,
            ringTiltDeg = if (def == SolarBody.SATURN) ill?.ringTilt ?: 0.0 else 0.0,
        )
    }

    fun toHorizontal(eqj: Vec3, withRefraction: Boolean = true): Vec3 {
        val h = eqjToHor * eqj
        return if (withRefraction) refract(h) else h
    }

    /** Sun altitude in degrees, the main driver of sky brightness. */
    val sunAltitude get() = sun.altitudeDeg
}
