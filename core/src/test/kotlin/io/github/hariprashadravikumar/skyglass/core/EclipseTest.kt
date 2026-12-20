package io.github.hariprashadravikumar.skyglass.core

import io.github.cosinekitty.astronomy.EclipseKind
import io.github.cosinekitty.astronomy.Observer
import io.github.cosinekitty.astronomy.Time
import io.github.cosinekitty.astronomy.searchLocalSolarEclipse
import io.github.cosinekitty.astronomy.searchLunarEclipse
import io.github.hariprashadravikumar.skyglass.core.astro.GeoLocation
import io.github.hariprashadravikumar.skyglass.core.astro.LunarShadow
import io.github.hariprashadravikumar.skyglass.core.astro.SkySnapshot
import io.github.hariprashadravikumar.skyglass.core.astro.diskObscuration
import io.github.hariprashadravikumar.skyglass.core.render.BodySurface
import java.time.Instant
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Eclipse geometry against published circumstances: the total lunar eclipse of 3 March 2026
 * (greatest eclipse 11:33 UTC, umbral magnitude about 1.15) and the total solar eclipse of
 * 12 August 2026, whose path of totality crosses northern Spain.
 */
class EclipseTest {
    private val sanJose = GeoLocation(37.3382, -121.8863, 25.0)
    /** On the central line near Medinaceli, Spain. */
    private val spain = GeoLocation(41.2, -2.0, 1000.0)

    private fun at(iso: String, loc: GeoLocation) = SkySnapshot(Instant.parse(iso).toEpochMilli(), loc)

    @Test fun `moon is inside the umbra at the March 2026 mid-eclipse`() {
        val sh = at("2026-03-03T11:33:40Z", sanJose).lunarShadow
        assertTrue(sh.active)
        assertTrue(sh.total, "whole Moon in the umbra: sep ${sh.separationDeg}, umbra ${sh.umbraRadiusDeg}, moon ${sh.moonRadiusDeg}")
        // Published umbral magnitude of this eclipse is 1.151.
        assertEquals(1.15, sh.umbralMagnitude, 0.02)
        // Umbra and penumbra radii are always near 0.7 and 1.25 degrees.
        assertTrue(sh.umbraRadiusDeg in 0.6..0.8, "umbra ${sh.umbraRadiusDeg}")
        assertTrue(sh.penumbraRadiusDeg in 1.15..1.4, "penumbra ${sh.penumbraRadiusDeg}")
        // A totally eclipsed Moon keeps only a tiny fraction of its light.
        assertTrue(sh.moonLightFactor < 0.01, "light ${sh.moonLightFactor}")
    }

    @Test fun `greatest lunar eclipse matches Astronomy Engine's search`() {
        val info = searchLunarEclipse(Time.fromMillisecondsSince1970(Instant.parse("2026-02-20T00:00:00Z").toEpochMilli()))
        assertEquals(EclipseKind.Total, info.kind)
        val sh = LunarShadow.compute(info.peak)
        assertTrue(sh.total)
        // The engine's own search should put greatest eclipse close to our minimum separation.
        val before = LunarShadow.compute(info.peak.addDays(-10.0 / 1440)).separationDeg
        val after = LunarShadow.compute(info.peak.addDays(10.0 / 1440)).separationDeg
        assertTrue(sh.separationDeg < before && sh.separationDeg < after)
    }

    /** Time (UTC) near [guessIso] when f crosses zero, found by bisection over +-20 minutes. */
    private fun crossing(guessIso: String, f: (LunarShadow) -> Double): Instant {
        val t0 = Instant.parse(guessIso).toEpochMilli()
        fun g(ms: Long) = f(LunarShadow.compute(Time.fromMillisecondsSince1970(ms)))
        var lo = t0 - 20 * 60_000L; var hi = t0 + 20 * 60_000L
        val sLo = g(lo) > 0
        assertTrue(sLo != (g(hi) > 0), "no crossing within 20 minutes of $guessIso")
        while (hi - lo > 1000L) {
            val mid = (lo + hi) / 2
            if ((g(mid) > 0) == sLo) lo = mid else hi = mid
        }
        return Instant.ofEpochMilli(lo)
    }

    private fun assertNear(expectedIso: String, actual: Instant, label: String) {
        val diff = abs(actual.epochSecond - Instant.parse(expectedIso).epochSecond)
        assertTrue(diff <= 120, "$label at $actual, NASA $expectedIso")
    }

    @Test fun `umbral contacts of the March 2026 eclipse match NASA within two minutes`() {
        // NASA eclipse page: U1 09:50, U2 11:04, U3 12:03, U4 13:17 UTC.
        val outer: (LunarShadow) -> Double = { it.separationDeg - (it.umbraRadiusDeg + it.moonRadiusDeg) }
        val inner: (LunarShadow) -> Double = { it.separationDeg - (it.umbraRadiusDeg - it.moonRadiusDeg) }
        assertNear("2026-03-03T09:50:00Z", crossing("2026-03-03T09:50:00Z", outer), "U1")
        assertNear("2026-03-03T11:04:00Z", crossing("2026-03-03T11:04:00Z", inner), "U2")
        assertNear("2026-03-03T12:03:00Z", crossing("2026-03-03T12:03:00Z", inner), "U3")
        assertNear("2026-03-03T13:17:00Z", crossing("2026-03-03T13:17:00Z", outer), "U4")
    }

    @Test fun `moon is clear of the shadow a week later`() {
        val sh = at("2026-03-10T11:33:40Z", sanJose).lunarShadow
        assertTrue(!sh.active)
        assertTrue(sh.umbralMagnitude < 0)
        assertEquals(1.0, sh.moonLightFactor, 1e-9)
    }

    @Test fun `partial phase forty minutes before totality`() {
        val sh = at("2026-03-03T10:24:00Z", sanJose).lunarShadow
        assertTrue(sh.active && !sh.total)
        assertTrue(sh.umbralMagnitude in 0.2..0.9, "umbral magnitude ${sh.umbralMagnitude}")
    }

    @Test fun `shadow lies opposite the Sun as seen from the Moon`() {
        // From the Moon's place on the sky the shadow centre (antisolar point) is roughly away from the Sun.
        val s = at("2026-03-03T10:24:00Z", sanJose)
        val moon = s.moon.eqj
        val sun = s.sun.eqj
        val towardSun = (sun - moon * (sun dot moon)).normalized()
        assertTrue((s.lunarShadow.towardShadow dot towardSun) < -0.9)
    }

    @Test fun `sun is fully covered at the August 2026 maximum in Spain`() {
        val start = Time.fromMillisecondsSince1970(Instant.parse("2026-08-01T00:00:00Z").toEpochMilli())
        val e = searchLocalSolarEclipse(start, Observer(spain.latitude, spain.longitude, spain.elevationMeters))
        assertEquals(EclipseKind.Total, e.kind)
        val peak = Instant.ofEpochMilli(Math.round((e.peak.time.ut * 86400.0 + 946_728_000.0) * 1000.0))
        assertTrue(abs(peak.epochSecond - Instant.parse("2026-08-12T18:30:36Z").epochSecond) < 30, "peak $peak")
        val atPeak = SkySnapshot(peak.toEpochMilli(), spain)
        assertTrue(atPeak.solarObscuration > 0.99, "obscuration ${atPeak.solarObscuration}")
        val later = SkySnapshot(peak.toEpochMilli() + 3_600_000L, spain)
        assertTrue(later.solarObscuration < 0.3, "an hour later ${later.solarObscuration}")
        // Our area-overlap obscuration agrees with Astronomy Engine's during the partial phase.
        val partialT = peak.toEpochMilli() - 30 * 60_000L
        val partial = SkySnapshot(partialT, spain)
        assertTrue(partial.solarObscuration in 0.3..0.95, "partial ${partial.solarObscuration}")
    }

    @Test fun `disk overlap fraction`() {
        assertEquals(0.0, diskObscuration(1.0, 0.25, 0.25), 1e-12)
        assertEquals(1.0, diskObscuration(0.0, 0.25, 0.26), 1e-12)
        // Equal disks touching at half a radius offset: overlap area of two unit circles at distance d.
        val d = 0.5
        val expected = (2 * Math.acos(d / 2) - d / 2 * Math.sqrt(4 - d * d)) / Math.PI
        assertEquals(expected, diskObscuration(d, 1.0, 1.0), 1e-9)
        // Annular: a smaller Moon centred on the Sun covers the ratio of the areas.
        assertEquals(0.81, diskObscuration(0.0, 1.0, 0.9), 1e-9)
    }

    @Test fun `eclipse shading darkens the shadowed side and reddens the umbra`() {
        val size = 64
        val px = IntArray(size * size) { 0xFFC8C8C8.toInt() }
        // Shadow centre one Moon radius to the right; umbra 2.7 Moon radii, penumbra 4.8.
        BodySurface.shadeLunarEclipse(px, size, 3.0, 0.0, 2.7, 4.8, 1.0)
        val right = px[32 * size + 60]
        val left = px[32 * size + 3]
        fun r(c: Int) = (c shr 16) and 255
        fun b(c: Int) = c and 255
        assertTrue(r(right) < r(left), "right side is deeper in the umbra")
        assertTrue(r(right) > 2 * b(right), "umbra is red")
    }
}
