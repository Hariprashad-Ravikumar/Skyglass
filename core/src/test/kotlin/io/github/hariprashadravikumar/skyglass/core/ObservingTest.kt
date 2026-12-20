package io.github.hariprashadravikumar.skyglass.core

import io.github.hariprashadravikumar.skyglass.core.astro.GeoLocation
import io.github.hariprashadravikumar.skyglass.core.astro.InfoBuilder
import io.github.hariprashadravikumar.skyglass.core.astro.SkySnapshot
import io.github.hariprashadravikumar.skyglass.core.astro.SolarBody
import io.github.hariprashadravikumar.skyglass.core.astro.horizontalAzimuth
import io.github.hariprashadravikumar.skyglass.core.astro.horizontalVector
import io.github.hariprashadravikumar.skyglass.core.data.StarCatalog
import io.github.hariprashadravikumar.skyglass.core.math.Vec3
import io.github.hariprashadravikumar.skyglass.core.render.SkyObjectRef
import io.github.hariprashadravikumar.skyglass.core.view.Camera
import java.time.Instant
import kotlin.math.abs
import kotlin.math.asin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Equatorial view orientation, rise and set jumps and zoomed-in star labels. */
class ObservingTest {
    private val sanJose = GeoLocation(37.3382, -121.8863, 25.0, "San Jose", "America/Los_Angeles")
    private val sydney = GeoLocation(-33.8688, 151.2093, 20.0, "Sydney", "Australia/Sydney")
    private val t = Instant.parse("2026-12-20T07:00:00Z").toEpochMilli()
    private val zenith = Vec3(0.0, 0.0, 1.0)

    private fun alt(v: Vec3) = Math.toDegrees(asin(v.z.coerceIn(-1.0, 1.0)))
    private fun close(a: Vec3, b: Vec3, tol: Double = 1e-9) = (a - b).length() < tol

    @Test fun `celestial pole stands at the observer's latitude due north`() {
        val s = SkySnapshot(t, sanJose)
        assertEquals(sanJose.latitude, alt(s.northPoleHor), 0.3)
        val az = horizontalAzimuth(s.northPoleHor)
        assertTrue(az < 0.5 || az > 359.5, "azimuth $az")
        assertTrue(close(s.elevatedPoleHor, s.northPoleHor))
    }

    @Test fun `southern observers keep the south celestial pole on top`() {
        val s = SkySnapshot(t, sydney)
        val p = s.elevatedPoleHor
        assertEquals(-sydney.latitude, alt(p), 0.3)
        assertEquals(180.0, horizontalAzimuth(p), 0.5)
    }

    @Test fun `pole up aiming with the zenith matches a level horizon`() {
        val a = Camera().apply { lookAt(123.0, 41.0) }
        val b = Camera().apply { aimWithPoleUp(horizontalVector(123.0, 41.0), zenith) }
        assertTrue(close(a.forward, b.forward))
        assertTrue(close(a.up, b.up))
    }

    @Test fun `panning around the zenith matches the horizon pan`() {
        val cam = Camera().apply { lookAt(200.0, 30.0) }
        cam.panAroundPole(zenith, 10.0, 5.0)
        // The horizon pan turns azimuth by -right / cos(alt) and adds to altitude.
        val expected = Camera().apply { lookAt(200.0 - 10.0 / kotlin.math.cos(Math.toRadians(30.0)), 35.0) }
        assertTrue(close(cam.forward, expected.forward, 1e-9), "${cam.forward} vs ${expected.forward}")
        assertTrue(close(cam.up, expected.up, 1e-9))
    }

    @Test fun `equatorial pan keeps declination for a sideways drag and the pole on top`() {
        val s = SkySnapshot(t, sanJose)
        val pole = s.northPoleHor
        val cam = Camera().apply { aimWithPoleUp(horizontalVector(180.0, 40.0), pole) }
        val dec0 = Math.toDegrees(asin(cam.forward dot pole))
        cam.panAroundPole(pole, 15.0, 0.0)
        assertEquals(dec0, Math.toDegrees(asin(cam.forward dot pole)), 1e-9)
        cam.panAroundPole(pole, 0.0, 7.0)
        assertEquals(dec0 + 7.0, Math.toDegrees(asin(cam.forward dot pole)), 1e-9)
        // Up lies in the plane of forward and the pole, on the pole's side: no twist.
        assertTrue(abs((cam.forward cross pole) dot cam.up) < 1e-9)
        assertTrue((cam.up dot pole) > 0)
        // Dragging over the pole stops just short of it instead of flipping the view.
        cam.panAroundPole(pole, 0.0, 200.0)
        assertTrue((cam.forward dot pole) > 0.9999 && (cam.up dot pole) > 0)
    }

    @Test fun `rise transit and set come in order and transit is the highest point`() {
        val sky = TestData.sky
        val info = InfoBuilder(sky) { it.toString() }
        val s = SkySnapshot(t, sanJose)
        val sirius = (0 until sky.stars.size).first { sky.stars.properName[it] == "Sirius" }
        val rts = assertNotNull(info.riseTransitSet(SkyObjectRef.Star(sirius), s))
        val rise = assertNotNull(rts.rise); val transit = assertNotNull(rts.highest); val set = assertNotNull(rts.set)
        assertTrue(listOf(rise, transit, set).all { it > t && it < t + 26 * 3_600_000L })
        // Sirius (dec -16.7) culminates at 90 - 37.3 - 16.7 = 36 degrees in San Jose.
        sky.stars.updateEpoch(s.year)
        val v = Vec3(sky.stars.xyz[sirius * 3].toDouble(), sky.stars.xyz[sirius * 3 + 1].toDouble(), sky.stars.xyz[sirius * 3 + 2].toDouble())
        assertEquals(36.0, alt(SkySnapshot(transit, sanJose).toHorizontal(v)), 0.5)
        assertEquals(0.0, alt(SkySnapshot(rise, sanJose).toHorizontal(v)), 0.3)
        // The card's own copy matches.
        val card = assertNotNull(info.build(SkyObjectRef.Star(sirius), s).riseSet)
        assertEquals(rts.transit, card.transit)
    }

    @Test fun `planets get times and constellations do not`() {
        val sky = TestData.sky
        val info = InfoBuilder(sky) { it.toString() }
        val s = SkySnapshot(t, sanJose)
        val moon = assertNotNull(info.riseTransitSet(SkyObjectRef.Planet(SolarBody.MOON), s))
        assertNotNull(moon.highest)
        assertNull(info.riseTransitSet(SkyObjectRef.ConstellationRef(sky.constellations.constellations.first()), s))
    }

    @Test fun `zoomed in stars get designations and then HIP numbers`() {
        val stars = TestData.sky.stars
        val named = (0 until stars.size).first { stars.properName[it] == "Betelgeuse" }
        assertEquals("Betelgeuse", stars.labelFor(named, 120.0))
        val bayerOnly = (0 until stars.size).first { stars.properName[it] == null && stars.bayer[it] != null && stars.constellation[it] != null }
        assertNull(stars.labelFor(bayerOnly, 60.0))
        assertEquals(stars.designation(bayerOnly), stars.labelFor(bayerOnly, 20.0))
        assertEquals(stars.designation(bayerOnly), stars.labelFor(bayerOnly, 1.0))
        val plain = (0 until stars.size).first { stars.properName[it] == null && stars.designation(it) == null && stars.hip[it] > 0 }
        assertNull(stars.labelFor(plain, StarCatalog.HIP_FOV + 1))
        assertEquals("HIP ${stars.hip[plain]}", stars.labelFor(plain, 2.0))
    }
}
