package io.github.hariprashadravikumar.skyglass.core

import io.github.hariprashadravikumar.skyglass.core.math.toDeg
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CatalogTest {
    private val sky = TestData.sky

    private fun star(name: String) = (0 until sky.stars.size).first { sky.stars.properName[it] == name }

    @Test fun `catalogue is sorted by magnitude and complete to 8`() {
        val m = sky.stars.mag
        for (i in 1 until m.size) assertTrue(m[i] >= m[i - 1])
        assertTrue(sky.stars.size > 40_000)
        assertEquals(-1.44, sky.stars.mag[0].toDouble(), 0.05) // Sirius in Hipparcos V
    }

    @Test fun `well known stars carry the right names and colours`() {
        val betelgeuse = star("Betelgeuse")
        assertTrue(sky.stars.colorIndex[betelgeuse] >= 1.4)
        assertEquals("α Ori", sky.stars.designation(betelgeuse))
        val rigel = star("Rigel")
        assertTrue(sky.stars.colorIndex[rigel] < 0.1)
        val polaris = star("Polaris")
        assertEquals(89.26, sky.stars.decRad(polaris).toDeg(), 0.02)
    }

    @Test fun `arcturus shows its proper motion`() {
        val i = star("Arcturus")
        sky.stars.updateEpoch(2000.0)
        val z2000 = sky.stars.xyz[i * 3 + 2].toDouble()
        sky.stars.updateEpoch(2100.0)
        val z2100 = sky.stars.xyz[i * 3 + 2].toDouble()
        sky.stars.updateEpoch(2000.0)
        // Hipparcos: -2.0 arcsec per year in declination, so -0.0555 degrees in a century.
        val dDec = Math.toDegrees(kotlin.math.asin(z2100) - kotlin.math.asin(z2000))
        assertEquals(-0.0555, dDec, 0.002)
    }

    @Test fun `all 88 constellations and 110 messier objects are present`() {
        // Serpens comes in two pieces (Caput and Cauda) that share one abbreviation.
        assertEquals(88, sky.constellations.constellations.map { it.abbr }.toSet().size)
        assertEquals(110, sky.dsos.mapNotNull { it.messier }.toSet().size)
        assertTrue(sky.constellations.constellations.sumOf { it.lines.size } >= 140)
    }

    @Test fun `milky way is bright in sagittarius and dark at the galactic pole`() {
        val mw = sky.milkyWay
        assertTrue(mw.sample(268.0, -29.0) > 0.4)       // towards the galactic centre
        assertTrue(mw.sample(192.86, 27.13) < 0.01)     // north galactic pole
        assertTrue(abs(mw.sample(0.0, 0.0) - mw.sample(360.0, 0.0)) < 1e-6)
    }
}
