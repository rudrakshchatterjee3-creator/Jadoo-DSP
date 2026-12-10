package com.jadoo.amp.update

import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Downloads a release's `update-banner` image for the What's New dialog.
 *
 * The banner used to be a drawable built into the APK, so the dialog always
 * showed the banner of the version already installed, never the one of the
 * release it announces. Loading it from the release fixes that for every
 * update offered from this version on. Any failure returns null and the
 * dialog keeps the built-in banner.
 */
object BannerLoader {
    private const val TAG = "BannerLoader"

    /** Banners are about 100-200 KB; anything far larger is not a banner. */
    const val MAX_BYTES = 3 * 1024 * 1024

    /** Decoded width cap: the dialog is at most 460 dp wide. */
    private const val MAX_WIDTH_PX = 1600

    suspend fun load(url: String): ImageBitmap? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            var current = URL(url)
            if (!current.protocol.equals("https", ignoreCase = true)) return@withContext null
            conn = open(current)
            var redirects = 0
            // GitHub redirects asset downloads to its CDN; re-check HTTPS on each hop.
            while (conn!!.responseCode in 300..399 && redirects < 5) {
                val location = conn.getHeaderField("Location") ?: break
                current = URL(conn.url, location)
                conn.disconnect()
                if (!current.protocol.equals("https", ignoreCase = true)) return@withContext null
                conn = open(current)
                redirects++
            }
            if (conn.responseCode != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "Banner download failed: HTTP ${conn.responseCode}")
                return@withContext null
            }
            if (conn.contentLengthLong > MAX_BYTES) return@withContext null
            val bytes = conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    if (out.size() > MAX_BYTES) return@withContext null
                }
                out.toByteArray()
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSizeFor(bounds.outWidth, MAX_WIDTH_PX)
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.asImageBitmap()
        } catch (e: Exception) {
            Log.w(TAG, "Banner download failed: ${e.message}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun open(url: URL): HttpURLConnection =
        (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 15000
            instanceFollowRedirects = false
        }

    /** Largest power of two that keeps the decoded width at or above [maxWidth]. */
    fun sampleSizeFor(width: Int, maxWidth: Int): Int {
        var sample = 1
        while (width / (sample * 2) >= maxWidth) sample *= 2
        return sample
    }
}
