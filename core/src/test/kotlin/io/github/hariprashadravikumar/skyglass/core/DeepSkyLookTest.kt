package io.github.hariprashadravikumar.skyglass.core

import io.github.hariprashadravikumar.skyglass.core.astro.GeoLocation
import io.github.hariprashadravikumar.skyglass.core.astro.SkySnapshot
import io.github.hariprashadravikumar.skyglass.core.astro.horizontalAzimuth
import io.github.hariprashadravikumar.skyglass.core.render.DeepSkyLook
import io.github.hariprashadravikumar.skyglass.core.render.DsoImage
import io.github.hariprashadravikumar.skyglass.core.render.LookKind
import io.github.hariprashadravikumar.skyglass.core.render.Painter
import io.github.hariprashadravikumar.skyglass.core.render.SkyRenderer
import io.github.hariprashadravikumar.skyglass.core.render.SkySettings
import io.github.hariprashadravikumar.skyglass.core.view.Camera
import java.time.Instant
import kotlin.math.asin
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeepSkyLookTest {
    private val sky = TestData.sky
    private fun dso(name: String) = sky.dsos.first { it.messier == name || it.id == name }

    private fun rendered(name: String, res: Int, logGain: Float): DsoImage {
        val o = dso(name)
        val img = DsoImage(o, DeepSkyLook.kindOf(o), 1234)
        DeepSkyLook.render(img, res)
        DeepSkyLook.tone(img, logGain)
        return img
    }

    private fun alpha(img: DsoImage, x: Int, y: Int) = (img.pixels[y * img.res + x] ushr 24) and 0xff

    @Test fun `objects get the look of their kind`() {
        assertEquals(LookKind.GALAXY, DeepSkyLook.kindOf(dso("M31")))
        assertEquals(LookKind.EMISSION, DeepSkyLook.kindOf(dso("M42")))
        assertEquals(LookKind.REFLECTION, DeepSkyLook.kindOf(dso("NGC 7023")))
        assertEquals(LookKind.GLOBULAR, DeepSkyLook.kindOf(dso("M13")))
        assertEquals(LookKind.PLANETARY, DeepSkyLook.kindOf(dso("M57")))
        assertEquals(LookKind.CRAB, DeepSkyLook.kindOf(dso("M1")))
        assertEquals(LookKind.FILAMENTS, DeepSkyLook.kindOf(dso("NGC 6960")))
        assertEquals(LookKind.NONE, DeepSkyLook.kindOf(dso("M35")))
    }

    @Test fun `pictures are deterministic, fade out before their edges and brighten with gain`() {
        for (name in listOf("M31", "M42", "M13", "M57", "M1", "M104", "M20", "NGC 6960")) {
            val a = rendered(name, 64, -1f)
            val b = rendered(name, 64, -1f)
            assertContentEquals(a.pixels.copyOf(64 * 64), b.pixels.copyOf(64 * 64), name)
            for ((x, y) in listOf(0 to 0, 63 to 0, 0 to 63, 63 to 63, 32 to 0, 0 to 32)) {
                assertEquals(0, alpha(a, x, y), "$name edge at $x,$y")
            }
            val bright = rendered(name, 64, 1f)
            var sumA = 0L; var sumB = 0L
            for (k in 0 until 64 * 64) { sumA += a.pixels[k] ushr 24; sumB += bright.pixels[k] ushr 24 }
            assertTrue(sumB > sumA, "$name brighter with more gain")
            assertTrue(sumA > 0, "$name shows something")
        }
    }

    @Test fun `cluster stars are deterministic, faint first in order, and skipped for huge clusters`() {
        val a = assertNotNull(DeepSkyLook.clusterStars(dso("M35"), 7))
        val b = assertNotNull(DeepSkyLook.clusterStars(dso("M35"), 7))
        assertContentEquals(a.mag, b.mag)
        assertContentEquals(a.dx, b.dx)
        for (i in 1 until a.size) assertTrue(a.mag[i] >= a.mag[i - 1])
        assertTrue(a.mag[0] >= DeepSkyLook.CATALOG_LIMIT)
        for (i in 0 until a.size) assertTrue(a.dx[i] * a.dx[i] + a.dy[i] * a.dy[i] <= 1.01f)
        val glob = assertNotNull(DeepSkyLook.clusterStars(dso("M13"), 7))
        assertTrue(glob.mag[0] > 11f && glob.mag[0] < 12.5f, "M13's brightest giants are near magnitude 12")
        assertNull(DeepSkyLook.clusterStars(dso("M45"), 7))
        assertNull(DeepSkyLook.clusterStars(dso("M31"), 7))
    }

    private class ImagePainter(override val width: Int, override val height: Int) : Painter {
        override val density = 1f
        val slots = HashSet<Int>()
        override fun clear(color: Int) {}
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
            slots += slot
        }
    }

    private fun slotsFor(time: String, settings: SkySettings): Set<Int> {
        val snap = SkySnapshot(Instant.parse(time).toEpochMilli(), GeoLocation(37.34, -121.89))
        val h = snap.toHorizontal(dso("M31").vector)
        val cam = Camera(fovDeg = 5.0).apply { lookAt(horizontalAzimuth(h), Math.toDegrees(asin(h.z))) }
        val p = ImagePainter(540, 1170)
        val renderer = SkyRenderer(sky)
        repeat(3) { renderer.render(p, snap, cam, settings, null) }
        return p.slots
    }

    @Test fun `the renderer draws deep sky pictures at night, in their own slots, and not in daylight or when off`() {
        val night = slotsFor("2026-12-10T04:00:00Z", SkySettings())
        assertTrue(night.isNotEmpty() && night.all { it >= 1000 }, "night slots $night")
        assertTrue(slotsFor("2026-12-10T21:00:00Z", SkySettings()).isEmpty(), "nothing in daylight")
        assertTrue(slotsFor("2026-12-10T04:00:00Z", SkySettings().apply { deepSkyImages = false }).isEmpty(), "nothing when off")
    }
}
