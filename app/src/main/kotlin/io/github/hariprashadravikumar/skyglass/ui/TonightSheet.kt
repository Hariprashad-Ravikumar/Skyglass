package io.github.hariprashadravikumar.skyglass.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hariprashadravikumar.skyglass.SkyController
import io.github.hariprashadravikumar.skyglass.core.astro.NightSummary
import io.github.hariprashadravikumar.skyglass.core.astro.SkyEvent
import io.github.hariprashadravikumar.skyglass.core.astro.TonightPlanner
import io.github.hariprashadravikumar.skyglass.core.render.SkyObjectRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Date

/** "What's up tonight" plus the next two months of sky events, worked out for the current place. */
@Composable
fun TonightSheet(c: SkyController, onShow: (SkyObjectRef, Long?) -> Unit) {
    val loc = c.location
    // Results are tied to the place they were worked out for, so a new place never shows old numbers.
    var night by remember(loc) { mutableStateOf<NightSummary?>(null) }
    var events by remember(loc) { mutableStateOf<List<SkyEvent>?>(null) }
    var failed by remember(loc) { mutableStateOf(false) }
    LaunchedEffect(loc) {
        val start = c.clock.now()
        val planner = TonightPlanner(loc)
        val n = withContext(Dispatchers.Default) { try { planner.night(start) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { null } }
        night = n
        failed = n == null
        events = withContext(Dispatchers.Default) { try { planner.events(start, 60) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { emptyList() } }
    }
    val time = c.timeFormat()
    val date = c.dateFormat()
    fun t(ms: Long?) = ms?.let { time.format(Date(it)) } ?: "—"

    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp).verticalScroll(rememberScrollState())) {
        Text("Tonight", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        val zone = c.zoneLabel(c.clock.now())
        Text(loc.name.ifBlank { "%.2f°, %.2f°".format(loc.latitude, loc.longitude) } + (zone?.let { " · times in $it" } ?: ""),
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val n = night
        if (n == null && failed) {
            Spacer(Modifier.height(16.dp))
            Text("Skyglass couldn't work out tonight's sky for this place.", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        if (n == null) {
            Spacer(Modifier.height(24.dp))
            CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
            return@Column
        }
        Spacer(Modifier.height(12.dp))
        Card {
            when {
                n.polarDay -> Line("Sun", "Up all night")
                n.polarNight -> Line("Sun", "Below the horizon all day")
                else -> {
                    Line("Sunset", t(n.sunset))
                    Line("Fully dark", if (n.darkness == null) "Not fully dark tonight" else "${t(n.astronomicalDusk)} to ${t(n.astronomicalDawn)}")
                    Line("Sunrise", t(n.sunrise))
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        Card(onClick = { onShow(SkyObjectRef.Planet(io.github.hariprashadravikumar.skyglass.core.astro.SolarBody.MOON), null) }) {
            Line("Moon", "${n.moonPhaseName}, %.0f%% lit".format(n.moonIlluminatedFraction * 100))
            // A snapshot works out every body's position: build it once per night and place.
            val moonUpAtMidnight = remember(n, loc) {
                io.github.hariprashadravikumar.skyglass.core.astro.SkySnapshot(n.solarMidnight, loc).moon.altitudeDeg > 0
            }
            Line("Moonrise / moonset", when {
                n.moonrise == null && n.moonset == null && moonUpAtMidnight -> "Up all night"
                n.moonrise == null && n.moonset == null -> "Below the horizon all night"
                else -> "${t(n.moonrise)} / ${t(n.moonset)}"
            })
            val h = n.moonFreeDarkMillis / 3_600_000.0
            Line("Dark sky without the Moon", if (h < 0.1) "None tonight" else "%.1f hours".format(h))
        }
        Section("Planets you can see")
        if (n.planets.isEmpty()) {
            Text("No bright planets are well placed tonight.", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        for (p in n.planets) {
            Card(onClick = { onShow(SkyObjectRef.Planet(p.body), p.bestTime) }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(p.body.displayName, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f))
                    Text("mag %.1f".format(p.magnitude), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("Visible ${t(p.visible.startMillis)} to ${t(p.visible.endMillis)}. Best at ${t(p.bestTime)}, " +
                    "${compass(p.azimuthAtBestDeg)}, %.0f° up.".format(p.maxAltitudeDeg),
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Section("Coming up")
        val ev = events
        if (ev == null) {
            Text("Working out the next two months…", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (ev.isEmpty()) {
            Text("No events found for the next two months.", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        for (e in ev.orEmpty().take(40)) {
            val body = e.body
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = body != null) { if (body != null) onShow(SkyObjectRef.Planet(body), e.timeMillis) }
                    .padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.width(92.dp)) {
                    Text(date.format(Date(e.timeMillis)), fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                    Text(time.format(Date(e.timeMillis)), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(Modifier.weight(1f)) {
                    Text(e.title, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
                    e.detail?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
    }
}

private fun compass(az: Double) = arrayOf("north", "northeast", "east", "southeast", "south", "southwest", "west", "northwest")[(((az % 360) + 382.5) / 45).toInt() % 8]

@Composable
private fun Section(t: String) {
    Text(t, fontSize = 13.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(top = 18.dp, bottom = 6.dp))
}

@Composable
private fun Card(onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    val mod = Modifier.fillMaxWidth().padding(vertical = 3.dp)
    if (onClick != null) {
        Surface(onClick = onClick, shape = shape, color = Color(0x33FFFFFF), modifier = mod) { Column(Modifier.padding(12.dp)) { content() } }
    } else {
        Surface(shape = shape, color = Color(0x33FFFFFF), modifier = mod) { Column(Modifier.padding(12.dp)) { content() } }
    }
}

@Composable
private fun Line(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.5f))
        Text(value, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(0.5f))
    }
}
