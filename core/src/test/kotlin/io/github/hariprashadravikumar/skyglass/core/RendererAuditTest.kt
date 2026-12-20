package io.github.hariprashadravikumar.skyglass.core

import io.github.hariprashadravikumar.skyglass.core.astro.GeoLocation
import io.github.hariprashadravikumar.skyglass.core.astro.SkySnapshot
import io.github.hariprashadravikumar.skyglass.core.astro.SolarBody
import io.github.hariprashadravikumar.skyglass.core.astro.horizontalAzimuth
import io.github.hariprashadravikumar.skyglass.core.math.Vec3
import io.github.hariprashadravikumar.skyglass.core.render.Landscape
import io.github.hariprashadravikumar.skyglass.core.render.Painter
import io.github.hariprashadravikumar.skyglass.core.render.SkyObjectRef
import io.github.hariprashadravikumar.skyglass.core.render.SkyRenderer
import io.github.hariprashadravikumar.skyglass.core.render.SkySettings
import io.github.hariprashadravikumar.skyglass.core.render.Terrain
import io.github.hariprashadravikumar.skyglass.core.view.Camera
import java.time.Instant
import kotlin.math.asin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Image slots, versions, scenery hiding and the per-frame render budget of the sky renderer. */
class RendererAuditTest {
    private val sky = TestData.sky
    private val sanJose = GeoLocation(37.34, -121.89)
    private fun dso(name: String) = sky.dsos.first { it.messier == name || it.id == name }

    /** Records what a real painter would cache: each slot's size and version, and releases. */
    private class RecordingPainter(override val width: Int, override val height: Int) : Painter {
        override val density = 1f
        val drawn = HashSet<Int>()
        val released = HashSet<Int>()
        /** Slot that first used each version. */
        val versionSlot = HashMap<Int, Int>()
        val lastVersion = HashMap<Int, Int>()
        val lastSize = HashMap<Int, Int>()
        /** Pixels of deep sky pictures that were new or changed size during the current frame. */
        var renderedPixels = 0
        var newSlots = 0
        override fun clear(color: Int) { renderedPixels = 0; newSlots = 0 }
        override fun triangles(xy: FloatArray, colors: IntArray, vertexCount: Int) {}
        override fun lines(xy: FloatArray, floatCount: Int, color: Int, width: Float) {}
        override fun points(xy: FloatArray, pointCount: Int, diameter: Float, color: Int) {}
        override fun glow(x: Float, y: Float, radius: Float, color: Int) {}
        override fun circle(x: Float, y: Float, radius: Float, color: Int, fill: Boolean, strokeWidth: Float) {}
        override fun ellipse(x: Float, y: Float, rx: Float, ry: Float, rotationDeg: Float, color: Int, fill: Boolean, strokeWidth: Float) {}
        override fun polygon(xy: FloatArray, pointCount: Int, color: Int) {}
        override fun text(text: String, x: Float, y: Float, size: Float, color: Int, align: Int, bold: Boolean) {}
        override fun textWidth(text: String, size: Float, bold: Boolean) = text.length * size * 0.55f
        override fun image(pixels: IntArray, size: Int, x: Float, y: Float, drawSize: Float, rotationDeg: Float, slot: Int, version: Int) {
            check(pixels.size >= size * size)
            drawn += slot
            released -= slot
            val owner = versionSlot.getOrPut(version) { slot }
            check(owner == slot) { "version $version used by slots $owner and $slot" }
            val prev = lastVersion[slot]
            check(prev == null || version >= prev) { "slot $slot went back from version $prev to $version" }
            lastVersion[slot] = version
            if (slot >= 1000 && lastSize[slot] != size) {
                if (lastSize[slot] == null) newSlots++
                renderedPixels += size * size
                lastSize[slot] = size
            }
        }
        override fun release(slot: Int) {
            released += slot
            lastSize.remove(slot)
        }
    }

    private fun cameraOn(h: Vec3, fov: Double) = Camera(fovDeg = fov).apply { lookAt(horizontalAzimuth(h), Math.toDegrees(asin(h.z))) }

    @Test fun `evicted deep sky pictures are released and come back with a newer version`() {
        val snap = SkySnapshot(Instant.parse("2026-12-10T04:00:00Z").toEpochMilli(), sanJose)
        val onM31 = cameraOn(snap.toHorizontal(dso("M31").vector), 5.0)
        val down = Camera(fovDeg = 5.0).apply { lookAt(0.0, -80.0) }
        val p = RecordingPainter(270, 585)
        val renderer = SkyRenderer(sky)
        val settings = SkySettings()
        repeat(4) { renderer.render(p, snap, onM31, settings, null) }
        val looks = p.drawn.filter { it >= 1000 }
        assertTrue(looks.isNotEmpty(), "M31's picture is drawn")
        val before = looks.associateWith { p.lastVersion.getValue(it) }
        repeat(620) { renderer.render(p, snap, down, settings, null) }
        assertTrue(p.released.containsAll(looks), "released ${p.released}, drawn $looks")
        repeat(4) { renderer.render(p, snap, onM31, settings, null) }
        for ((slot, v) in before) {
            val now = assertNotNull(p.lastVersion[slot])
            assertTrue(now > v, "slot $slot came back with version $now, had $v before eviction")
        }
    }

    @Test fun `a pinch never renders much more than the pixel budget in one frame`() {
        val snap = SkySnapshot(Instant.parse("2026-12-20T07:00:00Z").toEpochMilli(), sanJose)
        val h = snap.toHorizontal(dso("M42").vector)
        val p = RecordingPainter(1080, 2340)
        val renderer = SkyRenderer(sky)
        var fov = 60.0
        var worst = 0
        while (fov > 1.0) {
            renderer.render(p, snap, cameraOn(h, fov), SkySettings(), null)
            // First versions of newly seen objects may go past the budget by one small picture each.
            worst = maxOf(worst, p.renderedPixels - p.newSlots * 24 * 24)
            fov *= 0.85
        }
        assertTrue(worst <= 70_000, "rendered $worst picture pixels in one frame")
    }

    @Test fun `a Sun behind the mountains cannot be tapped`() {
        // Find a morning moment when the Sun is up but still below the mountain skyline.
        var t = Instant.parse("2026-12-20T14:30:00Z").toEpochMilli()
        var found: SkySnapshot? = null
        while (t < Instant.parse("2026-12-20T18:30:00Z").toEpochMilli()) {
            val s = SkySnapshot(t, sanJose)
            val sun = s.sun.hor
            val alt = Math.toDegrees(asin(sun.z))
            if (alt > 0.4 && alt < Terrain.skyline(Landscape.MOUNTAINS, horizontalAzimuth(sun)) - 0.6) { found = s; break }
            t += 60_000L
        }
        val snap = assertNotNull(found, "no morning with the Sun behind the mountains")
        val cam = cameraOn(snap.sun.hor, 20.0)
        val renderer = SkyRenderer(sky)
        val p = RecordingPainter(1080, 2340)
        renderer.render(p, snap, cam, SkySettings().apply { landscape = Landscape.MOUNTAINS }, null)
        assertNotEquals<SkyObjectRef?>(SkyObjectRef.Planet(SolarBody.SUN), renderer.pick(540f, 1170f, 40f))
        renderer.render(p, snap, cam, SkySettings().apply { landscape = Landscape.OCEAN }, null)
        assertEquals<SkyObjectRef?>(SkyObjectRef.Planet(SolarBody.SUN), renderer.pick(540f, 1170f, 40f))
    }

    @Test fun `a large galaxy's picture stays while its centre sinks under the horizon`() {
        val m31 = dso("M31")
        // On the equator M31 rises steeply in the September evening sky.
        val equator = GeoLocation(0.0, 0.0)
        fun altOf(s: SkySnapshot) = Math.toDegrees(asin(s.toHorizontal(m31.vector).z))
        var t = Instant.parse("2026-09-01T00:00:00Z").toEpochMilli()
        var found: SkySnapshot? = null
        while (found == null && t < Instant.parse("2026-10-01T00:00:00Z").toEpochMilli()) {
            val s = SkySnapshot(t, equator)
            if (s.sunAltitude < -20.0 && s.moon.altitudeDeg < -5.0 && altOf(s) in -4.0..0.0) {
                // Close in on the moment in small steps.
                var u = t - 10 * 60_000L
                while (u < t + 10 * 60_000L) {
                    val v = SkySnapshot(u, equator)
                    if (altOf(v) in -1.3..-0.8) { found = v; break }
                    u += 15_000L
                }
            }
            t += 10 * 60_000L
        }
        val snap = assertNotNull(found, "no dark moment with M31 just below the horizon")
        val h = snap.toHorizontal(m31.vector)
        val cam = Camera(fovDeg = 20.0).apply { lookAt(horizontalAzimuth(h), 3.0) }
        val renderer = SkyRenderer(sky)
        val p = RecordingPainter(1080, 2340)
        val settings = SkySettings().apply { landscape = Landscape.OCEAN }
        repeat(4) { renderer.render(p, snap, cam, settings, null) }
        val idx = sky.dsos.indexOf(m31)
        assertTrue(1000 + idx in p.drawn, "M31's picture is still drawn, slots ${p.drawn}")
        // Its symbol and tap target went with the centre.
        val sx = cam.let { io.github.hariprashadravikumar.skyglass.core.view.Projection(it, 1080, 2340).project(h) }
        if (sx != null) assertNotEquals<SkyObjectRef?>(SkyObjectRef.Dso(m31), renderer.pick(sx.first.toFloat(), sx.second.toFloat(), 30f))
    }
}
