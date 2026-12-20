package io.github.hariprashadravikumar.skyglass.core.search

import io.github.hariprashadravikumar.skyglass.core.astro.SolarBody
import io.github.hariprashadravikumar.skyglass.core.data.SkyData
import io.github.hariprashadravikumar.skyglass.core.data.StarCatalog
import io.github.hariprashadravikumar.skyglass.core.render.SkyObjectRef
import java.text.Normalizer

class SearchResult(val title: String, val subtitle: String, val ref: SkyObjectRef, internal val rank: Double)

/** Name lookup across planets, stars, constellations and deep sky objects. */
class SearchIndex(private val data: SkyData) {
    private class Entry(val key: String, val title: String, val subtitle: String, val ref: SkyObjectRef, val weight: Double)

    private val entries = ArrayList<Entry>()

    init {
        for (b in SolarBody.entries) {
            entries += Entry(norm(b.displayName), b.displayName, if (b.isPlanet) "Planet" else if (b == SolarBody.SUN) "Star" else "Moon",
                SkyObjectRef.Planet(b), 10.0)
        }
        for (c in data.constellations.constellations) {
            val ref = SkyObjectRef.ConstellationRef(c)
            entries += Entry(norm(c.name), c.name, "Constellation", ref, 6.0)
            entries += Entry(norm(c.abbr), c.name, "Constellation", ref, 5.0)
        }
        val stars = data.stars
        for (i in 0 until stars.size) {
            val mag = stars.mag[i]
            val weight = 4.0 - mag / 3.0
            val sub = "Star · mag %.1f".format(mag)
            val ref = SkyObjectRef.Star(i)
            stars.properName[i]?.let { entries += Entry(norm(it), it, sub + (stars.designation(i)?.let { d -> " · $d" } ?: ""), ref, weight + 2) }
            stars.designation(i)?.let { d ->
                val title = stars.properName[i]?.let { "$d ($it)" } ?: d
                entries += Entry(norm(d), title, sub, ref, weight)
                // Also allow "alpha ori" and "alp ori".
                val con = stars.constellation[i]
                val bayer = stars.bayer[i]
                if (con != null && bayer != null) {
                    val letters = bayer.replace("-", "").takeWhile { it.isLetter() }
                    val digits = bayer.replace("-", "").drop(letters.length)
                    val greek = StarCatalog.GREEK_NAMES.entries.firstOrNull { it.key.startsWith(letters.lowercase().take(3)) }?.key
                    if (greek != null) entries += Entry(norm("$greek$digits $con"), title, sub, ref, weight)
                    entries += Entry(norm("$letters$digits $con"), title, sub, ref, weight - 0.1)
                    val full = data.constellations.byAbbreviation(con)
                    if (full != null && greek != null) entries += Entry(norm("$greek ${full.genitive}"), title, sub, ref, weight)
                }
            }
            if (stars.hip[i] > 0 && mag < 7.5) entries += Entry("hip${stars.hip[i]}", "HIP ${stars.hip[i]}", sub, ref, weight - 3)
            if (stars.hd[i] > 0 && mag < 7.5) entries += Entry("hd${stars.hd[i]}", "HD ${stars.hd[i]}", sub, ref, weight - 3)
        }
        for (o in data.dsos) {
            val ref = SkyObjectRef.Dso(o)
            val sub = o.type.label + (if (o.mag < 90) " · mag %.1f".format(o.mag) else "")
            val w = (if (o.messier != null) 5.0 else 2.0) - o.mag / 5.0
            o.messier?.let { entries += Entry(norm(it), o.displayName, sub, ref, w + 1); entries += Entry(norm("messier " + it.drop(1)), o.displayName, sub, ref, w) }
            entries += Entry(norm(o.id), if (o.messier != null) "${o.id} (${o.messier})" else o.displayName, sub, ref, w)
            o.commonName?.let { entries += Entry(norm(it), o.displayName, sub, ref, w + 1) }
        }
    }

    fun search(query: String, limit: Int = 30): List<SearchResult> {
        val q = norm(query)
        if (q.isEmpty()) return emptyList()
        val best = HashMap<SkyObjectRef, SearchResult>()
        for (e in entries) {
            val score = when {
                e.key == q -> 100.0
                e.key.startsWith(q) -> 60.0 - (e.key.length - q.length) * 0.3
                q.length >= 3 && e.key.contains(q) -> 30.0
                else -> continue
            } + e.weight
            val prev = best[e.ref]
            if (prev == null || prev.rank < score) best[e.ref] = SearchResult(e.title, e.subtitle, e.ref, score)
        }
        return best.values.sortedByDescending { it.rank }.take(limit)
    }

    companion object {
        private val GREEK_TO_LATIN = mapOf(
            'α' to "alpha", 'β' to "beta", 'γ' to "gamma", 'δ' to "delta", 'ε' to "epsilon", 'ζ' to "zeta",
            'η' to "eta", 'θ' to "theta", 'ι' to "iota", 'κ' to "kappa", 'λ' to "lambda", 'μ' to "mu",
            'ν' to "nu", 'ξ' to "xi", 'ο' to "omicron", 'π' to "pi", 'ρ' to "rho", 'σ' to "sigma",
            'τ' to "tau", 'υ' to "upsilon", 'φ' to "phi", 'χ' to "chi", 'ψ' to "psi", 'ω' to "omega",
        )
        private val SUPERSCRIPTS = "⁰¹²³⁴⁵⁶⁷⁸⁹"

        /** Lowercase, no accents or spaces, Greek letters spelled out. */
        fun norm(s: String): String {
            val sb = StringBuilder()
            for (ch in s.lowercase()) {
                val g = GREEK_TO_LATIN[ch]
                when {
                    g != null -> sb.append(g)
                    SUPERSCRIPTS.indexOf(ch) >= 0 -> sb.append(SUPERSCRIPTS.indexOf(ch))
                    else -> sb.append(ch)
                }
            }
            val noAccents = Normalizer.normalize(sb, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
            return noAccents.filter { it.isLetterOrDigit() }
        }
    }
}
