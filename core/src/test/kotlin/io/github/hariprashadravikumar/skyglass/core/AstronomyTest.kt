package io.github.hariprashadravikumar.skyglass.core

import io.github.hariprashadravikumar.skyglass.core.astro.GeoLocation
import io.github.hariprashadravikumar.skyglass.core.astro.InfoBuilder
import io.github.hariprashadravikumar.skyglass.core.astro.SkySnapshot
import io.github.hariprashadravikumar.skyglass.core.astro.SolarBody
import io.github.hariprashadravikumar.skyglass.core.math.Vec3
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Checks the sky against events whose times are published by observatories (USNO, IMCCE, NASA eclipse pages).
 * Tolerances are set from how precisely those events are tabulated, not from what the code happens to produce.
 */
class AstronomyTest {
    private val greenwich = GeoLocation(51.4779, -0.0015, 46.0)
    private val sanJose = GeoLocation(37.3382, -121.8863, 25.0)

    private fun at(iso: String, loc: GeoLocation = greenwich) = SkySnapshot(Instant.parse(iso).toEpochMilli(), loc)
    private fun sep(a: Vec3, b: Vec3) = Math.toDegrees(acos((a dot b).coerceIn(-1.0, 1.0)))

    @Test fun `sun declination at the June 2026 solstice is the obliquity`() {
        // Solstice 2026 June 21 08:24 UTC (USNO). Declination then equals the obliquity, 23.44 degrees.
        val s = at("2026-06-21T08:24:00Z")
        assertEquals(23.436, s.sun.decOfDateDeg, 0.01)
    }

    @Test fun `sun crosses the equator at the March 2026 equinox`() {
        // Equinox 2026 March 20 14:46 UTC (USNO).
        val s = at("2026-03-20T14:46:00Z")
        assertEquals(0.0, s.sun.decOfDateDeg, 0.01)
    }

    @Test fun `moon covers the sun at the 12 August 2026 total eclipse`() {
        // Greatest eclipse 2026 Aug 12 17:46 UTC near 65.2 N, 25.2 W (NASA eclipse catalogue).
        val s = at("2026-08-12T17:46:00Z", GeoLocation(65.2, -25.2, 0.0))
        val d = sep(s.sun.eqj, s.moon.eqj)
        assertTrue(d < 0.1, "Sun and Moon centres $d degrees apart")
    }

    @Test fun `moon is opposite the sun at the 3 March 2026 lunar eclipse`() {
        // Greatest eclipse 2026 Mar 3 11:33 UTC (NASA). Geocentric opposition within the umbra radius.
        val s = SkySnapshot(Instant.parse("2026-03-03T11:33:00Z").toEpochMilli(), GeoLocation(0.0, -150.0, 0.0))
        val d = sep(s.sun.eqj, s.moon.eqj)
        assertTrue(abs(180.0 - d) < 1.3, "Elongation $d")
        assertTrue(s.moon.phaseFraction > 0.99)
    }

    @Test fun `polaris sits at the observer's latitude`() {
        val sky = TestData.sky
        val i = (0 until sky.stars.size).first { sky.stars.properName[it] == "Polaris" }
        for (loc in listOf(greenwich, sanJose, GeoLocation(64.1, -21.9))) {
            val s = SkySnapshot(Instant.parse("2026-12-20T07:00:00Z").toEpochMilli(), loc)
            sky.stars.updateEpoch(s.year)
            val v = Vec3(sky.stars.xyz[i * 3].toDouble(), sky.stars.xyz[i * 3 + 1].toDouble(), sky.stars.xyz[i * 3 + 2].toDouble())
            val alt = Math.toDegrees(asin(s.toHorizontal(v, withRefraction = false).z))
            assertEquals(loc.latitude, alt, 0.8)
        }
    }

    @Test fun `san jose sunrise on 21 December 2026`() {
        // USNO gives sunrise 07:19 PST for San Jose around the December solstice.
        val start = ZonedDateTime.of(2026, 12, 21, 0, 0, 0, 0, ZoneId.of("America/Los_Angeles")).toInstant().toEpochMilli()
        val s = SkySnapshot(start, sanJose)
        val rts = InfoBuilder(TestData.sky) { it.toString() }.bodyRiseSet(SolarBody.SUN.body, s)
        val rise = assertNotNull(rts.rise)
        val local = Instant.ofEpochMilli(rise).atZone(ZoneId.of("America/Los_Angeles"))
        val minutes = local.hour * 60 + local.minute
        assertEquals((7 * 60 + 19).toDouble(), minutes.toDouble(), 3.0)
    }

    @Test fun `jupiter and venus magnitudes are in their usual range`() {
        val s = at("2026-12-20T07:00:00Z")
        val jup = s.bodies.first { it.def == SolarBody.JUPITER }
        val ven = s.bodies.first { it.def == SolarBody.VENUS }
        assertTrue(jup.magnitude in -2.95..-1.6, "Jupiter ${jup.magnitude}")
        assertTrue(ven.magnitude in -4.9..-3.7, "Venus ${ven.magnitude}")
    }

    @Test fun `moon angular diameter is about half a degree`() {
        val s = at("2026-12-20T07:00:00Z")
        assertTrue(s.moon.angularRadiusDeg * 2 in 0.49..0.57)
    }

    @Test fun `saturn ring tilt is small near the 2025 ring plane crossing`() {
        val s = at("2025-03-23T00:00:00Z")
        val sat = s.bodies.first { it.def == SolarBody.SATURN }
        assertTrue(abs(sat.ringTiltDeg) < 2.0, "tilt ${sat.ringTiltDeg}")
    }
}
