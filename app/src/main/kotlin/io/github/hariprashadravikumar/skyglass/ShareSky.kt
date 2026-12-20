package io.github.hariprashadravikumar.skyglass

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

/** Saves the current sky view as a picture and opens the share sheet. */
object ShareSky {
    private const val DIR = "shared"
    /** Shared pictures kept on disk, the new one included. */
    private const val KEEP = 3

    /** Call from the main thread; the picture is drawn there and saved in the background. */
    suspend fun share(context: Context, view: SkyView, c: SkyController) {
        val bmp = view.renderToBitmap()
        if (bmp == null) {
            Toast.makeText(context, "The sky is still loading. Try again in a moment.", Toast.LENGTH_SHORT).show()
            return
        }
        val place = c.location.name.ifBlank { "%.2f°, %.2f°".format(c.location.latitude, c.location.longitude) }
        addCaption(bmp, c.formatDateTime(c.clock.now()), place, context.resources.displayMetrics.density)
        val file = withContext(Dispatchers.IO) {
            runCatching {
                val dir = File(context.cacheDir, DIR).apply { mkdirs() }
                // Keep the last few pictures: the app a picture went to may still be reading it.
                dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEEP - 1)?.forEach { it.delete() }
                val f = File(dir, "skyglass-${System.currentTimeMillis()}.png")
                FileOutputStream(f).use { out -> bmp.compress(Bitmap.CompressFormat.PNG, 100, out) }
                f
            }.getOrNull()
        }
        bmp.recycle()
        if (file == null) {
            Toast.makeText(context, "Couldn't save the picture.", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri("", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "Share the sky")
        if (context !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(chooser)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(context, "No app on this phone can share pictures.", Toast.LENGTH_SHORT).show()
        }
    }

    /** Adds a dark strip along the bottom with the app name, the time and the place. */
    private fun addCaption(bmp: Bitmap, time: String, place: String, density: Float) {
        val canvas = Canvas(bmp)
        val h = bmp.height.toFloat()
        val w = bmp.width.toFloat()
        val band = 64f * density
        val shade = Paint().apply {
            shader = LinearGradient(0f, h - band * 1.6f, 0f, h, Color.TRANSPARENT, Color.argb(220, 2, 3, 10), Shader.TileMode.CLAMP)
        }
        canvas.drawRect(0f, h - band * 1.6f, w, h, shade)
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 200, 87)
            textSize = 17f * density
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val body = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(230, 230, 234, 244)
            textSize = 12.5f * density
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        val x = 16f * density
        canvas.drawText("Skyglass", x, h - 34f * density, title)
        canvas.drawText("$time · $place", x, h - 14f * density, body)
    }
}
