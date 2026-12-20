package io.github.hariprashadravikumar.skyglass

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.hariprashadravikumar.skyglass.core.astro.GeoLocation
import io.github.hariprashadravikumar.skyglass.core.astro.InfoBuilder
import io.github.hariprashadravikumar.skyglass.core.astro.ObjectInfo
import io.github.hariprashadravikumar.skyglass.core.astro.SkySnapshot
import io.github.hariprashadravikumar.skyglass.core.astro.Refraction
import io.github.hariprashadravikumar.skyglass.core.astro.horizontalAzimuth
import io.github.hariprashadravikumar.skyglass.core.astro.horizontalVector
import io.github.hariprashadravikumar.skyglass.core.math.lat
import io.github.hariprashadravikumar.skyglass.core.math.lon
import io.github.hariprashadravikumar.skyglass.core.math.wrap360
import io.github.hariprashadravikumar.skyglass.core.data.DataSource
import io.github.hariprashadravikumar.skyglass.core.data.SkyData
import io.github.hariprashadravikumar.skyglass.core.math.Vec3
import io.github.hariprashadravikumar.skyglass.core.render.SkyObjectRef
import io.github.hariprashadravikumar.skyglass.core.render.SkyRenderer
import io.github.hariprashadravikumar.skyglass.core.render.SkySettings
import io.github.hariprashadravikumar.skyglass.core.search.SearchIndex
import io.github.hariprashadravikumar.skyglass.core.view.Camera
import java.text.DateFormat
import java.util.Date
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.sin

/** The app's state: what to show, where, when, and where the camera points. */
class SkyController(private val context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("skyglass", Context.MODE_PRIVATE)

    var data: SkyData? by mutableStateOf(null)
        private set
    @Volatile var renderer: SkyRenderer? = null
        private set
    @Volatile var search: SearchIndex? = null
        private set
    @Volatile private var infoBuilder: InfoBuilder? = null
    @Volatile var cities: io.github.hariprashadravikumar.skyglass.core.search.CityIndex? = null
        private set

    val settings = SkySettings()
    val camera = Camera()
    val clock = SkyClock()

    var location by mutableStateOf(loadLocation())
        private set
    var hasLocation by mutableStateOf(prefs.contains("lat"))
        private set
    var selection by mutableStateOf<SkyObjectRef?>(null)
    var sensorMode by mutableStateOf(false)
    /** Debug builds can open a sheet at launch ("tonight", "layers", "time") for CI screenshots. */
    var initialSheet: String? = null
    var nightMode by mutableStateOf(prefs.getBoolean("night", false))
        private set

    /** Bumped when settings change, so Compose and the view refresh. */
    var settingsVersion by mutableIntStateOf(0)
        private set
    /** Bumped every redraw tick; Compose reads it for time and FOV readouts. */
    var frameTick by mutableIntStateOf(0)

    var invalidate: () -> Unit = {}

    /** True until the first-run tips have been dismissed once. */
    var showTips by mutableStateOf(!prefs.getBoolean("tips_seen", false))
        private set

    fun dismissTips() {
        showTips = false
        prefs.edit().putBoolean("tips_seen", true).apply()
    }

    /** Hides the tips for this run only, for scripted screenshots. */
    fun hideTipsForSession() { showTips = false }

    /** Which eyepiece or binocular circle to draw in the middle of the screen. */
    var fovCircle by mutableStateOf(FovCircle.entries.getOrElse(prefs.getInt("fov_mode", 0)) { FovCircle.NONE })
        private set
    /** Size of the custom circle in degrees. */
    var fovCustomDeg by mutableFloatStateOf(prefs.getFloat("fov_custom", 2f))
        private set

    fun chooseFovCircle(mode: FovCircle) {
        fovCircle = mode
        prefs.edit().putInt("fov_mode", mode.ordinal).apply()
        invalidate()
    }

    /** Sets the custom circle's size; [save] false while a slider is still moving. */
    fun chooseFovCustom(deg: Float, save: Boolean = true) {
        fovCustomDeg = deg
        if (save) persistFovCustom()
        invalidate()
    }

    /** Saves the custom circle's size, once a slider is let go. */
    fun persistFovCustom() {
        prefs.edit().putFloat("fov_custom", fovCustomDeg).apply()
    }

    /** Diameter of the field-of-view circle in degrees, or null when none is chosen. */
    val fovCircleDeg: Double?
        get() = when (val m = fovCircle) {
            FovCircle.NONE -> null
            FovCircle.CUSTOM -> fovCustomDeg.toDouble()
            else -> m.degrees
        }

    /** Text drawn next to the circle. */
    val fovCircleLabel: String
        get() = when (val m = fovCircle) {
            FovCircle.CUSTOM -> "Field of view ${formatDegrees(fovCustomDeg.toDouble())}"
            else -> m.label
        }

    /** The point the user long-pressed, with its coordinates; null when nothing is shown. */
    var pointedAt by mutableStateOf<SkyPoint?>(null)

    /** Works out the coordinates under a screen point given as an apparent (refracted) horizontal vector. */
    fun describePoint(apparent: Vec3): SkyPoint {
        val snap = snapshot()
        val az = horizontalAzimuth(apparent)
        val appAlt = Math.toDegrees(asin(apparent.z.coerceIn(-1.0, 1.0)))
        // Take the refraction back out to get the true direction, then turn it into RA and Dec.
        var geoAlt = appAlt
        repeat(4) { geoAlt = appAlt - Refraction.angle(geoAlt) }
        val hor = horizontalVector(az, geoAlt)
        val eqj = ((snap.horToEqj * hor) - snap.aberration).normalized()
        val eqd = snap.eqjToEqd * eqj
        val raHours = wrap360(Math.toDegrees(eqd.lon())) / 15.0
        val decDeg = Math.toDegrees(eqd.lat())
        return SkyPoint(apparent, az, appAlt, raHours, decDeg)
    }

    private var cachedSnap: SkySnapshot? = null

    /**
     * Equatorial view: the screen keeps the celestial pole on top and drags move in right
     * ascension and declination, the way a telescope on an equatorial mount turns. Off means
     * the horizon stays level. Pointing the phone (sensor mode) uses the phone's own tilt either way.
     */
    var equatorialView by mutableStateOf(prefs.getBoolean("eq_view", false))
        private set

    /** Switches between a level horizon and an equatorial view, keeping the view centre. */
    fun chooseEquatorialView(on: Boolean) {
        if (on == equatorialView) return
        equatorialView = on
        prefs.edit().putBoolean("eq_view", on).apply()
        aim(camera.forward)
        invalidate()
    }

    /** Turns the camera to [target] (a horizontal vector) in the current view orientation. */
    fun aim(target: Vec3) {
        if (equatorialView) {
            camera.aimWithPoleUp(target, snapshot().elevatedPoleHor)
        } else {
            camera.lookAt(horizontalAzimuth(target), Math.toDegrees(asin(target.z.coerceIn(-1.0, 1.0))))
        }
    }

    /**
     * Pans as a finger drag does: [rightDeg] moves the sky right and [upDeg] moves it down, so
     * the view climbs. Keeps the horizon level, or the celestial pole on top in [equatorialView].
     */
    fun panView(rightDeg: Double, upDeg: Double) {
        if (equatorialView) {
            camera.panAroundPole(snapshot().elevatedPoleHor, rightDeg, upDeg)
        } else {
            val alt = camera.altitudeDeg
            val az = camera.azimuthDeg - rightDeg / kotlin.math.max(kotlin.math.cos(Math.toRadians(alt)), 0.15)
            camera.lookAt(az, (alt + upDeg).coerceIn(-90.0, 90.0))
        }
    }

    // ------------------------------------------------------------------ following and time jumps

    /** The object the view keeps centred as time runs, or null. */
    var followTarget by mutableStateOf<SkyObjectRef?>(null)
        private set

    /** Starts keeping [ref] in the middle of the screen; turns to it first. */
    fun startFollowing(ref: SkyObjectRef) {
        goTo(ref)
        followTarget = ref
    }

    fun stopFollowing() {
        if (followTarget != null) followTarget = null
    }

    /**
     * Re-centres the followed object; call once per frame when the user isn't dragging and
     * no slew runs. Returns true while following. Following ends when the selection changes.
     */
    fun followStep(): Boolean {
        val target = followTarget ?: return false
        if (target != selection || sensorMode) { followTarget = null; return false }
        val dest = renderer?.horizontalOf(target, snapshot()) ?: return false
        aim(dest)
        return true
    }

    /**
     * Sets the clock to [millis], pauses it there and turns to [ref], so the user sees the
     * object at that moment, for example when it rises or stands highest.
     */
    fun jumpToTime(ref: SkyObjectRef, millis: Long) {
        clock.setTime(millis)
        clock.setRate(0.0)
        goTo(ref)
        if (followTarget != null) followTarget = ref
    }

    init {
        loadSettings()
        camera.lookAt(prefs.getFloat("cam_az", 180f).toDouble(), prefs.getFloat("cam_alt", 35f).toDouble())
        camera.fovDeg = prefs.getFloat("cam_fov", 75f).toDouble()
        if (equatorialView) aim(camera.forward)
    }

    /** Loads the catalogues; call off the main thread. */
    fun loadData() {
        if (data != null) return
        val src = DataSource { name -> context.assets.open(name).buffered() }
        val d = SkyData.load(src)
        renderer = SkyRenderer(d)
        search = SearchIndex(d)
        infoBuilder = InfoBuilder(d) { millis -> formatDateTime(millis) }
        cities = runCatching { io.github.hariprashadravikumar.skyglass.core.search.CityIndex.load(src) }.getOrNull()
        // Compose state must change on the main thread.
        android.os.Handler(android.os.Looper.getMainLooper()).post { data = d }
        // A saved place from before cities were loaded may lack a time zone; fill it in now.
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            if (hasLocation && location.timeZoneId == null) updateLocation(location)
        }
    }

    fun snapshot(): SkySnapshot {
        val now = clock.now()
        val c = cachedSnap
        // Positions change by under an arcsecond in 200 ms of real time; rebuild sooner when fast-forwarding.
        val maxAge = if (clock.isFast) 0 else 200
        if (c != null && c.location == location && kotlin.math.abs(c.utcMillis - now) <= maxAge) return c
        val s = SkySnapshot(now, location)
        cachedSnap = s
        return s
    }

    fun info(ref: SkyObjectRef): ObjectInfo? = infoBuilder?.build(ref, snapshot())

    fun updateLocation(loc: GeoLocation) {
        // Places typed in as coordinates borrow the time zone of a nearby city.
        val withZone = if (loc.timeZoneId != null) loc else {
            val near = cities?.nearest(loc.latitude, loc.longitude)
            val km = near?.let { io.github.hariprashadravikumar.skyglass.core.search.CityIndex.distanceKm(loc.latitude, loc.longitude, it.latitude, it.longitude) }
            if (near != null && km != null && km < 600 && near.timeZone.isNotEmpty()) loc.copy(timeZoneId = near.timeZone) else loc
        }
        location = withZone
        hasLocation = true
        prefs.edit().putFloat("lat", withZone.latitude.toFloat()).putFloat("lon", withZone.longitude.toFloat())
            .putFloat("elev", withZone.elevationMeters.toFloat()).putString("loc_name", withZone.name)
            .putString("loc_tz", withZone.timeZoneId).apply()
        // The pole sits at a new altitude, and may change hemisphere.
        if (equatorialView) aim(camera.forward)
        invalidate()
    }

    /** The observing site's time zone; times in the app are shown in it. */
    val timeZone: java.util.TimeZone
        get() = location.timeZoneId?.let { java.util.TimeZone.getTimeZone(it) } ?: java.util.TimeZone.getDefault()

    /** Short zone name, shown next to times when it differs from the phone's own zone. */
    fun zoneLabel(millis: Long): String? {
        val tz = timeZone
        if (tz.getOffset(millis) == java.util.TimeZone.getDefault().getOffset(millis)) return null
        return tz.getDisplayName(tz.inDaylightTime(Date(millis)), java.util.TimeZone.SHORT)
    }

    fun timeFormat(): DateFormat = DateFormat.getTimeInstance(DateFormat.SHORT).apply { timeZone = this@SkyController.timeZone }
    fun dateFormat(style: Int = DateFormat.MEDIUM): DateFormat = DateFormat.getDateInstance(style).apply { timeZone = this@SkyController.timeZone }
    fun dateTimeFormat(dateStyle: Int = DateFormat.MEDIUM, timeStyle: Int = DateFormat.SHORT): DateFormat =
        DateFormat.getDateTimeInstance(dateStyle, timeStyle).apply { timeZone = this@SkyController.timeZone }

    private fun loadLocation(): GeoLocation = if (prefs.contains("lat")) GeoLocation(
        prefs.getFloat("lat", 0f).toDouble(), prefs.getFloat("lon", 0f).toDouble(),
        prefs.getFloat("elev", 0f).toDouble(), prefs.getString("loc_name", "") ?: "", prefs.getString("loc_tz", null),
    ) else GeoLocation(51.4779, -0.0015, 46.0, "Greenwich", "Europe/London")

    fun toggleNightMode() {
        nightMode = !nightMode
        prefs.edit().putBoolean("night", nightMode).apply()
    }

    /**
     * Applies [change] to the settings and redraws. Saves them too unless [save] is false, as
     * while a slider is dragged; call [persistSettings] when it is let go.
     */
    fun updateSettings(save: Boolean = true, change: SkySettings.() -> Unit) {
        settings.change()
        settingsVersion++
        if (save) saveSettings()
        invalidate()
    }

    /** Saves the current settings. */
    fun persistSettings() = saveSettings()

    private fun saveSettings() {
        val s = settings
        prefs.edit()
            .putBoolean("s_lines", s.constellationLines).putBoolean("s_names", s.constellationNames)
            .putBoolean("s_bounds", s.constellationBoundaries).putBoolean("s_starnames", s.starNames)
            .putBoolean("s_dso", s.deepSky).putBoolean("s_dsolabels", s.deepSkyLabels)
            .putBoolean("s_mw", s.milkyWay).putBoolean("s_atm", s.atmosphere).putBoolean("s_ground", s.ground)
            .putBoolean("s_card", s.cardinalPoints).putBoolean("s_azgrid", s.altAzGrid).putBoolean("s_eqgrid", s.equatorialGrid)
            .putBoolean("s_ecl", s.ecliptic).putBoolean("s_equator", s.celestialEquator).putBoolean("s_merid", s.meridian)
            .putBoolean("s_planetlabels", s.planetLabels).putFloat("s_starscale", s.starScale).putInt("s_bortle", s.bortle)
            .putFloat("s_magboost", s.magnitudeBoost).putString("s_landscape", s.landscape.name)
            .putBoolean("s_dsoimages", s.deepSkyImages)
            .apply()
    }

    private fun loadSettings() {
        val s = settings
        s.constellationLines = prefs.getBoolean("s_lines", s.constellationLines)
        s.constellationNames = prefs.getBoolean("s_names", s.constellationNames)
        s.constellationBoundaries = prefs.getBoolean("s_bounds", s.constellationBoundaries)
        s.starNames = prefs.getBoolean("s_starnames", s.starNames)
        s.deepSky = prefs.getBoolean("s_dso", s.deepSky)
        s.deepSkyLabels = prefs.getBoolean("s_dsolabels", s.deepSkyLabels)
        s.milkyWay = prefs.getBoolean("s_mw", s.milkyWay)
        s.atmosphere = prefs.getBoolean("s_atm", s.atmosphere)
        s.ground = prefs.getBoolean("s_ground", s.ground)
        s.cardinalPoints = prefs.getBoolean("s_card", s.cardinalPoints)
        s.altAzGrid = prefs.getBoolean("s_azgrid", s.altAzGrid)
        s.equatorialGrid = prefs.getBoolean("s_eqgrid", s.equatorialGrid)
        s.ecliptic = prefs.getBoolean("s_ecl", s.ecliptic)
        s.celestialEquator = prefs.getBoolean("s_equator", s.celestialEquator)
        s.meridian = prefs.getBoolean("s_merid", s.meridian)
        s.planetLabels = prefs.getBoolean("s_planetlabels", s.planetLabels)
        s.starScale = prefs.getFloat("s_starscale", s.starScale)
        s.bortle = prefs.getInt("s_bortle", s.bortle)
        s.magnitudeBoost = prefs.getFloat("s_magboost", s.magnitudeBoost)
        s.landscape = runCatching { io.github.hariprashadravikumar.skyglass.core.render.Landscape.valueOf(prefs.getString("s_landscape", s.landscape.name)!!) }
            .getOrDefault(s.landscape)
        s.deepSkyImages = prefs.getBoolean("s_dsoimages", s.deepSkyImages)
    }

    fun saveCamera() {
        prefs.edit().putFloat("cam_az", camera.azimuthDeg.toFloat()).putFloat("cam_alt", camera.altitudeDeg.toFloat())
            .putFloat("cam_fov", camera.fovDeg.toFloat()).apply()
    }

    // ------------------------------------------------------------------ camera animation

    private var slewFrom: Pair<Vec3, Vec3>? = null
    private var slewTarget: SkyObjectRef? = null
    private var slewStart = 0L
    private var slewFovFrom = 0.0
    private var slewFovTo = 0.0
    private val slewDuration = 900L

    val isAnimating get() = slewTarget != null

    /** Smoothly turns the camera to [ref] and selects it. */
    fun goTo(ref: SkyObjectRef, zoomFov: Double? = null) {
        sensorMode = false
        selection = ref
        slewFrom = camera.forward to camera.up
        slewTarget = ref
        slewStart = System.currentTimeMillis()
        slewFovFrom = camera.fovDeg
        slewFovTo = zoomFov ?: camera.fovDeg
        invalidate()
    }

    /** Advances the slew; returns true while it still runs. */
    fun stepAnimation(): Boolean {
        val target = slewTarget ?: return false
        val (f0, _) = slewFrom ?: return false
        val r = renderer ?: return false
        val dest = r.horizontalOf(target, snapshot()) ?: run { slewTarget = null; return false }
        val t = ((System.currentTimeMillis() - slewStart).toDouble() / slewDuration).coerceIn(0.0, 1.0)
        val e = t * t * (3 - 2 * t)
        val f = slerp(f0, dest, e)
        aim(f)
        camera.fovDeg = slewFovFrom + (slewFovTo - slewFovFrom) * e
        if (t >= 1.0) { slewTarget = null; saveCamera() }
        return t < 1.0
    }

    fun cancelAnimation() { slewTarget = null }

    private fun slerp(a: Vec3, b: Vec3, t: Double): Vec3 {
        val dot = (a dot b).coerceIn(-1.0, 1.0)
        val omega = acos(dot)
        if (omega < 1e-6) return b
        val s = sin(omega)
        return (a * (sin((1 - t) * omega) / s) + b * (sin(t * omega) / s)).normalized()
    }

    fun formatDateTime(millis: Long): String =
        dateTimeFormat().format(Date(millis)) + (zoneLabel(millis)?.let { " $it" } ?: "")
}

/** Circles that show what a pair of binoculars, a finder or a telescope would take in. */
enum class FovCircle(val label: String, val degrees: Double) {
    NONE("None", 0.0),
    BINOCULARS("Binoculars 7°", 7.0),
    FINDER("Finder 5°", 5.0),
    TELESCOPE_WIDE("Telescope 1°", 1.0),
    TELESCOPE_NARROW("Telescope 0.5°", 0.5),
    CUSTOM("Custom", 0.0),
}

/** A long-pressed point: where it is on the screen's sky and its coordinates. */
class SkyPoint(
    /** Apparent horizontal direction, used to mark the spot. */
    val hor: Vec3,
    val azimuthDeg: Double,
    val altitudeDeg: Double,
    /** Right ascension of date in hours. */
    val raHours: Double,
    /** Declination of date in degrees. */
    val decDeg: Double,
)

fun formatDegrees(deg: Double): String = if (deg >= 10) "%.0f°".format(deg) else if (deg >= 1) "%.1f°".format(deg) else "%.0f′".format(deg * 60)
