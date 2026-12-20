package io.github.hariprashadravikumar.skyglass.core.astro

import io.github.cosinekitty.astronomy.Aberration
import io.github.cosinekitty.astronomy.Body
import io.github.cosinekitty.astronomy.EquatorEpoch
import io.github.cosinekitty.astronomy.Observer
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
    /** IANA time zone such as "America/Los_Angeles", or null to use the phone's zone. */
    val timeZoneId: String? = null,
) {
    val observer get() = Observer(latitude, longitude, elevationMeters)

    /** The site's time zone, or [fallback] (the phone's zone) when the place has none. */
    fun timeZone(fallback: java.util.TimeZone = java.util.TimeZone.getDefault()): java.util.TimeZone =
        timeZoneId?.let { java.util.TimeZone.getTimeZone(it) } ?: fallback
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

/**
 * Atmospheric refraction from a table of Astronomy Engine's "normal" model, so render loops
 * can apply it to every vertex without allocating or calling trigonometry twice.
 */
object Refraction {
    private const val STEP = 0.05
    private val table = DoubleArray((180 / STEP).toInt() + 1) { i ->
        refractionAngle(io.github.cosinekitty.astronomy.Refraction.Normal, -90.0 + i * STEP)
    }

    /** Refraction in degrees to add at a geometric altitude in degrees. */
    fun angle(altDeg: Double): Double {
        val f = ((altDeg + 90.0) / STEP).coerceIn(0.0, (table.size - 1).toDouble())
        val i = f.toInt().coerceAtMost(table.size - 2)
        val t = f - i
        return table[i] * (1 - t) + table[i + 1] * t
    }

    @JvmField var x = 0.0
    @JvmField var y = 0.0
    @JvmField var z = 0.0

    /** Refracts (hx, hy, hz) into [x], [y], [z]. Not thread-safe; render on one thread. */
    fun apply(hx: Double, hy: Double, hz: Double) {
        val horiz = sqrt(hx * hx + hy * hy)
        if (horiz < 1e-9) { x = hx; y = hy; z = hz; return }
        val alt = Math.toDegrees(kotlin.math.atan2(hz, horiz))
        val r = angle(alt)
        if (r == 0.0) { x = hx; y = hy; z = hz; return }
        val newAlt = Math.toRadians(alt + r)
        val k = cos(newAlt) / horiz
        x = hx * k; y = hy * k; z = sin(newAlt)
    }
}

/** Lifts a horizontal vector by atmospheric refraction. */
fun refract(h: Vec3): Vec3 {
    val horiz = sqrt(h.x * h.x + h.y * h.y)
    if (horiz < 1e-9) return h
    val alt = Math.toDegrees(kotlin.math.atan2(h.z, horiz))
    val newAlt = (alt + Refraction.angle(alt)).toRad()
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

    /**
     * The north celestial pole of date as a horizontal unit vector (x north, y west, z up),
     * without refraction. Its altitude equals the observer's latitude.
     */
    val northPoleHor: Vec3 by lazy { (eqjToHor * eqdToEqj(Vec3(0.0, 0.0, 1.0))).normalized() }

    /**
     * The celestial pole above the observer's horizon: north for latitudes from 0 up, south
     * below. An equatorial mount is aligned on this pole, so equatorial views keep it on top.
     */
    val elevatedPoleHor: Vec3 get() = if (location.latitude >= 0) northPoleHor else -northPoleHor

    /** Rotates a vector from the equatorial frame of date back to J2000. */
    private fun eqdToEqj(eqd: Vec3): Vec3 = eqjToEqd.transposed() * eqd

    /** Decimal year, used for stellar proper motion. */
    val year: Double = 2000.0 + time.tt / 365.25

    val bodies: List<BodyState> = SolarBody.entries.map { computeBody(it) }
    val sun: BodyState get() = bodies[0]
    val moon: BodyState get() = bodies[1]

    /** Moon's ecliptic phase angle from new (0) through full (180). */
    val moonPhaseDeg: Double = moonPhase(time)

    /**
     * Annual aberration as a small J2000 vector (Earth's velocity over the speed of light).
     * Adding it to a star's unit vector shifts the star by up to 20.5 arcseconds, matching the
     * aberration already included in the planet positions.
     */
    val aberration: Vec3 = run {
        val s = io.github.cosinekitty.astronomy.baryState(Body.Earth, time)
        val c = 173.1446326846693 // AU per day
        Vec3(s.vx / c, s.vy / c, s.vz / c)
    }

    /** The Moon's place in the Earth's shadow (geocentric), for drawing lunar eclipses. */
    val lunarShadow: LunarShadow by lazy { LunarShadow.compute(time) }

    /** Angle between the topocentric centres of the Sun and the Moon, in degrees. */
    val sunMoonSeparationDeg: Double by lazy {
        Math.toDegrees(kotlin.math.acos((sun.eqj dot moon.eqj).coerceIn(-1.0, 1.0)))
    }

    /**
     * Fraction of the Sun's disk area hidden by the Moon for this observer: 0 outside a solar
     * eclipse, 1 during totality.
     */
    val solarObscuration: Double by lazy {
        diskObscuration(sunMoonSeparationDeg, sun.angularRadiusDeg, moon.angularRadiusDeg)
    }

    /** Moon libration (sub-observer selenographic latitude and longitude). */
    val moonLibration by lazy { io.github.cosinekitty.astronomy.libration(time) }

    /** Rotation axis of a body: RA in hours and Dec in degrees, J2000. */
    fun axis(body: Body) = io.github.cosinekitty.astronomy.rotationAxis(body, time)

    val jupiterMoons: List<JovianMoon> by lazy {
        // The library returns where the moons are; we see where they were when the light left.
        val jupDist = bodies.first { it.def == SolarBody.JUPITER }.distanceAu
        val j = jupiterMoons(time.addDays(-jupDist * 0.0057755183))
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

    /**
     * Horizontal direction of a fixed J2000 direction such as a star. [withAberration] should be
     * false for directions derived from planet positions, which already include it.
     */
    fun toHorizontal(eqj: Vec3, withRefraction: Boolean = true, withAberration: Boolean = true): Vec3 {
        val v = if (withAberration) (eqj + aberration).normalized() else eqj
        val h = eqjToHor * v
        return if (withRefraction) refract(h) else h
    }

    /** Sun altitude in degrees, the main driver of sky brightness. */
    val sunAltitude get() = sun.altitudeDeg
}
