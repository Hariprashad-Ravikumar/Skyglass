package io.github.hariprashadravikumar.skyglass.core.view

import io.github.hariprashadravikumar.skyglass.core.astro.horizontalAzimuth
import io.github.hariprashadravikumar.skyglass.core.astro.horizontalVector
import io.github.hariprashadravikumar.skyglass.core.math.Vec3
import io.github.hariprashadravikumar.skyglass.core.math.toDeg
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

import kotlin.math.tan

/**
 * Where the view points, in the horizontal frame (x north, y west, z up).
 * [forward] is the view centre and [up] the screen's up direction; they are kept orthonormal.
 */
class Camera(
    forward: Vec3 = horizontalVector(180.0, 35.0),
    up: Vec3? = null,
    /** Field of view across the shorter screen side, degrees. */
    var fovDeg: Double = 70.0,
) {
    var forward: Vec3 = forward.normalized()
        private set
    var up: Vec3 = (up ?: defaultUp(this.forward)).normalized()
        private set

    val azimuthDeg get() = horizontalAzimuth(forward)
    val altitudeDeg get() = asin(forward.z.coerceIn(-1.0, 1.0)).toDeg()

    fun set(forward: Vec3, up: Vec3) {
        val f = forward.normalized()
        // Gram-Schmidt so up stays perpendicular to forward.
        var u = up - f * (up dot f)
        if (u.length() < 1e-9) u = defaultUp(f)
        this.forward = f
        this.up = u.normalized()
    }

    /** Points the camera with the horizon level (no roll). */
    fun lookAt(azDeg: Double, altDeg: Double) {
        val a = altDeg.coerceIn(-90.0, 90.0)
        val f = horizontalVector(azDeg, a)
        set(f, horizontalVector(azDeg, a + 90.0))
    }

    /**
     * Points the camera at [target] with the screen's up direction toward [pole], the way an
     * equatorial mount holds a celestial pole on top. With the zenith as the pole this is the
     * same as [lookAt]. When [target] lies on the pole itself the current up is kept.
     */
    fun aimWithPoleUp(target: Vec3, pole: Vec3) {
        val f = target.normalized()
        val p = pole.normalized()
        val u = p - f * (p dot f)
        if (u.length() > 1e-6) set(f, u) else set(f, up)
    }

    /**
     * Turns the view as a finger drag would, with [pole] kept on top: [rightDeg] swings the
     * view around the pole (positive turns it so the sky moves right), [upDeg] moves it
     * toward the pole. Near the pole the swing is limited so a small drag doesn't spin the view.
     */
    fun panAroundPole(pole: Vec3, rightDeg: Double, upDeg: Double) {
        val p = pole.normalized()
        val f0 = forward
        val elev = asin((f0 dot p).coerceIn(-1.0, 1.0))
        // Swing about the pole (Rodrigues' rotation).
        val phi = Math.toRadians(rightDeg) / maxOf(cos(elev), 0.15)
        val cp = cos(phi); val sp = sin(phi)
        val f1 = (f0 * cp + (p cross f0) * sp + p * ((p dot f0) * (1 - cp))).normalized()
        // Then tilt toward or away from the pole along the great circle through it.
        val newElev = (elev + Math.toRadians(upDeg)).coerceIn(Math.toRadians(-89.99), Math.toRadians(89.99))
        var h = f1 - p * (p dot f1)
        if (h.length() < 1e-9) h = up * -1.0 - p * (p dot (up * -1.0))
        if (h.length() < 1e-9) return
        h = h.normalized()
        val f2 = p * sin(newElev) + h * cos(newElev)
        aimWithPoleUp(f2, p)
    }

    fun copy() = Camera(forward, up, fovDeg)

    companion object {
        const val MIN_FOV = 0.03
        const val MAX_FOV = 180.0

        fun defaultUp(f: Vec3): Vec3 {
            val az = horizontalAzimuth(f)
            val alt = asin(f.z.coerceIn(-1.0, 1.0)).toDeg()
            return horizontalVector(az, alt + 90.0)
        }
    }
}

/**
 * Stereographic projection of the camera onto a screen of [width] x [height] pixels.
 * Stereographic keeps shapes true (circles stay circles), which is why planetarium apps use it.
 */
class Projection(camera: Camera, val width: Int, val height: Int) {
    val forward = camera.forward
    val up = camera.up
    val right = forward cross up
    val fovDeg = camera.fovDeg
    val cx = width / 2.0
    val cy = height / 2.0

    /** Pixels per unit of stereographic radius. */
    val scale: Double = (minOf(width, height) / 2.0) / (2.0 * tan(Math.toRadians(fovDeg) / 4.0))

    /** Pixels per degree at the view centre. */
    val pixelsPerDegree: Double = scale * Math.toRadians(1.0)

    /** Cosine of the largest angle from the centre that can still land on screen, with a margin. */
    val cosLimit: Double

    init {
        val rho = hypot(width.toDouble(), height.toDouble()) / 2.0 / scale
        val theta = 2.0 * atan(rho / 2.0) + Math.toRadians(4.0)
        cosLimit = if (theta >= Math.PI) -0.98 else cos(theta).coerceAtLeast(-0.98)
    }

    // Row-major horizontal -> camera matrix entries.
    @JvmField val r0 = right.x; @JvmField val r1 = right.y; @JvmField val r2 = right.z
    @JvmField val u0 = up.x; @JvmField val u1 = up.y; @JvmField val u2 = up.z
    @JvmField val f0 = forward.x; @JvmField val f1 = forward.y; @JvmField val f2 = forward.z

    /** Result slots for [projectHor]; avoids allocating in hot loops. */
    @JvmField var sx = 0.0
    @JvmField var sy = 0.0
    @JvmField var depth = 0.0

    /**
     * Projects a horizontal unit vector. Returns false when it is too far behind the viewer to draw.
     * The screen position goes to [sx], [sy] and the cosine of the angle from centre to [depth].
     */
    fun projectHor(x: Double, y: Double, z: Double): Boolean {
        val lx = r0 * x + r1 * y + r2 * z
        val ly = u0 * x + u1 * y + u2 * z
        val lz = f0 * x + f1 * y + f2 * z
        depth = lz
        if (lz < -0.98) return false
        val k = 2.0 / (1.0 + lz)
        sx = cx + lx * k * scale
        sy = cy - ly * k * scale
        return true
    }

    fun project(h: Vec3): Pair<Double, Double>? =
        if (projectHor(h.x, h.y, h.z)) sx to sy else null

    /** Horizontal unit vector under a screen point. */
    fun unproject(px: Double, py: Double): Vec3 {
        val X = (px - cx) / scale
        val Y = (cy - py) / scale
        val rho2 = X * X + Y * Y
        val lz = (4.0 - rho2) / (4.0 + rho2)
        val k = (1.0 + lz) / 2.0
        val lx = X * k
        val ly = Y * k
        return (right * lx + up * ly + forward * lz).normalized()
    }

    fun isOnScreen(x: Double, y: Double, margin: Double = 0.0) =
        x >= -margin && y >= -margin && x <= width + margin && y <= height + margin

    /** Angle in degrees between the screen centre and a horizontal vector. */
    fun angleFromCentre(h: Vec3) = Math.toDegrees(kotlin.math.acos((h dot forward).coerceIn(-1.0, 1.0)))

}
