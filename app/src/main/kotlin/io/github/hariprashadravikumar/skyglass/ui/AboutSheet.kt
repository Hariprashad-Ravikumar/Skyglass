package io.github.hariprashadravikumar.skyglass.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.hariprashadravikumar.skyglass.BuildConfig

internal const val REPO_URL = "https://github.com/Hariprashad-Ravikumar/Skyglass"

/** One data source or library and the license it comes under. */
private class Credit(val what: String, val source: String, val license: String)

private val CREDITS = listOf(
    Credit(
        "Stars",
        "HYG database v4.1 by David Nash (astronexus), a merge of the Hipparcos, Yale Bright Star and Gliese catalogues. " +
            "Proper names follow the IAU Working Group on Star Names.",
        "CC BY-SA 4.0",
    ),
    Credit(
        "Deep sky objects",
        "OpenNGC by Mattia Verga (NGC, IC and Messier objects), plus a few Messier entries from d3-celestial.",
        "CC BY-SA 4.0 (OpenNGC), BSD 3-Clause (d3-celestial)",
    ),
    Credit(
        "Constellations",
        "d3-celestial by Olaf Frohn: stick figures after the IAU constellation charts, label positions, " +
            "and boundaries from Davenhall and Leggett (1989), VizieR VI/49.",
        "BSD 3-Clause",
    ),
    Credit(
        "Milky Way",
        "Outline contours from d3-celestial by Olaf Frohn, after the Milky Way Outline Catalog by José R. Vieira.",
        "BSD 3-Clause",
    ),
    Credit(
        "Cities",
        "Natural Earth 1:10m Populated Places.",
        "Public domain",
    ),
    Credit(
        "Sun, Moon and planets",
        "Astronomy Engine by Don Cross, which uses VSOP87 and a full lunar theory.",
        "MIT",
    ),
)

@Composable
fun AboutSheet() {
    val context = LocalContext.current
    Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp).verticalScroll(rememberScrollState())) {
        SheetTitle("About Skyglass")
        Text("Version ${BuildConfig.VERSION_NAME}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        Text("A free planetarium for your phone. It shows the stars, planets and deep sky objects above you, " +
            "worked out for your place and time.",
            fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurface)

        SectionLabel("Your privacy")
        Text("Skyglass has no internet permission. Your location is only used to work out the sky and stays on this phone.",
            fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)

        SectionLabel("Open source")
        Text("The app's code is free to use, change and share under the MIT License.",
            fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(8.dp))
        FilledTonalButton(onClick = { openLink(context, REPO_URL) }) {
            Icon(Icons.Filled.Code, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text("Source code on GitHub")
        }

        SectionLabel("Data and credits")
        Text("Skyglass is built on the work of these people and projects. Thank you.",
            fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
        for (credit in CREDITS) {
            Spacer(Modifier.height(12.dp))
            Text(credit.what, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
            Text(credit.source, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("License: ${credit.license}", fontSize = 12.sp, color = MaterialTheme.colorScheme.secondary)
        }
        HorizontalDivider(Modifier.padding(vertical = 16.dp))
        Text("The star and deep sky data is shared under CC BY-SA 4.0, so changed copies of it must keep these credits " +
            "and use the same license. Full details are in DATA-LICENSES.md in the source code.",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

internal fun openLink(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, "No browser found. The address is $url", Toast.LENGTH_LONG).show()
    }
}
