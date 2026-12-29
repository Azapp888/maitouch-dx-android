package com.maitouch.dx.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maitouch.dx.data.RemoteRepo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Tiny jacket-art loader for the song select screen. Local imported `bg.*` files are decoded
 * straight from disk; remote catalog jackets (`<mediaBase>/<musicId>/bg.jpg`) are fetched with
 * OkHttp and down-sampled to ~400 px so a full folder scroll stays light on memory.
 */
object Jackets {
    private const val TARGET_PX = 400
    private const val MAX_BYTES = 8 * 1024 * 1024

    private val cache = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    /** Local file paths (leading "/") pass through; remote specs resolve against [mediaBase]. */
    fun resolve(spec: String?, mediaBase: String): String? {
        if (spec.isNullOrBlank()) return null
        if (spec.startsWith("http://", true) || spec.startsWith("https://", true)) return spec
        if (spec.startsWith("/")) return spec
        return RemoteRepo.resolveUrl(spec, mediaBase)
    }

    fun keyOf(spec: String?, mediaBase: String): String? = resolve(spec, mediaBase)

    fun peek(key: String): Bitmap? = cache.get(key)

    suspend fun load(key: String): Bitmap? {
        cache.get(key)?.let { return it }
        val bitmap = withContext(Dispatchers.IO) {
            try {
                if (key.startsWith("http://", true) || key.startsWith("https://", true)) {
                    val request = Request.Builder().url(key).build()
                    client.newCall(request).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val bytes = resp.body?.bytes() ?: return@use null
                        if (bytes.size > MAX_BYTES) return@use null
                        decodeSampled(bytes)
                    }
                } else {
                    val file = File(key)
                    if (!file.isFile) null else decodeSampled(file.readBytes())
                }
            } catch (_: Throwable) {
                null
            }
        }
        if (bitmap != null) cache.put(key, bitmap)
        return bitmap
    }

    private fun decodeSampled(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= TARGET_PX && bounds.outHeight / (sample * 2) >= TARGET_PX) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: OutOfMemoryError) {
            null
        }
    }
}

@Composable
fun JacketImage(
    spec: String?,
    mediaBase: String,
    modifier: Modifier = Modifier,
    corner: Int = 12,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val key = Jackets.keyOf(spec, mediaBase)
    val bitmap by produceState<Bitmap?>(initialValue = key?.let { Jackets.peek(it) }, key) {
        value = key?.let { Jackets.peek(it) }
        if (value == null && key != null) value = Jackets.load(key)
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(corner.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF1B2A4A), Color(0xFF0D1628)))),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.matchParentSize(),
                contentScale = contentScale,
            )
        } else {
            Text("♪", color = MaiColors.TextDim, fontSize = 26.sp)
        }
    }
}
