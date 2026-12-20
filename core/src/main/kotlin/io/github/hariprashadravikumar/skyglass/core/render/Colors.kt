package io.github.hariprashadravikumar.skyglass.core.render

import kotlin.math.roundToInt

object Colors {
    fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        (a.coerceIn(0, 255) shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    fun rgb(r: Int, g: Int, b: Int) = argb(255, r, g, b)
    fun alpha(c: Int) = (c ushr 24) and 0xff
    fun red(c: Int) = (c shr 16) and 0xff
    fun green(c: Int) = (c shr 8) and 0xff
    fun blue(c: Int) = c and 0xff

    fun withAlpha(c: Int, a: Float): Int = (c and 0x00ffffff) or ((a.coerceIn(0f, 1f) * 255).roundToInt() shl 24)

    fun mix(a: Int, b: Int, t: Float): Int {
        val u = t.coerceIn(0f, 1f)
        fun ch(x: Int, y: Int) = (x + (y - x) * u).roundToInt()
        return argb(ch(alpha(a), alpha(b)), ch(red(a), red(b)), ch(green(a), green(b)), ch(blue(a), blue(b)))
    }

    /** Approximate star colour for a B-V index, kept fairly pale the way the eye sees it. */
    fun starColor(bv: Float): Int {
        val t = STAR_BV
        val v = bv.coerceIn(t.first().first, t.last().first)
        for (i in 0 until t.size - 1) {
            val (b0, c0) = t[i]
            val (b1, c1) = t[i + 1]
            if (v <= b1) return mix(c0, c1, (v - b0) / (b1 - b0))
        }
        return t.last().second
    }

    private val STAR_BV = listOf(
        -0.40f to rgb(160, 185, 255),
        -0.20f to rgb(178, 200, 255),
        0.00f to rgb(212, 224, 255),
        0.30f to rgb(245, 246, 255),
        0.60f to rgb(255, 246, 232),
        0.90f to rgb(255, 232, 205),
        1.20f to rgb(255, 214, 170),
        1.60f to rgb(255, 196, 140),
        2.00f to rgb(255, 170, 110),
    )

    val CONSTELLATION_LINE = argb(150, 90, 140, 210)
    val CONSTELLATION_NAME = argb(200, 120, 165, 230)
    val BOUNDARY = argb(90, 170, 120, 80)
    val ALTAZ_GRID = argb(70, 90, 190, 120)
    val EQ_GRID = argb(70, 90, 140, 230)
    val ECLIPTIC = argb(130, 230, 180, 80)
    val EQUATOR = argb(110, 120, 160, 255)
    val MERIDIAN = argb(110, 160, 220, 160)
    val CARDINAL = rgb(255, 128, 96)
    val STAR_LABEL = argb(220, 210, 215, 230)
    val PLANET_LABEL = rgb(255, 214, 140)
    val DSO = argb(200, 120, 200, 255)
    val DSO_LABEL = argb(200, 140, 200, 240)
    val SELECTION = rgb(255, 196, 64)
}
