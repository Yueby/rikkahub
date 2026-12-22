package me.rerere.rikkahub.enhancement.cards

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.webkit.WebView
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.sqrt

private const val MAX_IMAGE_DIMENSION = 4096
private const val MAX_PIXELS = 6_000_000L
private const val IMAGE_RETENTION_MILLIS = 24 * 60 * 60 * 1000L

internal suspend fun captureWebViewToPng(context: Context, webView: WebView, title: String): File = try {
    withContext(Dispatchers.Main.immediate) {
        val width = webView.width
        val height = webView.height
        check(webView.isAttachedToWindow && width > 0 && height > 0) { "Card preview is unavailable" }
        val scale = minOf(
            1.0,
            MAX_IMAGE_DIMENSION.toDouble() / maxOf(width, height),
            sqrt(MAX_PIXELS.toDouble() / (width.toLong() * height)),
        )
        val bitmap = Bitmap.createBitmap(
            (width * scale).toInt().coerceAtLeast(1),
            (height * scale).toInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        try {
            bitmap.eraseColor(Color.WHITE)
            Canvas(bitmap).apply {
                scale(scale.toFloat(), scale.toFloat())
                translate(-webView.scrollX.toFloat(), -webView.scrollY.toFloat())
                webView.draw(this)
            }
            withContext(Dispatchers.IO) {
                val directory = File(context.cacheDir, "shared_cards")
                check(directory.isDirectory || directory.mkdirs() || directory.isDirectory)
                val cutoff = System.currentTimeMillis() - IMAGE_RETENTION_MILLIS
                directory.listFiles()?.forEach { image ->
                    if (image.isFile && image.extension == "png" && image.lastModified() < cutoff) {
                        image.delete()
                    }
                }
                val filename = title.replace(Regex("[^\\p{L}\\p{N}_-]+"), "_").take(32)
                val file = File.createTempFile("card_${filename}_", ".png", directory)
                var saved = false
                try {
                    file.outputStream().use { output ->
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                    }
                    saved = true
                    file
                } finally {
                    if (!saved) file.delete()
                }
            }
        } finally {
            bitmap.recycle()
        }
    }
} catch (error: OutOfMemoryError) {
    throw IOException("Unable to allocate card image", error)
}

internal fun shareCardImage(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newUri(context.contentResolver, file.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, null))
}
