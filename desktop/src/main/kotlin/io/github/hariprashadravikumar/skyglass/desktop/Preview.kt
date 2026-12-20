package io.github.hariprashadravikumar.skyglass.desktop

import io.github.hariprashadravikumar.skyglass.core.astro.GeoLocation
import io.github.hariprashadravikumar.skyglass.core.astro.SkySnapshot
import io.github.hariprashadravikumar.skyglass.core.data.FolderDataSource
import io.github.hariprashadravikumar.skyglass.core.data.SkyData
import io.github.hariprashadravikumar.skyglass.core.render.SkyRenderer
import io.github.hariprashadravikumar.skyglass.core.render.SkySettings
import io.github.hariprashadravikumar.skyglass.core.view.Camera
import java.io.File
import java.time.Instant
import javax.imageio.ImageIO

/**
 * Renders a few fixed scenes to PNG files with the same engine the phone uses.
 * Run with: gradle :desktop:run --args="preview-out"
 */
fun main(args: Array<String>) {
    val out = File(args.getOrElse(0) { "preview-out" }).apply { mkdirs() }
    val t0 = System.nanoTime()
    val data = SkyData.load(FolderDataSource(File("skydata")))
    println("data loaded in ${(System.nanoTime() - t0) / 1e6} ms: ${data.stars.size} stars")
    val renderer = SkyRenderer(data)
    val sanJose = GeoLocation(37.3382, -121.8863, 25.0, "San Jose")

    data class Scene(val name: String, val time: String, val az: Double, val alt: Double, val fov: Double,
                     val loc: GeoLocation = sanJose, val setup: SkySettings.() -> Unit = {})

    val scenes = listOf(
        Scene("orion-winter-night", "2026-12-20T07:00:00Z", 160.0, 35.0, 80.0),
        Scene("summer-milky-way", "2026-07-15T06:30:00Z", 170.0, 30.0, 100.0) { bortle = 2 },
        Scene("sunset-west", "2026-12-21T01:05:00Z", 240.0, 12.0, 90.0),
        Scene("daytime", "2026-12-20T20:00:00Z", 180.0, 30.0, 90.0),
        Scene("pleiades-zoom", "2026-12-20T06:00:00Z", 0.0, 0.0, 8.0),
        Scene("grids-zenith", "2026-12-20T07:00:00Z", 180.0, 89.0, 150.0) { altAzGrid = true; ecliptic = true; constellationBoundaries = true },
        Scene("moon-zoom", "2026-12-27T07:00:00Z", 0.0, 0.0, 3.0),
        Scene("jupiter-zoom", "2026-12-20T12:00:00Z", 0.0, 0.0, 0.06),
        Scene("saturn-zoom", "2026-12-20T03:00:00Z", 0.0, 0.0, 0.08),
    )
    for (s in scenes) {
        val p = Java2DPainter(1080 / 2, 2340 / 2, 1.0f)
        val snap = SkySnapshot(Instant.parse(s.time).toEpochMilli(), s.loc)
        val cam = Camera(fovDeg = s.fov)
        when (s.name) {
            "pleiades-zoom" -> {
                val m45 = data.dsos.first { it.messier == "M45" }
                val h = snap.toHorizontal(m45.vector)
                cam.lookAt(io.github.hariprashadravikumar.skyglass.core.astro.horizontalAzimuth(h), Math.toDegrees(Math.asin(h.z)))
            }
            "jupiter-zoom", "saturn-zoom" -> {
                val body = if (s.name.startsWith("jupiter")) io.github.hariprashadravikumar.skyglass.core.astro.SolarBody.JUPITER else io.github.hariprashadravikumar.skyglass.core.astro.SolarBody.SATURN
                val h = snap.bodies.first { it.def == body }.hor
                cam.lookAt(io.github.hariprashadravikumar.skyglass.core.astro.horizontalAzimuth(h), Math.toDegrees(Math.asin(h.z)))
            }
            "moon-zoom" -> {
                val h = snap.moon.hor
                cam.lookAt(io.github.hariprashadravikumar.skyglass.core.astro.horizontalAzimuth(h), Math.toDegrees(Math.asin(h.z)))
            }
            else -> cam.lookAt(s.az, s.alt)
        }
        val settings = SkySettings().apply(s.setup)
        val t1 = System.nanoTime()
        renderer.render(p, snap, cam, settings, null)
        val ms = (System.nanoTime() - t1) / 1e6
        ImageIO.write(p.image, "png", File(out, "${s.name}.png"))
        println("${s.name}: ${"%.1f".format(ms)} ms, sun alt ${"%.1f".format(snap.sunAltitude)}, lm ${"%.2f".format(renderer.lastFrame.limitingMagnitude)}")
    }
}
