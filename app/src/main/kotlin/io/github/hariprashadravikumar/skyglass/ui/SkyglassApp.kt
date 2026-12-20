package io.github.hariprashadravikumar.skyglass.ui

import android.Manifest
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.hariprashadravikumar.skyglass.applyRedFilter
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.NightsStay
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.BlurOn
import androidx.compose.material.icons.outlined.Grid4x4
import androidx.compose.material.icons.outlined.Landscape
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.hariprashadravikumar.skyglass.FovCircle
import io.github.hariprashadravikumar.skyglass.LocationHelper
import io.github.hariprashadravikumar.skyglass.ShareSky
import io.github.hariprashadravikumar.skyglass.SkyPoint
import io.github.hariprashadravikumar.skyglass.formatDegrees
import io.github.hariprashadravikumar.skyglass.SkyController
import io.github.hariprashadravikumar.skyglass.SkyView
import io.github.hariprashadravikumar.skyglass.core.astro.GeoLocation
import io.github.hariprashadravikumar.skyglass.core.astro.RiseTransitSet
import io.github.hariprashadravikumar.skyglass.core.render.SkyObjectRef
import io.github.hariprashadravikumar.skyglass.core.render.SkySettings
import io.github.hariprashadravikumar.skyglass.core.search.SearchResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

internal val Accent = Color(0xFFFFC857)
internal val Glass = Color(0xCC0E1426)
internal val GlassStrong = Color(0xF00E1426)

private val SkyglassColors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF1B1300),
    secondary = Color(0xFF8FB4F0),
    surface = Color(0xFF0E1426),
    surfaceContainerLow = Color(0xFF111A30),
    surfaceContainer = Color(0xFF131D36),
    surfaceContainerHigh = Color(0xFF17223F),
    background = Color(0xFF02030A),
    onSurface = Color(0xFFE6EAF4),
    onSurfaceVariant = Color(0xFFA9B3C9),
    outline = Color(0xFF3A4766),
)

private enum class Sheet { NONE, LAYERS, TIME, LOCATION, TONIGHT, ABOUT }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SkyglassApp(c: SkyController) {
    MaterialTheme(colorScheme = SkyglassColors) {
        val context = LocalContext.current
        var sheet by remember {
            mutableStateOf(when (c.initialSheet) { "tonight" -> Sheet.TONIGHT; "layers" -> Sheet.LAYERS; "time" -> Sheet.TIME; else -> Sheet.NONE })
        }
        var searching by remember { mutableStateOf(false) }
        var skyView by remember { mutableStateOf<SkyView?>(null) }
        val scope = rememberCoroutineScope()
        var confirmShare by remember { mutableStateOf(false) }
        val shareNow: () -> Unit = {
            skyView?.let { v -> scope.launch { ShareSky.share(context, v, c) } }
        }
        val shareView: () -> Unit = {
            sheet = Sheet.NONE
            // The system share screen can't be tinted red, so ask before it lights up a dark-adapted eye.
            confirmShare = c.nightMode
            if (!c.nightMode) shareNow()
        }

        val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
            if (granted.values.any { it }) {
                LocationHelper.requestOnce(context) { loc -> if (loc != null) c.updateLocation(loc.copy(name = c.cities?.nearest(loc.latitude, loc.longitude)?.let { "Near ${it.name}" } ?: "Current location", timeZoneId = java.util.TimeZone.getDefault().id)) }
            } else if (!c.hasLocation) sheet = Sheet.LOCATION
        }
        LaunchedEffect(Unit) {
            if (!c.hasLocation) {
                if (LocationHelper.hasPermission(context)) {
                    LocationHelper.requestOnce(context) { loc -> if (loc != null) c.updateLocation(loc.copy(name = c.cities?.nearest(loc.latitude, loc.longitude)?.let { "Near ${it.name}" } ?: "Current location", timeZoneId = java.util.TimeZone.getDefault().id)) }
                } else permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
            }
        }
        // A light ticker so the clock and readouts update while the sky drifts.
        var now by remember { mutableStateOf(c.clock.now()) }
        val lifecycleOwner = LocalLifecycleOwner.current
        LaunchedEffect(lifecycleOwner) {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) { now = c.clock.now(); delay(250) }
            }
        }
        LaunchedEffect(c.data) { skyView?.invalidate() }
        LaunchedEffect(c.sensorMode) { skyView?.setSensorActive(c.sensorMode) }

        Box(Modifier.fillMaxSize().background(Color(0xFF02030A))) {
            AndroidView(
                modifier = Modifier.fillMaxSize().semantics { contentDescription = "Sky view" },
                factory = { ctx -> SkyView(ctx, c).also { v -> skyView = v; c.invalidate = { v.invalidate() } } },
                update = { v -> v.invalidate() },
            )

            if (c.data == null) {
                Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Skyglass", color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.Light)
                    Spacer(Modifier.height(8.dp))
                    Text("Loading 41,000 stars…", color = Color(0xFFA9B3C9), fontSize = 14.sp)
                }
            }

            TopBar(
                c = c, now = now,
                onSearch = { searching = true },
                onTime = { sheet = Sheet.TIME },
                onLocation = { sheet = Sheet.LOCATION },
                onTonight = { sheet = Sheet.TONIGHT },
                modifier = Modifier.align(Alignment.TopCenter),
            )

            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()) {
                val point = c.pointedAt
                val lastPoint = remember { mutableStateOf<SkyPoint?>(null) }
                if (point != null) lastPoint.value = point
                // The coordinates card goes away by itself after a while.
                LaunchedEffect(point) {
                    if (point != null) {
                        delay(12_000)
                        if (c.pointedAt === point) { c.pointedAt = null; skyView?.invalidate() }
                    }
                }
                AnimatedVisibility(visible = point != null, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
                    lastPoint.value?.let { shown -> PointCard(shown) { c.pointedAt = null; skyView?.invalidate() } }
                }
                val sel = c.selection
                // Keep showing the last object while the card slides away.
                val lastShown = remember { mutableStateOf<SkyObjectRef?>(null) }
                if (sel != null) lastShown.value = sel
                AnimatedVisibility(visible = sel != null, enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut()) {
                    lastShown.value?.let { shown -> InfoCard(c, shown, now) { c.selection = null; skyView?.invalidate() } }
                }
                StatusLine(c, now)
                BottomBar(
                    c = c,
                    sensorAvailable = skyView?.sensorAvailable ?: true,
                    onLayers = { sheet = Sheet.LAYERS },
                )
            }

            if (searching) SearchOverlay(c, onClose = { searching = false }) { result ->
                searching = false
                val zoom = when (val r = result.ref) {
                    is SkyObjectRef.Dso -> (r.obj.majorArcmin / 60.0 * 6).coerceIn(2.0, 30.0)
                    is SkyObjectRef.ConstellationRef -> 60.0
                    is SkyObjectRef.Planet -> if (r.body.isPlanet) 2.0 else 8.0
                    else -> null
                }
                c.goTo(result.ref, zoom)
            }

            if (c.showTips && c.data != null && !searching) FirstRunTips(onDone = { c.dismissTips() })
        }

        if (sheet != Sheet.NONE) {
            val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            ModalBottomSheet(onDismissRequest = { sheet = Sheet.NONE }, sheetState = state, containerColor = GlassStrong) {
                // The sheet lives in its own window, so night mode has to be applied to it as well.
                val sheetView = LocalView.current
                DisposableEffect(c.nightMode) { applyRedFilter(sheetView.rootView, c.nightMode); onDispose {} }
                when (sheet) {
                    Sheet.LAYERS -> LayersSheet(c, onShare = shareView, onAbout = { sheet = Sheet.ABOUT })
                    Sheet.ABOUT -> AboutSheet()
                    Sheet.TIME -> TimeSheet(c, now)
                    Sheet.TONIGHT -> TonightSheet(c) { ref, atTime ->
                        sheet = Sheet.NONE
                        if (atTime != null) { c.clock.setTime(atTime); c.clock.setRate(0.0) }
                        c.goTo(ref)
                    }
                    Sheet.LOCATION -> LocationSheet(c,
                        onUseDevice = {
                            if (LocationHelper.hasPermission(context)) {
                                LocationHelper.requestOnce(context) { loc -> if (loc != null) c.updateLocation(loc.copy(name = c.cities?.nearest(loc.latitude, loc.longitude)?.let { "Near ${it.name}" } ?: "Current location", timeZoneId = java.util.TimeZone.getDefault().id)) }
                            } else permissionLauncher.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                        },
                        onDone = { sheet = Sheet.NONE })
                    Sheet.NONE -> {}
                }
            }
        }

        if (confirmShare) {
            AlertDialog(
                onDismissRequest = { confirmShare = false },
                confirmButton = { TextButton(onClick = { confirmShare = false; shareNow() }) { Text("Share") } },
                dismissButton = { TextButton(onClick = { confirmShare = false }) { Text("Cancel") } },
                text = {
                    // The dialog has its own window, so night mode has to be applied to it as well.
                    val dialogView = LocalView.current
                    DisposableEffect(c.nightMode) { applyRedFilter(dialogView.rootView, c.nightMode); onDispose {} }
                    Text("Sharing opens the phone's share screen, which isn't red. Share anyway?")
                },
                containerColor = GlassStrong,
            )
        }
    }
}

// ---------------------------------------------------------------------- top bar

@Composable
private fun TopBar(c: SkyController, now: Long, onSearch: () -> Unit, onTime: () -> Unit, onLocation: () -> Unit, onTonight: () -> Unit, modifier: Modifier) {
    Column(modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(
                onClick = onSearch, shape = RoundedCornerShape(24.dp), color = Glass,
                modifier = Modifier.weight(1f).height(46.dp),
            ) {
                Row(Modifier.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(10.dp))
                    Text("Search stars, planets, nebulae", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 15.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(8.dp))
            GlassIcon(Icons.Filled.Event, "Tonight and upcoming events", onTonight)
            Spacer(Modifier.width(6.dp))
            GlassIcon(Icons.Filled.Place, "Location", onLocation)
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Surface(onClick = onTime, shape = RoundedCornerShape(16.dp), color = Glass) {
                Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.AccessTime, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(6.dp))
                    Text(c.formatDateTime(now), color = MaterialTheme.colorScheme.onSurface, fontSize = 13.sp)
                    Spacer(Modifier.width(8.dp))
                    val live = c.clock.isLive
                    val rate = c.clock.rate
                    val tag = when {
                        live -> "LIVE"
                        rate == 0.0 -> "PAUSED"
                        rate == 1.0 -> "TIME SHIFT"
                        else -> rateLabel(rate)
                    }
                    Text(tag, color = if (live) Color(0xFF7CE0A3) else Accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Spacer(Modifier.weight(1f))
            val name = c.location.name.ifBlank { "%.2f°, %.2f°".format(c.location.latitude, c.location.longitude) }
            Box(
                Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                    .clickable(onClickLabel = "Change location", role = Role.Button, onClick = onLocation).padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(name, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, maxLines = 1)
            }
        }
    }
}

private fun rateLabel(rate: Double): String {
    val a = abs(rate)
    val s = when {
        a >= 86400 -> "${(a / 86400).roundToInt()} day/s"
        a >= 3600 -> "${(a / 3600).roundToInt()} h/s"
        a >= 60 -> "${(a / 60).roundToInt()} min/s"
        else -> "${a.roundToInt()}×"
    }
    return (if (rate < 0) "−" else "") + s
}

@Composable
private fun GlassIcon(icon: ImageVector, description: String, onClick: () -> Unit, active: Boolean = false) {
    IconButton(
        onClick = onClick,
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = if (active) Accent.copy(alpha = 0.9f) else Glass,
            contentColor = if (active) Color(0xFF1B1300) else MaterialTheme.colorScheme.onSurface,
        ),
        modifier = Modifier.size(46.dp),
    ) { Icon(icon, contentDescription = description) }
}

// ---------------------------------------------------------------------- bottom

@Composable
private fun StatusLine(c: SkyController, now: Long) {
    @Suppress("UNUSED_EXPRESSION") now
    c.frameTick
    val lm = c.renderer?.lastFrame?.limitingMagnitude ?: 0.0
    val cam = c.camera
    val dir = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")[((cam.azimuthDeg + 22.5) / 45).toInt() % 8]
    Text(
        "%s %.0f° · alt %.0f° · FOV %s · stars to mag %.1f".format(dir, cam.azimuthDeg, cam.altitudeDeg, fovText(cam.fovDeg), lm),
        color = Color(0x99C8D2E8), fontSize = 11.sp,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
    )
}

private fun fovText(f: Double) = if (f >= 10) "%.0f°".format(f) else "%.1f°".format(f)

@Composable
private fun BottomBar(c: SkyController, sensorAvailable: Boolean, onLayers: () -> Unit) {
    @Suppress("UNUSED_EXPRESSION") c.settingsVersion
    val s = c.settings
    Surface(color = Glass, shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp), modifier = Modifier.fillMaxWidth()) {
        // Each button gets an equal share of the width (48 dp or more on most phones) and 48 dp of height.
        Row(Modifier.padding(horizontal = 2.dp, vertical = 6.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            val cell = Modifier.weight(1f)
            ToolButton(Icons.Outlined.Timeline, "Lines", s.constellationLines, cell) { c.updateSettings { constellationLines = !constellationLines; constellationNames = constellationLines } }
            ToolButton(Icons.Outlined.AutoAwesome, "Deep sky", s.deepSky, cell) { c.updateSettings { deepSky = !deepSky } }
            ToolButton(Icons.Outlined.Grid4x4, "Grid", s.altAzGrid || s.equatorialGrid, cell) { c.updateSettings { altAzGrid = !(altAzGrid || equatorialGrid); equatorialGrid = false } }
            ToolButton(Icons.Outlined.BlurOn, "Air", s.atmosphere, cell) { c.updateSettings { atmosphere = !atmosphere } }
            ToolButton(Icons.Outlined.Landscape, "Ground", s.ground, cell) { c.updateSettings { ground = !ground } }
            if (sensorAvailable) ToolButton(Icons.Filled.Explore, "Point", c.sensorMode, cell) { c.sensorMode = !c.sensorMode }
            ToolButton(Icons.Filled.NightsStay, "Night", c.nightMode, cell) { c.toggleNightMode() }
            ToolButton(Icons.Filled.Layers, "More", active = false, modifier = cell, isSwitch = false, onClick = onLayers)
        }
    }
}

@Composable
private fun ToolButton(icon: ImageVector, label: String, active: Boolean, modifier: Modifier = Modifier, isSwitch: Boolean = true, onClick: () -> Unit) {
    val base = modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
    // Switches report on or off themselves; the label below the icon is what TalkBack reads.
    val action = if (isSwitch) base.toggleable(value = active, role = Role.Switch, onValueChange = { onClick() })
        else base.clickable(role = Role.Button, onClick = onClick)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = action.padding(horizontal = 4.dp, vertical = 2.dp),
    ) {
        Box(
            Modifier.size(34.dp).clip(CircleShape).background(if (active) Accent.copy(alpha = 0.18f) else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = if (active) Accent else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
        }
        Text(label, fontSize = 10.sp, color = if (active) Accent else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ---------------------------------------------------------------------- info card

@Composable
private fun InfoCard(c: SkyController, ref: SkyObjectRef, now: Long, onClose: () -> Unit) {
    // Refresh the numbers every second; positions move as time runs.
    val info = remember(ref, now / 1000) { c.info(ref) } ?: return
    var expanded by remember(ref) { mutableStateOf(false) }
    Surface(
        color = GlassStrong, shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(info.title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    Text(info.subtitle, fontSize = 13.sp, color = MaterialTheme.colorScheme.secondary)
                }
                IconButton(onClick = { c.goTo(ref) }) { Icon(Icons.Filled.CenterFocusStrong, "Center on object") }
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Close") }
            }
            Spacer(Modifier.height(8.dp))
            val rows = if (expanded) info.rows else info.rows.take(4)
            Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                for (r in rows) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        Text(r.label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.45f))
                        Text(r.value, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(0.55f))
                    }
                }
            }
            ObservingActions(c, ref, info.riseSet)
            if (info.rows.size > 4) {
                TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Show less" else "Show all details") }
            }
        }
    }
}

/**
 * Buttons that move the clock to when the object rises, stands highest or sets (and pause it
 * there), plus a switch that keeps the object in the middle of the screen as time runs.
 */
@Composable
private fun ObservingActions(c: SkyController, ref: SkyObjectRef, rts: RiseTransitSet?) {
    val fmt = remember(c.location) { c.timeFormat() }
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (rts != null) {
            val jumps = listOf("Rise" to rts.rise, "Highest" to rts.highest, "Set" to rts.set)
            for ((label, time) in jumps) {
                if (time == null) continue
                val clock = fmt.format(Date(time))
                OutlinedButton(
                    onClick = { c.jumpToTime(ref, time) },
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
                    modifier = Modifier.semantics { contentDescription = "Go to $label time, $clock" },
                ) {
                    Text("$label $clock", fontSize = 13.sp, maxLines = 1)
                }
            }
        }
        val following = c.followTarget == ref
        FilterChip(
            selected = following,
            onClick = { if (following) c.stopFollowing() else c.startFollowing(ref) },
            label = { Text("Follow") },
            leadingIcon = if (following) {
                { Icon(Icons.Filled.Check, contentDescription = null, tint = Accent, modifier = Modifier.size(18.dp)) }
            } else null,
            colors = FilterChipDefaults.filterChipColors(
                selectedContainerColor = Accent.copy(alpha = 0.22f),
                selectedLabelColor = Accent,
            ),
            modifier = Modifier.semantics {
                contentDescription = "Follow. Keeps this object in the middle as time runs"
            },
        )
    }
}

// ---------------------------------------------------------------------- search

@Composable
private fun SearchOverlay(c: SkyController, onClose: () -> Unit, onPick: (SearchResult) -> Unit) {
    BackHandler(onBack = onClose)
    var query by remember { mutableStateOf("") }
    val results = remember(query, c.data) { c.search?.search(query) ?: emptyList() }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Surface(color = Color(0xF2070B18), modifier = Modifier.fillMaxSize()) {
        Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    placeholder = { Text("Mars, Vega, M31, Orion, α Cen…") },
                    modifier = Modifier.weight(1f).focusRequester(focus),
                )
            }
            Spacer(Modifier.height(8.dp))
            if (query.isBlank()) {
                Text("Popular tonight", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.padding(8.dp))
                val popular = listOf("Moon", "Jupiter", "Saturn", "Mars", "Venus", "Sirius", "Betelgeuse", "Orion", "Pleiades", "Andromeda Galaxy", "Orion Nebula", "Polaris")
                LazyColumn {
                    items(popular) { name ->
                        val r = c.search?.search(name, 1)?.firstOrNull()
                        if (r != null) ResultRow(r) { onPick(r) }
                    }
                }
            } else {
                LazyColumn {
                    items(results) { r -> ResultRow(r) { onPick(r) } }
                }
            }
        }
    }
}

@Composable
private fun ResultRow(r: SearchResult, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp)) {
        Text(r.title, fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface)
        Text(r.subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// ---------------------------------------------------------------------- layers

@Composable
private fun LayersSheet(c: SkyController, onShare: () -> Unit, onAbout: () -> Unit) {
    @Suppress("UNUSED_EXPRESSION") c.settingsVersion
    val s = c.settings
    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 24.dp).verticalScroll(rememberScrollState())) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { SheetTitle("Sky layers") }
            FilledTonalButton(onClick = onShare) {
                Icon(Icons.Filled.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Share view")
            }
        }
        SectionLabel("View orientation")
        Toggle("Equatorial mount", c.equatorialView) { c.chooseEquatorialView(it) }
        Text(
            if (c.equatorialView) "The celestial pole stays at the top and dragging moves in right ascension and declination, like a telescope on an equatorial mount."
            else "The horizon stays level, like an altazimuth mount. Turn this on to keep the celestial pole at the top instead.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SectionLabel("Constellations")
        Toggle("Lines", s.constellationLines) { c.updateSettings { constellationLines = it } }
        Toggle("Names", s.constellationNames) { c.updateSettings { constellationNames = it } }
        Toggle("Boundaries", s.constellationBoundaries) { c.updateSettings { constellationBoundaries = it } }
        SectionLabel("Objects")
        Toggle("Star names", s.starNames) { c.updateSettings { starNames = it } }
        Toggle("Planet names", s.planetLabels) { c.updateSettings { planetLabels = it } }
        Toggle("Deep sky objects", s.deepSky) { c.updateSettings { deepSky = it } }
        Toggle("Deep sky names", s.deepSkyLabels) { c.updateSettings { deepSkyLabels = it } }
        Toggle("Deep sky pictures", s.deepSkyImages) { c.updateSettings { deepSkyImages = it } }
        Toggle("Milky Way", s.milkyWay) { c.updateSettings { milkyWay = it } }
        SectionLabel("Lines and grids")
        Toggle("Azimuth grid", s.altAzGrid) { c.updateSettings { altAzGrid = it } }
        Toggle("Equatorial grid", s.equatorialGrid) { c.updateSettings { equatorialGrid = it } }
        Toggle("Ecliptic", s.ecliptic) { c.updateSettings { ecliptic = it } }
        Toggle("Celestial equator", s.celestialEquator) { c.updateSettings { celestialEquator = it } }
        Toggle("Meridian", s.meridian) { c.updateSettings { meridian = it } }
        FovSection(c)
        SectionLabel("Landscape")
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (kind in io.github.hariprashadravikumar.skyglass.core.render.Landscape.entries) {
                FilterChip(
                    selected = s.landscape == kind,
                    onClick = { c.updateSettings { landscape = kind; ground = true } },
                    label = { Text(kind.label) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = Accent.copy(alpha = 0.22f),
                        selectedLabelColor = Accent,
                    ),
                )
            }
        }
        Toggle("Atmosphere", s.atmosphere) { c.updateSettings { atmosphere = it } }
        Toggle("Ground", s.ground) { c.updateSettings { ground = it } }
        Toggle("Compass points", s.cardinalPoints) { c.updateSettings { cardinalPoints = it } }
        SectionLabel("Light pollution: Bortle ${s.bortle} (${bortleName(s.bortle)})")
        // Sliders change the view live and save once, when let go.
        Slider(value = s.bortle.toFloat(), onValueChange = { v -> c.updateSettings(save = false) { bortle = v.roundToInt() } },
            onValueChangeFinished = { c.persistSettings() }, valueRange = 1f..9f, steps = 7)
        SectionLabel("Star size: %.1f×".format(s.starScale))
        Slider(value = s.starScale, onValueChange = { v -> c.updateSettings(save = false) { starScale = v } },
            onValueChangeFinished = { c.persistSettings() }, valueRange = 0.5f..2f)
        SectionLabel("Extra faint stars: %+.1f mag".format(s.magnitudeBoost))
        Slider(value = s.magnitudeBoost, onValueChange = { v -> c.updateSettings(save = false) { magnitudeBoost = v } },
            onValueChangeFinished = { c.persistSettings() }, valueRange = -2f..2f)
        Spacer(Modifier.height(8.dp))
        OutlinedButton(onClick = { c.updateSettings { resetTo(SkySettings()) } }) { Text("Reset to defaults") }
        HorizontalDivider(Modifier.padding(vertical = 16.dp))
        TextButton(onClick = onAbout) {
            Icon(Icons.Outlined.Info, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("About Skyglass, credits and licenses")
        }
    }
}

/** Lets the user draw a binocular or telescope circle in the middle of the view. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FovSection(c: SkyController) {
    SectionLabel("Show field of view")
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (mode in FovCircle.entries) {
            FilterChip(
                selected = c.fovCircle == mode,
                onClick = { c.chooseFovCircle(mode) },
                label = { Text(mode.label) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = Accent.copy(alpha = 0.22f),
                    selectedLabelColor = Accent,
                ),
            )
        }
    }
    if (c.fovCircle == FovCircle.CUSTOM) {
        // A log scale so small telescope fields are as easy to set as wide binocular ones.
        val minLog = log10(0.1f); val maxLog = log10(20f)
        Text("Circle size: ${formatDegrees(c.fovCustomDeg.toDouble())}", fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.padding(top = 8.dp))
        Slider(
            value = log10(c.fovCustomDeg).coerceIn(minLog, maxLog),
            onValueChange = { v -> c.chooseFovCustom(10f.pow(v), save = false) },
            onValueChangeFinished = { c.persistFovCustom() },
            valueRange = minLog..maxLog,
        )
    }
}

private fun SkySettings.resetTo(d: SkySettings) {
    constellationLines = d.constellationLines; constellationNames = d.constellationNames
    constellationBoundaries = d.constellationBoundaries; starNames = d.starNames; deepSky = d.deepSky
    deepSkyLabels = d.deepSkyLabels; milkyWay = d.milkyWay; atmosphere = d.atmosphere; ground = d.ground
    cardinalPoints = d.cardinalPoints; altAzGrid = d.altAzGrid; equatorialGrid = d.equatorialGrid
    ecliptic = d.ecliptic; celestialEquator = d.celestialEquator; meridian = d.meridian
    planetLabels = d.planetLabels; starScale = d.starScale; bortle = d.bortle; magnitudeBoost = d.magnitudeBoost
    landscape = d.landscape; deepSkyImages = d.deepSkyImages; twinkle = d.twinkle
}

private fun bortleName(b: Int) = when (b) {
    1 -> "pristine"; 2 -> "truly dark"; 3 -> "rural"; 4 -> "rural edge"; 5 -> "suburban"
    6 -> "bright suburban"; 7 -> "suburb edge of city"; 8 -> "city"; else -> "inner city"
}

@Composable
internal fun SheetTitle(t: String) {
    Text(t, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(bottom = 8.dp))
}

@Composable
internal fun SectionLabel(t: String) {
    Text(t, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
}

@Composable
private fun Toggle(label: String, value: Boolean, onChange: (Boolean) -> Unit) {
    // The whole row is one switch for TalkBack, with its label read out, and at least 48 dp tall.
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
        .toggleable(value = value, role = Role.Switch, onValueChange = onChange).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(1f))
        Switch(checked = value, onCheckedChange = null)
    }
}

// ---------------------------------------------------------------------- time

@Composable
private fun TimeSheet(c: SkyController, now: Long) {
    val context = LocalContext.current
    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
        SheetTitle("Time")
        Text(c.dateTimeFormat(DateFormat.FULL, DateFormat.MEDIUM).format(Date(now)) + (c.zoneLabel(now)?.let { " $it" } ?: ""),
            fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = {
                val cal = Calendar.getInstance(c.timeZone).apply { timeInMillis = c.clock.now() }
                DatePickerDialog(context, { _, y, m, d ->
                    cal.set(y, m, d); c.clock.setTime(cal.timeInMillis); c.invalidate()
                }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).also {
                    it.show(); it.window?.decorView?.let { v -> applyRedFilter(v, c.nightMode) }
                }
            }) { Text("Pick date") }
            FilledTonalButton(onClick = {
                val cal = Calendar.getInstance(c.timeZone).apply { timeInMillis = c.clock.now() }
                TimePickerDialog(context, { _, h, min ->
                    cal.set(Calendar.HOUR_OF_DAY, h); cal.set(Calendar.MINUTE, min); c.clock.setTime(cal.timeInMillis); c.invalidate()
                }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), android.text.format.DateFormat.is24HourFormat(context)).also {
                    it.show(); it.window?.decorView?.let { v -> applyRedFilter(v, c.nightMode) }
                }
            }) { Text("Pick time") }
            Button(onClick = { c.clock.resetToNow(); c.invalidate() }) { Text("Now") }
        }
        SectionLabel("Step")
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val steps = listOf("−1 d" to -86_400_000L, "−1 h" to -3_600_000L, "−10 m" to -600_000L,
                "+10 m" to 600_000L, "+1 h" to 3_600_000L, "+1 d" to 86_400_000L)
            for ((label, ms) in steps) {
                OutlinedButton(onClick = { c.clock.shift(ms); c.invalidate() }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp)) {
                    Text(label, fontSize = 12.sp)
                }
            }
        }
        SectionLabel("Speed")
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            IconButton(onClick = { c.clock.setRate(nextRate(c.clock.rate, -1)); c.invalidate() }) { Icon(Icons.Filled.FastRewind, "Slower or backwards") }
            IconButton(onClick = { c.clock.setRate(if (c.clock.rate == 0.0) 1.0 else 0.0); c.invalidate() }) {
                Icon(if (c.clock.rate == 0.0) Icons.Filled.PlayArrow else Icons.Filled.Pause, "Play or pause")
            }
            IconButton(onClick = { c.clock.setRate(nextRate(c.clock.rate, 1)); c.invalidate() }) { Icon(Icons.Filled.FastForward, "Faster") }
            Text(when (val r = c.clock.rate) { 0.0 -> "Paused"; 1.0 -> "Real time"; else -> rateLabel(r) },
                color = Accent, fontSize = 14.sp)
        }
    }
}

private val RATE_STEPS = doubleArrayOf(-86400.0, -3600.0, -600.0, -60.0, -10.0, -1.0, 0.0, 1.0, 10.0, 60.0, 600.0, 3600.0, 86400.0)

private fun nextRate(current: Double, dir: Int): Double {
    val i = RATE_STEPS.indexOfFirst { it >= current }.let { if (it < 0) RATE_STEPS.size - 1 else it }
    val exact = RATE_STEPS.getOrNull(i) == current
    val j = when {
        dir > 0 -> if (exact) i + 1 else i
        else -> i - 1
    }
    return RATE_STEPS[j.coerceIn(0, RATE_STEPS.size - 1)]
}

// ---------------------------------------------------------------------- location

@Composable
private fun LocationSheet(c: SkyController, onUseDevice: () -> Unit, onDone: () -> Unit) {
    var lat by remember { mutableStateOf("%.4f".format(c.location.latitude)) }
    var lon by remember { mutableStateOf("%.4f".format(c.location.longitude)) }
    var name by remember { mutableStateOf(c.location.name) }
    var error by remember { mutableStateOf<String?>(null) }
    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp)) {
        SheetTitle("Location")
        Text("Skyglass works out the sky for where you stand. Your location stays on this phone.",
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Button(onClick = { onUseDevice(); onDone() }) {
            Icon(Icons.Filled.MyLocation, null); Spacer(Modifier.width(8.dp)); Text("Use this phone's location")
        }
        HorizontalDivider(Modifier.padding(vertical = 16.dp))
        var cityQuery by remember { mutableStateOf("") }
        OutlinedTextField(value = cityQuery, onValueChange = { cityQuery = it }, singleLine = true,
            label = { Text("Search for a city") }, modifier = Modifier.fillMaxWidth())
        val matches = remember(cityQuery) { if (cityQuery.length >= 2) c.cities?.search(cityQuery, 6) ?: emptyList() else emptyList() }
        for (city in matches) {
            Text(city.label, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .clickable { c.updateLocation(city.toLocation()); onDone() }.heightIn(min = 48.dp)
                    .padding(vertical = 10.dp, horizontal = 4.dp).wrapContentHeight(Alignment.CenterVertically))
        }
        HorizontalDivider(Modifier.padding(vertical = 16.dp))
        Text("Or enter coordinates", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Place name (optional)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = lat, onValueChange = { lat = it }, label = { Text("Latitude °N") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
            OutlinedTextField(value = lon, onValueChange = { lon = it }, label = { Text("Longitude °E") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = Modifier.weight(1f))
        }
        error?.let { Text(it, color = Color(0xFFFF8A80), fontSize = 12.sp) }
        Spacer(Modifier.height(10.dp))
        Button(onClick = {
            val la = lat.replace(',', '.').toDoubleOrNull()
            val lo = lon.replace(',', '.').toDoubleOrNull()
            if (la == null || lo == null || la !in -90.0..90.0 || lo !in -180.0..180.0) {
                error = "Latitude runs from −90 to 90 and longitude from −180 to 180."
            } else {
                c.updateLocation(GeoLocation(la, lo, 0.0, name.trim()))
                onDone()
            }
        }) { Text("Save location") }
    }
}
