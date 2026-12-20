package io.github.hariprashadravikumar.skyglass

import android.content.Intent
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/**
 * Starts the app on scripted scenes and saves screenshots to /sdcard/Download/skyglass,
 * which CI pulls off the emulator. The scenes use debug-only launch extras.
 */
@RunWith(AndroidJUnit4::class)
class ScreenshotTest {
    @get:Rule
    val permissions: GrantPermissionRule = GrantPermissionRule.grant(
        android.Manifest.permission.ACCESS_COARSE_LOCATION, android.Manifest.permission.ACCESS_FINE_LOCATION,
    )

    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    /** Runs a shell command and waits for it to finish by draining its output. */
    private fun shell(cmd: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(cmd)).use { it.readBytes() }
    }

    private fun scene(name: String, time: String, az: Double, alt: Double, fov: Double, extra: Intent.() -> Unit = {}) {
        val intent = Intent(instrumentation.targetContext, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_TIME, Instant.parse(time).toEpochMilli())
            putExtra(MainActivity.EXTRA_LAT, 37.3382)
            putExtra(MainActivity.EXTRA_LON, -121.8863)
            putExtra(MainActivity.EXTRA_AZ, az)
            putExtra(MainActivity.EXTRA_ALT, alt)
            putExtra(MainActivity.EXTRA_FOV, fov)
            extra()
        }
        ActivityScenario.launch<MainActivity>(intent).use { s ->
            var loaded = false
            repeat(60) {
                if (!loaded) {
                    Thread.sleep(250)
                    s.onActivity { a -> loaded = a.isSkyLoaded }
                }
            }
            assertTrue("sky data did not load", loaded)
            Thread.sleep(1500)
            shell("am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS")
            Thread.sleep(300)
            shell("mkdir -p /sdcard/Download/skyglass")
            shell("screencap -p /sdcard/Download/skyglass/$name.png")
        }
    }

    @Test fun winterNight() = scene("01-winter-night", "2026-12-20T07:00:00Z", 160.0, 35.0, 80.0)

    @Test fun summerMilkyWay() = scene("02-summer-milky-way", "2026-07-15T06:30:00Z", 170.0, 30.0, 100.0)

    @Test fun sunset() = scene("03-sunset", "2026-12-21T01:05:00Z", 240.0, 12.0, 90.0)

    @Test fun selectedPlanet() = scene("04-jupiter-selected", "2026-12-20T09:00:00Z", 0.0, 0.0, 4.0) {
        putExtra(MainActivity.EXTRA_SELECT, "Jupiter")
    }

    @Test fun tonightSheet() = scene("06-tonight", "2026-12-20T02:00:00Z", 200.0, 30.0, 90.0) {
        putExtra(MainActivity.EXTRA_SHEET, "tonight")
    }

    @Test fun layersSheet() = scene("07-layers", "2026-12-20T07:00:00Z", 160.0, 35.0, 80.0) {
        putExtra(MainActivity.EXTRA_SHEET, "layers")
    }

    @Test fun lunarEclipse() = scene("08-lunar-eclipse", "2026-03-03T11:33:00Z", 0.0, 0.0, 2.0) {
        putExtra(MainActivity.EXTRA_SELECT, "Moon")
    }

    @Test fun moonCloseUp() = scene("09-moon", "2026-12-27T07:00:00Z", 0.0, 0.0, 1.5) {
        putExtra(MainActivity.EXTRA_SELECT, "Moon")
    }

    @Test fun nightMode() = scene("05-night-mode", "2026-12-20T07:00:00Z", 200.0, 45.0, 120.0) {
        putExtra(MainActivity.EXTRA_NIGHT, true)
    }
}
