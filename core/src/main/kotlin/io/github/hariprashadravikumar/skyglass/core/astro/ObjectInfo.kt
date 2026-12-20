package io.github.hariprashadravikumar.skyglass.core.astro

import io.github.cosinekitty.astronomy.Body
import io.github.cosinekitty.astronomy.Direction
import io.github.cosinekitty.astronomy.Time
import io.github.cosinekitty.astronomy.defineStar
import io.github.cosinekitty.astronomy.searchHourAngle
import io.github.cosinekitty.astronomy.searchMoonQuarter
import io.github.cosinekitty.astronomy.searchRiseSet
import io.github.hariprashadravikumar.skyglass.core.data.SkyData
import io.github.hariprashadravikumar.skyglass.core.math.Vec3
import io.github.hariprashadravikumar.skyglass.core.math.lat
import io.github.hariprashadravikumar.skyglass.core.math.lon
import io.github.hariprashadravikumar.skyglass.core.math.toDeg
import io.github.hariprashadravikumar.skyglass.core.math.wrap360
import io.github.hariprashadravikumar.skyglass.core.render.SkyObjectRef
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.floor

class InfoRow(val label: String, val value: String)

class ObjectInfo(
    val title: String,
    val subtitle: String,
    val rows: List<InfoRow>,
    /** Next rise, transit and set from the snapshot's time; null for things that don't rise and set, like constellations. */
    val riseSet: RiseTransitSet? = null,
)

/** Times of the next rise, transit and set, as epoch milliseconds (null when it doesn't happen). */
class RiseTransitSet(val rise: Long?, val transit: Long?, val set: Long?, val circumpolar: Boolean, val neverRises: Boolean) {
    /** Time of the next upper transit when the object is above the horizon then, else null. */
    val highest: Long? get() = if (neverRises) null else transit
}

object Formats {
    fun hms(hours: Double): String {
        val h = ((hours % 24) + 24) % 24
        val total = Math.round(h * 3600.0 * 10) / 10.0
        val hh = floor(total / 3600).toInt()
        val mm = floor((total - hh * 3600) / 60).toInt()
        val ss = total - hh * 3600 - mm * 60
        return "%02dh %02dm %04.1fs".format(hh % 24, mm, ss)
    }

    fun dms(deg: Double, signed: Boolean = true): String {
        val sign = if (deg < 0) "−" else if (signed) "+" else ""
        val totalSec = Math.round(abs(deg) * 3600.0)
        val d = totalSec / 3600
        val m = (totalSec % 3600) / 60
        val s = totalSec % 60
        return "%s%d° %02d′ %02d″".format(sign, d, m, s)
    }

    fun degrees(deg: Double) = "%.1f°".format(deg)
}

/** Builds the details card for a selected object. [formatTime] turns epoch millis into local text. */
class InfoBuilder(private val data: SkyData, private val formatTime: (Long) -> String) {

    fun build(ref: SkyObjectRef, snap: SkySnapshot): ObjectInfo = when (ref) {
        is SkyObjectRef.Star -> star(ref.index, snap)
        is SkyObjectRef.Planet -> body(ref.body, snap)
        is SkyObjectRef.Dso -> dso(ref, snap)
        is SkyObjectRef.ConstellationRef -> {
            val c = ref.constellation
            val h = snap.toHorizontal(c.labelVector)
            ObjectInfo(c.name, "Constellation · ${c.abbr}", listOf(
                InfoRow("Genitive", c.genitive),
                InfoRow("Azimuth / altitude", "${Formats.degrees(horizontalAzimuth(h))} / ${Formats.degrees(asin(h.z).toDeg())}"),
            ))
        }
    }

    private fun positionRows(eqj: Vec3, snap: SkySnapshot, hor: Vec3 = snap.toHorizontal(eqj)): List<InfoRow> {
        val eqd = snap.eqjToEqd * eqj
        val raH = wrap360(eqd.lon().toDeg()) / 15.0
        val dec = eqd.lat().toDeg()
        return listOf(
            InfoRow("RA / Dec (of date)", "${Formats.hms(raH)} / ${Formats.dms(dec)}"),
            InfoRow("RA / Dec (J2000)", "${Formats.hms(wrap360(eqj.lon().toDeg()) / 15.0)} / ${Formats.dms(eqj.lat().toDeg())}"),
            InfoRow("Azimuth", Formats.dms(horizontalAzimuth(hor), signed = false)),
            InfoRow("Altitude", Formats.dms(asin(hor.z.coerceIn(-1.0, 1.0)).toDeg())),
        )
    }

    private fun riseSetRows(r: RiseTransitSet): List<InfoRow> = when {
        r.circumpolar -> listOf(InfoRow("Rise / set", "Always above the horizon"), InfoRow("Transit", r.transit?.let(formatTime) ?: "—"))
        r.neverRises -> listOf(InfoRow("Rise / set", "Never rises here"))
        else -> listOf(
            InfoRow("Rises", r.rise?.let(formatTime) ?: "—"),
            InfoRow("Transits", r.transit?.let(formatTime) ?: "—"),
            InfoRow("Sets", r.set?.let(formatTime) ?: "—"),
        )
    }

    private fun star(i: Int, snap: SkySnapshot): ObjectInfo {
        val s = data.stars
        val eqj = Vec3(s.xyz[i * 3].toDouble(), s.xyz[i * 3 + 1].toDouble(), s.xyz[i * 3 + 2].toDouble())
        val rows = ArrayList<InfoRow>()
        rows += InfoRow("Magnitude", "%.2f".format(s.mag[i]))
        s.spectral[i]?.let { rows += InfoRow("Spectral type", it) }
        rows += InfoRow("Colour index (B−V)", "%.2f".format(s.colorIndex[i]))
        if (s.distance[i] > 0) {
            val ly = s.distance[i] * 3.26156
            rows += InfoRow("Distance", if (ly < 100) "%.1f light-years".format(ly) else "%,.0f light-years".format(ly))
        }
        s.variable[i]?.let { rows += InfoRow("Variable star", it) }
        val cats = listOfNotNull(
            s.designation(i), s.hip[i].takeIf { it > 0 }?.let { "HIP $it" },
            s.hd[i].takeIf { it > 0 }?.let { "HD $it" }, s.hr[i].takeIf { it > 0 }?.let { "HR $it" },
        )
        if (cats.isNotEmpty()) rows += InfoRow("Catalogues", cats.joinToString(" · "))
        rows += positionRows(eqj, snap)
        val distLy = if (s.distance[i] > 0) s.distance[i] * 3.26156 else 1000.0
        val rts = fixedRiseSet(s.raRad(i), s.decRad(i), distLy, snap)
        rows += riseSetRows(rts)
        val con = s.constellation[i]?.let { data.constellations.byAbbreviation(it)?.name }
        val subtitle = "Star" + (con?.let { " in $it" } ?: "")
        return ObjectInfo(s.displayName(i), subtitle, rows, rts)
    }

    private fun dso(ref: SkyObjectRef.Dso, snap: SkySnapshot): ObjectInfo {
        val o = ref.obj
        val rows = ArrayList<InfoRow>()
        if (o.mag < 90) rows += InfoRow("Magnitude", "%.1f".format(o.mag))
        if (o.majorArcmin > 0) rows += InfoRow("Size", if (o.minorArcmin > 0 && o.minorArcmin != o.majorArcmin) "%.1f′ × %.1f′".format(o.majorArcmin, o.minorArcmin) else "%.1f′".format(o.majorArcmin))
        val ids = listOfNotNull(o.messier, o.id.takeIf { it != o.messier })
        rows += InfoRow("Catalogues", ids.joinToString(" · "))
        rows += positionRows(o.vector, snap)
        val rts = fixedRiseSet(Math.toRadians(o.raDeg), Math.toRadians(o.decDeg), 10_000.0, snap)
        rows += riseSetRows(rts)
        val con = data.constellations.byAbbreviation(o.constellation)?.name
        return ObjectInfo(o.displayName, o.type.label + (con?.let { " in $it" } ?: ""), rows, rts)
    }

    private fun body(def: SolarBody, snap: SkySnapshot): ObjectInfo {
        val b = snap.bodies.first { it.def == def }
        val rows = ArrayList<InfoRow>()
        rows += InfoRow("Magnitude", "%.2f".format(b.magnitude))
        if (def == SolarBody.MOON) {
            rows += InfoRow("Phase", moonPhaseName(snap.moonPhaseDeg))
            rows += InfoRow("Illuminated", "%.0f%%".format(b.phaseFraction * 100))
            rows += InfoRow("Distance", "%,.0f km".format(b.distanceAu * AU_KM))
            val next = runCatching {
                var q = searchMoonQuarter(snap.time)
                val names = arrayOf("New Moon", "First quarter", "Full Moon", "Last quarter")
                val out = ArrayList<InfoRow>()
                repeat(2) {
                    out += InfoRow(names[q.quarter], formatTime(q.time.toMillisecondsSince1970()))
                    q = io.github.cosinekitty.astronomy.nextMoonQuarter(q)
                }
                out
            }.getOrDefault(emptyList())
            rows += next
        } else if (def != SolarBody.SUN) {
            rows += InfoRow("Illuminated", "%.0f%%".format(b.phaseFraction * 100))
            rows += InfoRow("Distance", if (b.distanceAu < 0.01) "%,.0f km".format(b.distanceAu * AU_KM) else "%.3f AU".format(b.distanceAu))
            val lightMin = b.distanceAu * AU_KM / 299_792.458 / 60.0
            rows += InfoRow("Light time", if (lightMin < 120) "%.1f minutes".format(lightMin) else "%.1f hours".format(lightMin / 60))
        } else {
            rows += InfoRow("Distance", "%.4f AU".format(b.distanceAu))
        }
        rows += InfoRow("Apparent diameter", angularSize(b.angularRadiusDeg * 2))
        // Shown with the usual sign: positive when we see the north face of the rings.
        if (def == SolarBody.SATURN) rows += InfoRow("Ring tilt", "%+.1f°".format(-b.ringTiltDeg))
        rows += positionRows(b.eqj, snap, b.hor)
        val rts = bodyRiseSet(def.body, snap)
        rows += riseSetRows(rts)
        val subtitle = when {
            def == SolarBody.SUN -> "Star"
            def == SolarBody.MOON -> "Earth's moon"
            def == SolarBody.PLUTO -> "Dwarf planet"
            else -> "Planet"
        }
        return ObjectInfo(def.displayName, subtitle, rows, rts)
    }

    private fun angularSize(deg: Double): String = when {
        deg >= 1.0 / 60 * 10 -> "%.1f′".format(deg * 60)
        else -> "%.1f″".format(deg * 3600)
    }

    /**
     * Next rise, transit and set of a selectable object after the snapshot's time, or null for
     * a constellation. Searches take a few milliseconds, so call it off the drawing loop.
     */
    fun riseTransitSet(ref: SkyObjectRef, snap: SkySnapshot): RiseTransitSet? = when (ref) {
        is SkyObjectRef.Star -> {
            val s = data.stars
            val i = ref.index
            fixedRiseSet(s.raRad(i), s.decRad(i), if (s.distance[i] > 0) s.distance[i] * 3.26156 else 1000.0, snap)
        }
        is SkyObjectRef.Planet -> bodyRiseSet(ref.body.body, snap)
        is SkyObjectRef.Dso -> fixedRiseSet(Math.toRadians(ref.obj.raDeg), Math.toRadians(ref.obj.decDeg), 10_000.0, snap)
        is SkyObjectRef.ConstellationRef -> null
    }

    fun bodyRiseSet(body: Body, snap: SkySnapshot): RiseTransitSet {
        val obs = snap.location.observer
        val start = snap.time
        val rise = runCatching { searchRiseSet(body, obs, Direction.Rise, start, 1.2) }.getOrNull()
        val set = runCatching { searchRiseSet(body, obs, Direction.Set, start, 1.2) }.getOrNull()
        val transit = runCatching { searchHourAngle(body, obs, 0.0, start) }.getOrNull()
        val up = snap.toHorizontal(snap.bodies.firstOrNull { it.def.body == body }?.eqj ?: Vec3(0.0, 0.0, 1.0)).z > 0
        return RiseTransitSet(
            rise?.toMillisecondsSince1970(), transit?.time?.toMillisecondsSince1970(), set?.toMillisecondsSince1970(),
            circumpolar = rise == null && set == null && up, neverRises = rise == null && set == null && !up,
        )
    }

    private fun fixedRiseSet(raRad: Double, decRad: Double, distLy: Double, snap: SkySnapshot): RiseTransitSet = synchronized(STAR_LOCK) {
        defineStar(Body.Star1, wrap360(Math.toDegrees(raRad)) / 15.0 % 24.0, Math.toDegrees(decRad).coerceIn(-90.0, 90.0), distLy.coerceAtLeast(1.0))
        val obs = snap.location.observer
        val lat = snap.location.latitude
        val dec = Math.toDegrees(decRad)
        // Refraction lifts objects by about 0.57 degrees at the horizon.
        val margin = 0.57
        val circumpolar = if (lat >= 0) dec > 90 - lat + margin else dec < -90 - lat - margin
        val never = if (lat >= 0) dec < lat - 90 - margin else dec > lat + 90 + margin
        val start: Time = snap.time
        val rise = if (circumpolar || never) null else runCatching { searchRiseSet(Body.Star1, obs, Direction.Rise, start, 1.1) }.getOrNull()
        val set = if (circumpolar || never) null else runCatching { searchRiseSet(Body.Star1, obs, Direction.Set, start, 1.1) }.getOrNull()
        val transit = if (never) null else runCatching { searchHourAngle(Body.Star1, obs, 0.0, start) }.getOrNull()
        RiseTransitSet(rise?.toMillisecondsSince1970(), transit?.time?.toMillisecondsSince1970(), set?.toMillisecondsSince1970(), circumpolar, never)
    }

    companion object {
        private val STAR_LOCK = Any()

        fun moonPhaseName(phaseDeg: Double): String {
            val p = wrap360(phaseDeg)
            return when {
                p < 6 || p >= 354 -> "New Moon"
                p < 84 -> "Waxing crescent"
                p < 96 -> "First quarter"
                p < 174 -> "Waxing gibbous"
                p < 186 -> "Full Moon"
                p < 264 -> "Waning gibbous"
                p < 276 -> "Last quarter"
                else -> "Waning crescent"
            }
        }
    }
}
