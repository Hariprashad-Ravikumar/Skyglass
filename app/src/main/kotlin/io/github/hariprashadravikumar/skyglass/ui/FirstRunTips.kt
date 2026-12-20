package io.github.hariprashadravikumar.skyglass.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hariprashadravikumar.skyglass.SkyPoint
import io.github.hariprashadravikumar.skyglass.core.astro.Formats

/** A short welcome shown the first time the app opens. */
@Composable
fun FirstRunTips(onDone: () -> Unit) {
    BackHandler(onBack = onDone)
    Box(
        Modifier.fillMaxSize().background(Color(0x99000000))
            // Catch taps so the sky underneath doesn't move while the tips are up.
            .pointerInput(Unit) { detectTapGestures { } },
        contentAlignment = Alignment.Center,
    ) {
        Surface(color = GlassStrong, shape = RoundedCornerShape(24.dp), modifier = Modifier.padding(24.dp).widthIn(max = 420.dp)) {
            Column(Modifier.padding(22.dp)) {
                Text("Welcome to Skyglass", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.height(4.dp))
                Text("A few things to get you started.", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(16.dp))
                Tip(Icons.Filled.TouchApp, "Look around", "Drag to look around the sky. Pinch to zoom in and out.")
                Tip(Icons.Outlined.Info, "Find out more", "Tap a star or planet to see what it is. Press and hold anywhere to see the coordinates there.")
                Tip(Icons.Filled.Explore, "Point at the sky", "Turn on Point at the bottom and hold your phone up. The screen follows where you aim.")
                Spacer(Modifier.height(12.dp))
                Button(onClick = onDone, modifier = Modifier.align(Alignment.End)) { Text("Got it") }
            }
        }
    }
}

@Composable
private fun Tip(icon: ImageVector, title: String, text: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.size(38.dp).clip(CircleShape).background(Accent.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = Accent, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
            Text(text, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Small card with the coordinates of a long-pressed point. */
@Composable
fun PointCard(point: SkyPoint, onClose: () -> Unit) {
    Surface(
        color = GlassStrong, shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("This point in the sky", fontSize = 13.sp, color = Accent, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                CoordRow("Azimuth", Formats.dms(point.azimuthDeg, signed = false))
                CoordRow("Altitude", Formats.dms(point.altitudeDeg))
                CoordRow("RA (of date)", Formats.hms(point.raHours))
                CoordRow("Dec (of date)", Formats.dms(point.decDeg))
            }
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Close") }
        }
    }
}

@Composable
private fun CoordRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 1.dp)) {
        Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.45f))
        Text(value, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface, modifier = Modifier.weight(0.55f))
    }
}
