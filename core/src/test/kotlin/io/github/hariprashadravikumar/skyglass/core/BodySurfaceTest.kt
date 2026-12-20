package io.github.hariprashadravikumar.skyglass.core

import io.github.hariprashadravikumar.skyglass.core.math.Vec3
import io.github.hariprashadravikumar.skyglass.core.render.BodySurface
import io.github.hariprashadravikumar.skyglass.core.render.PlanetKind
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class BodySurfaceTest {
    private val up = -PI / 2

    /** Brightness of one pixel as it would look over black, 0..255. */
    private fun lum(c: Int): Double {
        val a = (c ushr 24) / 255.0
        return (0.30 * ((c shr 16) and 255) + 0.59 * ((c shr 8) and 255) + 0.11 * (c and 255)) * a
    }

    private fun meanLum(px: IntArray, size: Int, x0: Int = 0, x1: Int = size, y0: Int = 0, y1: Int = size): Double {
        var s = 0.0; var n = 0
        for (y in y0 until y1) for (x in x0 until x1) { s += lum(px[y * size + x]); n++ }
        return s / n
    }

    /** Pixel of a selenographic point on a north-up Moon with no libration. */
    private fun moonPixel(size: Int, latDeg: Double, lonDeg: Double): Int {
        val la = Math.toRadians(latDeg); val lo = Math.toRadians(lonDeg)
        val r = size / 2.0 - 0.5
        val x = (size / 2.0 + cos(la) * sin(lo) * r).roundToInt()
        val y = (size / 2.0 - sin(la) * r).roundToInt()
        return y * size + x
    }

    @Test fun `output has the requested size`() {
        assertEquals(64 * 64, BodySurface.renderMoon(64, Vec3(0.0, 0.0, 1.0), 0.0, 0.0, up, 0f).size)
        for (k in PlanetKind.entries) {
            assertEquals(40 * 40, BodySurface.renderPlanet(k, 40, Vec3(0.0, 0.0, 1.0), up).size)
        }
        // A larger reusable buffer is filled in place and returned.
        val buf = IntArray(50 * 50)
        val got = BodySurface.renderMoon(32, Vec3(0.0, 0.0, 1.0), 0.0, 0.0, up, 0f, out = buf)
        assertTrue(got === buf)
    }

    @Test fun `corners are transparent and the centre is opaque`() {
        val size = 96
        val images = mutableListOf(BodySurface.renderMoon(size, Vec3(0.0, 0.0, 1.0), 0.0, 0.0, up, 0f))
        for (k in PlanetKind.entries) images += BodySurface.renderPlanet(k, size, Vec3(0.0, 0.0, 1.0), up + 0.4, subObserverLatDeg = 10.0)
        for (px in images) {
            for (i in intArrayOf(0, size - 1, size * (size - 1), size * size - 1, size + 1)) {
                assertEquals(0, px[i] ushr 24, "corner pixel $i must be transparent")
            }
            assertEquals(255, px[(size / 2) * size + size / 2] ushr 24)
            // The limb is antialiased: some pixels are partly transparent.
            assertTrue(px.any { val a = it ushr 24; a in 1..254 })
        }
    }

    @Test fun `full Moon is at least twice as bright as a quarter Moon`() {
        val size = 128
        val full = BodySurface.renderMoon(size, BodySurface.sunDirection(0.0, 0.0), 0.0, 0.0, up, 0f)
        val quarter = BodySurface.renderMoon(size, BodySurface.sunDirection(0.0, 90.0), 0.0, 0.0, up, 0f)
        val ratio = meanLum(full, size) / meanLum(quarter, size)
        assertTrue(ratio >= 2.0, "full/quarter brightness ratio was $ratio")
        assertTrue(ratio < 6.0, "quarter Moon should not be crushed, ratio was $ratio")
    }

    @Test fun `lit side faces the Sun`() {
        val size = 96
        val h = size / 2
        // Sun to the right: right half bright.
        val right = BodySurface.renderMoon(size, BodySurface.sunDirection(0.0, 90.0), 0.0, 0.0, up, 0f)
        assertTrue(meanLum(right, size, x0 = h) > 5 * meanLum(right, size, x1 = h))
        // Sun straight up on screen: top half bright.
        val top = BodySurface.renderMoon(size, BodySurface.sunDirection(-PI / 2, 100.0), 0.0, 0.0, up, 0f)
        assertTrue(meanLum(top, size, y1 = h) > 5 * meanLum(top, size, y0 = h))
        // Crescent Venus lit from the left.
        val venus = BodySurface.renderPlanet(PlanetKind.VENUS, size, BodySurface.sunDirection(PI, 120.0), up)
        assertTrue(meanLum(venus, size, x1 = h) > 5 * meanLum(venus, size, x0 = h))
        // Without phase the planet is lit evenly on both sides.
        val flat = BodySurface.renderPlanet(PlanetKind.VENUS, size, BodySurface.sunDirection(PI, 120.0), up, phaseAware = false)
        val l = meanLum(flat, size, x1 = h); val r = meanLum(flat, size, x0 = h)
        assertTrue(abs(l - r) / (l + r) < 0.05)
    }

    @Test fun `earthshine lights the night side faintly`() {
        val size = 96
        val dark = BodySurface.renderMoon(size, BodySurface.sunDirection(0.0, 150.0), 0.0, 0.0, up, 0f)
        val shine = BodySurface.renderMoon(size, BodySurface.sunDirection(0.0, 150.0), 0.0, 0.0, up, 1f)
        val h = size / 2
        val dLeft = meanLum(dark, size, x1 = h); val sLeft = meanLum(shine, size, x1 = h)
        assertTrue(sLeft > dLeft + 5, "earthshine should brighten the night side: $dLeft -> $sLeft")
        assertTrue(sLeft < 60, "earthshine must stay faint: $sLeft")
    }

    @Test fun `dark side can be made transparent for a daytime sky`() {
        val size = 96
        val px = BodySurface.renderMoon(size, BodySurface.sunDirection(0.0, 90.0), 0.0, 0.0, up, 0f, darkSideAlpha = 0f)
        val c = size / 2
        assertTrue((px[c * size + 10] ushr 24) < 10, "night side should be nearly transparent")
        assertTrue((px[c * size + size - 20] ushr 24) > 240, "day side stays opaque")
    }

    @Test fun `maria sit where they belong`() {
        val size = 256
        val full = BodySurface.renderMoon(size, BodySurface.sunDirection(0.0, 0.0), 0.0, 0.0, up, 0f)
        // Mare Crisium (17N 59E) is on the right, darker than the highlands south of it.
        val crisium = lum(full[moonPixel(size, 17.0, 59.0)])
        val highland = lum(full[moonPixel(size, -30.0, 25.0)])
        assertTrue(crisium < highland * 0.75, "Crisium $crisium vs highland $highland")
        // Mare Imbrium (33N 16W) is dark too, Aristarchus (23.7N 47.4W) is the brightest spot around.
        assertTrue(lum(full[moonPixel(size, 30.0, -16.0)]) < highland * 0.75)
        val aristarchus = lum(full[moonPixel(size, 23.7, -47.4)])
        assertTrue(aristarchus > lum(full[moonPixel(size, 23.7, -40.0)]) * 1.3)
        // Turning the Moon upside down moves Crisium to the lower left.
        val flipped = BodySurface.renderMoon(size, BodySurface.sunDirection(0.0, 0.0), 0.0, 0.0, PI / 2, 0f)
        val mirrored = (size * size - 1) - moonPixel(size, 17.0, 59.0)
        assertTrue(lum(flipped[mirrored]) < highland * 0.75)
    }

    @Test fun `libration in longitude turns the globe`() {
        val size = 128
        val a = BodySurface.renderMoon(size, BodySurface.sunDirection(0.0, 0.0), 0.0, 0.0, up, 0f)
        val b = BodySurface.renderMoon(size, BodySurface.sunDirection(0.0, 0.0), 0.0, 7.0, up, 0f)
        val c = BodySurface.renderMoon(size, BodySurface.sunDirection(0.0, 0.0), 0.0, 7.0, up, 0f)
        assertTrue(!a.contentEquals(b))
        assertTrue(b.contentEquals(c))
    }

    @Test fun `renders are deterministic`() {
        val s = BodySurface.sunDirection(0.7, 64.0)
        assertTrue(BodySurface.renderMoon(80, s, 3.0, -4.0, 0.3, 0.4f).contentEquals(BodySurface.renderMoon(80, s, 3.0, -4.0, 0.3, 0.4f)))
        for (k in PlanetKind.entries) {
            val p1 = BodySurface.renderPlanet(k, 60, s, 1.0, true, 123.0, 12.0)
            val p2 = BodySurface.renderPlanet(k, 60, s, 1.0, true, 123.0, 12.0)
            assertTrue(p1.contentEquals(p2), "$k is not deterministic")
        }
    }

    @Test fun `Saturn globe is visibly oblate`() {
        val size = 128
        val px = BodySurface.renderPlanet(PlanetKind.SATURN, size, Vec3(0.0, 0.0, 1.0), up)
        val c = size / 2
        fun opaqueRun(horizontal: Boolean): Int = (0 until size).count {
            val i = if (horizontal) c * size + it else it * size + c
            (px[i] ushr 24) > 127
        }
        val ratio = opaqueRun(false).toDouble() / opaqueRun(true)
        assertTrue(ratio in 0.86..0.94, "polar/equatorial ratio $ratio")
    }

    @Test fun `sub-observer point follows the IAU frame`() {
        // Pole along +z, prime meridian along +y at W = 0: an observer on +x sees west longitude 90.
        val p = BodySurface.subObserverPoint(0.0, 90.0, 0.0, Vec3(1.0, 0.0, 0.0))
        assertEquals(0.0, p[0], 1e-9)
        assertEquals(90.0, p[1], 1e-9)
        // Spinning the body by 30 degrees moves the central meridian by 30 degrees.
        assertEquals(120.0, BodySurface.subObserverPoint(0.0, 90.0, 30.0, Vec3(1.0, 0.0, 0.0))[1], 1e-9)
    }

    @Test fun `fast atan2 is accurate`() {
        var worst = 0.0
        for (i in 0 until 2000) {
            val a = i * 2 * PI / 2000 - PI
            val r = 0.3 + (i % 7)
            worst = maxOf(worst, abs(BodySurface.fastAtan2(r * sin(a), r * cos(a)) - kotlin.math.atan2(r * sin(a), r * cos(a))))
        }
        assertTrue(worst < 2e-5, "worst error $worst")
    }

    @Test fun `256 pixel renders are fast once the maps exist`() {
        BodySurface.warmUp()
        val s = BodySurface.sunDirection(0.4, 70.0)
        val buf = IntArray(256 * 256)
        repeat(20) { BodySurface.renderMoon(256, s, 2.0, 3.0, up, 0.3f, out = buf) }
        val times = DoubleArray(15) {
            val t0 = System.nanoTime()
            BodySurface.renderMoon(256, s, 2.0, 3.0, up, 0.3f, out = buf)
            (System.nanoTime() - t0) / 1e6
        }.sorted()
        val median = times[times.size / 2]
        println("Moon 256 px median render: %.2f ms".format(median))
        assertTrue(median < 60.0, "median render took $median ms")
        repeat(10) { BodySurface.renderPlanet(PlanetKind.JUPITER, 256, s, up, out = buf) }
        val t0 = System.nanoTime()
        BodySurface.renderPlanet(PlanetKind.JUPITER, 256, s, up, out = buf)
        assertTrue((System.nanoTime() - t0) / 1e6 < 60.0)
    }
}
