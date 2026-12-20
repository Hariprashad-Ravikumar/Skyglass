package io.github.hariprashadravikumar.skyglass.core

import io.github.hariprashadravikumar.skyglass.core.data.FolderDataSource
import io.github.hariprashadravikumar.skyglass.core.search.CityIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CityTest {
    private val index: CityIndex by lazy { cities }

    companion object {
        val cities: CityIndex by lazy { CityIndex.load(FolderDataSource(TestData.dir)) }
    }

    @Test fun `file loads thousands of places with sane fields`() {
        assertTrue(index.size > 7000, "only ${index.size} cities")
        for (c in index.cities) {
            assertTrue(c.latitude in -90.0..90.0 && c.longitude in -180.0..180.0, c.label)
            assertTrue(c.name.isNotBlank())
        }
        // The file is sorted largest first.
        assertTrue(index.cities.zipWithNext().all { (a, b) -> a.population >= b.population })
    }

    @Test fun `san jose ranks the California city first`() {
        val hits = index.search("san jose")
        val first = hits.first()
        assertEquals("San Jose", first.name)
        assertEquals("California", first.admin1)
        assertEquals("US", first.countryCode)
        assertEquals("San Jose, California, United States", first.label)
        // The Costa Rican capital is an exact match too once accents are ignored.
        assertTrue(hits.any { it.name == "San José" && it.countryCode == "CR" })
    }

    @Test fun `accents and case are ignored`() {
        val sp = index.search("sao paulo").first()
        assertEquals("São Paulo", sp.name)
        assertEquals("BR", sp.countryCode)
        assertEquals("São Paulo", index.search("SÃO PAULO").first().name)
        assertEquals("Reykjavík", index.search("reykjav").first().name)
        assertEquals("Reykjavík", index.search("Reykjavík").first().name)
        assertEquals("Zürich", index.search("zurich").first().name)
    }

    @Test fun `name with region or country narrows the match`() {
        val es = index.search("san jose, costa rica").first()
        assertEquals("CR", es.countryCode)
        // York, Pennsylvania is larger, but naming the country picks the English city.
        assertEquals("US", index.search("york").first().countryCode)
        assertEquals("GB", index.search("york, united kingdom").first().countryCode)
        assertEquals("GB", index.search("york gb").first().countryCode)
        assertEquals("US", index.search("portland, maine").first().countryCode)
        assertEquals("Maine", index.search("portland, maine").first().admin1)
    }

    @Test fun `exact beats prefix and prefix beats word match`() {
        // "paris" is an exact name for the French capital; larger cities only match as prefixes.
        assertEquals("France", index.search("paris").first().country)
        // A word inside the name still matches, for example "paulo" finds São Paulo.
        assertTrue(index.search("paulo").any { it.name == "São Paulo" })
        // Prefix of the whole name outranks a word deeper in another name.
        val york = index.search("york")
        assertEquals("York", york.first().name.take(4))
    }

    @Test fun `search handles empty and unknown input`() {
        assertTrue(index.search("").isEmpty())
        assertTrue(index.search("   ,  ").isEmpty())
        assertTrue(index.search("qqqzzzxx").isEmpty())
        assertEquals(5, index.search("san", limit = 5).size)
    }

    @Test fun `nearest city to downtown San Jose is San Jose`() {
        val c = index.nearest(37.33, -121.89)
        assertNotNull(c)
        assertEquals("San Jose", c.name)
        assertEquals("California", c.admin1)
        val loc = c.toLocation()
        assertEquals(c.latitude, loc.latitude)
        assertEquals(c.longitude, loc.longitude)
        assertEquals(c.label, loc.name)
    }

    @Test fun `nearest matches a brute force search everywhere`() {
        val rnd = java.util.Random(42)
        repeat(400) {
            val lat = rnd.nextDouble() * 180 - 90
            val lon = rnd.nextDouble() * 360 - 180
            val expected = index.cities.minBy { CityIndex.distanceKm(lat, lon, it.latitude, it.longitude) }
            val got = index.nearest(lat, lon)
            assertNotNull(got)
            assertEquals(
                CityIndex.distanceKm(lat, lon, expected.latitude, expected.longitude),
                CityIndex.distanceKm(lat, lon, got.latitude, got.longitude), 1e-6,
                "at $lat, $lon",
            )
        }
    }

    @Test fun `nearest works in the open Pacific, at the poles and across the date line`() {
        val pacific = index.nearest(-30.0, -140.0)
        assertNotNull(pacific)
        assertTrue(CityIndex.distanceKm(-30.0, -140.0, pacific.latitude, pacific.longitude) < 5000)
        assertNotNull(index.nearest(90.0, 0.0))
        assertNotNull(index.nearest(-90.0, 0.0))
        // Suva, Fiji sits near 178.4 E; a point just across the date line should still find Fiji.
        assertEquals("FJ", index.nearest(-18.1, -179.9)?.countryCode)
        assertNull(index.nearest(Double.NaN, 0.0))
        assertNull(CityIndex(emptyList()).nearest(0.0, 0.0))
    }

    @Test fun `loading and searching are fast`() {
        // Warm up class loading and the JIT once, then time a fresh load.
        CityIndex.load(FolderDataSource(TestData.dir))
        val t0 = System.nanoTime()
        val fresh = CityIndex.load(FolderDataSource(TestData.dir))
        val loadMs = (System.nanoTime() - t0) / 1e6
        assertTrue(loadMs < 300, "load took $loadMs ms")

        val t1 = System.nanoTime()
        repeat(20) { fresh.search("new"); fresh.nearest(48.85, 2.35) }
        val perQueryMs = (System.nanoTime() - t1) / 1e6 / 20
        assertTrue(perQueryMs < 50, "query took $perQueryMs ms")
        println("cities: ${fresh.size} loaded in %.1f ms, search plus nearest %.2f ms".format(loadMs, perQueryMs))
    }
}
