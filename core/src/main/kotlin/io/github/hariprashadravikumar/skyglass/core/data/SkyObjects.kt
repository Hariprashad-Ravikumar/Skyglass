package io.github.hariprashadravikumar.skyglass.core.data

import io.github.hariprashadravikumar.skyglass.core.math.Vec3
import io.github.hariprashadravikumar.skyglass.core.math.toRad
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.acos
import kotlin.math.ceil

/** A polyline on the celestial sphere as J2000 unit vectors, densified so straight screen segments look right. */
class SpherePolyline(val points: FloatArray) {
    val count get() = points.size / 3

    companion object {
        fun fromRaDec(raDecDeg: List<Pair<Double, Double>>, maxStepDeg: Double = 2.0): SpherePolyline {
            val out = ArrayList<Float>()
            var prev: Vec3? = null
            for ((ra, dec) in raDecDeg) {
                val v = Vec3.fromSpherical(ra.toRad(), dec.toRad())
                val p = prev
                if (p != null) {
                    val ang = Math.toDegrees(acos((p dot v).coerceIn(-1.0, 1.0)))
                    val steps = ceil(ang / maxStepDeg).toInt().coerceAtLeast(1)
                    for (s in 1 until steps) {
                        val t = s.toDouble() / steps
                        val w = slerp(p, v, t)
                        out += w.x.toFloat(); out += w.y.toFloat(); out += w.z.toFloat()
                    }
                }
                out += v.x.toFloat(); out += v.y.toFloat(); out += v.z.toFloat()
                prev = v
            }
            return SpherePolyline(out.toFloatArray())
        }

        fun slerp(a: Vec3, b: Vec3, t: Double): Vec3 = (a * (1 - t) + b * t).normalized()
    }
}

class Constellation(
    val abbr: String,
    val name: String,
    val genitive: String,
    /** 1 = major, 3 = faint; used to thin labels when zoomed out. */
    val rank: Int,
    val labelRaDeg: Double,
    val labelDecDeg: Double,
    val lines: List<SpherePolyline>,
) {
    val labelVector: Vec3 = Vec3.fromSpherical(labelRaDeg.toRad(), labelDecDeg.toRad())
}

class ConstellationSet(val constellations: List<Constellation>, val boundaries: List<SpherePolyline>) {
    private val byAbbr = constellations.associateBy { it.abbr.lowercase() }
    fun byAbbreviation(abbr: String) = byAbbr[abbr.lowercase()]

    companion object {
        fun load(source: DataSource): ConstellationSet {
            val list = ArrayList<Constellation>()
            val bounds = ArrayList<SpherePolyline>()
            var cur: Array<String>? = null
            var curLines = ArrayList<SpherePolyline>()
            fun flush() {
                val c = cur ?: return
                list += Constellation(c[1], c[2], c[3], c[4].toIntOrNull() ?: 3, c[5].toDouble(), c[6].toDouble(), curLines)
                curLines = ArrayList()
            }
            fun parsePoints(p: List<String>) = p.drop(1).map { s ->
                val (a, b) = s.split(',')
                a.toDouble() to b.toDouble()
            }
            source.open("constellations.tsv").bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.isBlank()) continue
                    val p = line.split('\t')
                    when (p[0]) {
                        "C" -> { flush(); cur = p.toTypedArray() }
                        "L" -> curLines += SpherePolyline.fromRaDec(parsePoints(p), 3.0)
                        "B" -> bounds += SpherePolyline.fromRaDec(parsePoints(p), 2.0)
                    }
                }
            }
            flush()
            return ConstellationSet(list, bounds)
        }
    }
}

enum class DsoType(val label: String) {
    GALAXY("Galaxy"),
    OPEN_CLUSTER("Open cluster"),
    GLOBULAR_CLUSTER("Globular cluster"),
    PLANETARY_NEBULA("Planetary nebula"),
    NEBULA("Nebula"),
    CLUSTER_NEBULA("Cluster with nebula"),
    SUPERNOVA_REMNANT("Supernova remnant"),
    ASTERISM("Asterism"),
}

class DeepSkyObject(
    val id: String,
    val messier: String?,
    val type: DsoType,
    val raDeg: Double,
    val decDeg: Double,
    val mag: Double,
    /** Major and minor axes in arcminutes. */
    val majorArcmin: Double,
    val minorArcmin: Double,
    val positionAngle: Double,
    val constellation: String,
    val commonName: String?,
) {
    val vector: Vec3 = Vec3.fromSpherical(raDeg.toRad(), decDeg.toRad())
    val displayName: String
        get() = when {
            commonName != null && messier != null -> "$messier · $commonName"
            commonName != null -> commonName
            messier != null -> messier
            else -> id
        }
    val shortName: String get() = messier ?: id

    companion object {
        fun loadAll(source: DataSource): List<DeepSkyObject> {
            val out = ArrayList<DeepSkyObject>()
            source.open("dsos.tsv").bufferedReader().useLines { lines ->
                for (line in lines) {
                    if (line.isBlank()) continue
                    val p = line.split('\t')
                    val type = runCatching { DsoType.valueOf(p[2].uppercase()) }.getOrDefault(DsoType.ASTERISM)
                    out += DeepSkyObject(
                        id = p[0], messier = p[1].ifBlank { null }, type = type,
                        raDeg = p[3].toDouble(), decDeg = p[4].toDouble(), mag = p[5].toDouble(),
                        majorArcmin = p[6].toDouble(), minorArcmin = p[7].toDouble(), positionAngle = p[8].toDouble(),
                        constellation = p.getOrElse(9) { "" }, commonName = p.getOrNull(10)?.ifBlank { null },
                    )
                }
            }
            return out
        }
    }
}

/** Milky Way surface brightness on a 1 degree RA/Dec grid (0..1). */
class MilkyWayMap(val width: Int, val height: Int, private val values: ByteArray) {
    /** Brightness at RA/Dec in degrees, bilinear. */
    fun sample(raDeg: Double, decDeg: Double): Float {
        val fx = (raDeg / 360.0 * width).let { ((it % width) + width) % width }
        val fy = ((90.0 - decDeg) / 180.0 * (height - 1)).coerceIn(0.0, (height - 1).toDouble())
        val x0 = fx.toInt(); val y0 = fy.toInt()
        val x1 = (x0 + 1) % width; val y1 = minOf(y0 + 1, height - 1)
        val tx = (fx - x0).toFloat(); val ty = (fy - y0).toFloat()
        fun v(x: Int, y: Int) = (values[y * width + x].toInt() and 0xff) / 255f
        val a = v(x0, y0) * (1 - tx) + v(x1, y0) * tx
        val b = v(x0, y1) * (1 - tx) + v(x1, y1) * tx
        return a * (1 - ty) + b * ty
    }

    companion object {
        fun load(source: DataSource): MilkyWayMap {
            val bytes = source.open("milkyway.bin").use { it.readBytes() }
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(4).also { buf.get(it) }
            require(String(magic) == "SGMW")
            val w = buf.int; val h = buf.int
            val v = ByteArray(w * h).also { buf.get(it) }
            return MilkyWayMap(w, h, v)
        }
    }
}

/** Everything loaded from the data folder. */
class SkyData(
    val stars: StarCatalog,
    val constellations: ConstellationSet,
    val dsos: List<DeepSkyObject>,
    val milkyWay: MilkyWayMap,
) {
    companion object {
        fun load(source: DataSource) = SkyData(
            StarCatalog.load(source),
            ConstellationSet.load(source),
            DeepSkyObject.loadAll(source),
            MilkyWayMap.load(source),
        )
    }
}
