package io.github.hariprashadravikumar.skyglass.desktop

import io.github.hariprashadravikumar.skyglass.core.render.BodySurface
import io.github.hariprashadravikumar.skyglass.core.render.PlanetKind
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.acos
import kotlin.math.PI
import kotlin.math.pow

/**
 * Writes the procedural Moon and planet surfaces to PNG files so they can be reviewed by eye.
 * Run with: gradle :desktop:surfacePreview (output goes to /tmp/surfaces).
 */
fun main(args: Array<String>) {
    val out = File(args.getOrElse(0) { "/tmp/surfaces" }).apply { mkdirs() }
    val t0 = System.nanoTime()
    BodySurface.warmUp()
    println("maps built in ${"%.0f".format((System.nanoTime() - t0) / 1e6)} ms")

    val up = -PI / 2
    data class Item(val name: String, val render: (Int) -> IntArray)
    val items = mutableListOf<Item>()

    for (k in listOf(0.1, 0.25, 0.5, 0.75, 0.95, 1.0)) {
        val g = Math.toDegrees(acos(2 * k - 1))
        val es = (1 - k).pow(1.5).toFloat()
        items += Item("moon-%03d".format((k * 100).toInt())) { size ->
            BodySurface.renderMoon(size, BodySurface.sunDirection(0.0, g), 0.0, 0.0, up, es)
        }
    }
    items += Item("moon-librated") { size ->
        BodySurface.renderMoon(size, BodySurface.sunDirection(PI, 60.0), -6.5, 7.0, up + 0.35, 0.05f)
    }
    items += Item("jupiter") { size ->
        BodySurface.renderPlanet(PlanetKind.JUPITER, size, BodySurface.sunDirection(PI, 10.0), up, true, 50.0, 2.0)
    }
    items += Item("saturn") { size ->
        BodySurface.renderPlanet(PlanetKind.SATURN, size, BodySurface.sunDirection(0.0, 5.0), up, true, 0.0, 18.0)
    }
    items += Item("mars") { size ->
        BodySurface.renderPlanet(PlanetKind.MARS, size, BodySurface.sunDirection(PI, 35.0), up, true, 300.0, 15.0)
    }
    items += Item("mars-acidalium") { size ->
        BodySurface.renderPlanet(PlanetKind.MARS, size, BodySurface.sunDirection(PI, 5.0), up, true, 30.0, 20.0)
    }
    items += Item("venus-crescent") { size ->
        BodySurface.renderPlanet(PlanetKind.VENUS, size, BodySurface.sunDirection(0.0, 125.0), up, true)
    }
    items += Item("venus-gibbous") { size ->
        BodySurface.renderPlanet(PlanetKind.VENUS, size, BodySurface.sunDirection(PI, 50.0), up, true)
    }
    items += Item("mercury") { size ->
        BodySurface.renderPlanet(PlanetKind.MERCURY, size, BodySurface.sunDirection(0.0, 75.0), up, true, 20.0, 0.0)
    }
    items += Item("uranus") { size ->
        BodySurface.renderPlanet(PlanetKind.URANUS, size, BodySurface.sunDirection(0.0, 2.0), up + 1.2, false, 0.0, 55.0)
    }
    items += Item("neptune") { size ->
        BodySurface.renderPlanet(PlanetKind.NEPTUNE, size, BodySurface.sunDirection(0.0, 1.0), up, false, 320.0, -25.0)
    }

    val sizes = intArrayOf(256, 120, 48)
    val sheetW = items.size.coerceAtMost(7)
    val rows = (items.size + sheetW - 1) / sheetW
    val cell = 266
    val sheet = BufferedImage(sheetW * cell, rows * (cell + 130 + 10), BufferedImage.TYPE_INT_RGB)
    val sky = Color(6, 9, 20).rgb
    for (y in 0 until sheet.height) for (x in 0 until sheet.width) sheet.setRGB(x, y, sky)

    for ((n, item) in items.withIndex()) {
        val t1 = System.nanoTime()
        val px = item.render(256)
        val ms = (System.nanoTime() - t1) / 1e6
        println("%-16s 256 px in %.2f ms".format(item.name, ms))
        val img = BufferedImage(256, 256, BufferedImage.TYPE_INT_ARGB)
        img.setRGB(0, 0, 256, 256, px, 0, 256)
        ImageIO.write(img, "png", File(out, "${item.name}.png"))

        val ox = (n % sheetW) * cell + 5
        val oy = (n / sheetW) * (cell + 140) + 5
        var cx = ox
        for ((si, s) in sizes.withIndex()) {
            val p = if (s == 256) px else item.render(s)
            val x0 = if (si == 0) ox else cx
            val y0 = if (si == 0) oy else oy + 262 + (120 - s) / 2
            blend(sheet, p, s, x0, y0)
            if (si > 0) cx += s + 10 else cx = ox
        }
    }
    ImageIO.write(sheet, "png", File(out, "contact-sheet.png"))
    println("wrote ${items.size} images to $out")
}

/** Draws non-premultiplied ARGB pixels over an RGB image. */
private fun blend(dst: BufferedImage, src: IntArray, size: Int, x0: Int, y0: Int) {
    for (y in 0 until size) for (x in 0 until size) {
        val c = src[y * size + x]
        val a = (c ushr 24) / 255.0
        if (a <= 0.0) continue
        val bg = dst.getRGB(x0 + x, y0 + y)
        fun ch(sh: Int) = (((c shr sh) and 255) * a + ((bg shr sh) and 255) * (1 - a)).toInt().coerceIn(0, 255)
        dst.setRGB(x0 + x, y0 + y, (ch(16) shl 16) or (ch(8) shl 8) or ch(0))
    }
}
