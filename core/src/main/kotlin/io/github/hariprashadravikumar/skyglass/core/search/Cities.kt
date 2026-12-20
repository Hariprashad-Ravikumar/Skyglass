package io.github.hariprashadravikumar.skyglass.core.search

import io.github.hariprashadravikumar.skyglass.core.astro.GeoLocation
import io.github.hariprashadravikumar.skyglass.core.data.DataSource
import java.text.Normalizer
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A populated place from Natural Earth (skydata/cities.tsv).
 * Latitude and longitude are WGS84 degrees, north and east positive.
 */
class City(
    val name: String,
    val asciiName: String,
    val admin1: String,
    val country: String,
    val countryCode: String,
    val latitude: Double,
    val longitude: Double,
    val population: Int,
    /** IANA time zone, empty when unknown. */
    val timeZone: String = "",
) {
    /** For example "San Jose, California, United States". The region is left out when it repeats the name. */
    val label: String by lazy {
        buildString {
            append(name)
            if (admin1.isNotEmpty() && admin1 != name) append(", ").append(admin1)
            if (country.isNotEmpty()) append(", ").append(country)
        }
    }

    /** The city as an observing site. Natural Earth has no heights, so elevation is sea level. */
    fun toLocation(): GeoLocation = GeoLocation(latitude, longitude, 0.0, label, timeZone.ifEmpty { null })

    override fun toString(): String = label
}

/** Offline city lookup by name and by position. */
class CityIndex(cities: List<City>) {
    val cities: List<City> = cities

    val size: Int get() = cities.size

    // Normalized search text, one entry per city in the same order as [cities].
    private val nameKeys = arrayOfNulls<String>(cities.size)
    private val asciiKeys = arrayOfNulls<String>(cities.size)
    private val adminKeys = arrayOfNulls<String>(cities.size)
    private val countryKeys = arrayOfNulls<String>(cities.size)

    init {
        // Regions and countries repeat a lot, so normalize each distinct string once.
        val cache = HashMap<String, String>()
        fun cached(s: String) = cache.getOrPut(s) { normalize(s) }
        for ((i, c) in cities.withIndex()) {
            val n = normalize(c.name)
            nameKeys[i] = n
            val a = if (c.asciiName.isEmpty()) n else normalize(c.asciiName)
            asciiKeys[i] = if (a == n) null else a
            adminKeys[i] = cached(c.admin1)
            countryKeys[i] = cached(c.country)
        }
    }

    // Latitude bands one degree tall, each listing the indices of the cities inside it.
    private val bands: Array<IntArray> = run {
        val lists = Array(BANDS) { ArrayList<Int>() }
        for ((i, c) in cities.withIndex()) lists[bandOf(c.latitude)].add(i)
        Array(BANDS) { b -> lists[b].toIntArray() }
    }

    /**
     * Finds cities whose name starts with the query, or whose words match it.
     * Accents and case are ignored, and "name, region" or "name, country" also match.
     * Exact names rank first, then name prefixes, then word matches; ties go to the larger city.
     */
    fun search(query: String, limit: Int = 20): List<City> {
        val q = normalize(query)
        if (q.isEmpty() || limit <= 0) return emptyList()
        val qWords = q.split(' ')
        val hits = ArrayList<Pair<Int, Int>>() // city index to tier, higher tier is better
        for (i in cities.indices) {
            val tier = tierOf(i, q, qWords)
            if (tier > 0) hits += i to tier
        }
        // Cities are already sorted by population in the data file, but sort explicitly so the
        // index works for any input order.
        hits.sortWith(compareByDescending<Pair<Int, Int>> { it.second }.thenByDescending { cities[it.first].population })
        return hits.asSequence().take(limit).map { cities[it.first] }.toList()
    }

    private fun tierOf(i: Int, q: String, qWords: List<String>): Int {
        val name = nameKeys[i]!!
        val ascii = asciiKeys[i]
        val admin = adminKeys[i]!!
        val country = countryKeys[i]!!
        if (name == q || ascii == q) return EXACT
        if (admin.isNotEmpty() && (q == "$name $admin" || (ascii != null && q == "$ascii $admin"))) return EXACT
        if (country.isNotEmpty() && (q == "$name $country" || (ascii != null && q == "$ascii $country"))) return EXACT
        if (name.startsWith(q) || (ascii != null && ascii.startsWith(q))) return PREFIX
        if (admin.isNotEmpty() && ("$name $admin".startsWith(q) || (ascii != null && "$ascii $admin".startsWith(q)))) return PREFIX
        if (country.isNotEmpty() && ("$name $country".startsWith(q) || (ascii != null && "$ascii $country".startsWith(q)))) return PREFIX
        if (wordsMatch(qWords, name, ascii, admin, country, cities[i].countryCode)) return WORD
        return 0
    }

    /**
     * True when the first query word starts a word of the name, and every other query word
     * starts a word of the name, region, country or country code.
     */
    private fun wordsMatch(qWords: List<String>, name: String, ascii: String?, admin: String, country: String, code: String): Boolean {
        val first = qWords[0]
        if (!startsAWord(name, first) && (ascii == null || !startsAWord(ascii, first))) return false
        for (k in 1 until qWords.size) {
            val w = qWords[k]
            val found = startsAWord(name, w) || (ascii != null && startsAWord(ascii, w)) ||
                startsAWord(admin, w) || startsAWord(country, w) || (code.length == 2 && code.equals(w, ignoreCase = true))
            if (!found) return false
        }
        return true
    }

    /** True when [word] is a prefix of [text] or of any word after a space inside it. */
    private fun startsAWord(text: String, word: String): Boolean {
        if (word.isEmpty() || text.length < word.length) return false
        if (text.startsWith(word)) return true
        var i = text.indexOf(' ')
        while (i >= 0) {
            if (text.regionMatches(i + 1, word, 0, word.length)) return true
            i = text.indexOf(' ', i + 1)
        }
        return false
    }

    /** The city nearest to a position by great-circle distance, or null when the index is empty. */
    fun nearest(lat: Double, lon: Double): City? {
        if (cities.isEmpty() || lat.isNaN() || lon.isNaN()) return null
        val latR = Math.toRadians(lat.coerceIn(-90.0, 90.0))
        val lonR = Math.toRadians(lon)
        val cosLat = cos(latR)
        val home = bandOf(lat)
        var best = -1
        var bestAngle = Double.MAX_VALUE
        // Walk outwards one band at a time. A band k steps away is at least (k - 1) degrees of
        // latitude away, and no point there can be closer than that, so stop once that bound
        // exceeds the best distance found so far.
        for (step in 0 until BANDS) {
            val bound = Math.toRadians((step - 1).coerceAtLeast(0).toDouble())
            if (bound > bestAngle) break
            for (b in intArrayOf(home - step, home + step)) {
                if (b < 0 || b >= BANDS || (step == 0 && b != home)) continue
                for (i in bands[b]) {
                    val c = cities[i]
                    val a = centralAngle(latR, lonR, cosLat, Math.toRadians(c.latitude), Math.toRadians(c.longitude))
                    if (a < bestAngle) { bestAngle = a; best = i }
                }
                if (step == 0) break
            }
        }
        return if (best >= 0) cities[best] else null
    }

    companion object {
        const val FILE = "cities.tsv"
        private const val BANDS = 180
        private const val EXACT = 3
        private const val PREFIX = 2
        private const val WORD = 1

        /** Mean Earth radius in kilometres, for [distanceKm]. */
        const val EARTH_RADIUS_KM = 6371.0088

        /** Reads skydata/cities.tsv (see tools/build_cities.py for the format). */
        fun load(source: DataSource): CityIndex {
            val list = ArrayList<City>(8000)
            source.open(FILE).bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    if (line.isBlank()) continue
                    val f = line.split('\t')
                    if (f.size < 8) continue
                    val lat = f[5].toDoubleOrNull() ?: continue
                    val lon = f[6].toDoubleOrNull() ?: continue
                    list += City(
                        name = f[0],
                        asciiName = f[1].ifEmpty { f[0] },
                        admin1 = f[2],
                        country = f[3],
                        countryCode = f[4],
                        latitude = lat,
                        longitude = lon,
                        population = f[7].toIntOrNull() ?: 0,
                        timeZone = f.getOrElse(8) { "" },
                    )
                }
            }
            return CityIndex(list)
        }

        /** Great-circle distance between two positions in kilometres. */
        fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val l1 = Math.toRadians(lat1)
            return EARTH_RADIUS_KM * centralAngle(l1, Math.toRadians(lon1), cos(l1), Math.toRadians(lat2), Math.toRadians(lon2))
        }

        private fun bandOf(lat: Double): Int = floor(lat + 90.0).toInt().coerceIn(0, BANDS - 1)

        /** Haversine central angle in radians; cosLat1 is passed in so callers can reuse it. */
        private fun centralAngle(lat1: Double, lon1: Double, cosLat1: Double, lat2: Double, lon2: Double): Double {
            val sDLat = sin((lat2 - lat1) / 2)
            val sDLon = sin((lon2 - lon1) / 2)
            val h = sDLat * sDLat + cosLat1 * cos(lat2) * sDLon * sDLon
            return 2 * asin(sqrt(min(1.0, h)))
        }

        private val COMBINING = Regex("\\p{Mn}+")

        // Letters that Unicode decomposition does not reduce to plain Latin.
        private val SPECIAL = mapOf(
            'ð' to "d", 'đ' to "d", 'þ' to "th", 'ø' to "o", 'æ' to "ae", 'œ' to "oe",
            'ß' to "ss", 'ł' to "l", 'ı' to "i", 'ħ' to "h", 'ŀ' to "l",
        )

        /**
         * Lowercases, drops accents, turns punctuation into spaces and collapses runs of spaces,
         * so "São Paulo" and "sao-paulo" both become "sao paulo".
         */
        fun normalize(s: String): String {
            if (s.isEmpty()) return s
            val stripped = COMBINING.replace(Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD), "")
            val sb = StringBuilder(stripped.length)
            var space = true
            for (ch in stripped) {
                val special = SPECIAL[ch]
                when {
                    special != null -> { sb.append(special); space = false }
                    ch.isLetterOrDigit() -> { sb.append(ch); space = false }
                    ch == '\'' || ch == '’' -> {} // "Be'er Sheva" matches "beer sheva"
                    !space -> { sb.append(' '); space = true }
                }
            }
            if (sb.isNotEmpty() && sb[sb.length - 1] == ' ') sb.setLength(sb.length - 1)
            return sb.toString()
        }
    }
}
