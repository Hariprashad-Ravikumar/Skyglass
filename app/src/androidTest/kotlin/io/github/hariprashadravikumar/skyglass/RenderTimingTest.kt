package io.github.hariprashadravikumar.skyglass

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.hariprashadravikumar.skyglass.core.astro.GeoLocation
import io.github.hariprashadravikumar.skyglass.core.astro.SkySnapshot
import io.github.hariprashadravikumar.skyglass.core.data.DataSource
import io.github.hariprashadravikumar.skyglass.core.data.SkyData
import io.github.hariprashadravikumar.skyglass.core.render.BodySurface
import io.github.hariprashadravikumar.skyglass.core.render.SkyRenderer
import io.github.hariprashadravikumar.skyglass.core.render.SkySettings
import io.github.hariprashadravikumar.skyglass.core.view.Camera
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant

/**
 * Measures how long the engine takes to draw typical views on the device's CPU (software canvas),
 * and writes the numbers next to the screenshots so CI can print them. Emulators are slower than
 * phones, so these are an upper bound for the drawing code itself.
 */
@RunWith(AndroidJUnit4::class)
class RenderTimingTest {
    @Test
    fun timeTypicalViews() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val t0 = System.nanoTime()
        val data = SkyData.load(DataSource { name -> ctx.assets.open(name).buffered() })
        val loadMs = (System.nanoTime() - t0) / 1e6
        val t1 = System.nanoTime()
        BodySurface.warmUp()
        val warmMs = (System.nanoTime() - t1) / 1e6
        val renderer = SkyRenderer(data)
        val bmp = Bitmap.createBitmap(1080, 2400, Bitmap.Config.ARGB_8888)
        val painter = AndroidPainter(2.625f).apply { begin(Canvas(bmp), bmp.width, bmp.height) }
        val loc = GeoLocation(37.3382, -121.8863, 0.0, "San Jose", "America/Los_Angeles")
        val lines = StringBuilder("load $loadMs ms, surface maps $warmMs ms\n")
        val scenes = listOf(
            Triple("winter wide", "2026-12-20T07:00:00Z", doubleArrayOf(160.0, 35.0, 80.0)),
            Triple("milky way", "2026-07-15T06:30:00Z", doubleArrayOf(170.0, 30.0, 100.0)),
            Triple("zenith 150", "2026-12-20T07:00:00Z", doubleArrayOf(180.0, 89.0, 150.0)),
            Triple("narrow 5", "2026-12-20T07:00:00Z", doubleArrayOf(60.0, 50.0, 5.0)),
            Triple("sunset", "2026-12-21T01:05:00Z", doubleArrayOf(240.0, 12.0, 90.0)),
        )
        for ((name, time, v) in scenes) {
            val snap = SkySnapshot(Instant.parse(time).toEpochMilli(), loc)
            val cam = Camera(fovDeg = v[2]).apply { lookAt(v[0], v[1]) }
            val settings = SkySettings()
            repeat(5) { renderer.render(painter, snap, cam, settings, null) }
            val times = DoubleArray(20)
            for (i in times.indices) {
                cam.lookAt(v[0] + i * 0.5, v[1])
                val s = System.nanoTime()
                renderer.render(painter, snap, cam, settings, null)
                times[i] = (System.nanoTime() - s) / 1e6
            }
            times.sort()
            lines.append("%s: median %.1f ms, worst %.1f ms\n".format(name, times[times.size / 2], times.last()))
        }
        // Write in the app's own folder, then let the shell copy it where CI collects files.
        val own = File(ctx.getExternalFilesDir(null), "timing.txt").apply { writeText(lines.toString()) }
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        for (cmd in listOf("mkdir -p /sdcard/Download/skyglass", "cp ${own.absolutePath} /sdcard/Download/skyglass/timing.txt")) {
            android.os.ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(cmd)).use { it.readBytes() }
        }
        println(lines)
    }
}
