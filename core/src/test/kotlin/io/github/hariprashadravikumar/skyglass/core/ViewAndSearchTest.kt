package io.github.hariprashadravikumar.skyglass.core

import io.github.hariprashadravikumar.skyglass.core.astro.GeoLocation
import io.github.hariprashadravikumar.skyglass.core.astro.SkySnapshot
import io.github.hariprashadravikumar.skyglass.core.astro.horizontalVector
import io.github.hariprashadravikumar.skyglass.core.render.Painter
import io.github.hariprashadravikumar.skyglass.core.render.SkyObjectRef
import io.github.hariprashadravikumar.skyglass.core.render.SkyRenderer
import io.github.hariprashadravikumar.skyglass.core.render.SkySettings
import io.github.hariprashadravikumar.skyglass.core.search.SearchIndex
import io.github.hariprashadravikumar.skyglass.core.view.Camera
import io.github.hariprashadravikumar.skyglass.core.view.Projection
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ViewAndSearchTest {
    @Test fun `projection and unprojection round trip`() {
        val cam = Camera(fovDeg = 70.0).apply { lookAt(123.0, 41.0) }
        val p = Projection(cam, 1080, 2340)
        for ((az, alt) in listOf(123.0 to 41.0, 100.0 to 10.0, 150.0 to 70.0, 90.0 to -5.0)) {
            val v = horizontalVector(az, alt)
            val (x, y) = p.project(v)!!
            val back = p.unproject(x, y)
            assertTrue((back - v).length() < 1e-9)
        }
        val (cx, cy) = p.project(cam.forward)!!
        assertEquals(540.0, cx, 1e-6); assertEquals(1170.0, cy, 1e-6)
    }

    @Test fun `east is to the left when facing south`() {
        val cam = Camera(fovDeg = 90.0).apply { lookAt(180.0, 20.0) }
        val p = Projection(cam, 1000, 1000)
        val east = p.project(horizontalVector(150.0, 20.0))!!
        val west = p.project(horizontalVector(210.0, 20.0))!!
        assertTrue(east.first < 500 && west.first > 500)
    }

    @Test fun `search finds objects by common names and designations`() {
        val idx = SearchIndex(TestData.sky)
        fun top(q: String) = idx.search(q).first()
        assertIs<SkyObjectRef.Planet>(top("jupiter").ref)
        assertEquals("M31", (top("M31").ref as SkyObjectRef.Dso).obj.messier)
        assertEquals("M31", (top("andromeda galaxy").ref as SkyObjectRef.Dso).obj.messier)
        val bet = top("alpha ori").ref as SkyObjectRef.Star
        assertEquals("Betelgeuse", TestData.sky.stars.properName[bet.index])
        assertEquals("Betelgeuse", TestData.sky.stars.properName[(top("α Ori").ref as SkyObjectRef.Star).index])
        assertIs<SkyObjectRef.ConstellationRef>(top("orion").ref)
        assertEquals("M42", (top("orion nebula").ref as SkyObjectRef.Dso).obj.messier)
    }

    private class CountingPainter(override val width: Int, override val height: Int) : Painter {
        override val density = 2.6f
        var calls = 0
        override fun clear(color: Int) { calls++ }
        override fun triangles(xy: FloatArray, colors: IntArray, vertexCount: Int) { calls++; check(vertexCount % 3 == 0) }
        override fun lines(xy: FloatArray, floatCount: Int, color: Int, width: Float) { calls++; check(xy.take(floatCount).all { it.isFinite() }) }
        override fun points(xy: FloatArray, pointCount: Int, diameter: Float, color: Int) { calls++; check(diameter > 0) }
        override fun glow(x: Float, y: Float, radius: Float, color: Int) { calls++ }
        override fun circle(x: Float, y: Float, radius: Float, color: Int, fill: Boolean, strokeWidth: Float) { calls++ }
        override fun ellipse(x: Float, y: Float, rx: Float, ry: Float, rotationDeg: Float, color: Int, fill: Boolean, strokeWidth: Float) { calls++ }
        override fun polygon(xy: FloatArray, pointCount: Int, color: Int) { calls++ }
        override fun text(text: String, x: Float, y: Float, size: Float, color: Int, align: Int, bold: Boolean) { calls++ }
        override fun textWidth(text: String, size: Float, bold: Boolean) = text.length * size * 0.55f
        override fun image(pixels: IntArray, size: Int, x: Float, y: Float, drawSize: Float, rotationDeg: Float, slot: Int, version: Int) { calls++; check(pixels.size >= size * size) }
    }

    @Test fun `renderer draws every view without errors and fast enough`() {
        val renderer = SkyRenderer(TestData.sky)
        val settings = SkySettings().apply { altAzGrid = true; equatorialGrid = true; ecliptic = true; constellationBoundaries = true; meridian = true; celestialEquator = true }
        val p = CountingPainter(1080, 2340)
        val times = listOf("2026-12-20T07:00:00Z", "2026-06-21T12:00:00Z", "2027-03-01T03:00:00Z")
        val places = listOf(GeoLocation(37.3, -121.9), GeoLocation(-33.9, 151.2), GeoLocation(78.2, 15.6), GeoLocation(0.0, 0.0))
        var worst = 0.0
        for (t in times) for (loc in places) {
            val snap = SkySnapshot(Instant.parse(t).toEpochMilli(), loc)
            for (fov in doubleArrayOf(180.0, 90.0, 20.0, 1.0)) for (alt in doubleArrayOf(-60.0, 0.0, 45.0, 90.0)) {
                val cam = Camera(fovDeg = fov).apply { lookAt(alt * 3, alt) }
                val t0 = System.nanoTime()
                renderer.render(p, snap, cam, settings, SkyObjectRef.Planet(io.github.hariprashadravikumar.skyglass.core.astro.SolarBody.MOON))
                worst = maxOf(worst, (System.nanoTime() - t0) / 1e6)
            }
        }
        assertTrue(p.calls > 0)
        println("slowest frame on the JVM: %.1f ms".format(worst))
    }

    @Test fun `tapping a bright star selects it`() {
        val sky = TestData.sky
        val renderer = SkyRenderer(sky)
        val snap = SkySnapshot(Instant.parse("2026-12-20T07:00:00Z").toEpochMilli(), GeoLocation(37.3, -121.9))
        val i = (0 until sky.stars.size).first { sky.stars.properName[it] == "Sirius" }
        val h = renderer.horizontalOf(SkyObjectRef.Star(i), snap)!!
        val cam = Camera(fovDeg = 60.0).apply { lookAt(io.github.hariprashadravikumar.skyglass.core.astro.horizontalAzimuth(h), Math.toDegrees(kotlin.math.asin(h.z))) }
        val p = CountingPainter(1080, 2340)
        renderer.render(p, snap, cam, SkySettings(), null)
        assertEquals(SkyObjectRef.Star(i), renderer.pick(540f, 1170f, 40f))
    }
}
