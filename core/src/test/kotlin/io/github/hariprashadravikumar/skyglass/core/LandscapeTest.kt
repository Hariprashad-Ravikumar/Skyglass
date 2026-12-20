package io.github.hariprashadravikumar.skyglass.core

import io.github.hariprashadravikumar.skyglass.core.astro.GeoLocation
import io.github.hariprashadravikumar.skyglass.core.astro.SkySnapshot
import io.github.hariprashadravikumar.skyglass.core.astro.horizontalAzimuth
import io.github.hariprashadravikumar.skyglass.core.render.Landscape
import io.github.hariprashadravikumar.skyglass.core.render.Painter
import io.github.hariprashadravikumar.skyglass.core.render.SkyObjectRef
import io.github.hariprashadravikumar.skyglass.core.render.SkyRenderer
import io.github.hariprashadravikumar.skyglass.core.render.SkySettings
import io.github.hariprashadravikumar.skyglass.core.render.hidesBelowHorizon
import io.github.hariprashadravikumar.skyglass.core.view.Camera
import java.time.Instant
import kotlin.math.asin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class LandscapeTest {
    private class TriPainter(override val width: Int, override val height: Int) : Painter {
        override val density = 2.6f
        var vertices = 0
        override fun clear(color: Int) {}
        override fun triangles(xy: FloatArray, colors: IntArray, vertexCount: Int) {
            check(vertexCount % 3 == 0)
            check((0 until vertexCount * 2).all { xy[it].isFinite() })
            vertices += vertexCount
        }
        override fun lines(xy: FloatArray, floatCount: Int, color: Int, width: Float) { check(xy.take(floatCount).all { it.isFinite() }) }
        override fun points(xy: FloatArray, pointCount: Int, diameter: Float, color: Int) { check(diameter > 0 && (0 until pointCount * 2).all { xy[it].isFinite() }) }
        override fun glow(x: Float, y: Float, radius: Float, color: Int) {}
        override fun circle(x: Float, y: Float, radius: Float, color: Int, fill: Boolean, strokeWidth: Float) {}
        override fun ellipse(x: Float, y: Float, rx: Float, ry: Float, rotationDeg: Float, color: Int, fill: Boolean, strokeWidth: Float) {}
        override fun polygon(xy: FloatArray, pointCount: Int, color: Int) {}
        override fun text(text: String, x: Float, y: Float, size: Float, color: Int, align: Int, bold: Boolean) {}
        override fun textWidth(text: String, size: Float, bold: Boolean) = text.length * size * 0.55f
        override fun image(pixels: IntArray, size: Int, x: Float, y: Float, drawSize: Float, rotationDeg: Float, slot: Int, version: Int) {}
    }

    @Test fun `every landscape has a label and only the transparent one shows the sky below`() {
        assertEquals(Landscape.entries.size, Landscape.entries.map { it.label }.toSet().size)
        for (k in Landscape.entries) {
            val s = SkySettings().apply { landscape = k }
            assertEquals(k != Landscape.NONE_TRANSPARENT, s.hidesBelowHorizon)
            s.ground = false
            assertFalse(s.hidesBelowHorizon)
        }
        assertEquals(Landscape.FOREST, SkySettings().landscape)
    }

    @Test fun `skylines are seamless at north and stay in range`() {
        for (k in Landscape.entries) {
            assertEquals(k.skylineAltitude(0.0), k.skylineAltitude(360.0), 1e-9, "$k at north")
            var top = 0.0
            for (i in 0 until 3600) {
                val h = k.skylineAltitude(i * 0.1)
                assertTrue(h.isFinite())
                top = maxOf(top, h)
            }
            when (k) {
                Landscape.OCEAN, Landscape.NONE_TRANSPARENT -> assertEquals(0.0, top)
                Landscape.MOUNTAINS -> assertTrue(top in 7.0..12.0, "mountain peaks $top")
                else -> assertTrue(top in 0.5..4.6, "$k top $top")
            }
        }
    }

    @Test fun `every landscape draws at every zoom with a bounded triangle count`() {
        val renderer = SkyRenderer(TestData.sky)
        val times = listOf("2026-12-20T07:00:00Z", "2026-12-21T00:45:00Z", "2026-12-20T20:00:00Z", "2026-12-20T11:00:00Z")
        for (k in Landscape.entries) {
            val settings = SkySettings().apply { landscape = k }
            var most = 0
            var worst = ""
            for (t in times) {
                val snap = SkySnapshot(Instant.parse(t).toEpochMilli(), GeoLocation(37.3, -121.9))
                for (fov in doubleArrayOf(180.0, 90.0, 30.0, 10.0, 1.0, 0.1)) for (alt in doubleArrayOf(-89.0, -20.0, 0.0, 2.0, 30.0, 89.0)) {
                    for (az in doubleArrayOf(0.0, 117.0, 204.0, 359.99)) {
                        val p = TriPainter(1080, 2340)
                        renderer.render(p, snap, Camera(fovDeg = fov).apply { lookAt(az, alt) }, settings, null)
                        if (p.vertices / 3 > most) { most = p.vertices / 3; worst = "$t fov $fov alt $alt az $az" }
                    }
                }
            }
            println("$k: at most $most triangles a frame ($worst)")
            assertTrue(most < 60_000, "$k drew $most triangles")
        }
    }

    @Test fun `a star behind the mountains cannot be picked`() {
        val sky = TestData.sky
        val renderer = SkyRenderer(sky)
        val loc = GeoLocation(37.3, -121.9)
        // Find a bright star that is above the horizon but below the mountain skyline.
        for (hour in 0 until 48) {
            val snap = SkySnapshot(Instant.parse("2026-12-20T00:00:00Z").toEpochMilli() + hour * 1_800_000L, loc)
            if (snap.sunAltitude > -18.0) continue
            for (i in 0 until sky.stars.size) {
                if (sky.stars.mag[i] > 2.5f) continue
                val h = renderer.horizontalOf(SkyObjectRef.Star(i), snap)!!
                val alt = Math.toDegrees(asin(h.z)); val az = horizontalAzimuth(h)
                if (alt < 4.0 || alt > Landscape.MOUNTAINS.skylineAltitude(az) - 0.8) continue
                val cam = Camera(fovDeg = 40.0).apply { lookAt(az, alt) }
                val p = TriPainter(1080, 2340)
                renderer.render(p, snap, cam, SkySettings().apply { landscape = Landscape.MOUNTAINS }, null)
                assertNotEquals<SkyObjectRef?>(SkyObjectRef.Star(i), renderer.pick(540f, 1170f, 30f))
                renderer.render(p, snap, cam, SkySettings().apply { landscape = Landscape.NONE_TRANSPARENT }, null)
                assertEquals<SkyObjectRef?>(SkyObjectRef.Star(i), renderer.pick(540f, 1170f, 30f))
                return
            }
        }
        error("no bright star behind the mountains in two days")
    }
}
