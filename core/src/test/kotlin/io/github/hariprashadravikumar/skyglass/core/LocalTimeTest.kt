package io.github.hariprashadravikumar.skyglass.core

import io.github.hariprashadravikumar.skyglass.core.astro.GeoLocation
import io.github.hariprashadravikumar.skyglass.core.astro.TonightPlanner
import io.github.hariprashadravikumar.skyglass.core.data.FolderDataSource
import io.github.hariprashadravikumar.skyglass.core.search.CityIndex
import java.text.SimpleDateFormat
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * Times must show in the observing site's own zone even when the phone runs in another one,
 * as the CI emulator does (UTC). Expected values: USNO sun tables for San Jose, 21 Dec 2026,
 * sunset 4:55 PM and sunrise 7:20 AM PST, within a few minutes.
 */
class LocalTimeTest {
    private val cities = CityIndex.load(FolderDataSource(TestData.dir))

    private fun minutesOfDay(millis: Long, zone: TimeZone): Int {
        val f = SimpleDateFormat("HH:mm", Locale.US).apply { timeZone = zone }
        val (h, m) = f.format(Date(millis)).split(":").map { it.toInt() }
        return h * 60 + m
    }

    @Test fun `san jose from the city list carries its time zone`() {
        val sj = cities.search("san jose").first()
        assertEquals("America/Los_Angeles", sj.toLocation().timeZoneId)
    }

    @Test fun `san jose sunset and sunrise read in local time on a phone set to UTC`() {
        val loc = cities.search("san jose").first().toLocation()
        val phoneZone = TimeZone.getTimeZone("UTC")
        val zone = loc.timeZone(fallback = phoneZone)
        val noon = ZonedDateTime.of(2026, 12, 21, 12, 0, 0, 0, ZoneId.of("America/Los_Angeles")).toInstant().toEpochMilli()
        val night = TonightPlanner(loc).night(noon)
        val sunset = minutesOfDay(assertNotNull(night.sunset), zone)
        val sunrise = minutesOfDay(assertNotNull(night.sunrise), zone)
        assertEquals((16 * 60 + 55).toDouble(), sunset.toDouble(), 4.0)
        assertEquals((7 * 60 + 20).toDouble(), sunrise.toDouble(), 4.0)
    }

    @Test fun `a place without a zone falls back to the phone's zone`() {
        val loc = GeoLocation(37.3, -121.9)
        assertEquals("UTC", loc.timeZone(fallback = TimeZone.getTimeZone("UTC")).id)
    }
}
