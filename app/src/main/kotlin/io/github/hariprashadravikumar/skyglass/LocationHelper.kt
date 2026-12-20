package io.github.hariprashadravikumar.skyglass

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import io.github.hariprashadravikumar.skyglass.core.astro.GeoLocation

/** Gets a position from the platform location service. No Google Play services needed. */
object LocationHelper {
    fun hasPermission(context: Context) =
        ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun requestOnce(context: Context, onResult: (GeoLocation?) -> Unit) {
        if (!hasPermission(context)) { onResult(null); return }
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = listOf(LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .filter { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        val last = providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
        val main = Handler(Looper.getMainLooper())
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        fun deliver(l: Location?) = main.post { if (done.compareAndSet(false, true)) onResult(l?.let { GeoLocation(it.latitude, it.longitude, if (it.hasAltitude()) it.altitude else 0.0, "") }) }
        if (last != null && System.currentTimeMillis() - last.time < 30 * 60_000) { deliver(last); return }
        val provider = providers.firstOrNull { it != LocationManager.PASSIVE_PROVIDER }
        if (provider == null) { deliver(last); return }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            lm.getCurrentLocation(provider, CancellationSignal(), context.mainExecutor) { l -> deliver(l ?: last) }
        } else {
            val listener = android.location.LocationListener { l -> deliver(l) }
            @Suppress("DEPRECATION")
            lm.requestSingleUpdate(provider, listener, Looper.getMainLooper())
            main.postDelayed({
                lm.removeUpdates(listener)
                if (last != null) deliver(last)
            }, 15_000)
        }
    }
}
