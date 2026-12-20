package io.github.hariprashadravikumar.skyglass.core.render

import io.github.cosinekitty.astronomy.rotationEqjEcl
import io.github.hariprashadravikumar.skyglass.core.astro.BodyState
import io.github.hariprashadravikumar.skyglass.core.astro.SkySnapshot
import io.github.hariprashadravikumar.skyglass.core.astro.SolarBody
import io.github.hariprashadravikumar.skyglass.core.astro.horizontalAzimuth
import io.github.hariprashadravikumar.skyglass.core.astro.horizontalVector
import io.github.hariprashadravikumar.skyglass.core.astro.Refraction
import io.github.hariprashadravikumar.skyglass.core.astro.refract
import io.github.hariprashadravikumar.skyglass.core.astro.toMat3
import io.github.hariprashadravikumar.skyglass.core.data.DeepSkyObject
import io.github.hariprashadravikumar.skyglass.core.data.DsoType
import io.github.hariprashadravikumar.skyglass.core.data.SkyData
import io.github.hariprashadravikumar.skyglass.core.data.SpherePolyline
import io.github.hariprashadravikumar.skyglass.core.data.StarCatalog
import io.github.hariprashadravikumar.skyglass.core.math.Mat3
import io.github.hariprashadravikumar.skyglass.core.math.Vec3
import io.github.hariprashadravikumar.skyglass.core.math.toRad
import io.github.hariprashadravikumar.skyglass.core.view.Camera
import io.github.hariprashadravikumar.skyglass.core.view.Projection
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Something drawn that a tap can select. */
class PickTarget(val x: Float, val y: Float, val radius: Float, val ref: SkyObjectRef, val priority: Int)

/** Facts about the frame that the UI shows, such as the faintest visible magnitude. */
class FrameInfo(
    val limitingMagnitude: Double,
    val skyBrightness: Float,
)

/**
 * Draws the whole sky for one frame. Holds reusable buffers, so keep one instance per view
 * and call it from one thread.
 */
class SkyRenderer(val data: SkyData) {
    private val stars = data.stars
    private val palette = IntArray(COLOR_BUCKETS) { k ->
        Colors.starColor(-0.4f + 2.4f * k / (COLOR_BUCKETS - 1))
    }

    private var lineBuf = FloatArray(16384)
    private var lineCount = 0
    private var triXY = FloatArray(8192)
    private var triColor = IntArray(4096)
    private var triCount = 0

    // Star batches keyed by size/colour/alpha bucket.
    private val bucketXY = arrayOfNulls<FloatArray>(MAX_BUCKETS)
    private val bucketCount = IntArray(MAX_BUCKETS)
    private val activeBuckets = IntArray(MAX_BUCKETS)
    private var activeCount = 0

    private val picks = ArrayList<PickTarget>(2048)
    private val labels = ArrayList<LabelRequest>(512)
    private val placed = ArrayList<FloatArray>(256)

    private val eclToEqj: Mat3 = rotationEqjEcl().toMat3().transposed()

    /** Projection used for the last frame; the UI uses it to turn touches into sky directions. */
    var lastProjection: Projection? = null
        private set
    var lastFrame: FrameInfo = FrameInfo(6.0, 0f)
        private set

    // Milky Way mesh, built once. Each node keeps its colour at full visibility; a frame only
    // scales the alpha, so no per-vertex maths runs while panning.
    private val mwNodes: FloatArray
    private val mwBase: IntArray
    private val mwAlpha: FloatArray
    private val mwCells: IntArray
    private val mwUsed: IntArray
    private val mwScreen: FloatArray
    private val mwOk: BooleanArray
    private val mwFade: FloatArray

    init {
        val step = MW_STEP
        val cols = (360 / step).toInt()
        val rows = (180 / step).toInt() + 1
        val n = cols * rows
        mwNodes = FloatArray(n * 3)
        mwBase = IntArray(n)
        mwAlpha = FloatArray(n)
        val map = data.milkyWay
        for (r in 0 until rows) {
            val dec = 90.0 - r * step
            for (c in 0 until cols) {
                val ra = c * step
                val v = Vec3.fromSpherical(ra.toRad(), dec.toRad())
                val k = r * cols + c
                mwNodes[k * 3] = v.x.toFloat(); mwNodes[k * 3 + 1] = v.y.toFloat(); mwNodes[k * 3 + 2] = v.z.toFloat()
                // A light blur softens the contour steps in the map without filling the dark rift.
                val cosDec = max(cos(dec.toRad()), 0.2)
                var near = 0f
                var far = 0f
                for (q in 0 until 8) {
                    val ang = q * Math.PI / 4
                    val ca = cos(ang); val sa = sin(ang)
                    near += map.sample(ra + 0.9 * ca / cosDec, (dec + 0.9 * sa).coerceIn(-90.0, 90.0))
                    far += map.sample(ra + 2.2 * ca / cosDec, (dec + 2.2 * sa).coerceIn(-90.0, 90.0))
                }
                // Blur wide in the faint outskirts to hide the contour steps; inside the star
                // clouds sharpen against the local mean instead, so the dust lanes stand out.
                val c0 = map.sample(ra, dec)
                val base = 0.65f * c0 + 0.35f * near / 8f
                val mean = far / 8f
                val inner = smoothstepF(0.18f, 0.4f, max(c0, mean))
                val soft = 0.7f * base + 0.3f * mean
                val sharp = base + 0.6f * (base - mean)
                val i = (soft + (sharp - soft) * inner).coerceIn(0f, 1f)
                // Galactic longitude and latitude from the J2000 direction.
                val gx = GAL[0] * v.x + GAL[1] * v.y + GAL[2] * v.z
                val gy = GAL[3] * v.x + GAL[4] * v.y + GAL[5] * v.z
                val gz = GAL[6] * v.x + GAL[7] * v.y + GAL[8] * v.z
                val l = atan2(gy, gx)
                val b = Math.toDegrees(asin(gz.coerceIn(-1.0, 1.0)))
                val toCentre = (0.5 + 0.5 * cos(l)).toFloat()
                // Unresolved starlight hugging the plane, brighter toward the bulge.
                val diffuse = (exp(-(b / 9.0).pow(2)) * (0.35 + 0.65 * toCentre * toCentre)).toFloat()
                val (rgb, a) = mwColor(i, toCentre, diffuse)
                mwBase[k] = rgb; mwAlpha[k] = a
            }
        }
        val cells = ArrayList<Int>()
        val used = BooleanArray(n)
        for (r in 0 until rows - 1) for (c in 0 until cols) {
            val a = r * cols + c
            val b = r * cols + (c + 1) % cols
            val d = (r + 1) * cols + c
            val e = (r + 1) * cols + (c + 1) % cols
            if (max(max(mwAlpha[a], mwAlpha[b]), max(mwAlpha[d], mwAlpha[e])) > 0.006f) {
                cells += a; cells += b; cells += e; cells += d
                used[a] = true; used[b] = true; used[d] = true; used[e] = true
            }
        }
        mwCells = cells.toIntArray()
        mwUsed = (0 until n).filter { used[it] }.toIntArray()
        mwScreen = FloatArray(n * 2)
        mwOk = BooleanArray(n)
        mwFade = FloatArray(n)
    }

    fun render(p: Painter, snap: SkySnapshot, camera: Camera, settings: SkySettings, selection: SkyObjectRef?) {
        val proj = Projection(camera, p.width, p.height)
        lastProjection = proj
        picks.clear(); labels.clear(); placed.clear()
        currentSnapForRings = snap
        abX = snap.aberration.x; abY = snap.aberration.y; abZ = snap.aberration.z
        if (abs(stars.epochYear - snap.year) > 1.0) stars.updateEpoch(snap.year.roundToInt().toDouble())

        val d = p.density
        sceneryKind = if (settings.hidesBelowHorizon) settings.landscape else null
        sceneryMaxSin = sceneryKind?.let { sin(Terrain.maxHeight(it).toRad()) } ?: -1.0
        // Zoomed in, the landscape is drawn from the exact silhouette, finer than the table.
        sceneryExact = proj.fovDeg < 10.0
        updateEclipseState(snap)
        // The sky, the ground and the faintest stars follow the Sun's light, which a solar eclipse dims.
        val sunAlt = skyAlt
        val moon = snap.moon
        val fov = proj.fovDeg

        // ---- how dark is the sky and how faint can we see?
        val bortleLm = BORTLE_LM[(settings.bortle - 1).coerceIn(0, 8)]
        var nakedLm = bortleLm
        var skyBrightness = 0f
        if (settings.atmosphere) {
            val twi = smoothstep(-18.0, -4.0, sunAlt)
            nakedLm -= twi * (bortleLm - 2.0)
            if (sunAlt > -4.0) nakedLm = 2.0 + (-2.5 - 2.0) * smoothstep(-4.0, 6.0, sunAlt)
            if (moon.altitudeDeg > 0) {
                nakedLm -= 1.3 * moon.phaseFraction * moonLight * sqrt(sin(moon.altitudeDeg.toRad()))
            }
            skyBrightness = smoothstep(-18.0, 4.0, sunAlt).toFloat()
        }
        val zoomGain = when {
            fov < 60.0 -> 2.4 * log10(60.0 / fov)
            fov > 100.0 -> -0.6 * (fov - 100.0) / 80.0
            else -> 0.0
        }
        val lm = min(nakedLm + zoomGain + settings.magnitudeBoost, 8.0)
        lastFrame = FrameInfo(lm, skyBrightness)
        frameNakedLm = nakedLm
        frameZoomGain = max(zoomGain, 0.0)
        frameNumber++

        // ---- background and atmosphere
        val centerColor = if (settings.atmosphere) skyColor(camera.forward, snap, settings) else NIGHT_BLACK
        p.clear(centerColor)
        if (settings.atmosphere) drawAtmosphere(p, proj, snap, settings)

        val m = snap.eqjToHor.m
        if (settings.milkyWay) {
            val vis = if (settings.atmosphere) ((nakedLm - 3.6) / 2.6).coerceIn(0.0, 1.0) else 1.0
            if (vis > 0.01) drawMilkyWay(p, proj, m, vis.toFloat(), settings.atmosphere)
        }

        // ---- reference lines
        if (settings.altAzGrid) drawAltAzGrid(p, proj, d)
        if (settings.equatorialGrid) drawEquatorialGrid(p, proj, snap, d)
        if (settings.celestialEquator) drawGreatCircle(p, proj, snap.eqjToHor * snap.eqjToEqd.transposed(), Colors.EQUATOR, 1.2f * d)
        if (settings.ecliptic) drawGreatCircle(p, proj, snap.eqjToHor * eclToEqj, Colors.ECLIPTIC, 1.4f * d)
        if (settings.meridian) drawMeridian(p, proj, d)

        // ---- constellations
        val figureAlpha = if (settings.atmosphere) (1.0 - 0.75 * skyBrightness).toFloat() else 1f
        if (settings.constellationBoundaries) {
            beginLines()
            for (b in data.constellations.boundaries) addSpherePolyline(proj, m, b)
            p.lines(lineBuf, lineCount, Colors.BOUNDARY, 1f * d)
        }
        if (settings.constellationLines) {
            beginLines()
            for (c in data.constellations.constellations) for (l in c.lines) addSpherePolyline(proj, m, l)
            p.lines(lineBuf, lineCount, Colors.withAlpha(Colors.CONSTELLATION_LINE, 0.6f * figureAlpha), 1.3f * d)
        }
        if (settings.constellationNames) {
            val maxRank = when { fov > 110 -> 1; fov > 60 -> 2; else -> 3 }
            for (c in data.constellations.constellations) {
                if (c.rank > maxRank) continue
                val h = snap.toHorizontal(c.labelVector, withRefraction = false)
                if (settings.hidesBelowHorizon && h.z < -0.05) continue
                if (h.z < sceneryMaxSin && behindScenery(h.x, h.y, h.z)) continue
                if (!proj.projectHor(h.x, h.y, h.z) || proj.depth < proj.cosLimit) continue
                labels += LabelRequest(c.name.uppercase(), proj.sx.toFloat(), proj.sy.toFloat(), 11.5f * d,
                    Colors.withAlpha(Colors.CONSTELLATION_NAME, 0.8f * figureAlpha), 0, LabelRequest.PRIO_CONSTELLATION, centered = true)
            }
        }

        // ---- deep sky
        if (settings.deepSky) drawDeepSky(p, proj, snap, settings, lm, d)

        // ---- stars
        drawStars(p, proj, m, settings, lm, fov, d, snap.utcMillis)

        // ---- Solar System
        drawSolarSystem(p, proj, snap, settings, lm, d)

        // ---- ground
        if (settings.ground) drawGround(p, proj, snap, settings, d)
        else drawHorizonLine(p, proj, d)
        if (settings.cardinalPoints) drawCardinals(p, proj, d)

        // ---- selection and labels
        if (selection != null) drawSelection(p, proj, snap, selection, d)
        placeLabels(p)
    }

    // ------------------------------------------------------------------ picking

    /** Finds the object nearest to a tap, preferring planets, then bright stars. */
    fun pick(x: Float, y: Float, maxDistance: Float): SkyObjectRef? {
        var best: PickTarget? = null
        var bestScore = Float.MAX_VALUE
        for (t in picks) {
            val dist = hypot(t.x - x, t.y - y)
            if (dist > maxDistance + t.radius) continue
            val score = dist - t.radius - t.priority * 6f
            if (score < bestScore) { bestScore = score; best = t }
        }
        return best?.ref
    }

    // ------------------------------------------------------------------ atmosphere

    private fun skyColor(h: Vec3, snap: SkySnapshot, settings: SkySettings): Int {
        val s = skyAlt
        // Below the horizon (seen only through the transparent ground) the sky is mirrored.
        val alt = abs(Math.toDegrees(asin(h.z.coerceIn(-1.0, 1.0))))
        val zen = interpColor(ZENITH_TABLE, s)
        val hor = interpColor(HORIZON_TABLE, s)
        val f = (1.0 - alt / 90.0).pow(4.0).toFloat()
        var r = lerp(Colors.red(zen), Colors.red(hor), f)
        var g = lerp(Colors.green(zen), Colors.green(hor), f)
        var b = lerp(Colors.blue(zen), Colors.blue(hor), f)

        val sunDot = (h dot snap.sun.hor).coerceIn(-1.0, 1.0)
        val ang = Math.toDegrees(acos(sunDot))
        // Warm glow around a low Sun, from late twilight to a few degrees up.
        val low = (smoothstep(-14.0, -2.0, s) * (1.0 - smoothstep(4.0, 16.0, s))).toFloat()
        // A covered Sun casts no glow of its own; near totality the light comes from all round
        // the horizon instead, from sunlit air outside the Moon's shadow.
        val uncovered = 1f - eclipseDark
        val glow = (exp(-ang / 28.0) * low).toFloat() * (0.55f + 0.45f * f) * uncovered
        val warm = Colors.mix(Colors.rgb(255, 120, 50), Colors.rgb(255, 200, 150), smoothstep(-6.0, 6.0, s).toFloat())
        r += Colors.red(warm) * glow * 0.75f; g += Colors.green(warm) * glow * 0.75f; b += Colors.blue(warm) * glow * 0.75f
        // Broad brightening around the Sun in daytime; the tight halo is drawn as a glow.
        val day = smoothstep(-2.0, 8.0, s).toFloat()
        val halo = (exp(-ang / 40.0)).toFloat() * day * uncovered
        r += 60 * halo; g += 62 * halo; b += 50 * halo
        if (eclipseDark > 0f) {
            val ring = eclipseDark * f.pow(4f) * ECLIPSE_RING
            r += 235 * ring; g += 150 * ring; b += 92 * ring
        }

        // Moonlight and light pollution at night.
        val night = 1f - smoothstep(-16.0, -6.0, s).toFloat()
        val moon = snap.moon
        if (moon.altitudeDeg > 0) {
            val mk = (moon.phaseFraction * moonLight * sin(moon.altitudeDeg.toRad())).toFloat() * night
            val mAng = Math.toDegrees(acos((h dot moon.hor).coerceIn(-1.0, 1.0)))
            val near = exp(-mAng / 20.0).toFloat()
            r += mk * (10 + 26 * near); g += mk * (16 + 30 * near); b += mk * (30 + 38 * near)
        }
        val lp = (settings.bortle - 1) / 8f * night
        r += lp * (22 + 40 * f); g += lp * (18 + 26 * f); b += lp * (16 + 14 * f)
        return Colors.rgb(r.roundToInt(), g.roundToInt(), b.roundToInt())
    }

    private fun drawAtmosphere(p: Painter, proj: Projection, snap: SkySnapshot, settings: SkySettings) {
        // Through a see-through ground the sky's colours carry on down to the nadir.
        val alts = if (settings.ground && settings.hidesBelowHorizon) ATMOSPHERE_ALTS else ATMOSPHERE_ALTS_FULL
        val cols = 36
        val nodeX = FloatArray(alts.size * cols)
        val nodeY = FloatArray(alts.size * cols)
        val nodeZ = DoubleArray(alts.size * cols)
        val nodeOk = BooleanArray(alts.size * cols)
        val nodeC = IntArray(alts.size * cols)
        for (r in alts.indices) for (c in 0 until cols) {
            val n = r * cols + c
            val h = horizontalVector(c * 360.0 / cols, alts[r])
            nodeOk[n] = proj.projectHor(h.x, h.y, h.z)
            nodeX[n] = proj.sx.toFloat(); nodeY[n] = proj.sy.toFloat(); nodeZ[n] = proj.depth
            nodeC[n] = skyColor(h, snap, settings)
        }
        beginTriangles()
        for (r in 0 until alts.size - 1) for (c in 0 until cols) {
            val a = r * cols + c
            val b = r * cols + (c + 1) % cols
            val e = (r + 1) * cols + (c + 1) % cols
            val f = (r + 1) * cols + c
            if (!(nodeOk[a] && nodeOk[b] && nodeOk[e] && nodeOk[f])) continue
            if (max(max(nodeZ[a], nodeZ[b]), max(nodeZ[e], nodeZ[f])) < proj.cosLimit - 0.1) continue
            if (min(min(nodeZ[a], nodeZ[b]), min(nodeZ[e], nodeZ[f])) < -0.85) continue
            addTri(nodeX[a], nodeY[a], nodeC[a], nodeX[b], nodeY[b], nodeC[b], nodeX[e], nodeY[e], nodeC[e])
            addTri(nodeX[a], nodeY[a], nodeC[a], nodeX[e], nodeY[e], nodeC[e], nodeX[f], nodeY[f], nodeC[f])
        }
        flushTriangles(p)
    }

    // ------------------------------------------------------------------ Milky Way

    private fun drawMilkyWay(p: Painter, proj: Projection, m: DoubleArray, visibility: Float, atmosphere: Boolean) {
        val nodes = mwNodes
        for (i in mwUsed) {
            val x = nodes[i * 3].toDouble(); val y = nodes[i * 3 + 1].toDouble(); val z = nodes[i * 3 + 2].toDouble()
            val hx = m[0] * x + m[1] * y + m[2] * z
            val hy = m[3] * x + m[4] * y + m[5] * z
            val hz = m[6] * x + m[7] * y + m[8] * z
            val ok = proj.projectHor(hx, hy, hz) && proj.depth > -0.8
            mwOk[i] = ok && proj.depth > proj.cosLimit - 0.08
            mwScreen[i * 2] = proj.sx.toFloat(); mwScreen[i * 2 + 1] = proj.sy.toFloat()
            // Extinction dims the band toward the horizon, as it does the stars.
            mwFade[i] = if (atmosphere) 0.3f + 0.7f * smoothstepF(-0.02f, 0.3f, hz.toFloat()) else 1f
        }
        beginTriangles()
        val cells = mwCells
        // A brighter sky first drowns the faint outskirts, then the star clouds themselves.
        val vis = visibility.pow(1.6f)
        mwFloor = 0.05f * (1f - visibility)
        var k = 0
        while (k < cells.size) {
            val a = cells[k]; val b = cells[k + 1]; val e = cells[k + 2]; val f = cells[k + 3]
            k += 4
            if (!(mwOk[a] || mwOk[b] || mwOk[e] || mwOk[f])) continue
            if (!(okLoose(proj, a) && okLoose(proj, b) && okLoose(proj, e) && okLoose(proj, f))) continue
            val ca = mwVertex(a, vis); val cb = mwVertex(b, vis)
            val ce = mwVertex(e, vis); val cf = mwVertex(f, vis)
            addTri(mwScreen[a * 2], mwScreen[a * 2 + 1], ca, mwScreen[b * 2], mwScreen[b * 2 + 1], cb, mwScreen[e * 2], mwScreen[e * 2 + 1], ce)
            addTri(mwScreen[a * 2], mwScreen[a * 2 + 1], ca, mwScreen[e * 2], mwScreen[e * 2 + 1], ce, mwScreen[f * 2], mwScreen[f * 2 + 1], cf)
        }
        flushTriangles(p)
    }

    private var mwFloor = 0f

    private fun mwVertex(i: Int, vis: Float): Int {
        val a = (mwAlpha[i] - mwFloor) * mwFade[i] * vis
        return (mwBase[i] and 0x00ffffff) or ((a * 255f).toInt().coerceIn(0, 255) shl 24)
    }

    /** A node far behind the viewer would stretch its cell across the screen; skip those cells. */
    private fun okLoose(proj: Projection, i: Int): Boolean {
        val x = mwScreen[i * 2]; val y = mwScreen[i * 2 + 1]
        val lim = 4f * max(proj.width, proj.height)
        return abs(x - proj.cx) < lim && abs(y - proj.cy) < lim
    }

    /**
     * Colour and opacity of the Milky Way at full visibility. [i] is the map brightness (0..1),
     * [toCentre] is 1 toward the galactic centre and 0 toward the anticentre, [diffuse] the
     * smooth glow of the galactic plane. Faint outskirts stay a thin veil; the star clouds
     * rise steeply above them so the structure and the dark lanes read clearly.
     */
    private fun mwColor(i: Float, toCentre: Float, diffuse: Float): Pair<Int, Float> {
        // The map's outer contour sits near 0.2; the brightest star clouds reach 1.
        val veil = 0.075f * smoothstepF(0.02f, 0.2f, i)
        val cloud = ((i - 0.2f) / 0.8f).coerceIn(0f, 1f).pow(1.1f) * 0.44f
        val a = (veil + cloud + 0.05f * diffuse).coerceIn(0f, 0.6f)
        // Old bulge stars are yellower; the outer disc and the anticentre look cooler.
        val cool = Colors.rgb(172, 186, 226)
        val warm = Colors.rgb(238, 224, 200)
        val warmth = (0.15f + 0.5f * toCentre + 0.3f * i).coerceIn(0f, 1f)
        return Colors.mix(cool, warm, warmth) to a
    }

    // ------------------------------------------------------------------ stars

    /** Core radius of a star in pixels for [delta] magnitudes above the limit, before scaling. */
    private fun coreRadius(delta: Float): Float {
        // Flux relative to the faintest visible star, compressed by a fifth power the way the
        // apparent size of a blurred point source grows with its brightness.
        val rel = 10f.pow(0.4f * delta.coerceIn(0f, 11f))
        return min(CORE_R0 + CORE_R1 * (rel.pow(0.2f) - 1f), CORE_MAX)
    }

    /** Magnitudes added to a star's size range when the sky is brighter than a dark site. */
    private fun sizeLift(lm: Double): Float = (0.5 * (DARK_LM - lm)).coerceIn(0.0, 5.0).toFloat()

    private fun drawStars(p: Painter, proj: Projection, m: DoubleArray, settings: SkySettings, lm: Double, fov: Double, d: Float, utcMillis: Long) {
        resetBuckets()
        glowCount = 0
        val xyz = stars.xyz
        val hideBelow = settings.hidesBelowHorizon
        val extinction = settings.atmosphere
        // Deep in, only a handful of stars fill the screen, so all of them get a label.
        val nameLimit = if (fov < StarCatalog.HIP_FOV) 99.0
            else (1.6 + 2.6 * log10((90.0 / fov).coerceAtLeast(1.0))).coerceAtMost(6.5)
        val zoomBoost = if (fov < 60.0) (1.0 + 0.35 * kotlin.math.log2(60.0 / fov)).coerceAtMost(2.3).toFloat() else 1f
        val scale = settings.starScale * d * zoomBoost
        starPixelScale = scale
        val ab = abX; val bb = abY; val cb = abZ
        val cull = proj.cosLimit - 0.01
        val twinkle = settings.twinkle && settings.atmosphere
        val tSec = (utcMillis % 86_400_000L) / 1000.0
        val lmF = lm.toFloat()
        val lift = sizeLift(lm)
        for (i in 0 until stars.size) {
            val mag0 = stars.mag[i]
            if (mag0 > lm) break
            var x = xyz[i * 3] + ab; var y = xyz[i * 3 + 1] + bb; var z = xyz[i * 3 + 2] + cb
            val inv = 1.0 / sqrt(x * x + y * y + z * z)
            x *= inv; y *= inv; z *= inv
            var hx = m[0] * x + m[1] * y + m[2] * z
            var hy = m[3] * x + m[4] * y + m[5] * z
            var hz = m[6] * x + m[7] * y + m[8] * z
            if (hideBelow && hz < -0.012) continue
            if (proj.f0 * hx + proj.f1 * hy + proj.f2 * hz < cull) continue
            Refraction.apply(hx, hy, hz); hx = Refraction.x; hy = Refraction.y; hz = Refraction.z
            if (hz < sceneryMaxSin && behindScenery(hx, hy, hz)) continue
            var mag = mag0.toDouble()
            if (extinction && hz < 0.6 && hz > 0) mag += 0.25 * (min(1.0 / max(hz, 0.025), 40.0) - 1.0)
            var bv = stars.colorIndex[i]
            if (twinkle && hz < TWINKLE_SIN_ALT && hz > -0.01) {
                // Scintillation grows with airmass; two incommensurate tones per star keep it irregular.
                val k = (1.0 - hz / TWINKLE_SIN_ALT).coerceIn(0.0, 1.0)
                val ph = (i * 0.6180339887) % 1.0 * 2 * Math.PI
                val w = sin(tSec * 7.3 + ph) * 0.6 + sin(tSec * 17.9 + ph * 2.7) * 0.4
                mag += 0.6 * k * w
                if (mag0 < 2.0) bv += (0.4 * k * sin(tSec * 11.1 + ph * 1.9)).toFloat()
            }
            if (mag > lm) continue
            if (!proj.projectHor(hx, hy, hz) || proj.depth < proj.cosLimit) continue
            val sx = proj.sx.toFloat(); val sy = proj.sy.toFloat()
            if (!proj.isOnScreen(proj.sx, proj.sy, 20.0)) continue
            val delta = lmF - mag.toFloat()
            // Fade in over the last magnitude above the limit so zooming never pops stars in.
            val fade = smoothstepF(0f, FADE_MAG, delta)
            if (fade < 0.04f) continue
            // Size and colour follow the brightness above the limit, but a bright sky does not
            // shrink a star as much as it hides faint ones, so part of the lost range comes back.
            val sd = delta + lift
            val core = coreRadius(sd) * scale
            // The eye sees colour only in brighter stars: desaturate faint ones toward white.
            val sat = 0.15f + 1.1f * smoothstepF(1.0f, 5.5f, sd)
            val colorIdx = colorBucket(NEUTRAL_BV + (bv - NEUTRAL_BV) * sat).toInt()
            addStar(LAYER_CORE, sx, sy, core, colorIdx, fade)
            if (core > 1.3f * scale) {
                // A soft shoulder fading out from the core and a small white-hot centre, so
                // bright stars look intense rather than like flat discs.
                val k = smoothstepF(1.3f, 2.2f, core / scale)
                addGlow(sx, sy, core * 3.0f, colorIdx, (0.25f + 0.35f * k) * fade)
                addStar(LAYER_HOT, sx, sy, core * 0.45f, colorBucket(NEUTRAL_BV + (bv - NEUTRAL_BV) * 0.5f).toInt(), fade)
            }
            if (mag0 < HALO_MAG && sd > 3.2f) {
                // Wide halo for the brightest stars: light scattered in the eye and the air.
                val strength = smoothstepF(3.2f, 8.5f, sd)
                val rel = 10f.pow(0.4f * sd.coerceIn(0f, 12f))
                addGlow(sx, sy, scale * HALO_R * rel.pow(0.17f), colorIdx, 0.08f + 0.42f * strength)
            }
            picks += PickTarget(sx, sy, max(core, 2f * d), SkyObjectRef.Star(i), if (mag < 2) 2 else if (mag < 4) 1 else 0)
            if (settings.starNames && mag < nameLimit) {
                val name = stars.labelFor(i, fov)
                if (name != null) labels += LabelRequest(name, sx + core + 3 * d, sy + 4 * d, 11f * d,
                    Colors.STAR_LABEL, -1, LabelRequest.PRIO_STAR - mag.toFloat())
            }
        }
        // Halos go under the star cores.
        for (g in 0 until glowCount) {
            val c = palette[glowColor[g]]
            p.glow(glowXY[g * 3], glowXY[g * 3 + 1], glowXY[g * 3 + 2], Colors.withAlpha(c, glowAlpha[g]))
        }
        flushStars(p)
    }

    // Bright-star halos collected during the star pass.
    private var glowXY = FloatArray(3 * 256)
    private var glowColor = IntArray(256)
    private var glowAlpha = FloatArray(256)
    private var glowCount = 0
    /** Pixels per unit of star radius in the current frame; planets reuse it. */
    private var starPixelScale = 1f

    private fun addGlow(x: Float, y: Float, radius: Float, colorIdx: Int, alpha: Float) {
        if (glowCount == glowColor.size) {
            glowXY = glowXY.copyOf(glowXY.size * 2); glowColor = glowColor.copyOf(glowColor.size * 2); glowAlpha = glowAlpha.copyOf(glowAlpha.size * 2)
        }
        glowXY[glowCount * 3] = x; glowXY[glowCount * 3 + 1] = y; glowXY[glowCount * 3 + 2] = radius
        glowColor[glowCount] = colorIdx
        // Quantised alpha keeps the number of distinct glow colours small (Android caches filters).
        glowAlpha[glowCount] = (alpha.coerceIn(0f, 1f) * 16f).roundToInt() / 16f
        glowCount++
    }

    private fun resetBuckets() {
        for (k in 0 until activeCount) bucketCount[activeBuckets[k]] = 0
        activeCount = 0
    }

    private fun sizeIndex(radius: Float): Int {
        val idx = if (radius <= 6f) (radius * 4f).roundToInt() else 24 + ((radius - 6f) * 1.5f).roundToInt()
        return idx.coerceIn(1, SIZE_BUCKETS - 1)
    }

    private fun sizeOf(idx: Int): Float = if (idx <= 24) idx / 4f else 6f + (idx - 24) / 1.5f

    private fun addStar(layer: Int, x: Float, y: Float, radius: Float, colorIdx: Int, alpha: Float) {
        val sizeIdx = sizeIndex(radius)
        val alphaIdx = (alpha * (ALPHA_BUCKETS - 1)).roundToInt().coerceIn(1, ALPHA_BUCKETS - 1)
        val key = ((layer * SIZE_BUCKETS + sizeIdx) * COLOR_BUCKETS + colorIdx) * ALPHA_BUCKETS + alphaIdx
        var arr = bucketXY[key]
        if (arr == null) { arr = FloatArray(64); bucketXY[key] = arr }
        val c = bucketCount[key]
        if (c == 0) activeBuckets[activeCount++] = key
        if (c * 2 + 2 > arr.size) { arr = arr.copyOf(arr.size * 2); bucketXY[key] = arr }
        arr[c * 2] = x; arr[c * 2 + 1] = y
        bucketCount[key] = c + 1
    }

    private fun flushStars(p: Painter) {
        // Cores, then hot centres; within a layer small stars first.
        activeBuckets.sort(0, activeCount)
        for (k in 0 until activeCount) {
            val key = activeBuckets[k]
            val alphaIdx = key % ALPHA_BUCKETS
            val colorIdx = (key / ALPHA_BUCKETS) % COLOR_BUCKETS
            val sizeIdx = (key / ALPHA_BUCKETS / COLOR_BUCKETS) % SIZE_BUCKETS
            val alpha = alphaIdx.toFloat() / (ALPHA_BUCKETS - 1)
            val color = Colors.withAlpha(palette[colorIdx], alpha)
            p.points(bucketXY[key]!!, bucketCount[key], sizeOf(sizeIdx) * 2f, color)
        }
    }

    // ------------------------------------------------------------------ Solar System

    private fun drawSolarSystem(p: Painter, proj: Projection, snap: SkySnapshot, settings: SkySettings, lm: Double, d: Float) {
        // Draw far bodies first so the Moon passes in front of planets and the Sun.
        val order = snap.bodies.sortedByDescending { it.distanceAu }
        beadK = 0f
        for (b in order) {
            val h = b.hor
            if (settings.hidesBelowHorizon && h.z < -0.02 && b.def != SolarBody.SUN && b.def != SolarBody.MOON) continue
            // Behind hills or buildings: planets vanish; the Sun and Moon are still drawn (the
            // scenery covers their disks, their glow shows over it) but lose their labels.
            val hidden = h.z < sceneryMaxSin && behindScenery(h.x, h.y, h.z)
            if (hidden && b.def != SolarBody.SUN && b.def != SolarBody.MOON) continue
            if (b.def.isPlanet && b.magnitude > lm + 0.5 && proj.fovDeg > 3.0) continue
            val bigGlow = b.def == SolarBody.SUN || b.def == SolarBody.MOON
            if (!proj.projectHor(h.x, h.y, h.z) || proj.depth < proj.cosLimit - (if (bigGlow) 0.35 else 0.0)) continue
            val x = proj.sx.toFloat(); val y = proj.sy.toFloat()
            val realR = (b.angularRadiusDeg * proj.pixelsPerDegree).toFloat()
            // A set Sun or Moon still lights the sky a little, but its halo must not float above the hills.
            val horizonFade = if (settings.hidesBelowHorizon) smoothstep(-4.0, 0.3, b.altitudeDeg).toFloat() else 1f
            when (b.def) {
                SolarBody.SUN -> {
                    val r = max(realR, 9f * d)
                    // The glare comes from whatever photosphere the Moon leaves uncovered.
                    val obs = snap.solarObscuration.toFloat()
                    val glare = (1f - obs).coerceIn(0f, 1f).pow(0.18f)
                    if (settings.atmosphere) {
                        val day = smoothstep(-4.0, 10.0, skyAlt).toFloat()
                        p.glow(x, y, (25.0 * proj.pixelsPerDegree).toFloat(), Colors.argb((150 * day * horizonFade * glare).roundToInt(), 235, 240, 250))
                    }
                    if (glare > 0.01f) {
                        val k = sqrt(glare)
                        p.glow(x, y, r * (1.6f + 7.4f * glare), Colors.argb((110 * horizonFade * k).roundToInt(), 255, 236, 190))
                        p.glow(x, y, r * (1.2f + 1.4f * glare), Colors.argb((200 * horizonFade * k).roundToInt(), 255, 248, 225))
                    }
                    val corona = smoothstep(0.99, 0.9995, obs.toDouble()).toFloat() * max(horizonFade, 0.15f)
                    if (corona > 0f) drawCorona(p, proj, snap, b, x, y, r, corona)
                    p.circle(x, y, r, Colors.rgb(255, 252, 238), true)
                    if (obs > 0.9f && obs < 1f) drawLastLight(p, proj, snap, b, x, y, r, obs, horizonFade)
                    // A disk drawn larger than life (wide views) scales the Moon's offset with it,
                    // so the two disks overlap as they really do.
                    sunDrawn = true; sunSX = x; sunSY = y
                    sunScale = if (realR > 0f) r / realR else 1f
                    if (!hidden) addBodyPick(b, x, y, r)
                }
                SolarBody.MOON -> {
                    var mx = x; var my = y
                    var r = max(realR, 9f * d)
                    val sun = snap.sun
                    // In front of the Sun the Moon is a black disk with no glow of its own.
                    val onSun = snap.sunMoonSeparationDeg < (sun.angularRadiusDeg + b.angularRadiusDeg) * 1.02
                    if (onSun && sunDrawn && sunScale > 1f) {
                        mx = sunSX + (x - sunSX) * sunScale; my = sunSY + (y - sunSY) * sunScale
                        r = max(realR * sunScale, r)
                    }
                    val sunAngle = screenAngleToward(proj, h, sun.hor)
                    if (settings.atmosphere && !onSun) {
                        val k = moonLight.pow(0.3).toFloat()
                        p.glow(mx, my, r * 5f, Colors.argb(((70 * b.phaseFraction + 10) * horizonFade * k).roundToInt(), 200, 215, 240))
                    }
                    if (r * 2 >= 12f && BodySurface.isReady) drawMoonSurface(p, proj, snap, b, mx, my, r, sunAngle, onSun)
                    else if (onSun) p.circle(mx, my, r, Colors.rgb(0, 0, 0), true)
                    else {
                        val lit = if (moonLight < 0.98) eclipsedMoonColor() else Colors.rgb(236, 234, 224)
                        drawPhaseDisk(p, mx, my, r, sunAngle, b.phaseAngleDeg, lit, Colors.argb(235, 34, 36, 44))
                    }
                    if (!hidden) addBodyPick(b, mx, my, r)
                }
                else -> drawPlanet(p, proj, snap, b, x, y, realR, lm, d)
            }
            if (settings.planetLabels && !hidden) {
                var r = max(realR, if (b.def == SolarBody.SUN || b.def == SolarBody.MOON) 9f * d else 3f * d)
                if (b.def == SolarBody.SATURN && realR > 3f * d) r = realR * 2.3f
                labels += LabelRequest(b.def.displayName, x + r + 4 * d, y + 4 * d + (if (b.def == SolarBody.MOON) r * 0.6f else 0f),
                    12f * d, Colors.PLANET_LABEL, -1, LabelRequest.PRIO_PLANET, bold = true)
            }
        }
        drawBead(p)
    }

    private fun addBodyPick(b: BodyState, x: Float, y: Float, r: Float) {
        picks += PickTarget(x, y, r, SkyObjectRef.Planet(b.def), 4)
    }

    private fun drawPlanet(p: Painter, proj: Projection, snap: SkySnapshot, b: BodyState, x: Float, y: Float, realR: Float, lm: Double, d: Float) {
        val delta = (lm - b.magnitude).toFloat().coerceAtLeast(0.4f) + sizeLift(lm)
        // Same point-spread model as the stars, a touch larger: planets shine steadily and
        // read as the brightest points in the sky.
        val scale = max(starPixelScale, d)
        val dotR = (coreRadius(delta) * 1.12f * scale).coerceIn(1.2f * d, 5.5f * d)
        val color = b.def.color
        if (realR < dotR * 0.9f) {
            val strength = smoothstepF(2.5f, 9f, delta)
            if (strength > 0f) {
                val rel = 10f.pow(0.4f * delta.coerceIn(0f, 12f))
                p.glow(x, y, scale * HALO_R * 1.1f * rel.pow(0.17f), Colors.withAlpha(color, 0.08f + 0.30f * strength))
            }
            p.glow(x, y, dotR * 3f, Colors.withAlpha(color, 0.55f))
            p.circle(x, y, dotR, color, true)
            if (dotR > 1.6f * d) p.circle(x, y, dotR * 0.5f, Colors.mix(color, Colors.rgb(255, 255, 250), 0.65f), true)
        } else {
            val r = realR
            if (b.def == SolarBody.SATURN) drawSaturnRings(p, proj, b, x, y, r, back = true)
            val kind = PlanetKind.of(b.def)
            if (kind != null && r * 2 >= 7f && BodySurface.isReady) {
                drawPlanetSurface(p, proj, snap, b, kind, x, y, r)
            } else if (b.def == SolarBody.MERCURY || b.def == SolarBody.VENUS || b.def == SolarBody.MARS) {
                drawPhaseDisk(p, x, y, r, screenAngleToward(proj, b.hor, snap.sun.hor), b.phaseAngleDeg, color, Colors.argb(200, 20, 20, 24))
            } else {
                p.circle(x, y, r, color, true)
            }
            if (b.def == SolarBody.SATURN) drawSaturnRings(p, proj, b, x, y, r, back = false)
        }
        addBodyPick(b, x, y, max(dotR, realR))
        if (b.def == SolarBody.JUPITER && proj.fovDeg < 6.0) drawJovianMoons(p, proj, snap, b, d)
    }

    // ------------------------------------------------------------------ textured disks

    private class SurfaceCache(var key: Long = Long.MIN_VALUE, var size: Int = 0, var pixels: IntArray = IntArray(0), var version: Int = 0)
    private val surfaces = HashMap<SolarBody, SurfaceCache>()

    private fun quant(v: Double, step: Double) = Math.round(v / step)

    private fun surfaceKey(vararg parts: Long): Long {
        var h = 1125899906842597L
        for (x in parts) h = 31 * h + x
        return h
    }

    /**
     * Images are rendered with the body's north pointing up and turned on screen afterwards, and
     * their size snaps to steps 12% apart. Panning and zooming then reuse the same image.
     */
    private fun surfaceSize(r: Float, max: Int): Int {
        val want = kotlin.math.ceil(r * 2.0).coerceIn(8.0, max.toDouble())
        val step = kotlin.math.ceil(ln(want / 8.0) / ln(1.12))
        return (8.0 * 1.12.pow(step)).roundToInt().coerceIn(8, max)
    }

    private fun cachedSurface(body: SolarBody, size: Int, key: Long, render: (IntArray) -> IntArray): SurfaceCache {
        val c = surfaces.getOrPut(body) { SurfaceCache() }
        if (c.key == key && c.size == size) return c
        if (c.pixels.size < size * size) c.pixels = IntArray(size * size)
        c.pixels = render(c.pixels)
        c.key = key; c.size = size; c.version = nextImageVersion()
        return c
    }

    private val northUp = -Math.PI / 2

    /**
     * One counter for every image this renderer hands out (Moon, planets, deep sky), so a
     * version is never reused: a painter that kept an old copy in a slot always re-uploads.
     */
    private var imageVersion = 0
    private fun nextImageVersion(): Int = ++imageVersion

    private fun drawMoonSurface(p: Painter, proj: Projection, snap: SkySnapshot, b: BodyState, x: Float, y: Float, r: Float, sunAngle: Double, onSun: Boolean) {
        val size = surfaceSize(r, 320)
        val axis = snap.axis(b.def.body)
        val north = poleScreenAngle(proj, b, axis.ra * 15.0, axis.dec) { snap.toHorizontal(it, withAberration = false) }
        val lib = snap.moonLibration
        val sky = lastFrame.skyBrightness
        // Against the Sun the night side must stay black: no earthshine and no daylight through it.
        val earthshine = if (onSun) 0f else ((1 - b.phaseFraction).pow(1.5) * (1 - sky)).toFloat()
        val darkAlpha = if (onSun) 1f else (1f - sky * 0.95f).coerceIn(0f, 1f)
        val sunRel = sunAngle - north + northUp
        // Earth's shadow, in Moon radii in the image frame (north up), when the Moon is in it.
        var shX = 0.0; var shY = 0.0; var shU = 0.0; var shP = 0.0; var shGain = 0.0
        val shadow = if (b.phaseAngleDeg < ECLIPSE_PHASE_DEG) snap.lunarShadow else null
        if (shadow != null && shadow.active) {
            val m = shadow.moonRadiusDeg
            val phi = tangentScreenAngle(proj, snap, b, shadow.towardShadow) - north + northUp
            val dist = shadow.separationDeg / m
            shX = dist * cos(phi); shY = dist * sin(phi)
            shU = shadow.umbraRadiusDeg / m; shP = shadow.penumbraRadiusDeg / m
            // The eye adapts to a fully eclipsed Moon; next to a sunlit part the umbra looks much darker.
            val outside = ((shadow.separationDeg + m - shadow.umbraRadiusDeg) / (2 * m)).coerceIn(0.0, 1.0)
            shGain = 1.0 - 0.72 * smoothstep(0.0, 0.3, outside)
        }
        val key = surfaceKey(size.toLong(), quant(sunRel, 0.01), quant(b.phaseAngleDeg, 0.25),
            quant(lib.elat, 0.1), quant(lib.elon, 0.1), quant(earthshine.toDouble(), 0.02), quant(darkAlpha.toDouble(), 0.05),
            quant(shX, 0.005), quant(shY, 0.005), quant(shU, 0.005), quant(shP, 0.005), quant(shGain, 0.02))
        val c = cachedSurface(b.def, size, key) { out ->
            val px = BodySurface.renderMoon(size, BodySurface.sunDirection(sunRel, b.phaseAngleDeg), lib.elat, lib.elon, northUp,
                earthshine, darkAlpha, out)
            if (shP > 0.0) BodySurface.shadeLunarEclipse(px, size, shX, shY, shU, shP, shGain)
            px
        }
        p.image(c.pixels, size, x, y, r * 2f, Math.toDegrees(north - northUp).toFloat(), b.def.ordinal, c.version)
    }

    private fun drawPlanetSurface(p: Painter, proj: Projection, snap: SkySnapshot, b: BodyState, kind: PlanetKind, x: Float, y: Float, r: Float) {
        val size = surfaceSize(r, 256)
        val sunAngle = screenAngleToward(proj, b.hor, snap.sun.hor)
        val north = poleScreenAngle(proj, b, kind.poleRaDeg, kind.poleDecDeg) { snap.toHorizontal(it, withAberration = false) }
        val phaseAware = kind != PlanetKind.URANUS && kind != PlanetKind.NEPTUNE
        var meridian = 0.0
        if (kind == PlanetKind.JUPITER) {
            val axis = snap.axis(b.def.body)
            // We see Jupiter as it was when the light left, about 35 to 50 minutes earlier.
            val emitted = snap.time.tt - b.distanceAu * 0.0057755183
            meridian = BodySurface.subObserverPoint(axis.ra * 15.0, axis.dec, BodySurface.jupiterSystemIISpinDeg(emitted), -b.eqj)[1]
        }
        // Astronomy Engine's ringTilt has the opposite sign to the usual B (north face toward us > 0).
        val subLat = if (kind == PlanetKind.SATURN) -b.ringTiltDeg else 0.0
        val sunRel = sunAngle - north + northUp
        val key = surfaceKey(size.toLong(), quant(sunRel, 0.02), quant(b.phaseAngleDeg, 0.5), quant(meridian, 1.0), quant(subLat, 0.2))
        val c = cachedSurface(b.def, size, key) { out ->
            BodySurface.renderPlanet(kind, size, BodySurface.sunDirection(sunRel, b.phaseAngleDeg), northUp, phaseAware,
                centralMeridianDeg = meridian, subObserverLatDeg = subLat, out = out)
        }
        p.image(c.pixels, size, x, y, r * 2f, Math.toDegrees(north - northUp).toFloat(), b.def.ordinal, c.version)
    }

    private fun drawJovianMoons(p: Painter, proj: Projection, snap: SkySnapshot, jupiter: BodyState, d: Float) {
        val jv = jupiter.eqj * jupiter.distanceAu
        for (moon in snap.jupiterMoons) {
            val v = (jv + moon.eqj).normalized()
            val h = snap.toHorizontal(v, withAberration = false)
            if (!proj.projectHor(h.x, h.y, h.z)) continue
            val x = proj.sx.toFloat(); val y = proj.sy.toFloat()
            p.circle(x, y, 1.8f * d, Colors.rgb(235, 228, 210), true)
            labels += LabelRequest(moon.name, x, y - 5 * d, 9.5f * d, Colors.argb(200, 220, 210, 190), 0, LabelRequest.PRIO_PLANET - 1, centered = true)
        }
    }

    private fun poleScreenAngle(proj: Projection, body: BodyState, poleRaDeg: Double, poleDecDeg: Double, snapToHor: (Vec3) -> Vec3): Double {
        val pole = Vec3.fromSpherical(poleRaDeg.toRad(), poleDecDeg.toRad())
        val towardPole = (body.eqj + (pole - body.eqj * (pole dot body.eqj)) * 0.002).normalized()
        val h0 = body.hor
        val h1 = snapToHor(towardPole)
        if (!proj.projectHor(h0.x, h0.y, h0.z)) return 0.0
        val x0 = proj.sx; val y0 = proj.sy
        if (!proj.projectHor(h1.x, h1.y, h1.z)) return 0.0
        return atan2(proj.sy - y0, proj.sx - x0)
    }

    private fun drawSaturnRings(p: Painter, proj: Projection, b: BodyState, x: Float, y: Float, r: Float, back: Boolean) {
        val snap = currentSnapForRings ?: return
        val pole = poleScreenAngle(proj, b, 40.589, 83.537) { snap.toHorizontal(it, withAberration = false) }
        val tilt = abs(sin(b.ringTiltDeg.toRad())).toFloat().coerceAtLeast(0.03f)
        val rot = Math.toDegrees(pole).toFloat() + 90f
        val ringColor = if (back) Colors.argb(140, 200, 185, 150) else Colors.argb(210, 225, 210, 170)
        if (back) {
            // Whole rings first; the globe drawn next hides the part behind it.
            p.ellipse(x, y, r * 2.25f, r * 2.25f * tilt, rot, ringColor, false, max(1f, r * 0.35f))
            p.ellipse(x, y, r * 1.75f, r * 1.75f * tilt, rot, Colors.argb(120, 190, 175, 140), false, max(1f, r * 0.25f))
            return
        }
        // Then only the near half again, on top of the globe. With the north face toward us
        // (positive tilt) the near half lies on the side away from the north pole.
        // Astronomy Engine's ringTilt has the opposite sign to the usual B (north face toward us > 0).
        val side = if (-b.ringTiltDeg >= 0) -1.0 else 1.0
        val major = Math.toRadians(rot.toDouble())
        val mx = cos(major); val my = sin(major)
        val nx = -my; val ny = mx                    // ring minor axis direction on screen
        // Make "minor axis" point toward the pole so [side] picks the right half.
        val flip = if (nx * cos(pole) + ny * sin(pole) >= 0) 1.0 else -1.0
        for ((radius, color, width) in listOf(Triple(2.25f, ringColor, r * 0.35f), Triple(1.75f, Colors.argb(150, 190, 175, 140), r * 0.25f))) {
            val steps = 48
            val buf = FloatArray(steps * 4)
            var n = 0
            var px = 0f; var py = 0f
            for (k in 0..steps) {
                val t = Math.PI * k / steps
                val u = cos(t) * radius * r
                val v = sin(t) * radius * r * tilt * side * flip
                val qx = (x + mx * u + nx * v).toFloat(); val qy = (y + my * u + ny * v).toFloat()
                if (k > 0) { buf[n++] = px; buf[n++] = py; buf[n++] = qx; buf[n++] = qy }
                px = qx; py = qy
            }
            p.lines(buf, n, color, max(1f, width))
        }
    }

    private var currentSnapForRings: SkySnapshot? = null
    private var abX = 0.0
    private var abY = 0.0
    private var abZ = 0.0

    /** Screen angle (radians) from body [h] toward [target], both horizontal unit vectors. */
    /** Screen angle of the J2000 tangent direction [t] at body [b] (topocentric), radians. */
    private fun tangentScreenAngle(proj: Projection, snap: SkySnapshot, b: BodyState, t: Vec3): Double {
        val h0 = b.hor
        val h1 = snap.toHorizontal((b.eqj + t * 0.002).normalized(), withAberration = false)
        if (!proj.projectHor(h0.x, h0.y, h0.z)) return 0.0
        val x0 = proj.sx; val y0 = proj.sy
        if (!proj.projectHor(h1.x, h1.y, h1.z)) return 0.0
        return atan2(proj.sy - y0, proj.sx - x0)
    }

    // ------------------------------------------------------------------ eclipses

    /** Sun altitude the sky is lit as if from, after a solar eclipse dims the Sun. */
    private var skyAlt = 0.0
    /** 0 normally, rising to 1 at totality: the Sun's own glow gives way to light from the horizon. */
    private var eclipseDark = 0f
    /** The Moon's brightness as a fraction of normal; below 1 during a lunar eclipse. */
    private var moonLight = 1.0
    private var sunDrawn = false
    private var sunSX = 0f
    private var sunSY = 0f
    private var sunScale = 1f

    private fun updateEclipseState(snap: SkySnapshot) {
        val alt = snap.sunAltitude
        val obs = snap.solarObscuration
        skyAlt = if (obs > 0.0) eclipsedSkyAltitude(alt, obs) else alt
        // Only the last fraction of a percent: at 99% the sky is still bright twilight blue.
        eclipseDark = (smoothstep(0.995, 1.0, obs) * smoothstep(-6.0, 0.0, alt)).toFloat()
        moonLight = if (snap.moon.phaseAngleDeg < ECLIPSE_PHASE_DEG) snap.lunarShadow.moonLightFactor else 1.0
        sunDrawn = false
    }

    /**
     * The sky's brightness falls with the uncovered part of the Sun. Zenith luminance against Sun
     * altitude ([SKY_LOG_LUM]) turns that drop into the altitude of an uneclipsed Sun that would
     * light the sky as dimly, which drives the sky colours, the landscape and the faintest stars.
     */
    private fun eclipsedSkyAltitude(alt: Double, obscuration: Double): Double {
        // Light scattered in from outside the shadow and the corona keep totality near deep civil twilight.
        val remaining = max(1.0 - obscuration, 3e-4)
        val lum = tableInterp(SKY_ALTS, SKY_LOG_LUM, alt) + log10(remaining)
        return min(alt, tableInterp(SKY_LOG_LUM, SKY_ALTS, lum))
    }

    private fun tableInterp(xs: DoubleArray, ys: DoubleArray, x: Double): Double {
        if (x <= xs[0]) return ys[0]
        for (i in 0 until xs.size - 1) {
            if (x <= xs[i + 1]) return ys[i] + (ys[i + 1] - ys[i]) * (x - xs[i]) / (xs[i + 1] - xs[i])
        }
        return ys[ys.size - 1]
    }

    /** Average colour of an eclipsed Moon for the small fallback disk. */
    private fun eclipsedMoonColor(): Int {
        val k = moonLight.coerceIn(0.0, 1.0)
        // Perceived brightness: totality keeps a dim copper colour, a partial eclipse stays grey.
        val v = k.pow(1 / 2.2)
        val red = Colors.rgb(120, 52, 30)
        return Colors.mix(red, Colors.rgb(236, 234, 224), v.toFloat())
    }

    /**
     * The solar corona during totality: a bright inner ring fading outward with helmet streamers
     * near the solar equator and fine plumes over the poles. A fixed pattern, so it does not
     * flicker, oriented by the Sun's rotation axis. [r] is the Sun's radius on screen.
     */
    private fun drawCorona(p: Painter, proj: Projection, snap: SkySnapshot, b: BodyState, x: Float, y: Float, r: Float, strength: Float) {
        val axis = snap.axis(b.def.body)
        val north = poleScreenAngle(proj, b, axis.ra * 15.0, axis.dec) { snap.toHorizontal(it, withAberration = false) }
        // Wide outer glow first, under the structured part.
        p.glow(x, y, r * 7f, Colors.argb((46 * strength).roundToInt(), 214, 224, 255))
        val us = CORONA_U
        val nA = CORONA_ANGLES
        val op = CORONA_OPACITY
        val cn = cos(north).toFloat(); val sn = sin(north).toFloat()
        beginTriangles()
        for (j in 0 until us.size - 1) {
            val r0 = r * (1f + us[j]); val r1 = r * (1f + us[j + 1])
            for (i in 0 until nA) {
                val i2 = (i + 1) % nA
                val c00 = coronaColor(op[j * nA + i], j, strength); val c10 = coronaColor(op[j * nA + i2], j, strength)
                val c01 = coronaColor(op[(j + 1) * nA + i], j + 1, strength); val c11 = coronaColor(op[(j + 1) * nA + i2], j + 1, strength)
                if ((c00 or c10 or c01 or c11) ushr 24 == 0) continue
                // Unit vectors of the two column edges, turned so 0 points to solar north.
                val ca0 = CORONA_COS[i] * cn - CORONA_SIN[i] * sn; val sa0 = CORONA_SIN[i] * cn + CORONA_COS[i] * sn
                val ca1 = CORONA_COS[i2] * cn - CORONA_SIN[i2] * sn; val sa1 = CORONA_SIN[i2] * cn + CORONA_COS[i2] * sn
                val x00 = x + r0 * ca0; val y00 = y + r0 * sa0
                val x10 = x + r0 * ca1; val y10 = y + r0 * sa1
                val x01 = x + r1 * ca0; val y01 = y + r1 * sa0
                val x11 = x + r1 * ca1; val y11 = y + r1 * sa1
                addTri(x00, y00, c00, x10, y10, c10, x11, y11, c11)
                addTri(x00, y00, c00, x11, y11, c11, x01, y01, c01)
            }
        }
        flushTriangles(p)
        // A few prominences, pink, just reaching past the Moon's limb when zoomed in.
        if (r > 30f) {
            for (k in PROMINENCES.indices step 3) {
                val a = north + Math.toRadians(PROMINENCES[k].toDouble())
                val rho = r * (1f + PROMINENCES[k + 1])
                p.glow(x + rho * cos(a).toFloat(), y + rho * sin(a).toFloat(), r * PROMINENCES[k + 2],
                    Colors.argb((235 * strength).roundToInt(), 255, 96, 128))
            }
        }
    }

    /**
     * The last sliver of the Sun just before or after totality, which the eye sees as a dazzling
     * point on the limb (the "diamond ring"). Skipped during the annular phase, when the ring of
     * photosphere shows on its own.
     */
    private fun drawLastLight(p: Painter, proj: Projection, snap: SkySnapshot, b: BodyState, x: Float, y: Float, r: Float, obs: Float, fade: Float) {
        val moon = snap.moon
        if (snap.sunMoonSeparationDeg <= abs(b.angularRadiusDeg - moon.angularRadiusDeg)) return
        val a = screenAngleToward(proj, b.hor, moon.hor) + Math.PI
        val k = smoothstepF(0.9f, 0.975f, obs) * fade
        if (k <= 0f) return
        // Drawn after the Moon (see drawSolarSystem), since its glare spills over the dark limb.
        beadX = x + r * cos(a).toFloat(); beadY = y + r * sin(a).toFloat(); beadR = r; beadK = k
    }

    private var beadX = 0f
    private var beadY = 0f
    private var beadR = 0f
    private var beadK = 0f

    private fun drawBead(p: Painter) {
        if (beadK <= 0f) return
        p.glow(beadX, beadY, beadR * 0.65f, Colors.argb((170 * beadK).roundToInt(), 255, 250, 236))
        p.glow(beadX, beadY, beadR * 0.28f, Colors.argb((255 * beadK).roundToInt(), 255, 255, 250))
        beadK = 0f
    }

    /** ARGB corona colour for a mesh node of opacity [opacity] in ring [j]. */
    private fun coronaColor(opacity: Float, j: Int, strength: Float): Int {
        val alpha = (opacity * strength * 255f).roundToInt().coerceIn(0, 255)
        return if (alpha == 0) 0 else (alpha shl 24) or CORONA_RGB[j]
    }

    private fun screenAngleToward(proj: Projection, h: Vec3, target: Vec3): Double {
        if (!proj.projectHor(h.x, h.y, h.z)) return 0.0
        val x0 = proj.sx; val y0 = proj.sy
        val q = (h + (target - h * (target dot h)).normalized() * 0.01).normalized()
        if (!proj.projectHor(q.x, q.y, q.z)) return 0.0
        return atan2(proj.sy - y0, proj.sx - x0)
    }

    /**
     * Draws a disk lit from screen direction [sunAngle] (radians). [phaseAngleDeg] is 0 when full
     * and 180 when new.
     */
    private fun drawPhaseDisk(p: Painter, x: Float, y: Float, r: Float, sunAngle: Double, phaseAngleDeg: Double, lit: Int, dark: Int) {
        p.circle(x, y, r, dark, true)
        val k = cos(phaseAngleDeg.toRad())
        val ux = cos(sunAngle); val uy = sin(sunAngle)
        val wx = -uy; val wy = ux
        val steps = 40
        val poly = FloatArray((steps + 1) * 4)
        var n = 0
        for (s in 0..steps) {               // bright limb, from -90 to +90 degrees around the sun direction
            val a = -Math.PI / 2 + Math.PI * s / steps
            val px = r * (cos(a) * ux + sin(a) * wx); val py = r * (cos(a) * uy + sin(a) * wy)
            poly[n++] = (x + px).toFloat(); poly[n++] = (y + py).toFloat()
        }
        for (s in 0..steps) {               // terminator back from +90 to -90
            val a = Math.PI / 2 - Math.PI * s / steps
            val along = -k * cos(a)
            val px = r * (along * ux + sin(a) * wx); val py = r * (along * uy + sin(a) * wy)
            poly[n++] = (x + px).toFloat(); poly[n++] = (y + py).toFloat()
        }
        p.polygon(poly, n / 2, lit)
        // Soft limb darkening ring.
        p.circle(x, y, r, Colors.argb(60, 0, 0, 0), false, max(1f, r * 0.08f))
    }

    // ------------------------------------------------------------------ deep sky

    // Deep sky appearance: per-object images and synthetic cluster stars.
    private var frameNakedLm = 6.0
    private var frameZoomGain = 0.0
    private var frameNumber = 0L
    private val dsoImages = HashMap<Int, DsoImage>()
    /** Pixels of deep sky pictures still allowed to be rendered this frame. */
    private var lookPixelBudget = 0
    private val dsoStars = HashMap<Int, ClusterStars?>()
    private var clusterXY = arrayOfNulls<FloatArray>(CL_BUCKETS)
    private val clusterCount = IntArray(CL_BUCKETS)
    private val clusterColors = intArrayOf(Colors.rgb(226, 234, 255), Colors.rgb(255, 238, 206), Colors.rgb(255, 214, 168))

    /**
     * Sky surface brightness in magnitudes per square arcsecond for a naked-eye limit: about 22
     * at a pristine site, 21.4 in a rural sky, brighter in town, twilight and moonlight.
     */
    private fun skySurfaceBrightness(nakedLm: Double) = (19.2 + 1.0 * (nakedLm - 4.0)).coerceIn(12.0, 22.0)

    private fun drawDeepSky(p: Painter, proj: Projection, snap: SkySnapshot, settings: SkySettings, lm: Double, d: Float) {
        val fov = proj.fovDeg
        val dsoLimit = lm - 1.0
        val showLabelsBelow = if (fov > 80) 5.0 else if (fov > 40) 7.5 else 11.0
        val looks = settings.deepSkyImages
        // Twilight and moonlight brighten the sky behind faint glows faster than they hide stars.
        var skySb = 22.0
        if (settings.atmosphere) {
            skySb = skySurfaceBrightness(frameNakedLm) - 6.0 * sqrt(lastFrame.skyBrightness.toDouble())
            val moon = snap.moon
            if (moon.altitudeDeg > 0) skySb -= 1.2 * moon.phaseFraction * moonLight * sqrt(sin(moon.altitudeDeg.toRad()))
        }
        // Zooming in stands for more aperture and magnification: faint detail and faint stars come up.
        val zoomLog2 = (0.4 * 0.25 * frameZoomGain * LOG2_10).toFloat()
        val deepLm = min((if (settings.atmosphere) frameNakedLm else 7.0) + 1.25 * frameZoomGain + settings.magnitudeBoost, 16.0).toFloat()
        val minLook = max(10f, 6f * d)
        val starDiam = 2f * CORE_R0 * settings.starScale * d * (if (fov < 60.0) (1.0 + 0.35 * kotlin.math.log2(60.0 / fov)).coerceAtMost(2.3).toFloat() else 1f)
        for (k in 0 until CL_BUCKETS) clusterCount[k] = 0
        lookPixelBudget = LOOK_PIXEL_BUDGET
        val dsos = data.dsos
        for (idx in dsos.indices) {
            val o = dsos[idx]
            val visible = o.mag <= dsoLimit || (o.messier != null && fov < 140 && o.mag <= lm + 1.5)
            if (!visible) continue
            val h = snap.toHorizontal(o.vector)
            // The symbol, label and tap target go with the centre. A large picture's top can
            // still clear the skyline: keep it while any of it can, and let the ground drawn
            // afterwards cover the rest, so big objects sink behind the scenery instead of popping out.
            val centreHidden = (settings.hidesBelowHorizon && h.z < -0.01) || (h.z < sceneryMaxSin && behindScenery(h.x, h.y, h.z))
            if (centreHidden) {
                if (!looks) continue
                val reach = DeepSkyLook.majorArcmin(o) / 120.0 * DeepSkyLook.extent(DeepSkyLook.kindOf(o))
                val top = Math.toDegrees(asin(h.z.coerceIn(-1.0, 1.0))) + reach
                if (settings.hidesBelowHorizon && top < HORIZON_CUT_DEG) continue
                if (behindScenery(top, Math.toDegrees(atan2(-h.y, h.x)))) continue
            }
            if (!proj.projectHor(h.x, h.y, h.z) || proj.depth < proj.cosLimit) continue
            val x = proj.sx.toFloat(); val y = proj.sy.toFloat()
            val ppd = proj.pixelsPerDegree
            val sizePx = (o.majorArcmin / 60.0 * ppd).toFloat()
            val r = max(sizePx / 2f, 4.5f * d)
            val lookPx = if (looks) (DeepSkyLook.majorArcmin(o) / 60.0 * ppd).toFloat() else 0f
            if (!proj.isOnScreen(proj.sx, proj.sy, max(40.0, max(r, lookPx * 0.7f).toDouble()))) continue

            // ---- what it looks like, under the symbol
            var lookStrength = 0f
            if (lookPx >= minLook) {
                val kind = DeepSkyLook.kindOf(o)
                val northAngle = screenAngleToward(proj, h, snap.toHorizontal(Vec3(0.0, 0.0, 1.0)))
                val sizeFade = smoothstepF(minLook, minLook * 1.7f, lookPx)
                if (kind != LookKind.NONE) {
                    val contrast = 0.4 * (skySb - DeepSkyLook.drawnSurfaceBrightness(o, kind))
                    val logGain = (contrast * LOG2_10).toFloat() + zoomLog2 + LOOK_LOG2_K + log2f(max(sizeFade, 1e-3f))
                    lookStrength = drawLook(p, idx, o, kind, x, y, lookPx, northAngle, logGain) * sizeFade
                }
                if (o.type == DsoType.OPEN_CLUSTER || o.type == DsoType.CLUSTER_NEBULA || o.type == DsoType.GLOBULAR_CLUSTER) {
                    val shown = addClusterStars(idx, o, x, y, lookPx / 2f, northAngle, deepLm, starDiam, sizeFade)
                    if (o.type == DsoType.OPEN_CLUSTER) lookStrength = max(lookStrength, sizeFade * smoothstepF(4f, 25f, shown.toFloat()))
                }
            }
            if (centreHidden) continue

            // ---- the symbol, faded once the object itself shows
            val sym = 1f - 0.72f * lookStrength * smoothstepF(minLook * 1.2f, minLook * 4f, lookPx)
            val fill = 1f - lookStrength
            when (o.type) {
                DsoType.GALAXY -> {
                    val ratio = if (o.majorArcmin > 0) (o.minorArcmin / o.majorArcmin).toFloat().coerceIn(0.25f, 1f) else 0.6f
                    val northAngle = Math.toDegrees(screenAngleToward(proj, h, snap.toHorizontal(Vec3(0.0, 0.0, 1.0)))).toFloat()
                    // Position angle runs from north through east, and east is 90 degrees
                    // counter-clockwise from north on screen. ellipse() rotates its x axis.
                    val rot = northAngle - o.positionAngle.toFloat()
                    if (sizePx > 12 * d && fill > 0.05f) p.ellipse(x, y, r, r * ratio, rot, Colors.argb((40 * fill).roundToInt(), 200, 210, 255), true)
                    p.ellipse(x, y, r, r * ratio, rot, Colors.argb(faded(200, sym), 255, 150, 150), false, 1.1f * d)
                }
                DsoType.OPEN_CLUSTER, DsoType.ASTERISM -> p.circle(x, y, r, Colors.argb(faded(200, sym), 255, 230, 120), false, 1.1f * d)
                DsoType.GLOBULAR_CLUSTER -> {
                    p.circle(x, y, r, Colors.argb(faded(200, sym), 255, 230, 120), false, 1.1f * d)
                    p.lines(floatArrayOf(x - r, y, x + r, y, x, y - r, x, y + r), 8, Colors.argb(faded(170, sym), 255, 230, 120), 1f * d)
                }
                DsoType.PLANETARY_NEBULA -> {
                    p.circle(x, y, r * 0.7f, Colors.argb(faded(210, sym), 130, 255, 170), false, 1.1f * d)
                    val t = r * 0.7f; val u = r * 1.2f
                    p.lines(floatArrayOf(x - u, y, x - t, y, x + t, y, x + u, y, x, y - u, x, y - t, x, y + t, x, y + u), 16,
                        Colors.argb(faded(210, sym), 130, 255, 170), 1f * d)
                }
                else -> {
                    if (sizePx > 12 * d && fill > 0.05f) p.circle(x, y, r, Colors.argb((30 * fill).roundToInt(), 140, 255, 170), true)
                    val s = r * 0.85f
                    p.lines(floatArrayOf(x - s, y - s, x + s, y - s, x + s, y - s, x + s, y + s, x + s, y + s, x - s, y + s, x - s, y + s, x - s, y - s),
                        16, Colors.argb(faded(200, sym), 130, 255, 170), 1.1f * d)
                }
            }
            picks += PickTarget(x, y, r, SkyObjectRef.Dso(o), 1)
            if (settings.deepSkyLabels && o.mag <= showLabelsBelow) {
                labels += LabelRequest(o.messier ?: o.commonName ?: o.id, x + r + 3 * d, y + 4 * d, 10f * d,
                    Colors.DSO_LABEL, -1, LabelRequest.PRIO_DSO - o.mag.toFloat())
            }
        }
        flushClusterStars(p)
        evictLooks(p)
    }

    private fun faded(alpha: Int, k: Float) = (alpha * k).roundToInt()

    private fun log2f(v: Float) = (ln(v.toDouble()) / ln(2.0)).toFloat()

    /** Draws the cached picture of one object and returns how visible it is (0..1). */
    private fun drawLook(p: Painter, idx: Int, o: DeepSkyObject, kind: LookKind, x: Float, y: Float, lookPx: Float, northAngle: Double, logGain0: Float): Float {
        val img = dsoImages[idx]
        // Skip objects too faint to show before paying for a render.
        if (img != null && img.res > 0 && DeepSkyLook.alphaAt(img.logPeak + logGain0) < 0.02f) return 0f
        if (img == null && logGain0 < LOOK_MIN_LOG2) return 0f
        val ext = DeepSkyLook.extent(kind)
        val drawSize = lookPx * ext
        val res = LOOK_RES.firstOrNull { it >= drawSize * 0.8f } ?: LOOK_RES.last()
        val c = img ?: DsoImage(o, kind, idx * 7919 + 17).also {
            if (kind == LookKind.PLEIADES) it.anchors = DeepSkyLook.anchorsFor(o, stars, 7f)
            dsoImages[idx] = it
        }
        if (c.res != res) {
            // Renders cost time in proportion to their pixels, and a pinch can ask for many at
            // once: spend at most a fixed number of pixels a frame, drawing the previous picture
            // scaled until its turn comes. A new object gets the largest first version that fits,
            // or the smallest, so it never waits to appear.
            val cost = res * res
            if (cost <= lookPixelBudget) {
                DeepSkyLook.render(c, res)
                lookPixelBudget -= cost
            } else if (c.res == 0) {
                val first = LOOK_RES.lastOrNull { it <= res && it * it <= lookPixelBudget } ?: LOOK_RES[0]
                DeepSkyLook.render(c, first)
                lookPixelBudget -= first * first
            }
        }
        // Bright, small objects would saturate to a flat disc: hold the brightest pixel just
        // below full so rings, lobes and cores keep their structure.
        val logGain = min(logGain0, LOOK_PEAK_LOG2 - c.logPeak)
        val peakAlpha = DeepSkyLook.alphaAt(c.logPeak + logGain)
        if (peakAlpha < 0.02f) { c.lastUsed = frameNumber; return 0f }
        // Tone in steps of 1/24 magnitude so a slow fade never re-tones every frame.
        val key = (logGain * 16f).roundToInt()
        if (key != c.toneKey) { DeepSkyLook.tone(c, key / 16f); c.toneKey = key; c.version = nextImageVersion() }
        c.lastUsed = frameNumber
        p.image(c.pixels, c.res, x, y, drawSize, Math.toDegrees(northAngle).toFloat() + 90f, LOOK_SLOT + idx, c.version)
        return smoothstepF(0.05f, 0.35f, peakAlpha)
    }

    /** Queues the faint members of a cluster; returns how many are bright enough to show. */
    private fun addClusterStars(idx: Int, o: DeepSkyObject, x: Float, y: Float, radius: Float, northAngle: Double, deepLm: Float, diam: Float, fade: Float): Int {
        // Null is cached too: clusters the catalogue's own stars already show get none.
        val cs = (if (dsoStars.containsKey(idx)) dsoStars[idx] else DeepSkyLook.clusterStars(o, idx * 7919 + 17).also { dsoStars[idx] = it }) ?: return 0
        if (deepLm <= cs.mag[0]) return 0
        val glob = o.type == DsoType.GLOBULAR_CLUSTER
        // Turned like the images: north of the cluster toward the screen's north.
        val th = northAngle + Math.PI / 2
        val ct = cos(th).toFloat(); val st = sin(th).toFloat()
        var shown = 0
        for (i in 0 until cs.size) {
            val m = cs.mag[i]
            if (m >= deepLm) break
            val s = smoothstepF(0f, if (glob) 1.1f else 1.6f, deepLm - m)
            var alpha = 0.85f * s * fade
            // Inside a globular the stars merge into the glow; they resolve toward the edge.
            if (glob) alpha *= smoothstepF(0.1f, 0.5f, cs.inner[i])
            if (alpha < 0.06f) continue
            val sx = x + radius * (cs.dx[i] * ct - cs.dy[i] * st)
            val sy = y + radius * (cs.dx[i] * st + cs.dy[i] * ct)
            val sizeIdx = ((diam * (0.62f + 0.3f * s)) * 4f).roundToInt().coerceIn(2, CL_SIZES - 1)
            val alphaIdx = (alpha * (CL_ALPHAS - 1)).roundToInt().coerceIn(1, CL_ALPHAS - 1)
            val key = (sizeIdx * CL_ALPHAS + alphaIdx) * 3 + cs.color[i]
            var arr = clusterXY[key]
            if (arr == null) { arr = FloatArray(64); clusterXY[key] = arr }
            val c = clusterCount[key]
            if (c * 2 + 2 > arr.size) { arr = arr.copyOf(arr.size * 2); clusterXY[key] = arr }
            arr[c * 2] = sx; arr[c * 2 + 1] = sy
            clusterCount[key] = c + 1
            shown++
        }
        return shown
    }

    private fun flushClusterStars(p: Painter) {
        for (key in 0 until CL_BUCKETS) {
            val n = clusterCount[key]
            if (n == 0) continue
            val color = key % 3
            val alphaIdx = (key / 3) % CL_ALPHAS
            val sizeIdx = key / 3 / CL_ALPHAS
            p.points(clusterXY[key]!!, n, sizeIdx / 4f, Colors.withAlpha(clusterColors[color], alphaIdx.toFloat() / (CL_ALPHAS - 1)))
        }
    }

    /**
     * Frees pictures not drawn for a while, and the oldest ones beyond a budget, and tells the
     * painter so it can drop its copies too.
     */
    private fun evictLooks(p: Painter) {
        if (dsoImages.isEmpty()) return
        val it = dsoImages.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (frameNumber - e.value.lastUsed > LOOK_KEEP_FRAMES) { it.remove(); p.release(LOOK_SLOT + e.key) }
        }
        if (dsoImages.size > LOOK_MAX_CACHED) {
            val drop = dsoImages.entries.sortedBy { it.value.lastUsed }.take(dsoImages.size - LOOK_MAX_CACHED).map { it.key }
            for (k in drop) { dsoImages.remove(k); p.release(LOOK_SLOT + k) }
        }
    }

    // ------------------------------------------------------------------ lines and grids

    private fun beginLines() { lineCount = 0 }

    private fun ensureLines(extra: Int) {
        if (lineCount + extra > lineBuf.size) lineBuf = lineBuf.copyOf(max(lineBuf.size * 2, lineCount + extra))
    }

    /** Adds the visible segments of an EQJ polyline, transformed by [m] (EQJ to horizontal). */
    private fun addSpherePolyline(proj: Projection, m: DoubleArray, line: SpherePolyline, closed: Boolean = false) {
        addPolyline(proj, m, line.points, line.count, closed, refraction = true, aberration = true)
    }

    private fun addPolyline(proj: Projection, m: DoubleArray, pts: FloatArray, count: Int, closed: Boolean, refraction: Boolean, aberration: Boolean = false) {
        var havePrev = false
        var px = 0f; var py = 0f; var pDepth = 0.0
        val total = if (closed) count + 1 else count
        for (j in 0 until total) {
            val i = j % count
            var x = pts[i * 3].toDouble(); var y = pts[i * 3 + 1].toDouble(); var z = pts[i * 3 + 2].toDouble()
            if (aberration) {
                x += abX; y += abY; z += abZ
                val inv = 1.0 / sqrt(x * x + y * y + z * z); x *= inv; y *= inv; z *= inv
            }
            var hx = m[0] * x + m[1] * y + m[2] * z
            var hy = m[3] * x + m[4] * y + m[5] * z
            var hz = m[6] * x + m[7] * y + m[8] * z
            if (refraction) { Refraction.apply(hx, hy, hz); hx = Refraction.x; hy = Refraction.y; hz = Refraction.z }
            val ok = proj.projectHor(hx, hy, hz) && proj.depth > -0.9
            val sx = proj.sx.toFloat(); val sy = proj.sy.toFloat(); val dep = proj.depth
            if (ok && havePrev && (dep > proj.cosLimit || pDepth > proj.cosLimit)) {
                ensureLines(4)
                lineBuf[lineCount++] = px; lineBuf[lineCount++] = py
                lineBuf[lineCount++] = sx; lineBuf[lineCount++] = sy
            }
            havePrev = ok; px = sx; py = sy; pDepth = dep
        }
    }

    private fun drawAltAzGrid(p: Painter, proj: Projection, d: Float) {
        beginLines()
        val id = Mat3.IDENTITY.m
        for (alt in -80..80 step 10) {
            val pts = circlePoints { a -> horizontalVector(a, alt.toDouble()) }
            addPolyline(proj, id, pts, pts.size / 3, true, refraction = false)
        }
        for (az in 0 until 360 step 15) {
            val pts = FloatArray(91 * 3)
            for (k in 0..90) {
                val v = horizontalVector(az.toDouble(), -90.0 + k * 2.0)
                pts[k * 3] = v.x.toFloat(); pts[k * 3 + 1] = v.y.toFloat(); pts[k * 3 + 2] = v.z.toFloat()
            }
            addPolyline(proj, id, pts, 91, false, refraction = false)
        }
        p.lines(lineBuf, lineCount, Colors.ALTAZ_GRID, 1f * d)
    }

    private fun drawEquatorialGrid(p: Painter, proj: Projection, snap: SkySnapshot, d: Float) {
        beginLines()
        val m = (snap.eqjToHor * snap.eqjToEqd.transposed()).m
        for (dec in -80..80 step 10) {
            val pts = circlePoints { a -> Vec3.fromSpherical(a.toRad(), dec.toDouble().toRad()) }
            addPolyline(proj, m, pts, pts.size / 3, true, refraction = false)
        }
        for (h in 0 until 24) {
            val pts = FloatArray(91 * 3)
            for (k in 0..90) {
                val v = Vec3.fromSpherical((h * 15.0).toRad(), (-90.0 + k * 2.0).toRad())
                pts[k * 3] = v.x.toFloat(); pts[k * 3 + 1] = v.y.toFloat(); pts[k * 3 + 2] = v.z.toFloat()
            }
            addPolyline(proj, m, pts, 91, false, refraction = false)
        }
        p.lines(lineBuf, lineCount, Colors.EQ_GRID, 1f * d)
    }

    private fun drawGreatCircle(p: Painter, proj: Projection, toHor: Mat3, color: Int, width: Float) {
        beginLines()
        val pts = circlePoints { a -> Vec3.fromSpherical(a.toRad(), 0.0) }
        addPolyline(proj, toHor.m, pts, pts.size / 3, true, refraction = false)
        p.lines(lineBuf, lineCount, color, width)
    }

    private fun drawMeridian(p: Painter, proj: Projection, d: Float) {
        beginLines()
        val pts = FloatArray(181 * 3)
        for (k in 0..180) {
            // North horizon, through the zenith, to the south horizon and on below.
            val v = horizontalVector(0.0, -90.0 + k * 1.0)
            pts[k * 3] = v.x.toFloat(); pts[k * 3 + 1] = v.y.toFloat(); pts[k * 3 + 2] = v.z.toFloat()
        }
        val pts2 = FloatArray(181 * 3)
        for (k in 0..180) {
            val v = horizontalVector(180.0, -90.0 + k * 1.0)
            pts2[k * 3] = v.x.toFloat(); pts2[k * 3 + 1] = v.y.toFloat(); pts2[k * 3 + 2] = v.z.toFloat()
        }
        addPolyline(proj, Mat3.IDENTITY.m, pts, 181, false, refraction = false)
        addPolyline(proj, Mat3.IDENTITY.m, pts2, 181, false, refraction = false)
        p.lines(lineBuf, lineCount, Colors.MERIDIAN, 1.2f * d)
    }

    private fun circlePoints(f: (Double) -> Vec3): FloatArray {
        val n = 180
        val pts = FloatArray(n * 3)
        for (k in 0 until n) {
            val v = f(k * 2.0)
            pts[k * 3] = v.x.toFloat(); pts[k * 3 + 1] = v.y.toFloat(); pts[k * 3 + 2] = v.z.toFloat()
        }
        return pts
    }

    // ------------------------------------------------------------------ ground

    private var sceneryKind: Landscape? = null
    /** Sine of the scenery's highest point; -1 when nothing stands above the horizon. */
    private var sceneryMaxSin = -1.0

    /** True in narrow fields, where the landscape is drawn from the exact silhouette functions. */
    private var sceneryExact = false

    /** True when a direction (apparent, horizontal frame) lies behind the landscape's skyline. */
    private fun behindScenery(hx: Double, hy: Double, hz: Double): Boolean =
        behindScenery(Math.toDegrees(asin(hz.coerceIn(-1.0, 1.0))), Math.toDegrees(atan2(-hy, hx)))

    /** True when altitude [altDeg] at azimuth [azDeg] lies below the landscape's skyline. */
    private fun behindScenery(altDeg: Double, azDeg: Double): Boolean {
        val kind = sceneryKind ?: return false
        val top = if (sceneryExact) Terrain.skyline(kind, azDeg) else Terrain.skylineFast(kind, azDeg)
        return altDeg < top
    }

    private val landscape = LandscapeRenderer()
    private val groundLight = GroundLight()

    private fun drawGround(p: Painter, proj: Projection, snap: SkySnapshot, settings: SkySettings, d: Float) {
        val gl = groundLight
        gl.atmosphere = settings.atmosphere
        // Without an atmosphere the land keeps a dim, even light.
        gl.daylightAlt = if (settings.atmosphere) skyAlt else -7.6
        gl.sunAlt = snap.sun.altitudeDeg
        gl.sunAz = horizontalAzimuth(snap.sun.hor)
        gl.moonAlt = snap.moon.altitudeDeg
        gl.moonAz = horizontalAzimuth(snap.moon.hor)
        gl.moonBrightness = snap.moon.phaseFraction * moonLight
        for (k in 0 until GroundLight.HAZE_COLS) {
            gl.haze[k] = if (settings.atmosphere) skyColor(HAZE_DIRS[k], snap, settings) else NIGHT_BLACK
        }
        landscape.draw(p, proj, settings.landscape, gl, d)
        if (!settings.landscape.opaque) drawCardinalTicks(p, proj, d)
    }

    /** Short ticks at the cardinal points on the see-through ground, where no hills mark the horizon. */
    private fun drawCardinalTicks(p: Painter, proj: Projection, d: Float) {
        beginLines()
        for (k in 0 until 8) {
            val a = horizontalVector(k * 45.0, 0.0)
            val b = horizontalVector(k * 45.0, if (k % 2 == 0) -1.2 else -0.6)
            if (!proj.projectHor(a.x, a.y, a.z) || proj.depth < proj.cosLimit) continue
            val x0 = proj.sx.toFloat(); val y0 = proj.sy.toFloat()
            if (!proj.projectHor(b.x, b.y, b.z)) continue
            ensureLines(4)
            lineBuf[lineCount] = x0; lineBuf[lineCount + 1] = y0
            lineBuf[lineCount + 2] = proj.sx.toFloat(); lineBuf[lineCount + 3] = proj.sy.toFloat()
            lineCount += 4
        }
        p.lines(lineBuf, lineCount, Colors.withAlpha(Colors.CARDINAL, 0.6f), 1.4f * d)
    }

    private fun drawHorizonLine(p: Painter, proj: Projection, d: Float) {
        beginLines()
        val pts = circlePoints { a -> horizontalVector(a, 0.0) }
        addPolyline(proj, Mat3.IDENTITY.m, pts, pts.size / 3, true, refraction = false)
        p.lines(lineBuf, lineCount, Colors.argb(160, 200, 120, 90), 1.4f * d)
    }

    private fun drawCardinals(p: Painter, proj: Projection, d: Float) {
        val names = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
        for (k in 0 until 8) {
            val v = horizontalVector(k * 45.0, 0.0)
            if (!proj.projectHor(v.x, v.y, v.z) || proj.depth < proj.cosLimit) continue
            val major = k % 2 == 0
            labels += LabelRequest(names[k], proj.sx.toFloat(), proj.sy.toFloat() + (if (major) 18f else 15f) * d,
                (if (major) 16f else 12f) * d, if (major) Colors.CARDINAL else Colors.withAlpha(Colors.CARDINAL, 0.75f),
                0, LabelRequest.PRIO_CARDINAL, bold = major, centered = true)
        }
    }

    // ------------------------------------------------------------------ selection

    /** Horizontal direction of a selectable object, or null if unknown. */
    fun horizontalOf(ref: SkyObjectRef, snap: SkySnapshot): Vec3? = when (ref) {
        is SkyObjectRef.Star -> {
            val i = ref.index
            snap.toHorizontal(Vec3(stars.xyz[i * 3].toDouble(), stars.xyz[i * 3 + 1].toDouble(), stars.xyz[i * 3 + 2].toDouble()))
        }
        is SkyObjectRef.Planet -> snap.bodies.first { it.def == ref.body }.hor
        is SkyObjectRef.Dso -> snap.toHorizontal(ref.obj.vector)
        is SkyObjectRef.ConstellationRef -> snap.toHorizontal(ref.constellation.labelVector, false)
    }

    private fun drawSelection(p: Painter, proj: Projection, snap: SkySnapshot, ref: SkyObjectRef, d: Float) {
        val h = horizontalOf(ref, snap) ?: return
        if (!proj.projectHor(h.x, h.y, h.z) || proj.depth < proj.cosLimit) return
        val x = proj.sx.toFloat(); val y = proj.sy.toFloat()
        val baseR = when (ref) {
            is SkyObjectRef.Planet -> {
                val b = snap.bodies.first { it.def == ref.body }
                max((b.angularRadiusDeg * proj.pixelsPerDegree).toFloat(), if (b.def == SolarBody.SUN || b.def == SolarBody.MOON) 9f * d else 3f * d)
            }
            is SkyObjectRef.Dso -> max((ref.obj.majorArcmin / 120.0 * proj.pixelsPerDegree).toFloat(), 4.5f * d)
            else -> 4f * d
        }
        val r = baseR + 9f * d
        val g = 5f * d
        val c = Colors.SELECTION
        // Four corner brackets.
        val buf = floatArrayOf(
            x - r, y - r, x - r + g, y - r, x - r, y - r, x - r, y - r + g,
            x + r, y - r, x + r - g, y - r, x + r, y - r, x + r, y - r + g,
            x - r, y + r, x - r + g, y + r, x - r, y + r, x - r, y + r - g,
            x + r, y + r, x + r - g, y + r, x + r, y + r, x + r, y + r - g,
        )
        p.lines(buf, buf.size, c, 1.8f * d)
    }

    // ------------------------------------------------------------------ labels

    class LabelRequest(
        val text: String, val x: Float, val y: Float, val size: Float, val color: Int, val align: Int,
        val priority: Float, val bold: Boolean = false, val centered: Boolean = false,
    ) {
        companion object {
            const val PRIO_CARDINAL = 1000f
            const val PRIO_PLANET = 900f
            const val PRIO_STAR = 500f
            const val PRIO_CONSTELLATION = 300f
            const val PRIO_DSO = 200f
        }
    }

    private fun placeLabels(p: Painter) {
        labels.sortByDescending { it.priority }
        for (l in labels) {
            val w = p.textWidth(l.text, l.size, l.bold)
            val left = when (l.align) { 0 -> l.x - w / 2; 1 -> l.x - w; else -> l.x }
            val top = l.y - l.size * 0.85f
            val rect = floatArrayOf(left - 2, top - 2, left + w + 2, l.y + l.size * 0.25f + 2)
            if (rect[2] < 0 || rect[0] > p.width || rect[3] < 0 || rect[1] > p.height) continue
            if (placed.any { overlaps(it, rect) }) continue
            placed += rect
            // A soft dark outline keeps labels readable over the Milky Way and twilight.
            p.text(l.text, l.x, l.y, l.size, l.color, l.align, l.bold)
        }
    }

    private fun overlaps(a: FloatArray, b: FloatArray) = a[0] < b[2] && b[0] < a[2] && a[1] < b[3] && b[1] < a[3]

    // ------------------------------------------------------------------ triangle batching

    private fun beginTriangles() { triCount = 0 }

    private fun addTri(x0: Float, y0: Float, c0: Int, x1: Float, y1: Float, c1: Int, x2: Float, y2: Float, c2: Int) {
        if (triCount + 3 > triColor.size) {
            triColor = triColor.copyOf(triColor.size * 2)
            triXY = triXY.copyOf(triColor.size * 2)
        }
        val k = triCount
        triXY[k * 2] = x0; triXY[k * 2 + 1] = y0; triColor[k] = c0
        triXY[k * 2 + 2] = x1; triXY[k * 2 + 3] = y1; triColor[k + 1] = c1
        triXY[k * 2 + 4] = x2; triXY[k * 2 + 5] = y2; triColor[k + 2] = c2
        triCount += 3
    }

    private fun flushTriangles(p: Painter) {
        if (triCount > 0) p.triangles(triXY, triColor, triCount)
    }

    companion object {
        private const val COLOR_BUCKETS = 16
        private const val ALPHA_BUCKETS = 12
        private const val SIZE_BUCKETS = 64
        private const val LAYER_CORE = 0
        private const val LAYER_HOT = 1
        private const val MAX_BUCKETS = 2 * SIZE_BUCKETS * COLOR_BUCKETS * ALPHA_BUCKETS

        /** B-V that the palette shows as nearly white; desaturation pulls colours toward it. */
        private const val NEUTRAL_BV = 0.42f
        /** Star radius model, in density-independent pixels. */
        private const val CORE_R0 = 0.65f
        private const val CORE_R1 = 0.75f
        private const val CORE_MAX = 3.2f
        /** Limiting magnitude of a dark site, where star sizes use the full range. */
        private const val DARK_LM = 6.8
        /** Magnitudes over which a star fades in above the limit. */
        private const val FADE_MAG = 0.9f
        /** Stars brighter than this (about the hundred brightest) get a halo. */
        private const val HALO_MAG = 2.5f
        private const val HALO_R = 3.6f
        /** Sine of the altitude below which stars twinkle (25 degrees). */
        private const val TWINKLE_SIN_ALT = 0.4226
        private const val MW_STEP = 1.5
        private val LOG2_10 = ln(10.0) / ln(2.0)
        /** Overall brightness of deep sky pictures, as log2 of the gain at equal object and sky brightness. */
        private const val LOOK_LOG2_K = -3.3f
        /** Below this log2 gain an object is too faint to bother rendering. */
        private const val LOOK_MIN_LOG2 = -9f
        private val LOOK_RES = intArrayOf(24, 32, 48, 64, 96, 128, 192, 256)
        /** Painter image slots for deep sky pictures start here, clear of the Solar System bodies. */
        private const val LOOK_SLOT = 1000
        /** Deep sky picture pixels rendered per frame at most (one 256 x 256 picture and change). */
        private const val LOOK_PIXEL_BUDGET = 70_000
        /** Altitude below which a direction counts as under a flat horizon (sin = -0.01). */
        private const val HORIZON_CUT_DEG = -0.573
        /** log2 of gain times intensity at the brightest pixel, at most: about 78% opacity. */
        private const val LOOK_PEAK_LOG2 = 1.6f
        private const val LOOK_KEEP_FRAMES = 600L
        private const val LOOK_MAX_CACHED = 48
        private const val CL_SIZES = 32
        private const val CL_ALPHAS = 8
        private const val CL_BUCKETS = CL_SIZES * CL_ALPHAS * 3

        /** J2000 equatorial to galactic rotation (IAU 1958 system as tied to FK5). */
        private val GAL = doubleArrayOf(
            -0.0548755604, -0.8734370902, -0.4838350155,
            0.4941094279, -0.4448296300, 0.7469822445,
            -0.8676661490, -0.1980763734, 0.4559837762,
        )

        fun smoothstepF(e0: Float, e1: Float, x: Float): Float {
            val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
            return t * t * (3 - 2 * t)
        }
        private val NIGHT_BLACK = Colors.rgb(2, 3, 8)
        /** Directions just above the horizon where the landscape samples the sky's haze colour. */
        private val HAZE_DIRS = Array(GroundLight.HAZE_COLS) { horizontalVector(it * GroundLight.HAZE_STEP, 0.8) }

        /** The Moon must be within this phase angle of full for a lunar eclipse to be possible. */
        private const val ECLIPSE_PHASE_DEG = 3.0

        /** Strength of the sunset-coloured band all round the horizon during totality. */
        private const val ECLIPSE_RING = 0.42f

        /** Sun altitude (degrees) against the log10 of the clear-sky zenith luminance (cd/m2). */
        private val SKY_ALTS = doubleArrayOf(-90.0, -18.0, -15.0, -12.0, -9.0, -6.0, -3.0, 0.0, 5.0, 10.0, 20.0, 40.0, 60.0, 90.0)
        private val SKY_LOG_LUM = doubleArrayOf(-3.7, -3.6, -3.0, -2.0, -0.9, 0.3, 1.4, 2.3, 3.0, 3.4, 3.7, 3.95, 4.05, 4.1)

        /** Corona mesh: heights above the limb in solar radii, and angular steps. */
        private val CORONA_U = floatArrayOf(0f, 0.02f, 0.05f, 0.1f, 0.17f, 0.27f, 0.4f, 0.6f, 0.85f, 1.2f, 1.7f, 2.4f, 3.3f, 4.5f)
        private const val CORONA_ANGLES = 144
        private const val CORONA_STEP = 2 * Math.PI / CORONA_ANGLES

        /**
         * Helmet streamers as (angle from solar north in degrees, e-folding length in solar radii,
         * angular half-width at the limb in degrees, strength). Fixed, so the corona is the same
         * each time and does not flicker.
         */
        private val STREAMERS = floatArrayOf(
            60f, 0.9f, 22f, 0.26f,
            93f, 1.5f, 26f, 0.36f,
            122f, 0.8f, 16f, 0.20f,
            238f, 1.1f, 24f, 0.30f,
            270f, 1.6f, 28f, 0.34f,
            300f, 0.8f, 18f, 0.22f,
            150f, 0.5f, 12f, 0.12f,
            207f, 0.6f, 14f, 0.14f,
        )

        private val CORONA_COS = FloatArray(CORONA_ANGLES) { cos(it * CORONA_STEP).toFloat() }
        private val CORONA_SIN = FloatArray(CORONA_ANGLES) { sin(it * CORONA_STEP).toFloat() }

        /** Pearly white near the limb, slightly cooler outward (RGB per ring of the mesh). */
        private val CORONA_RGB = IntArray(CORONA_U.size) {
            val t = (CORONA_U[it] / 2.5f).coerceIn(0f, 1f)
            Colors.rgb((255 - 30 * t).roundToInt(), (250 - 18 * t).roundToInt(), (242 + 13 * t).roundToInt()) and 0xFFFFFF
        }

        /** Corona opacity at each mesh node (ring-major), built once. */
        private val CORONA_OPACITY: FloatArray by lazy {
            FloatArray(CORONA_U.size * CORONA_ANGLES) { n -> coronaOpacity(n % CORONA_ANGLES, CORONA_U[n / CORONA_ANGLES]) }
        }

        /** Opacity of the corona at column [i] (from solar north) and height [u] above the limb in solar radii. */
        private fun coronaOpacity(i: Int, u: Float): Float {
            // Radial fall-off: a thin bright K-corona ring and a wider, fainter halo.
            val base = 0.95f * exp(-u / 0.08f) + 0.5f * exp(-u / 0.35f) + 0.16f * exp(-u / 1.2f)
            // Helmet streamers: broad at the base, narrowing outward into long rays.
            var streak = 0f
            val ang = i * 360f / CORONA_ANGLES
            for (k in STREAMERS.indices step 4) {
                var da = abs(ang - STREAMERS[k]); if (da > 180f) da = 360f - da
                val w = STREAMERS[k + 2] / (1f + 0.45f * u)
                val across = exp(-(da / w) * (da / w))
                streak += STREAMERS[k + 3] * across * exp(-u / STREAMERS[k + 1])
            }
            // Polar plumes: short fine rays within 30 degrees of either pole.
            val polar = CORONA_POLAR[i] * exp(-u / 0.35f)
            // The mesh ends 4.5 radii out; fade to nothing before that edge.
            val edge = 1f - smoothstepF(2.6f, 4.5f, u)
            return base * (0.55f + 0.45f * CORONA_EQUATOR[i]) + streak * smoothstepF(0f, 0.05f, u) * edge + polar
        }

        /** 1 at the solar equator and 0 at the poles: the inner corona is flatter near solar minimum. */
        private val CORONA_EQUATOR = FloatArray(CORONA_ANGLES) {
            val a = Math.toRadians(it * 360.0 / CORONA_ANGLES)
            abs(sin(a)).toFloat()
        }

        /** Fine polar plumes: comb-like rays within about 30 degrees of each pole. */
        private val CORONA_POLAR = FloatArray(CORONA_ANGLES) {
            val deg = it * 360.0 / CORONA_ANGLES
            val fromPole = min(abs(((deg + 180.0) % 360.0) - 180.0), abs(deg - 180.0))
            val envelope = exp(-(fromPole / 22.0).pow(2.0))
            val comb = 0.5 + 0.5 * cos(Math.toRadians(deg) * 26.0 + 0.7 * sin(Math.toRadians(deg) * 7.0))
            (0.16 * envelope * comb * comb).toFloat()
        }

        /** Prominences as (angle from solar north in degrees, height above the limb, size), in solar radii. */
        private val PROMINENCES = floatArrayOf(
            74f, 0.055f, 0.05f,
            201f, 0.05f, 0.042f,
            283f, 0.06f, 0.04f,
            12f, 0.045f, 0.036f,
        )

        /** Naked-eye limiting magnitude for Bortle classes 1..9. */
        private val BORTLE_LM = doubleArrayOf(7.6, 7.1, 6.6, 6.2, 5.8, 5.3, 4.8, 4.3, 4.0)

        private val ATMOSPHERE_ALTS_FULL = doubleArrayOf(-90.0, -72.0, -56.0, -42.0, -30.0, -21.0, -14.0, -9.0, -5.0, -2.0, 0.0,
            2.0, 5.0, 9.0, 14.0, 21.0, 30.0, 42.0, 56.0, 72.0, 90.0)
        private val ATMOSPHERE_ALTS = doubleArrayOf(-12.0, -3.0, 0.0, 2.0, 5.0, 9.0, 14.0, 21.0, 30.0, 42.0, 56.0, 72.0, 90.0)

        private val ZENITH_TABLE = listOf(
            -90.0 to Colors.rgb(2, 3, 8), -18.0 to Colors.rgb(2, 3, 8), -12.0 to Colors.rgb(5, 9, 22),
            -8.0 to Colors.rgb(12, 22, 50), -4.0 to Colors.rgb(28, 50, 96), 0.0 to Colors.rgb(48, 84, 148),
            8.0 to Colors.rgb(52, 104, 184), 25.0 to Colors.rgb(46, 110, 206), 90.0 to Colors.rgb(40, 104, 204),
        )
        private val HORIZON_TABLE = listOf(
            -90.0 to Colors.rgb(4, 6, 12), -18.0 to Colors.rgb(5, 7, 14), -12.0 to Colors.rgb(14, 18, 36),
            -8.0 to Colors.rgb(38, 44, 72), -4.0 to Colors.rgb(84, 82, 104), 0.0 to Colors.rgb(160, 140, 136),
            8.0 to Colors.rgb(178, 196, 214), 25.0 to Colors.rgb(186, 208, 232), 90.0 to Colors.rgb(190, 212, 236),
        )

        private fun colorBucket(bv: Float): Byte =
            (((bv + 0.4f) / 2.4f) * (COLOR_BUCKETS - 1)).roundToInt().coerceIn(0, COLOR_BUCKETS - 1).toByte()

        fun smoothstep(e0: Double, e1: Double, x: Double): Double {
            val t = ((x - e0) / (e1 - e0)).coerceIn(0.0, 1.0)
            return t * t * (3 - 2 * t)
        }

        private fun lerp(a: Int, b: Int, t: Float) = a + (b - a) * t

        private fun interpColor(table: List<Pair<Double, Int>>, x: Double): Int {
            if (x <= table.first().first) return table.first().second
            for (i in 0 until table.size - 1) {
                val (x0, c0) = table[i]; val (x1, c1) = table[i + 1]
                if (x <= x1) return Colors.mix(c0, c1, ((x - x0) / (x1 - x0)).toFloat())
            }
            return table.last().second
        }
    }
}
