package io.github.hariprashadravikumar.skyglass.core

import io.github.hariprashadravikumar.skyglass.core.astro.GeoLocation
import io.github.hariprashadravikumar.skyglass.core.astro.SkyEvent
import io.github.hariprashadravikumar.skyglass.core.astro.SkyEventKind
import io.github.hariprashadravikumar.skyglass.core.astro.SolarBody
import io.github.hariprashadravikumar.skyglass.core.astro.TonightPlanner
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Checks the Tonight planner against published times. Each test names its source.
 * Tolerances reflect how the source rounds its values (usually to the minute) plus a small margin
 * for differences in models of refraction and elevation.
 */
class TonightTest {
    private val sanJose = GeoLocation(37.3382, -121.8863, 25.0)
    private val london = GeoLocation(51.5074, -0.1278, 11.0)
    private val reykjavik = GeoLocation(64.1466, -21.9426, 20.0)
    private val tromso = GeoLocation(69.6492, 18.9553, 10.0)
    private val sydney = GeoLocation(-33.8688, 151.2093, 20.0)
    private val pacific = ZoneId.of("America/Los_Angeles")

    private fun utc(iso: String) = Instant.parse(iso).toEpochMilli()
    private fun local(y: Int, m: Int, d: Int, h: Int, min: Int, zone: ZoneId = pacific) =
        ZonedDateTime.of(y, m, d, h, min, 0, 0, zone).toInstant().toEpochMilli()

    private fun assertNear(expected: Long, actual: Long?, toleranceMinutes: Double, what: String) {
        assertNotNull(actual, "$what missing")
        val diff = abs(actual - expected) / 60_000.0
        assertTrue(diff <= toleranceMinutes, "$what off by %.1f minutes (got %s)".format(diff, Instant.ofEpochMilli(actual)))
    }

    private fun List<SkyEvent>.of(kind: SkyEventKind) = filter { it.kind == kind }

    // ------------------------------------------------------------------ night

    @Test fun `San Jose sun and twilight times on 21 December 2026`() {
        // Expected values follow USNO "Sun and Moon data for one day" for San Jose near the
        // December solstice (PST): sunset about 16:54, civil twilight ends about 17:23,
        // astronomical twilight ends about 18:28, sunrise about 07:19. Tolerances of 4 to 5
        // minutes cover rounding and small differences in refraction and elevation.
        val n = TonightPlanner(sanJose).night(local(2026, 12, 21, 12, 0))
        assertNear(local(2026, 12, 21, 16, 54), n.sunset, 4.0, "sunset")
        assertNear(local(2026, 12, 21, 17, 23), n.civilDusk, 4.0, "civil dusk")
        assertNear(local(2026, 12, 21, 18, 28), n.astronomicalDusk, 5.0, "astronomical dusk")
        assertNear(local(2026, 12, 22, 7, 19), n.sunrise, 4.0, "sunrise")
        // Twilight stages come in order.
        val order = listOf(n.sunset, n.civilDusk, n.nauticalDusk, n.astronomicalDusk,
            n.astronomicalDawn, n.nauticalDawn, n.civilDawn, n.sunrise).map { assertNotNull(it) }
        assertEquals(order.sorted(), order)
        assertFalse(n.polarDay); assertFalse(n.polarNight)
        val dark = assertNotNull(n.darkness)
        assertEquals(n.astronomicalDusk, dark.startMillis)
        assertEquals(n.astronomicalDawn, dark.endMillis)
        // Solar midnight in San Jose is close to 00:05 PST (longitude 121.9 W, equation of time near +2 min).
        assertNear(local(2026, 12, 22, 0, 5), n.solarMidnight, 6.0, "solar midnight")
    }

    @Test fun `night already in progress is the current night`() {
        val p = TonightPlanner(sanJose)
        val evening = p.night(local(2026, 12, 21, 12, 0))
        val small = p.night(local(2026, 12, 22, 3, 0))
        assertEquals(evening.sunset, small.sunset)
        assertEquals(evening.sunrise, small.sunrise)
        // After sunrise the planner moves on to the next evening.
        val next = p.night(local(2026, 12, 22, 9, 0))
        assertTrue(next.sunset!! > evening.sunrise!!)
        assertNear(local(2026, 12, 22, 16, 54), next.sunset, 5.0, "next sunset")
    }

    @Test fun `moon on the night of 21 December 2026 in San Jose`() {
        // First quarter 2026 Dec 17 05:43 UTC and Full Moon Dec 24 01:28 UTC (USNO), so on Dec 21
        // the Moon is a waxing gibbous, rises in the early afternoon and sets near dawn.
        val n = TonightPlanner(sanJose).night(local(2026, 12, 21, 12, 0))
        assertEquals("Waxing gibbous", n.moonPhaseName)
        assertTrue(n.moonIlluminatedFraction in 0.85..0.99, "illumination ${n.moonIlluminatedFraction}")
        val rise = assertNotNull(n.moonrise); val set = assertNotNull(n.moonset)
        assertTrue(rise < n.sunset!!, "Moon rises before sunset")
        assertTrue(set > n.astronomicalDawn!!, "Moon sets after dawn starts")
        // The Moon is up through all of astronomical darkness, so no moonless dark time.
        assertEquals(0L, n.moonFreeDarkMillis)
    }

    @Test fun `near new moon almost all darkness is moon free`() {
        // New Moon 2026 Dec 9 00:52 UTC (USNO): the evening of Dec 8 in San Jose has no Moon.
        val n = TonightPlanner(sanJose).night(local(2026, 12, 8, 12, 0))
        val dark = assertNotNull(n.darkness)
        assertTrue(n.moonFreeDarkMillis <= dark.durationMillis)
        assertTrue(n.moonFreeDarkMillis > dark.durationMillis - 30 * 60_000L,
            "moon-free ${n.moonFreeDarkMillis / 60_000} of ${dark.durationMillis / 60_000} minutes")
        assertTrue(n.moonIlluminatedFraction < 0.03)
    }

    @Test fun `moon free darkness never exceeds darkness and lies inside it`() {
        val p = TonightPlanner(sanJose)
        var t = utc("2026-01-01T20:00:00Z")
        repeat(30) {
            val n = p.night(t)
            val dark = n.darkness
            if (dark == null) assertTrue(n.moonFreeDarkness.isEmpty())
            else for (s in n.moonFreeDarkness) {
                assertTrue(s.startMillis >= dark.startMillis && s.endMillis <= dark.endMillis)
                assertTrue(s.durationMillis > 0)
            }
            t += 86_400_000L
        }
    }

    @Test fun `planets on the night of 21 December 2026 in San Jose`() {
        val n = TonightPlanner(sanJose).night(local(2026, 12, 21, 12, 0))
        val names = n.planets.map { it.body }
        // Jupiter (solar conjunction 2026 Jul 29) is in the late evening and morning sky, Saturn
        // (opposition 2026 Oct 4) in the evening sky, Venus (inferior conjunction 2026 Oct 24)
        // in the morning sky.
        assertTrue(SolarBody.JUPITER in names && SolarBody.SATURN in names && SolarBody.VENUS in names, "got $names")
        for (p in n.planets) {
            assertTrue(p.maxAltitudeDeg >= TonightPlanner.MIN_PLANET_ALTITUDE)
            assertTrue(p.bestTime >= n.civilDusk!! && p.bestTime <= n.civilDawn!!, "${p.body} best time outside the dark window")
            assertTrue(p.visible.startMillis <= p.bestTime && p.bestTime <= p.visible.endMillis)
        }
        val venus = n.planets.first { it.body == SolarBody.VENUS }
        assertTrue(venus.magnitude < -4.0, "Venus magnitude ${venus.magnitude}")
        assertTrue(venus.bestTime > n.solarMidnight, "Venus is a morning object")
        val saturn = n.planets.first { it.body == SolarBody.SATURN }
        assertTrue(saturn.bestTime < n.solarMidnight, "Saturn is an evening object")
        assertTrue(saturn.magnitude in 0.3..1.2)
    }

    @Test fun `polar day and polar night at Tromso`() {
        val p = TonightPlanner(tromso)
        val summer = p.night(utc("2026-06-21T12:00:00Z"))
        assertTrue(summer.polarDay)
        assertNull(summer.sunset); assertNull(summer.sunrise); assertNull(summer.darkness)
        assertTrue(summer.planets.isEmpty())
        val winter = p.night(utc("2026-12-21T12:00:00Z"))
        assertTrue(winter.polarNight)
        assertNull(winter.sunset); assertNull(winter.sunrise)
        // At 69.6 N the Sun still climbs to about -3 degrees at noon, so civil twilight occurs
        // but there is real darkness around midnight.
        assertNotNull(winter.civilDusk)
        assertNotNull(winter.darkness)
    }

    @Test fun `night is fast`() {
        val p = TonightPlanner(sanJose)
        p.night(local(2026, 6, 1, 12, 0)) // warm up
        val runs = 20
        val t0 = System.nanoTime()
        for (i in 0 until runs) p.night(local(2026, 6, 1, 12, 0) + i * 86_400_000L)
        val ms = (System.nanoTime() - t0) / 1e6 / runs
        // Measured about 4 ms on a desktop JVM; the bound is loose so slow CI machines pass.
        assertTrue(ms < 200, "night() took $ms ms")
    }

    // ------------------------------------------------------------------ events

    private val sanJose2026: List<SkyEvent> by lazy { TonightPlanner(sanJose).events(utc("2026-01-01T00:00:00Z"), 365) }

    @Test fun `events are sorted and inside the window`() {
        val start = utc("2026-01-01T00:00:00Z")
        val end = start + 365L * 86_400_000L
        assertEquals(sanJose2026.sortedBy { it.timeMillis }, sanJose2026)
        assertTrue(sanJose2026.all { it.timeMillis in start..end })
    }

    @Test fun `full moons of 2026`() {
        // USNO phases of the Moon 2026 (UTC): Full Moon Jan 3 10:03, Mar 3 11:38, Dec 24 01:28.
        // New Moon Dec 9 00:52.
        val full = sanJose2026.filter { it.title == "Full Moon" }
        assertEquals(13, full.size, "2026 has 13 full moons")
        assertNear(utc("2026-01-03T10:03:00Z"), full.first().timeMillis, 3.0, "Jan full moon")
        assertNear(utc("2026-03-03T11:38:00Z"), full[2].timeMillis, 3.0, "Mar full moon")
        assertNear(utc("2026-12-24T01:28:00Z"), full.last().timeMillis, 3.0, "Dec full moon")
        val newDec = sanJose2026.last { it.title == "New Moon" }
        assertNear(utc("2026-12-09T00:52:00Z"), newDec.timeMillis, 3.0, "Dec new moon")
    }

    @Test fun `equinoxes and solstices of 2026`() {
        // USNO Earth's seasons 2026 (UTC): equinox Mar 20 14:46, solstice Jun 21 08:24,
        // equinox Sep 23 00:05, solstice Dec 21 20:50.
        val eq = sanJose2026.of(SkyEventKind.EQUINOX)
        val sol = sanJose2026.of(SkyEventKind.SOLSTICE)
        assertEquals(2, eq.size); assertEquals(2, sol.size)
        assertNear(utc("2026-03-20T14:46:00Z"), eq[0].timeMillis, 2.0, "March equinox")
        assertNear(utc("2026-06-21T08:24:00Z"), sol[0].timeMillis, 2.0, "June solstice")
        assertNear(utc("2026-09-23T00:05:00Z"), eq[1].timeMillis, 2.0, "September equinox")
        assertNear(utc("2026-12-21T20:50:00Z"), sol[1].timeMillis, 2.0, "December solstice")
        assertEquals("June solstice", sol[0].title)
        assertTrue(sol[0].detail!!.contains("summer"))
    }

    @Test fun `seasons are named for the southern hemisphere in Sydney`() {
        val ev = TonightPlanner(sydney).events(utc("2026-06-01T00:00:00Z"), 30)
        val sol = ev.of(SkyEventKind.SOLSTICE).single()
        assertTrue(sol.detail!!.contains("winter"))
    }

    @Test fun `total lunar eclipse of 3 March 2026 is visible from San Jose`() {
        // NASA lunar eclipse catalogue (Espenak): total eclipse with greatest eclipse near
        // 2026 Mar 3 11:33 UTC, visible from western North America before dawn.
        val e = sanJose2026.of(SkyEventKind.LUNAR_ECLIPSE).first()
        assertEquals("Total lunar eclipse", e.title)
        assertNear(utc("2026-03-03T11:33:00Z"), e.timeMillis, 3.0, "eclipse peak")
        assertEquals(true, e.visible, "Moon is up at 03:33 PST")
    }

    @Test fun `partial lunar eclipse of 28 August 2026 is visible from San Jose`() {
        // NASA lunar eclipse catalogue: deep partial eclipse (umbral magnitude about 0.93),
        // greatest near 2026 Aug 28 04:13 UTC, which is 21:13 PDT on Aug 27, after moonrise.
        val e = sanJose2026.of(SkyEventKind.LUNAR_ECLIPSE).last()
        assertEquals("Partial lunar eclipse", e.title)
        assertNear(utc("2026-08-28T04:13:00Z"), e.timeMillis, 3.0, "eclipse peak")
        assertEquals(true, e.visible)
        assertTrue(e.value!! > 0.8, "obscuration ${e.value}")
    }

    @Test fun `March 2026 lunar eclipse is not listed for London`() {
        // The Moon sets in London about 06:40 UTC, before the penumbral phase starts near 08:44 UTC.
        val ev = TonightPlanner(london).events(utc("2026-02-25T00:00:00Z"), 14)
        assertTrue(ev.of(SkyEventKind.LUNAR_ECLIPSE).isEmpty())
    }

    @Test fun `12 August 2026 solar eclipse from Reykjavik`() {
        // NASA solar eclipse catalogue: total eclipse of 2026 Aug 12, path of totality crosses
        // western Iceland in the evening; local maximum at Reykjavik near 17:48 UTC.
        val ev = TonightPlanner(reykjavik).events(utc("2026-08-01T00:00:00Z"), 30)
        val e = ev.of(SkyEventKind.SOLAR_ECLIPSE).single()
        assertNear(utc("2026-08-12T17:48:00Z"), e.timeMillis, 5.0, "local peak")
        assertTrue(e.value!! > 0.95, "obscuration ${e.value}")
        assertTrue(e.title == "Total solar eclipse" || e.title == "Partial solar eclipse")
        assertEquals(true, e.visible)
    }

    @Test fun `oppositions in 2026`() {
        // Published almanac dates: Jupiter at opposition 2026 Jan 10, Saturn 2026 Oct 4.
        // Mars has no opposition in 2026 (the next is in February 2027).
        val opp = sanJose2026.of(SkyEventKind.OPPOSITION)
        val jupiter = opp.single { it.body == SolarBody.JUPITER }
        assertNear(utc("2026-01-10T12:00:00Z"), jupiter.timeMillis, 24 * 60.0, "Jupiter opposition")
        val saturn = opp.single { it.body == SolarBody.SATURN }
        assertNear(utc("2026-10-04T12:00:00Z"), saturn.timeMillis, 24 * 60.0, "Saturn opposition")
        assertTrue(opp.none { it.body == SolarBody.MARS })
        assertEquals("Jupiter at opposition", jupiter.title)
    }

    @Test fun `greatest elongations have the right size`() {
        val el = sanJose2026.of(SkyEventKind.GREATEST_ELONGATION)
        // Mercury's greatest elongations range from about 17.9 to 27.8 degrees, Venus's from
        // about 45 to 47.5 degrees. Mercury has six or seven a year.
        val mercury = el.filter { it.body == SolarBody.MERCURY }
        assertTrue(mercury.size in 5..7, "${mercury.size} Mercury elongations")
        assertTrue(mercury.all { it.value!! in 17.5..28.0 })
        val venus = el.filter { it.body == SolarBody.VENUS }
        assertTrue(venus.isNotEmpty() && venus.all { it.value!! in 45.0..47.5 })
    }

    @Test fun `moon and planet close approaches`() {
        val close = sanJose2026.of(SkyEventKind.MOON_NEAR_PLANET)
        assertTrue(close.isNotEmpty())
        for (e in close) {
            assertTrue(e.value!! < TonightPlanner.MOON_LIMIT_DEG)
            assertTrue(e.title.startsWith("Moon passes ") && e.title.endsWith(" from ${e.otherBody!!.displayName}"), e.title)
        }
    }

    @Test fun `Venus and Jupiter conjunction of June 2026`() {
        // Widely published (for example Sky and Telescope, In the Sky): Venus passes about 1.6
        // degrees from Jupiter on 2026 June 9.
        val pair = sanJose2026.of(SkyEventKind.PLANET_CONJUNCTION)
            .single { setOf(it.body, it.otherBody) == setOf(SolarBody.VENUS, SolarBody.JUPITER) }
        assertNear(utc("2026-06-09T12:00:00Z"), pair.timeMillis, 24 * 60.0, "conjunction date")
        assertEquals(1.6, pair.value!!, 0.3)
        assertTrue(sanJose2026.of(SkyEventKind.PLANET_CONJUNCTION).all { it.value!! < TonightPlanner.PLANET_LIMIT_DEG })
    }

    @Test fun `meteor shower peaks in 2026`() {
        val showers = sanJose2026.of(SkyEventKind.METEOR_SHOWER)
        assertEquals(9, showers.size, showers.joinToString { it.title })
        // IMO 2026 calendar: Perseid maximum at solar longitude 140.0 (J2000), 2026 Aug 12-13.
        val per = showers.single { it.title.startsWith("Perseid") }
        assertTrue(per.timeMillis in utc("2026-08-12T12:00:00Z")..utc("2026-08-13T12:00:00Z"),
            "Perseids at ${Instant.ofEpochMilli(per.timeMillis)}")
        assertEquals("Perseid meteor shower peaks (up to 100 per hour)", per.title)
        // IMO 2026 calendar: Geminid maximum at solar longitude 262.2, 2026 Dec 14.
        val gem = showers.single { it.title.startsWith("Geminid") }
        assertTrue(gem.timeMillis in utc("2026-12-14T00:00:00Z")..utc("2026-12-15T00:00:00Z"))
        // IMO 2026 calendar: Quadrantid maximum at solar longitude 283.15, 2026 Jan 3.
        val qua = showers.single { it.title.startsWith("Quadrantid") }
        assertTrue(qua.timeMillis in utc("2026-01-03T00:00:00Z")..utc("2026-01-04T12:00:00Z"))
    }

    @Test fun `events for 60 days are fast`() {
        val p = TonightPlanner(sanJose)
        p.events(utc("2026-01-01T00:00:00Z"), 60) // warm up
        val t0 = System.nanoTime()
        val ev = p.events(utc("2026-12-20T00:00:00Z"), 60)
        val ms = (System.nanoTime() - t0) / 1e6
        // Measured about 20 ms on a desktop JVM; the bound is loose for slow CI machines.
        assertTrue(ms < 3000, "events() took $ms ms")
        assertTrue(ev.isNotEmpty())
    }
}
