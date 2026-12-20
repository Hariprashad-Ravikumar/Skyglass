package io.github.hariprashadravikumar.skyglass

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import io.github.hariprashadravikumar.skyglass.ui.SkyglassApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private lateinit var controller: SkyController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Stargazing means long stretches without touching the screen.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        controller = SkyController(applicationContext)
        if (BuildConfig.DEBUG) applyTestExtras()
        setContent {
            val c = remember { controller }
            LaunchedEffect(Unit) {
                withContext(Dispatchers.Default) { c.loadData() }
                pendingSelect?.let { name -> c.search?.search(name, 1)?.firstOrNull()?.let { c.goTo(it.ref) } }
                // Build the Moon and planet surface maps in the background; flat disks stand in until then.
                withContext(Dispatchers.Default) { io.github.hariprashadravikumar.skyglass.core.render.BodySurface.warmUp() }
                c.invalidate()
            }
            LaunchedEffect(c.nightMode) { applyNightMode(c.nightMode) }
            SkyglassApp(c)
        }
    }

    val isSkyLoaded get() = ::controller.isInitialized && controller.data != null

    private var pendingSelect: String? = null

    /** Debug builds accept a scripted scene so CI can take repeatable screenshots. */
    private fun applyTestExtras() {
        val e = intent?.extras ?: return
        // Scripted scenes are for screenshots, so keep the first-run tips out of them.
        if (e.keySet().any { it.startsWith("skyglass.") }) controller.hideTipsForSession()
        if (e.containsKey(EXTRA_LAT)) {
            controller.updateLocation(io.github.hariprashadravikumar.skyglass.core.astro.GeoLocation(
                e.getDouble(EXTRA_LAT), e.getDouble(EXTRA_LON), 0.0, "San Jose", "America/Los_Angeles"))
        }
        if (e.containsKey(EXTRA_TIME)) { controller.clock.setTime(e.getLong(EXTRA_TIME)); controller.clock.setRate(0.0) }
        if (e.containsKey(EXTRA_AZ)) controller.camera.lookAt(e.getDouble(EXTRA_AZ), e.getDouble(EXTRA_ALT))
        if (e.containsKey(EXTRA_FOV)) controller.camera.fovDeg = e.getDouble(EXTRA_FOV)
        if (e.getBoolean(EXTRA_NIGHT, false) != controller.nightMode) controller.toggleNightMode()
        pendingSelect = e.getString(EXTRA_SELECT)
        controller.initialSheet = e.getString(EXTRA_SHEET)
    }

    /** Night mode turns the whole window red so the eyes stay dark-adapted. */
    private fun applyNightMode(on: Boolean) = applyRedFilter(window.decorView, on)

    companion object {
        const val EXTRA_TIME = "skyglass.time"
        const val EXTRA_LAT = "skyglass.lat"
        const val EXTRA_LON = "skyglass.lon"
        const val EXTRA_AZ = "skyglass.az"
        const val EXTRA_ALT = "skyglass.alt"
        const val EXTRA_FOV = "skyglass.fov"
        const val EXTRA_NIGHT = "skyglass.night"
        const val EXTRA_SELECT = "skyglass.select"
        const val EXTRA_SHEET = "skyglass.sheet"
    }
}

/** Gives a window a red-only colour filter, or removes it. Used for the activity and every dialog or sheet. */
fun applyRedFilter(root: View, on: Boolean) {
    if (on) {
        val m = ColorMatrix(floatArrayOf(
            0.30f, 0.59f, 0.11f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        ))
        root.setLayerType(View.LAYER_TYPE_HARDWARE, Paint().apply { colorFilter = ColorMatrixColorFilter(m) })
    } else {
        root.setLayerType(View.LAYER_TYPE_NONE, null)
    }
}
