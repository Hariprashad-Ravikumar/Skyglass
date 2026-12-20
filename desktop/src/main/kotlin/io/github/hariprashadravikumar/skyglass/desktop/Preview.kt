package io.github.hariprashadravikumar.skyglass.desktop

import io.github.hariprashadravikumar.skyglass.core.astro.GeoLocation
import io.github.hariprashadravikumar.skyglass.core.astro.SkySnapshot
import io.github.hariprashadravikumar.skyglass.core.data.FolderDataSource
import io.github.hariprashadravikumar.skyglass.core.data.SkyData
import io.github.hariprashadravikumar.skyglass.core.render.Landscape
import io.github.hariprashadravikumar.skyglass.core.render.SkyRenderer
import io.github.hariprashadravikumar.skyglass.core.render.SkySettings
import io.github.hariprashadravikumar.skyglass.core.view.Camera
import java.io.File
import java.time.Instant
import javax.imageio.ImageIO

/** Accepts every call and draws nothing, so a timing run measures the engine alone. */
private class NullPainter(override val width: Int, override val height: Int, override val density: Float) :
    io.github.hariprashadravikumar.skyglass.core.render.Painter {
    override fun clear(color: Int) {}
    override fun triangles(xy: FloatArray, colors: IntArray, vertexCount: Int) {}
    override fun lines(xy: FloatArray, floatCount: Int, color: Int, width: Float) {}
    override fun points(xy: FloatArray, pointCount: Int, diameter: Float, color: Int) {}
    override fun glow(x: Float, y: Float, radius: Float, color: Int) {}
    override fun circle(x: Float, y: Float, radius: Float, color: Int, fill: Boolean, strokeWidth: Float) {}
    override fun ellipse(x: Float, y: Float, rx: Float, ry: Float, rotationDeg: Float, color: Int, fill: Boolean, strokeWidth: Float) {}
    override fun polygon(xy: FloatArray, pointCount: Int, color: Int) {}
    override fun text(text: String, x: Float, y: Float, size: Float, color: Int, align: Int, bold: Boolean) {}
    override fun textWidth(text: String, size: Float, bold: Boolean): Float = text.length * size * 0.55f
    override fun image(pixels: IntArray, size: Int, x: Float, y: Float, drawSize: Float, rotationDeg: Float, slot: Int, version: Int) {}
}

/** Turns off every overlay so only the sky itself is drawn. */
private fun SkySettings.clean() {
    constellationLines = false; constellationNames = false; starNames = false
    deepSky = false; deepSkyLabels = false; planetLabels = false; cardinalPoints = false
}

private data class LandScene(val name: String, val time: String, val az: Double, val alt: Double, val fov: Double, val kind: Landscape)

/**
 * Every landscape at night (with the Moon up), at sunset, in daylight and zoomed to 10 degrees on
 * the horizon. San Jose, December 2026: sunset about 00:55 UTC toward azimuth 240.
 */
private fun landscapeScenes(): List<LandScene> = Landscape.entries.flatMap { k ->
    val n = "land-" + k.name.lowercase().substringBefore('_')
    listOf(
        LandScene("$n-night", "2026-12-24T05:30:00Z", 150.0, 14.0, 90.0, k),
        LandScene("$n-dark", "2026-12-20T11:00:00Z", 200.0, 14.0, 90.0, k),
        LandScene("$n-sunset", "2026-12-21T00:45:00Z", 238.0, 8.0, 90.0, k),
        LandScene("$n-day", "2026-12-20T20:00:00Z", 180.0, 10.0, 90.0, k),
        LandScene("$n-zoom", "2026-12-21T00:40:00Z", 236.0, 1.5, 10.0, k),
        LandScene("$n-zoomnight", "2026-12-20T07:00:00Z", 204.0, 1.5, 10.0, k),
        // Looking at a low Moon (the azimuth is taken from the Moon itself).
        LandScene("$n-moon", "2026-12-20T11:00:00Z", 0.0, 0.0, 70.0, k),
    )
}

/**
 * Renders a few fixed scenes to PNG files with the same engine the phone uses.
 * Run with: gradle :desktop:run --args="preview-out" (add a scene-name prefix to render only those)
 */
fun main(args: Array<String>) {
    val out = File(args.getOrElse(0) { "preview-out" }).apply { mkdirs() }
    val t0 = System.nanoTime()
    val data = SkyData.load(FolderDataSource(File("skydata")))
    println("data loaded in ${(System.nanoTime() - t0) / 1e6} ms: ${data.stars.size} stars")
    io.github.hariprashadravikumar.skyglass.core.render.BodySurface.warmUp()
    val renderer = SkyRenderer(data)
    val sanJose = GeoLocation(37.3382, -121.8863, 25.0, "San Jose")
    val spain = GeoLocation(41.2, -2.0, 1000.0, "Central line, Spain")

    data class Scene(val name: String, val time: String, val az: Double, val alt: Double, val fov: Double,
                     val loc: GeoLocation = sanJose, val target: String? = null, val setup: SkySettings.() -> Unit = {})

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
        // Clean views with every overlay off, for judging stars and the Milky Way on their own.
        Scene("clean-orion-dark", "2026-12-10T08:00:00Z", 180.0, 40.0, 70.0) { bortle = 2; clean() },
        Scene("clean-summer-mw", "2026-07-15T06:30:00Z", 170.0, 30.0, 100.0) { bortle = 1; clean() },
        Scene("clean-cygnus-zenith", "2026-08-12T06:30:00Z", 100.0, 70.0, 100.0) { bortle = 1; clean() },
        Scene("clean-sagittarius-50", "2026-07-15T06:30:00Z", 175.0, 22.0, 50.0) { bortle = 1; clean() },
        Scene("clean-anticentre", "2026-12-10T08:00:00Z", 60.0, 60.0, 100.0) { bortle = 1; clean() },
        Scene("clean-suburb", "2026-12-10T08:00:00Z", 180.0, 40.0, 70.0) { bortle = 6; clean() },
        Scene("jupiter-wide", "2026-12-20T12:00:00Z", 0.0, 0.0, 60.0) { bortle = 3; clean() },
        Scene("clean-twinkle-low", "2026-12-10T08:00:00Z", 120.0, 12.0, 70.0) { bortle = 2; clean(); twinkle = true },
        // Total lunar eclipse of 3 March 2026: greatest eclipse 11:33:40 UTC, totality from about
        // 11:04 to 12:03. The partial scene is 40 minutes before totality.
        Scene("lunar-total-zoom", "2026-03-03T11:33:40Z", 0.0, 0.0, 1.5) { clean() },
        Scene("lunar-total-wide", "2026-03-03T11:33:40Z", 0.0, 0.0, 60.0) { bortle = 3; clean(); planetLabels = true },
        Scene("lunar-partial-zoom", "2026-03-03T10:24:00Z", 0.0, 0.0, 1.5) { clean() },
        Scene("lunar-penumbral-zoom", "2026-03-03T09:55:00Z", 0.0, 0.0, 1.5) { clean() },
        // Total solar eclipse of 12 August 2026 from the central line near Medinaceli, Spain
        // (local maximum 18:30:36 UTC, 1 min 45 s of totality, Sun 6.6 degrees up).
        Scene("solar-total-zoom", "2026-08-12T18:30:36Z", 0.0, 0.0, 3.0, spain) { clean() },
        Scene("solar-total-wide", "2026-08-12T18:30:36Z", 0.0, 0.0, 90.0, spain) { clean(); planetLabels = true; cardinalPoints = true },
        Scene("solar-partial-zoom", "2026-08-12T18:05:00Z", 0.0, 0.0, 3.0, spain) { clean() },
        Scene("solar-partial-wide", "2026-08-12T18:29:00Z", 0.0, 0.0, 90.0, spain) { clean() },
        Scene("solar-diamond-zoom", "2026-08-12T18:29:38Z", 0.0, 0.0, 3.0, spain) { clean() },
        // Deep sky objects, each well up on a moonless night from a dark site near San Jose.
        // [target] names the Messier objects to centre on ("M8+M20" centres between two).
        Scene("dso-m31", "2026-12-10T04:00:00Z", 0.0, 0.0, 5.0, target = "M31") { bortle = 2 },
        Scene("dso-m42", "2026-12-10T08:00:00Z", 0.0, 0.0, 2.0, target = "M42") { bortle = 2 },
        Scene("dso-m13", "2026-07-15T05:30:00Z", 0.0, 0.0, 0.6, target = "M13") { bortle = 2 },
        Scene("dso-m8-m20", "2026-07-15T06:30:00Z", 0.0, 0.0, 4.0, target = "M8+M20") { bortle = 2 },
        Scene("dso-m45", "2026-12-10T06:00:00Z", 0.0, 0.0, 3.0, target = "M45") { bortle = 2 },
        Scene("dso-m104", "2026-04-17T06:30:00Z", 0.0, 0.0, 0.3, target = "M104") { bortle = 2 },
        Scene("dso-m35", "2026-12-10T08:00:00Z", 0.0, 0.0, 1.5, target = "M35") { bortle = 2 },
        Scene("dso-m81-m82", "2026-04-17T05:00:00Z", 0.0, 0.0, 1.5, target = "M81+M82") { bortle = 2 },
        Scene("dso-m51", "2026-04-17T07:00:00Z", 0.0, 0.0, 0.4, target = "M51") { bortle = 2 },
        Scene("dso-m57", "2026-07-15T07:00:00Z", 0.0, 0.0, 0.12, target = "M57") { bortle = 2 },
        Scene("dso-m27", "2026-07-15T08:00:00Z", 0.0, 0.0, 0.4, target = "M27") { bortle = 2 },
        Scene("dso-m1", "2026-12-10T08:00:00Z", 0.0, 0.0, 0.4, target = "M1") { bortle = 2 },
        Scene("dso-m31-suburb", "2026-12-10T04:00:00Z", 0.0, 0.0, 5.0, target = "M31") { bortle = 6 },
        Scene("dso-m42-twilight", "2026-12-10T13:50:00Z", 0.0, 0.0, 2.0, target = "M42") { bortle = 2 },
        Scene("dso-m42-moonlit", "2026-12-24T07:00:00Z", 0.0, 0.0, 2.0, target = "M42") { bortle = 2 },
        Scene("dso-wide-sagittarius", "2026-07-15T06:30:00Z", 175.0, 22.0, 40.0) { bortle = 2 },
        Scene("dso-wide-orion", "2026-12-10T08:00:00Z", 0.0, 0.0, 20.0, target = "M42") { bortle = 2 },
    ) + landscapeScenes().map { (name, time, az, alt, fov, kind) ->
        Scene(name, time, az, alt, fov) { landscape = kind; constellationLines = false; constellationNames = false; deepSky = false }
    }
    val warm = System.getProperty("skyglass.warm", "5").toInt()
    // JIT warm-up so the timings below reflect steady-state frames.
    if (warm > 0) {
        val s0 = scenes[0]
        val snap0 = SkySnapshot(Instant.parse(s0.time).toEpochMilli(), s0.loc)
        val cam0 = Camera(fovDeg = s0.fov).apply { lookAt(s0.az, s0.alt) }
        repeat(15) { renderer.render(Java2DPainter(540, 1170, 1f), snap0, cam0, SkySettings(), null) }
    }
    // An optional second argument renders only the scenes whose names start with it.
    val only = args.getOrNull(1)
    for (s in scenes) {
        if (only != null && !s.name.startsWith(only)) continue
        val p = Java2DPainter(1080 / 2, 2340 / 2, 1.0f)
        val snap = SkySnapshot(Instant.parse(s.time).toEpochMilli(), s.loc)
        val cam = Camera(fovDeg = s.fov)
        val target = s.target
        when {
            target != null -> {
                val v = target.split('+').map { name -> data.dsos.first { it.messier == name }.vector }
                    .reduce { a, b -> a + b }.normalized()
                val h = snap.toHorizontal(v)
                cam.lookAt(io.github.hariprashadravikumar.skyglass.core.astro.horizontalAzimuth(h), Math.toDegrees(Math.asin(h.z)))
            }
            else -> when (s.name) {
            "pleiades-zoom" -> {
                val m45 = data.dsos.first { it.messier == "M45" }
                val h = snap.toHorizontal(m45.vector)
                cam.lookAt(io.github.hariprashadravikumar.skyglass.core.astro.horizontalAzimuth(h), Math.toDegrees(Math.asin(h.z)))
            }
            "jupiter-zoom", "saturn-zoom", "jupiter-wide" -> {
                val body = if (s.name.startsWith("jupiter")) io.github.hariprashadravikumar.skyglass.core.astro.SolarBody.JUPITER else io.github.hariprashadravikumar.skyglass.core.astro.SolarBody.SATURN
                val h = snap.bodies.first { it.def == body }.hor
                cam.lookAt(io.github.hariprashadravikumar.skyglass.core.astro.horizontalAzimuth(h), Math.toDegrees(Math.asin(h.z)))
            }
            "moon-zoom", "lunar-total-zoom", "lunar-total-wide", "lunar-partial-zoom", "lunar-penumbral-zoom" -> {
                val h = snap.moon.hor
                cam.lookAt(io.github.hariprashadravikumar.skyglass.core.astro.horizontalAzimuth(h), Math.toDegrees(Math.asin(h.z)))
            }
            "solar-total-zoom", "solar-total-wide", "solar-partial-zoom", "solar-partial-wide", "solar-diamond-zoom" -> {
                val h = snap.sun.hor
                // The wide view keeps the landscape in the lower part of the frame.
                val lift = if (s.fov > 30) 20.0 else 0.0
                cam.lookAt(io.github.hariprashadravikumar.skyglass.core.astro.horizontalAzimuth(h), Math.toDegrees(Math.asin(h.z)) + lift)
            }
            else -> if (s.name.endsWith("-moon")) {
                cam.lookAt(io.github.hariprashadravikumar.skyglass.core.astro.horizontalAzimuth(snap.moon.hor), 12.0)
            } else cam.lookAt(s.az, s.alt)
            }
        }
        val settings = SkySettings().apply(s.setup)
        // Deep sky pictures render one large image per frame; let them settle as they would on screen.
        if (s.name.startsWith("dso-")) repeat(6) { renderer.render(NullPainter(p.width, p.height, p.density), snap, cam, settings, null) }
        val t1 = System.nanoTime()
        renderer.render(p, snap, cam, settings, null)
        val ms = (System.nanoTime() - t1) / 1e6
        ImageIO.write(p.image, "png", File(out, "${s.name}.png"))
        // Warm timings: render the same frame again into scratch painters and keep the median.
        val times = DoubleArray(warm) {
            val q = Java2DPainter(p.width, p.height, p.density)
            val t = System.nanoTime(); renderer.render(q, snap, cam, settings, null); (System.nanoTime() - t) / 1e6
        }.sorted()
        val med = if (times.isEmpty()) ms else times[times.size / 2]
        // Engine-only cost: the same frame into a painter that draws nothing.
        val engine = DoubleArray(maxOf(warm * 4, 1)) {
            val q = NullPainter(p.width, p.height, p.density)
            val t = System.nanoTime(); renderer.render(q, snap, cam, settings, null); (System.nanoTime() - t) / 1e6
        }.sorted().let { it[it.size / 2] }
        println("${s.name}: first ${"%.1f".format(ms)} ms, warm median ${"%.1f".format(med)} ms, engine ${"%.2f".format(engine)} ms, sun alt ${"%.1f".format(snap.sunAltitude)}, " +
            "moon alt ${"%.1f".format(snap.moon.altitudeDeg)}, sun covered ${"%.4f".format(snap.solarObscuration)}, lm ${"%.2f".format(renderer.lastFrame.limitingMagnitude)}")
    }
}
