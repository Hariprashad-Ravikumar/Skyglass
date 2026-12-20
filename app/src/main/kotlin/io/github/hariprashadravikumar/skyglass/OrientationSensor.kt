package io.github.hariprashadravikumar.skyglass

import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import io.github.hariprashadravikumar.skyglass.core.math.Vec3
import kotlin.math.cos
import kotlin.math.sin

/**
 * Turns the phone's rotation vector into a camera direction in the horizontal frame
 * (x north, y west, z up), corrected from magnetic to true north.
 */
class OrientationSensor(context: Context, private val displayRotation: () -> Int) : SensorEventListener {
    private val manager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor: Sensor? = manager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        ?: manager.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)

    val available get() = sensor != null

    /** Smoothed view direction and screen-up direction. */
    @Volatile var forward: Vec3? = null
        private set
    @Volatile var up: Vec3? = null
        private set
    @Volatile var accuracy: Int = SensorManager.SENSOR_STATUS_ACCURACY_HIGH
        private set

    private var declinationDeg = 0.0
    private val rot = FloatArray(9)
    private val remapped = FloatArray(9)
    var onUpdate: (() -> Unit)? = null

    fun setLocation(latitude: Double, longitude: Double, altitudeM: Double, timeMillis: Long) {
        declinationDeg = GeomagneticField(latitude.toFloat(), longitude.toFloat(), altitudeM.toFloat(), timeMillis).declination.toDouble()
    }

    fun start() {
        val s = sensor ?: return
        forward = null; up = null
        manager.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME)
    }

    fun stop() = manager.unregisterListener(this)

    override fun onSensorChanged(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rot, event.values)
        val (ax, ay) = when (displayRotation()) {
            Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
            Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
            Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
            else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
        }
        SensorManager.remapCoordinateSystem(rot, ax, ay, remapped)
        val r = remapped
        // World frame is east, north, up. The back camera looks along -Z of the device; screen up is +Y.
        val fE = -r[2].toDouble(); val fN = -r[5].toDouble(); val fU = -r[8].toDouble()
        val uE = r[1].toDouble(); val uN = r[4].toDouble(); val uU = r[7].toDouble()
        val f = toHorizontal(fE, fN, fU)
        val u = toHorizontal(uE, uN, uU)
        val pf = forward; val pu = up
        if (pf == null || pu == null) {
            forward = f; up = u
        } else {
            // Exponential smoothing; faster when the phone moves a lot so it doesn't feel laggy.
            val diff = (f - pf).length()
            val k = (0.12 + diff * 2.0).coerceAtMost(0.6)
            forward = (pf * (1 - k) + f * k).normalized()
            up = (pu * (1 - k) + u * k).normalized()
        }
        onUpdate?.invoke()
    }

    /** East/north/up (magnetic) to the app's north/west/up frame (true north). */
    private fun toHorizontal(e: Double, n: Double, u: Double): Vec3 {
        val x = n; val y = -e
        val d = Math.toRadians(declinationDeg)
        // Rotating by the declination turns magnetic azimuths into true ones.
        return Vec3(cos(d) * x + sin(d) * y, -sin(d) * x + cos(d) * y, u)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        this.accuracy = accuracy
    }
}
