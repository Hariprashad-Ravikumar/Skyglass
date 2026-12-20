package io.github.hariprashadravikumar.skyglass.core.astro

import io.github.cosinekitty.astronomy.Aberration
import io.github.cosinekitty.astronomy.Body
import io.github.cosinekitty.astronomy.Direction
import io.github.cosinekitty.astronomy.EclipseKind
import io.github.cosinekitty.astronomy.EquatorEpoch
import io.github.cosinekitty.astronomy.Observer
import io.github.cosinekitty.astronomy.Refraction
import io.github.cosinekitty.astronomy.Time
import io.github.cosinekitty.astronomy.Vector
import io.github.cosinekitty.astronomy.Visibility
import io.github.cosinekitty.astronomy.equator
import io.github.cosinekitty.astronomy.geoVector
import io.github.cosinekitty.astronomy.horizon
import io.github.cosinekitty.astronomy.illumination
import io.github.cosinekitty.astronomy.moonPhase
import io.github.cosinekitty.astronomy.nextLocalSolarEclipse
import io.github.cosinekitty.astronomy.nextLunarEclipse
import io.github.cosinekitty.astronomy.nextMoonQuarter
import io.github.cosinekitty.astronomy.rotationEqjEcl
import io.github.cosinekitty.astronomy.search
import io.github.cosinekitty.astronomy.searchAltitude
import io.github.cosinekitty.astronomy.searchHourAngle
import io.github.cosinekitty.astronomy.searchLocalSolarEclipse
import io.github.cosinekitty.astronomy.searchLunarEclipse
import io.github.cosinekitty.astronomy.searchMaxElongation
import io.github.cosinekitty.astronomy.searchMoonQuarter
import io.github.cosinekitty.astronomy.searchRelativeLongitude
import io.github.cosinekitty.astronomy.searchRiseSet
import io.github.cosinekitty.astronomy.seasons
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import kotlin.math.asin
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A stretch of time in epoch milliseconds, start inclusive, end exclusive. */
data class TimeSpan(val startMillis: Long, val endMillis: Long) {
    val durationMillis: Long get() = endMillis - startMillis
}

/** How one planet behaves during a night. Times are epoch milliseconds. */
data class PlanetNight(
    val body: SolarBody,
    /** Last rise before [bestTime], or null if the planet does not set that day. */
    val rise: Long?,
    /** Upper transit (highest point) nearest to [bestTime]. */
    val transit: Long?,
    /** First set after [bestTime], or null if the planet does not set that day. */
    val set: Long?,
    /** Part of the dark period (Sun below -6 degrees) when the planet is above the horizon. */
    val visible: TimeSpan,
    /** When the planet stands highest while the Sun is below -6 degrees. */
    val bestTime: Long,
    /** Apparent altitude at [bestTime], degrees, refraction included. */
    val maxAltitudeDeg: Double,
    /** Azimuth at [bestTime], degrees east of north. */
    val azimuthAtBestDeg: Double,
    /** Visual magnitude at [bestTime]. */
    val magnitude: Double,
)

/**
 * One night at one place. Every time is epoch milliseconds, null when the event does not happen
 * that night (for example in polar summer or polar winter).
 *
 * The night is bounded by the local solar noons before and after [solarMidnight].
 */
data class NightSummary(
    /** The Sun's lower transit, the middle of the night. */
    val solarMidnight: Long,
    val sunset: Long?,
    /** Sun 6 degrees below the horizon, evening. */
    val civilDusk: Long?,
    /** Sun 12 degrees below the horizon, evening. */
    val nauticalDusk: Long?,
    /** Sun 18 degrees below the horizon, evening. Astronomical darkness starts. */
    val astronomicalDusk: Long?,
    /** Sun 18 degrees below the horizon, morning. Astronomical darkness ends. */
    val astronomicalDawn: Long?,
    val nauticalDawn: Long?,
    val civilDawn: Long?,
    val sunrise: Long?,
    /** The Sun stays up the whole day. */
    val polarDay: Boolean,
    /** The Sun stays down the whole day. */
    val polarNight: Boolean,
    /** Astronomical darkness (Sun below -18 degrees), or null if the sky never gets that dark. */
    val darkness: TimeSpan?,
    /** First moonrise between the solar noons around the night. */
    val moonrise: Long?,
    /** First moonset between the solar noons around the night. */
    val moonset: Long?,
    /** Phase name at solar midnight, such as "Waxing gibbous". */
    val moonPhaseName: String,
    /** Illuminated fraction of the Moon at solar midnight, 0 to 1. */
    val moonIlluminatedFraction: Double,
    /** Moon's ecliptic phase angle at solar midnight: 0 new, 90 first quarter, 180 full. */
    val moonPhaseDeg: Double,
    /** Parts of [darkness] with the Moon below the horizon. */
    val moonFreeDarkness: List<TimeSpan>,
    /** Planets from Mercury to Neptune that are at least 5 degrees up while the Sun is below -6 degrees. */
    val planets: List<PlanetNight>,
) {
    /** Total length of [moonFreeDarkness] in milliseconds. */
    val moonFreeDarkMillis: Long get() = moonFreeDarkness.sumOf { it.durationMillis }
}

enum class SkyEventKind {
    MOON_PHASE,
    LUNAR_ECLIPSE,
    SOLAR_ECLIPSE,
    EQUINOX,
    SOLSTICE,
    OPPOSITION,
    CONJUNCTION_WITH_SUN,
    GREATEST_ELONGATION,
    MOON_NEAR_PLANET,
    PLANET_CONJUNCTION,
    METEOR_SHOWER,
}

/**
 * One upcoming event.
 *
 * [value] carries the main number of the event: separation in degrees for close approaches,
 * elongation in degrees, obscuration (0 to 1) for eclipses, or ZHR for meteor showers.
 * [visible] is set for eclipses only: whether the Moon (lunar) or the Sun (solar) is above the
 * horizon at the peak.
 */
data class SkyEvent(
    val timeMillis: Long,
    val kind: SkyEventKind,
    val title: String,
    val detail: String? = null,
    val body: SolarBody? = null,
    val otherBody: SolarBody? = null,
    val value: Double? = null,
    val visible: Boolean? = null,
)

/** A major annual meteor shower. Peak solar longitudes are J2000, from the IMO calendar. */
data class MeteorShower(
    /** Adjective form used in titles, such as "Perseid". */
    val name: String,
    /** Solar longitude of the peak, degrees, equinox J2000.0. */
    val solarLongitudeJ2000: Double,
    /** Zenithal hourly rate at the peak. */
    val zhr: Int,
    /** Constellation that holds the radiant. */
    val radiant: String,
) {
    companion object {
        /**
         * Peak solar longitudes and ZHRs from the International Meteor Organization's
         * Meteor Shower Calendar (2026 edition, working list of visual showers).
         */
        val MAJOR = listOf(
            MeteorShower("Quadrantid", 283.15, 80, "Boötes"),
            MeteorShower("Lyrid", 32.32, 18, "Lyra"),
            MeteorShower("Eta Aquariid", 45.5, 50, "Aquarius"),
            MeteorShower("Southern Delta Aquariid", 127.0, 25, "Aquarius"),
            MeteorShower("Perseid", 140.0, 100, "Perseus"),
            MeteorShower("Orionid", 208.0, 20, "Orion"),
            MeteorShower("Leonid", 235.27, 15, "Leo"),
            MeteorShower("Geminid", 262.2, 150, "Gemini"),
            MeteorShower("Ursid", 270.7, 10, "Ursa Minor"),
        )
    }
}

/**
 * Works out what a given night looks like at [location] and which sky events are coming up.
 * All calls are pure computation on Astronomy Engine; the class holds no mutable state.
 */
class TonightPlanner(val location: GeoLocation) {
    private val observer: Observer = location.observer

    // ---------------------------------------------------------------- night

    /**
     * Summary of the night that starts on the local evening at or after [startMillis], or of the
     * night in progress if the Sun is already down at [startMillis].
     */
    fun night(startMillis: Long): NightSummary {
        val start = Time.fromMillisecondsSince1970(startMillis)
        val sunUp = isUp(Body.Sun, start)
        // The night is centred on the Sun's lower transit. When the Sun is down, take the
        // midnight within 12 hours of the start; when it is up, take the next one.
        val midnight = searchHourAngle(Body.Sun, observer, 12.0, if (sunUp) start else start.addDays(-0.5)).time
        val noon0 = midnight.addDays(-0.5)
        val noon1 = midnight.addDays(0.5)

        // Small margins cover the slight asymmetry of the day when the Sun only just sets.
        val eveningSpan = 0.52
        val morningFrom = midnight.addDays(-0.02)
        val sunset = searchRiseSet(Body.Sun, observer, Direction.Set, noon0, eveningSpan)
        val sunrise = searchRiseSet(Body.Sun, observer, Direction.Rise, morningFrom, eveningSpan)
        fun dusk(alt: Double) = searchAltitude(Body.Sun, observer, Direction.Set, noon0, eveningSpan, alt)
        fun dawn(alt: Double) = searchAltitude(Body.Sun, observer, Direction.Rise, morningFrom, eveningSpan, alt)
        val civilDusk = dusk(-6.0); val civilDawn = dawn(-6.0)
        val nauticalDusk = dusk(-12.0); val nauticalDawn = dawn(-12.0)
        val astroDusk = dusk(-18.0); val astroDawn = dawn(-18.0)

        val sunAltMidnight = geometricAltitude(Body.Sun, midnight)
        val polarDay = sunset == null && sunrise == null && sunAltMidnight > SUN_HORIZON
        val polarNight = sunset == null && sunrise == null && !polarDay

        fun belowSpan(dusk: Time?, dawn: Time?, limit: Double): TimeSpan? {
            if (dusk == null && dawn == null) {
                // No crossing: the Sun is below the limit all day or never reaches it.
                return if (sunAltMidnight < limit) TimeSpan(noon0.ms(), noon1.ms()) else null
            }
            return TimeSpan((dusk ?: noon0).ms(), (dawn ?: noon1).ms())
        }
        val darkness = belowSpan(astroDusk, astroDawn, -18.0)
        val planetWindow = belowSpan(civilDusk, civilDawn, -6.0)

        val moonrise = searchRiseSet(Body.Moon, observer, Direction.Rise, noon0, 1.0)
        val moonset = searchRiseSet(Body.Moon, observer, Direction.Set, noon0, 1.0)
        val phase = moonPhase(midnight)
        val moonIll = illumination(Body.Moon, midnight)

        val moonFree = darkness?.let { d -> subtract(d, upIntervals(Body.Moon, d)) } ?: emptyList()

        val planets = if (planetWindow == null) emptyList() else PLANETS.mapNotNull { planetNight(it, planetWindow) }

        return NightSummary(
            solarMidnight = midnight.ms(),
            sunset = sunset?.ms(), civilDusk = civilDusk?.ms(), nauticalDusk = nauticalDusk?.ms(),
            astronomicalDusk = astroDusk?.ms(), astronomicalDawn = astroDawn?.ms(),
            nauticalDawn = nauticalDawn?.ms(), civilDawn = civilDawn?.ms(), sunrise = sunrise?.ms(),
            polarDay = polarDay, polarNight = polarNight,
            darkness = darkness,
            moonrise = moonrise?.ms(), moonset = moonset?.ms(),
            moonPhaseName = InfoBuilder.moonPhaseName(phase),
            moonIlluminatedFraction = moonIll.phaseFraction,
            moonPhaseDeg = phase,
            moonFreeDarkness = moonFree,
            planets = planets,
        )
    }

    private fun planetNight(def: SolarBody, window: TimeSpan): PlanetNight? {
        val body = def.body
        val a = Time.fromMillisecondsSince1970(window.startMillis)
        val b = Time.fromMillisecondsSince1970(window.endMillis)
        // Over less than a day, altitude peaks at the upper transit, so the highest point in the
        // window is at the transit (if it falls inside) or at one of the ends.
        val candidates = arrayListOf(a, b)
        val tr = searchHourAngle(body, observer, 0.0, a).time
        if (tr.ut < b.ut) candidates += tr
        var best = a
        var bestAlt = -90.0
        for (t in candidates) {
            val alt = apparentAltitude(body, t)
            if (alt > bestAlt) { bestAlt = alt; best = t }
        }
        if (bestAlt < MIN_PLANET_ALTITUDE) return null

        val rise = searchRiseSet(body, observer, Direction.Rise, best, -1.0)
        val set = searchRiseSet(body, observer, Direction.Set, best, 1.0)
        val transit = searchHourAngle(body, observer, 0.0, best.addDays(-0.5)).time
        val visible = TimeSpan(
            max(window.startMillis, rise?.ms() ?: Long.MIN_VALUE),
            min(window.endMillis, set?.ms() ?: Long.MAX_VALUE),
        )
        val eq = equator(body, best, observer, EquatorEpoch.OfDate, Aberration.Corrected)
        val hor = horizon(best, observer, eq.ra, eq.dec, Refraction.Normal)
        return PlanetNight(
            body = def,
            rise = rise?.ms(), transit = transit.ms(), set = set?.ms(),
            visible = visible,
            bestTime = best.ms(),
            maxAltitudeDeg = hor.altitude,
            azimuthAtBestDeg = hor.azimuth,
            magnitude = illumination(body, best).mag,
        )
    }

    // ---------------------------------------------------------------- events

    /** Events from [startMillis] through [days] days later, sorted by time. */
    fun events(startMillis: Long, days: Int): List<SkyEvent> {
        require(days >= 0) { "days must not be negative" }
        val start = Time.fromMillisecondsSince1970(startMillis)
        val end = start.addDays(days.toDouble())
        val out = ArrayList<SkyEvent>()
        moonQuarters(start, end, out)
        lunarEclipses(start, end, out)
        solarEclipses(start, end, out)
        seasonEvents(start, end, out)
        planetSunEvents(start, end, out)
        elongations(start, end, out)
        moonApproaches(start, end, out)
        planetPairs(start, end, out)
        meteorShowers(start, end, out)
        out.sortBy { it.timeMillis }
        return out
    }

    private fun moonQuarters(start: Time, end: Time, out: MutableList<SkyEvent>) {
        val names = arrayOf("New Moon", "First quarter Moon", "Full Moon", "Last quarter Moon")
        var q = searchMoonQuarter(start)
        while (q.time.ut <= end.ut) {
            out += SkyEvent(q.time.ms(), SkyEventKind.MOON_PHASE, names[q.quarter], body = SolarBody.MOON)
            q = nextMoonQuarter(q)
        }
    }

    private fun lunarEclipses(start: Time, end: Time, out: MutableList<SkyEvent>) {
        var e = searchLunarEclipse(start)
        while (e.peak.ut <= end.ut) {
            // Visible if the Moon is up at some point of the main phase: the umbral phase for
            // partial and total eclipses, the penumbral phase otherwise.
            val semi = (if (e.sdPartial > 0) e.sdPartial else e.sdPenum) / MINUTES_PER_DAY
            val steps = max(2, (semi * 2 * MINUTES_PER_DAY / 10).toInt())
            var anyUp = false
            for (i in 0..steps) {
                val t = e.peak.addDays(-semi + 2 * semi * i / steps)
                if (apparentAltitude(Body.Moon, t) > 0) { anyUp = true; break }
            }
            if (anyUp) {
                val upAtPeak = apparentAltitude(Body.Moon, e.peak) > 0
                val title = when (e.kind) {
                    EclipseKind.Total -> "Total lunar eclipse"
                    EclipseKind.Partial -> "Partial lunar eclipse"
                    else -> "Penumbral lunar eclipse"
                }
                val parts = ArrayList<String>()
                when (e.kind) {
                    EclipseKind.Total -> parts += "Totality lasts ${minutes(2 * e.sdTotal)}."
                    EclipseKind.Partial -> parts += "Earth's shadow covers ${pct(e.obscuration)} of the Moon at the peak."
                    else -> parts += "The Moon dims only slightly."
                }
                parts += if (upAtPeak) "The Moon is above your horizon at the peak."
                else "The Moon is below your horizon at the peak; only part of the eclipse can be seen."
                out += SkyEvent(
                    e.peak.ms(), SkyEventKind.LUNAR_ECLIPSE, title, parts.joinToString(" "),
                    body = SolarBody.MOON, value = e.obscuration, visible = upAtPeak,
                )
            }
            e = nextLunarEclipse(e.peak)
        }
    }

    private fun solarEclipses(start: Time, end: Time, out: MutableList<SkyEvent>) {
        // The local search skips eclipses that happen entirely while the Sun is down.
        var e = searchLocalSolarEclipse(start, observer)
        while (e.peak.time.ut <= end.ut) {
            val title = when (e.kind) {
                EclipseKind.Total -> "Total solar eclipse"
                EclipseKind.Annular -> "Annular solar eclipse"
                else -> "Partial solar eclipse"
            }
            val upAtPeak = e.peak.altitude > 0
            val detail = buildString {
                append("The Moon covers ${pct(e.obscuration)} of the Sun's disc at the peak")
                append(if (upAtPeak) ", with the Sun ${deg(e.peak.altitude, 0)} above the horizon." else ", but the Sun is below the horizon then.")
                append(" Never look at the Sun without certified eclipse glasses.")
            }
            out += SkyEvent(
                e.peak.time.ms(), SkyEventKind.SOLAR_ECLIPSE, title, detail,
                body = SolarBody.SUN, value = e.obscuration, visible = upAtPeak,
            )
            e = nextLocalSolarEclipse(e.peak.time, observer)
        }
    }

    private fun seasonEvents(start: Time, end: Time, out: MutableList<SkyEvent>) {
        val y0 = Instant.ofEpochMilli(start.ms()).atZone(ZoneOffset.UTC).year
        val y1 = Instant.ofEpochMilli(end.ms()).atZone(ZoneOffset.UTC).year
        val south = location.latitude < 0
        for (y in y0..y1) {
            val s = seasons(y)
            listOf(
                Triple(s.marchEquinox, "March equinox", if (south) "autumn" else "spring"),
                Triple(s.juneSolstice, "June solstice", if (south) "winter" else "summer"),
                Triple(s.septemberEquinox, "September equinox", if (south) "spring" else "autumn"),
                Triple(s.decemberSolstice, "December solstice", if (south) "summer" else "winter"),
            ).forEachIndexed { i, (t, title, season) ->
                if (t.ut >= start.ut && t.ut <= end.ut) {
                    val kind = if (i % 2 == 0) SkyEventKind.EQUINOX else SkyEventKind.SOLSTICE
                    out += SkyEvent(t.ms(), kind, title, "Start of astronomical $season in your hemisphere.", body = SolarBody.SUN)
                }
            }
        }
    }

    private fun planetSunEvents(start: Time, end: Time, out: MutableList<SkyEvent>) {
        for (def in PLANETS) {
            val inner = def == SolarBody.MERCURY || def == SolarBody.VENUS
            for (target in doubleArrayOf(0.0, 180.0)) {
                var t = searchRelativeLongitude(def.body, target, start)
                while (t.ut <= end.ut) {
                    val (kind, title, detail) = when {
                        !inner && target == 0.0 -> Triple(
                            SkyEventKind.OPPOSITION, "${def.displayName} at opposition",
                            "Opposite the Sun: up all night and near its closest and brightest.",
                        )
                        !inner -> Triple(
                            SkyEventKind.CONJUNCTION_WITH_SUN, "${def.displayName} in conjunction with the Sun",
                            "Lost in the Sun's glare for a few weeks.",
                        )
                        target == 0.0 -> Triple(
                            SkyEventKind.CONJUNCTION_WITH_SUN, "${def.displayName} at inferior conjunction",
                            "Passes between the Earth and the Sun and moves from the evening sky to the morning sky.",
                        )
                        else -> Triple(
                            SkyEventKind.CONJUNCTION_WITH_SUN, "${def.displayName} at superior conjunction",
                            "Behind the Sun and moves from the morning sky to the evening sky.",
                        )
                    }
                    out += SkyEvent(t.ms(), kind, title, detail, body = def)
                    t = searchRelativeLongitude(def.body, target, t.addDays(1.0))
                }
            }
        }
    }

    private fun elongations(start: Time, end: Time, out: MutableList<SkyEvent>) {
        for (def in listOf(SolarBody.MERCURY, SolarBody.VENUS)) {
            var e = searchMaxElongation(def.body, start)
            while (e.time.ut <= end.ut) {
                val evening = e.visibility == Visibility.Evening
                val side = if (evening) "eastern" else "western"
                val title = "${def.displayName} at greatest $side elongation (${deg(e.elongation, 1)} from the Sun)"
                val detail = if (evening) "Best seen in the west after sunset." else "Best seen in the east before sunrise."
                out += SkyEvent(e.time.ms(), SkyEventKind.GREATEST_ELONGATION, title, detail, body = def, value = e.elongation)
                e = searchMaxElongation(def.body, e.time.addDays(10.0))
            }
        }
    }

    private fun moonApproaches(start: Time, end: Time, out: MutableList<SkyEvent>) {
        for (def in BRIGHT_PLANETS) {
            val sepAt = { t: Time -> separation(Body.Moon, def.body, t) }
            for (m in localMinima(start, end, MOON_STEP_DAYS, MOON_LIMIT_DEG + 4.0, sepAt)) {
                if (m.second >= MOON_LIMIT_DEG) continue
                if (separation(Body.Sun, def.body, m.first) < SUN_GLARE_DEG) continue
                val lit = illumination(Body.Moon, m.first).phaseFraction
                out += SkyEvent(
                    m.first.ms(), SkyEventKind.MOON_NEAR_PLANET,
                    "Moon passes ${deg(m.second, 1)} from ${def.displayName}",
                    "Separation as seen from the centre of the Earth; it differs by up to a degree from your location. Moon ${pct(lit)} lit.",
                    body = SolarBody.MOON, otherBody = def, value = m.second,
                )
            }
        }
    }

    private fun planetPairs(start: Time, end: Time, out: MutableList<SkyEvent>) {
        // Sample every planet once per step, then look for minima of each pair's separation.
        val step = PLANET_STEP_DAYS
        val n = ((end.ut - start.ut) / step).toInt() + 3
        val times = Array(n) { start.addDays((it - 1) * step) }
        val vecs = PLANETS.map { p -> Array(n) { geoVector(p.body, times[it], Aberration.Corrected) } }
        for (i in PLANETS.indices) for (j in i + 1 until PLANETS.size) {
            val a = PLANETS[i]; val b = PLANETS[j]
            val s = DoubleArray(n) { vecs[i][it].angleWith(vecs[j][it]) }
            for (k in 1 until n - 1) {
                if (!(s[k] <= s[k - 1] && s[k] < s[k + 1]) || s[k] > PLANET_LIMIT_DEG + 2.0) continue
                val (t, sep) = goldenMin(times[k - 1], times[k + 1]) { separation(a.body, b.body, it) }
                if (sep >= PLANET_LIMIT_DEG || t.ut < start.ut || t.ut > end.ut) continue
                if (separation(Body.Sun, a.body, t) < SUN_GLARE_DEG) continue
                out += SkyEvent(
                    t.ms(), SkyEventKind.PLANET_CONJUNCTION,
                    "${a.displayName} passes ${deg(sep, 1)} from ${b.displayName}",
                    "Closest approach in the sky as seen from the Earth.",
                    body = a, otherBody = b, value = sep,
                )
            }
        }
    }

    private fun meteorShowers(start: Time, end: Time, out: MutableList<SkyEvent>) {
        for (shower in MeteorShower.MAJOR) {
            var from = start
            while (true) {
                val ahead = wrap360(shower.solarLongitudeJ2000 - sunLongitudeJ2000(from)) / SUN_DEG_PER_DAY
                val estimate = from.addDays(ahead)
                if (estimate.ut > end.ut + 3.0) break
                val peak = search(estimate.addDays(-4.0), estimate.addDays(4.0), 1.0) { t ->
                    signedAngle(sunLongitudeJ2000(t) - shower.solarLongitudeJ2000)
                }
                if (peak != null && peak.ut >= start.ut && peak.ut <= end.ut) {
                    val lit = illumination(Body.Moon, peak).phaseFraction
                    out += SkyEvent(
                        peak.ms(), SkyEventKind.METEOR_SHOWER,
                        "${shower.name} meteor shower peaks (up to ${shower.zhr} per hour)",
                        "Radiant in ${shower.radiant}. Rates are for a radiant overhead under a dark sky. Moon ${pct(lit)} lit at the peak.",
                        value = shower.zhr.toDouble(),
                    )
                }
                from = (peak ?: estimate).addDays(30.0)
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    /**
     * Finds local minima of [f] between [start] and [end] by sampling every [stepDays] and
     * refining with a golden-section search. Only samples below [prefilter] are refined.
     */
    private fun localMinima(start: Time, end: Time, stepDays: Double, prefilter: Double, f: (Time) -> Double): List<Pair<Time, Double>> {
        val n = ((end.ut - start.ut) / stepDays).toInt() + 3
        val times = Array(n) { start.addDays((it - 1) * stepDays) }
        val v = DoubleArray(n) { f(times[it]) }
        val out = ArrayList<Pair<Time, Double>>()
        for (k in 1 until n - 1) {
            if (v[k] <= v[k - 1] && v[k] < v[k + 1] && v[k] < prefilter) {
                val m = goldenMin(times[k - 1], times[k + 1], f)
                if (m.first.ut >= start.ut && m.first.ut <= end.ut) out += m
            }
        }
        return out
    }

    private fun goldenMin(a0: Time, b0: Time, f: (Time) -> Double): Pair<Time, Double> {
        val g = (sqrt(5.0) - 1) / 2
        var a = a0.ut; var b = b0.ut
        var c = b - g * (b - a); var d = a + g * (b - a)
        var fc = f(Time(c)); var fd = f(Time(d))
        while (b - a > GOLDEN_TOLERANCE_DAYS) {
            if (fc < fd) { b = d; d = c; fd = fc; c = b - g * (b - a); fc = f(Time(c)) }
            else { a = c; c = d; fc = fd; d = a + g * (b - a); fd = f(Time(d)) }
        }
        val t = Time((a + b) / 2)
        return t to f(t)
    }

    private fun separation(a: Body, b: Body, t: Time): Double =
        geoVector(a, t, Aberration.Corrected).angleWith(geoVector(b, t, Aberration.Corrected))

    /** Geocentric apparent ecliptic longitude of the Sun referred to the J2000 ecliptic and equinox. */
    private fun sunLongitudeJ2000(t: Time): Double {
        val v: Vector = ECL_ROTATION.rotate(geoVector(Body.Sun, t, Aberration.Corrected))
        return v.toSpherical().lon
    }

    /** Geometric altitude of the body's centre, no refraction. */
    private fun geometricAltitude(body: Body, t: Time): Double {
        val eq = equator(body, t, observer, EquatorEpoch.OfDate, Aberration.Corrected)
        return horizon(t, observer, eq.ra, eq.dec, Refraction.None).altitude
    }

    /** Apparent altitude of the body's centre with standard refraction. */
    private fun apparentAltitude(body: Body, t: Time): Double {
        val eq = equator(body, t, observer, EquatorEpoch.OfDate, Aberration.Corrected)
        return horizon(t, observer, eq.ra, eq.dec, Refraction.Normal).altitude
    }

    /** Whether the body's upper limb is above the horizon, matching the rise/set convention. */
    private fun isUp(body: Body, t: Time): Boolean {
        val eq = equator(body, t, observer, EquatorEpoch.OfDate, Aberration.Corrected)
        val alt = horizon(t, observer, eq.ra, eq.dec, Refraction.None).altitude
        val radiusKm = when (body) { Body.Sun -> SolarBody.SUN.radiusKm; Body.Moon -> SolarBody.MOON.radiusKm; else -> 0.0 }
        val semi = Math.toDegrees(asin((radiusKm / (eq.dist * AU_KM)).coerceAtMost(1.0)))
        return alt + semi > -HORIZON_REFRACTION
    }

    /** Intervals inside [span] when the body is above the horizon. */
    private fun upIntervals(body: Body, span: TimeSpan): List<TimeSpan> {
        val a = Time.fromMillisecondsSince1970(span.startMillis)
        val endUt = Time.fromMillisecondsSince1970(span.endMillis).ut
        val out = ArrayList<TimeSpan>()
        var up = isUp(body, a)
        var segStart = span.startMillis
        var t = a
        while (true) {
            val left = endUt - t.ut
            if (left <= 0) break
            val next = searchRiseSet(body, observer, if (up) Direction.Set else Direction.Rise, t, left) ?: break
            if (up) out += TimeSpan(segStart, next.ms()) else segStart = next.ms()
            up = !up
            t = next.addDays(1.0 / SECONDS_PER_DAY)
        }
        if (up) out += TimeSpan(segStart, span.endMillis)
        return out.filter { it.durationMillis > 0 }
    }

    /** [span] minus the sorted, non-overlapping [holes]. */
    private fun subtract(span: TimeSpan, holes: List<TimeSpan>): List<TimeSpan> {
        val out = ArrayList<TimeSpan>()
        var cursor = span.startMillis
        for (h in holes) {
            if (h.startMillis > cursor) out += TimeSpan(cursor, min(h.startMillis, span.endMillis))
            cursor = max(cursor, h.endMillis)
        }
        if (cursor < span.endMillis) out += TimeSpan(cursor, span.endMillis)
        return out.filter { it.durationMillis > 0 }
    }

    private fun Time.ms() = toMillisecondsSince1970()

    companion object {
        val PLANETS = listOf(
            SolarBody.MERCURY, SolarBody.VENUS, SolarBody.MARS, SolarBody.JUPITER,
            SolarBody.SATURN, SolarBody.URANUS, SolarBody.NEPTUNE,
        )
        private val BRIGHT_PLANETS = listOf(SolarBody.MERCURY, SolarBody.VENUS, SolarBody.MARS, SolarBody.JUPITER, SolarBody.SATURN)

        /** A planet counts as visible if it gets this high (degrees) while the Sun is below -6 degrees. */
        const val MIN_PLANET_ALTITUDE = 5.0
        /** Moon to planet approaches closer than this (degrees) are reported. */
        const val MOON_LIMIT_DEG = 3.0
        /** Planet to planet approaches closer than this (degrees) are reported. */
        const val PLANET_LIMIT_DEG = 2.0
        /** Approaches closer than this to the Sun (degrees) are skipped as unobservable. */
        const val SUN_GLARE_DEG = 10.0

        private const val SUN_HORIZON = -0.833
        private const val HORIZON_REFRACTION = 34.0 / 60.0
        private const val MOON_STEP_DAYS = 0.25
        private const val PLANET_STEP_DAYS = 0.5
        private const val GOLDEN_TOLERANCE_DAYS = 30.0 / 86_400.0
        private const val MINUTES_PER_DAY = 1440.0
        private const val SECONDS_PER_DAY = 86_400.0
        private const val SUN_DEG_PER_DAY = 360.0 / 365.2422
        private val ECL_ROTATION = rotationEqjEcl()

        private fun wrap360(x: Double): Double = ((x % 360.0) + 360.0) % 360.0
        private fun signedAngle(x: Double): Double = wrap360(x + 180.0) - 180.0

        private fun deg(x: Double, decimals: Int) = "%.${decimals}f°".format(Locale.ROOT, x)
        private fun pct(f: Double) = "${(f * 100).roundToInt()}%"
        private fun minutes(m: Double) = "${m.roundToInt()} minutes"
    }
}
