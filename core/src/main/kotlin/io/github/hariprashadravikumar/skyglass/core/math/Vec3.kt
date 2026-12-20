package io.github.hariprashadravikumar.skyglass.core.math

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Small immutable 3-vector used outside the hot render loops. */
data class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Double) = Vec3(x * s, y * s, z * s)
    operator fun unaryMinus() = Vec3(-x, -y, -z)
    infix fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
    infix fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun length() = sqrt(x * x + y * y + z * z)
    fun normalized(): Vec3 {
        val l = length()
        return if (l == 0.0) this else Vec3(x / l, y / l, z / l)
    }

    companion object {
        /** Unit vector from spherical angles in radians (longitude measured toward +y). */
        fun fromSpherical(lon: Double, lat: Double): Vec3 {
            val c = cos(lat)
            return Vec3(c * cos(lon), c * sin(lon), sin(lat))
        }
    }
}

/** Longitude (radians, -pi..pi) of a vector, measured from +x toward +y. */
fun Vec3.lon(): Double = atan2(y, x)

/** Latitude (radians) of a unit-ish vector. */
fun Vec3.lat(): Double = asin((z / length()).coerceIn(-1.0, 1.0))

/** Row-major 3x3 matrix. */
class Mat3(@JvmField val m: DoubleArray) {
    init {
        require(m.size == 9)
    }

    operator fun times(v: Vec3) = Vec3(
        m[0] * v.x + m[1] * v.y + m[2] * v.z,
        m[3] * v.x + m[4] * v.y + m[5] * v.z,
        m[6] * v.x + m[7] * v.y + m[8] * v.z,
    )

    operator fun times(o: Mat3): Mat3 {
        val r = DoubleArray(9)
        for (i in 0..2) for (j in 0..2) {
            var s = 0.0
            for (k in 0..2) s += m[i * 3 + k] * o.m[k * 3 + j]
            r[i * 3 + j] = s
        }
        return Mat3(r)
    }

    fun transposed() = Mat3(doubleArrayOf(m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8]))

    companion object {
        val IDENTITY = Mat3(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0))

        /** Matrix whose rows are the given vectors. */
        fun rows(a: Vec3, b: Vec3, c: Vec3) = Mat3(doubleArrayOf(a.x, a.y, a.z, b.x, b.y, b.z, c.x, c.y, c.z))
    }
}

fun Double.toRad() = Math.toRadians(this)
fun Double.toDeg() = Math.toDegrees(this)

/** Wraps an angle in degrees into [0, 360). */
fun wrap360(a: Double): Double {
    val r = a % 360.0
    return if (r < 0) r + 360.0 else r
}

/** Wraps an angle in degrees into [-180, 180). */
fun wrap180(a: Double): Double = wrap360(a + 180.0) - 180.0
