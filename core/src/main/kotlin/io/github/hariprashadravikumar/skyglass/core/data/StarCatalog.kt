package io.github.hariprashadravikumar.skyglass.core.data

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import kotlin.math.sin

/**
 * Stars brighter than magnitude 8, sorted by magnitude so render loops can stop early.
 * Positions are J2000 unit vectors in the equatorial frame, recomputed for proper motion
 * whenever the epoch moves by more than a year.
 */
class StarCatalog(
    val size: Int,
    private val ra: DoubleArray,      // radians, J2000 epoch 2000.0
    private val dec: DoubleArray,     // radians
    private val pmRa: FloatArray,     // mas/yr, includes cos(dec)
    private val pmDec: FloatArray,    // mas/yr
    /** Visual magnitude. */
    val mag: FloatArray,
    /** B-V colour index. */
    val colorIndex: FloatArray,
    val hip: IntArray,
    val hd: IntArray,
    val hr: IntArray,
    /** Distance in parsecs, 0 when unknown. */
    val distance: FloatArray,
) {
    /** Unit vectors for [epochYear]: x, y, z interleaved. Replaced, never mutated, when the epoch changes. */
    @Volatile var xyz = FloatArray(size * 3)
        private set
    var epochYear = Double.NaN
        private set

    var properName: Array<String?> = arrayOfNulls(size)
    var bayer: Array<String?> = arrayOfNulls(size)
    var flamsteed: Array<String?> = arrayOfNulls(size)
    var constellation: Array<String?> = arrayOfNulls(size)
    var spectral: Array<String?> = arrayOfNulls(size)
    var variable: Array<String?> = arrayOfNulls(size)

    init {
        updateEpoch(2000.0)
    }

    /** Applies linear proper motion from J2000 to [year]. Cheap: about 2 ms for 41k stars. */
    fun updateEpoch(year: Double) {
        if (year == epochYear) return
        val out = FloatArray(size * 3)
        val dt = year - 2000.0
        val masToRad = Math.PI / 180.0 / 3_600_000.0
        for (i in 0 until size) {
            val d = dec[i] + pmDec[i] * dt * masToRad
            val c = cos(dec[i])
            val r = ra[i] + (if (c > 1e-6) pmRa[i] * dt * masToRad / c else 0.0)
            val cd = cos(d)
            out[i * 3] = (cd * cos(r)).toFloat()
            out[i * 3 + 1] = (cd * sin(r)).toFloat()
            out[i * 3 + 2] = sin(d).toFloat()
        }
        xyz = out
        epochYear = year
    }

    fun raRad(i: Int) = ra[i]
    fun decRad(i: Int) = dec[i]

    /** Best display name: proper name, then Bayer, then Flamsteed, then a catalogue number. */
    fun displayName(i: Int): String {
        properName[i]?.let { return it }
        designation(i)?.let { return it }
        return catalogName(i)
    }

    /** Bayer or Flamsteed designation such as "α Ori" or "61 Cyg". */
    fun designation(i: Int): String? {
        val con = constellation[i] ?: return null
        bayer[i]?.let { b -> return greekDesignation(b) + " " + con }
        flamsteed[i]?.let { f -> return "$f $con" }
        return null
    }

    /**
     * The label drawn beside a star at a field of view of [fovDeg]: the proper name always,
     * the Bayer or Flamsteed designation once zoomed in below [DESIGNATION_FOV], and the
     * Hipparcos number below [HIP_FOV] for stars with neither. Null when nothing fits.
     */
    fun labelFor(i: Int, fovDeg: Double): String? {
        properName[i]?.let { return it }
        if (fovDeg >= DESIGNATION_FOV) return null
        val d = designationCache[i] ?: (designation(i) ?: "").also { designationCache[i] = it }
        if (d.isNotEmpty()) return d
        return if (fovDeg < HIP_FOV && hip[i] > 0) "HIP ${hip[i]}" else null
    }

    // Designations are built from two strings; keep them so labelling doesn't allocate each frame.
    private val designationCache = arrayOfNulls<String>(size)

    fun catalogName(i: Int): String = when {
        hip[i] > 0 -> "HIP ${hip[i]}"
        hd[i] > 0 -> "HD ${hd[i]}"
        hr[i] > 0 -> "HR ${hr[i]}"
        else -> "Star ${i + 1}"
    }

    companion object {
        /** Fields of view (degrees) below which designations, then HIP numbers, label stars. */
        const val DESIGNATION_FOV = 30.0
        const val HIP_FOV = 3.0

        private val GREEK = mapOf(
            "Alp" to "α", "Bet" to "β", "Gam" to "γ", "Del" to "δ", "Eps" to "ε", "Zet" to "ζ",
            "Eta" to "η", "The" to "θ", "Iot" to "ι", "Kap" to "κ", "Lam" to "λ", "Mu" to "μ",
            "Nu" to "ν", "Xi" to "ξ", "Omi" to "ο", "Pi" to "π", "Rho" to "ρ", "Sig" to "σ",
            "Tau" to "τ", "Ups" to "υ", "Phi" to "φ", "Chi" to "χ", "Psi" to "ψ", "Ome" to "ω",
        )
        val GREEK_NAMES = mapOf(
            "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "epsilon" to "ε", "zeta" to "ζ",
            "eta" to "η", "theta" to "θ", "iota" to "ι", "kappa" to "κ", "lambda" to "λ", "mu" to "μ",
            "nu" to "ν", "xi" to "ξ", "omicron" to "ο", "pi" to "π", "rho" to "ρ", "sigma" to "σ",
            "tau" to "τ", "upsilon" to "υ", "phi" to "φ", "chi" to "χ", "psi" to "ψ", "omega" to "ω",
        )

        /** HYG writes Bayer letters like "Alp", "Bet-2" or "Gam1". */
        fun greekDesignation(b: String): String {
            val clean = b.replace("-", "")
            val letters = clean.takeWhile { it.isLetter() }
            val rest = clean.drop(letters.length)
            val g = GREEK[letters] ?: return b
            return g + rest.map { superscript(it) }.joinToString("")
        }

        private fun superscript(c: Char): Char = when (c) {
            '0' -> '⁰'; '1' -> '¹'; '2' -> '²'; '3' -> '³'; '4' -> '⁴'
            '5' -> '⁵'; '6' -> '⁶'; '7' -> '⁷'; '8' -> '⁸'; '9' -> '⁹'
            else -> c
        }

        fun load(source: DataSource): StarCatalog {
            val bytes = source.open("stars.bin").use { it.readBytes() }
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(4).also { buf.get(it) }
            require(String(magic) == "SGST") { "Bad star file" }
            buf.int // version
            val n = buf.int
            val ra = DoubleArray(n); val dec = DoubleArray(n)
            val pmRa = FloatArray(n); val pmDec = FloatArray(n)
            val mag = FloatArray(n); val ci = FloatArray(n)
            val hip = IntArray(n); val hd = IntArray(n); val hr = IntArray(n)
            val dist = FloatArray(n)
            for (i in 0 until n) {
                ra[i] = buf.float.toDouble(); dec[i] = buf.float.toDouble()
                pmRa[i] = buf.float; pmDec[i] = buf.float
                mag[i] = buf.short / 100f; ci[i] = buf.short / 1000f
                hip[i] = buf.int; hd[i] = buf.int; hr[i] = buf.int
                dist[i] = buf.float
            }
            val cat = StarCatalog(n, ra, dec, pmRa, pmDec, mag, ci, hip, hd, hr, dist)
            source.open("stars_names.tsv").bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.isBlank()) continue
                    val p = line.split('\t')
                    val i = p[0].toInt()
                    fun field(k: Int) = p.getOrNull(k)?.takeIf { it.isNotBlank() }
                    cat.properName[i] = field(1)
                    cat.bayer[i] = field(2)
                    cat.flamsteed[i] = field(3)
                    cat.constellation[i] = field(4)
                    cat.spectral[i] = field(5)
                    cat.variable[i] = field(6)
                }
            }
            return cat
        }
    }
}
