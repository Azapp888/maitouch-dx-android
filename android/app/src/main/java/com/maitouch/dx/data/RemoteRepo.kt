package com.maitouch.dx.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Remote static library access (port of `fetchRemoteLibrary` + bounded preview fetch in
 * src/storage.ts / src/songSelect.ts):
 *  - `fetchRemoteLibrary(baseOrIndexUrl)` → `LibrarySong[]` from `index.json` / catalog JSON
 *  - `fetchText` for on-demand maidata.txt
 *  - `fetchRangeBytes` reads only the first 256 KB (HTTP `Range: bytes=0-262143`) for chorus preview
 *  - `downloadToFile` for full track / BGA caching
 */
class RemoteRepo(private val client: OkHttpClient = DEFAULT_CLIENT) {

    /**
     * Loads a remote chart index, mirroring `fetchRemoteLibrary(indexUrlOrBase, mediaBaseOverride)`.
     * Every relative `maidata` / `track` / `bg` / `video` / `pv` path is resolved against the index
     * root (or [mediaBaseOverride]) so the returned songs carry absolute URLs.
     */
    suspend fun fetchRemoteLibrary(indexUrlOrBase: String, mediaBaseOverride: String? = null): List<LibrarySong> {
        val cleanBase = indexUrlOrBase.trim().trimEnd('/')
        if (cleanBase.isEmpty()) throw MaiTouchException("远程曲库地址为空")
        val indexUrl = if (cleanBase.endsWith(".json", ignoreCase = true)) cleanBase else "$cleanBase/index.json"
        val rootDir = (
            mediaBaseOverride?.takeIf { it.isNotBlank() }?.trim()?.trimEnd('/')
                ?: if (cleanBase.endsWith(".json", ignoreCase = true)) {
                    cleanBase.substringBeforeLast('/', missingDelimiterValue = "")
                } else {
                    cleanBase
                }
            )
        var body: String
        var code = 0
        try {
            body = fetchText(indexUrl) { code = it }
        } catch (e: MaiTouchException) {
            throw e
        } catch (e: IOException) {
            throw MaiTouchException("无法读取远程谱面索引 $indexUrl (${e.message ?: "网络错误"})", e)
        }
        val entries = try {
            CatalogCodec.parseEntries(body)
        } catch (e: Throwable) {
            throw MaiTouchException("远程谱面索引解析失败: ${e.message}", e)
        }
        val now = System.currentTimeMillis()
        return entries.mapIndexed { index, entry ->
            entry.toLibrarySong(orderIndex = index, addedAt = now) { rel -> resolveUrl(rel, rootDir) }
        }
    }

    suspend fun fetchText(url: String): String = fetchText(url) {}

    private suspend fun fetchText(url: String, onCode: (Int) -> Unit): String = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).header("Accept", "application/json, text/plain, */*").build()
        val call = client.newCall(request)
        try {
            call.await().use { response ->
                onCode(response.code)
                if (!response.isSuccessful) {
                    throw MaiTouchException("无法读取远程谱面索引 $url (HTTP ${response.code})")
                }
                response.body?.string() ?: throw MaiTouchException("远程响应为空: $url")
            }
        } catch (e: IllegalArgumentException) {
            throw MaiTouchException("无效的地址: $url", e)
        }
    }

    /** Fetches a remote `maidata.txt` (on demand for songs whose maidata is not cached yet). */
    suspend fun fetchMaidata(url: String): String = fetchText(url)

    /**
     * Bounded chorus preview: `Range: bytes=0-(maxBytes-1)`; servers that ignore Range (HTTP 200)
     * are cut off after [maxBytes] and the connection is cancelled, exactly like the web reader cap.
     * Returns null when the server answered with a non-success code.
     */
    suspend fun fetchRangeBytes(url: String, maxBytes: Int = PREVIEW_MAX_BYTES): ByteArray? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(url)
            .header("Range", "bytes=0-${maxBytes - 1}")
            .build()
        val call = client.newCall(request)
        try {
            call.await().use { response ->
                if (!response.isSuccessful) return@withContext null
                val stream = response.body?.byteStream() ?: return@withContext null
                val out = java.io.ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
                val buffer = ByteArray(16 * 1024)
                var total = 0
                while (total < maxBytes) {
                    val want = minOf(buffer.size, maxBytes - total)
                    val read = stream.read(buffer, 0, want)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    total += read
                }
                // If the server ignored Range we may still have an open full-file download: stop it.
                if (response.code == 200) runCatching { call.cancel() }
                if (total == 0) null else out.toByteArray()
            }
        } catch (e: IOException) {
            // Aborted by rapid scrolling / network hiccup → treated as "no preview".
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** Streams [url] into [dest] (via a temp file + rename so partial downloads never look complete). */
    suspend fun downloadToFile(url: String, dest: File): Long = withContext(Dispatchers.IO) {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.parentFile, dest.name + ".part")
        val request = Request.Builder().url(url).build()
        val call = client.newCall(request)
        try {
            call.await().use { response ->
                if (!response.isSuccessful) throw MaiTouchException("下载失败 $url (HTTP ${response.code})")
                val body = response.body ?: throw MaiTouchException("下载响应为空: $url")
                tmp.outputStream().use { out -> body.byteStream().copyTo(out, 64 * 1024) }
            }
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            dest.length()
        } catch (e: IOException) {
            runCatching { tmp.delete() }
            throw MaiTouchException("下载失败: ${e.message ?: e.javaClass.simpleName}", e)
        } catch (e: Throwable) {
            if (e !is MaiTouchException) runCatching { tmp.delete() }
            throw e
        }
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine<Response> { cont ->
        cont.invokeOnCancellation { runCatching { cancel() } }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) {
                    cont.resume(response) { runCatching { response.close() } }
                } else {
                    runCatching { response.close() }
                }
            }
        })
    }

    companion object {
        /** `MAX_BYTES` constant in src/songSelect.ts `loadBoundedPreview`. */
        const val PREVIEW_MAX_BYTES: Int = 262_144

        val DEFAULT_CLIENT: OkHttpClient = OkHttpClient.Builder()
            // The original CN media route sits behind a WAF that 403s non-browser User-Agents.
            .addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .header("User-Agent", MediaRoutes.BROWSER_UA)
                    .build()
                chain.proceed(request)
            }
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

        fun isAbsoluteUrl(value: String?): Boolean =
            value != null && (value.startsWith("http://", true) || value.startsWith("https://", true))

        /** Resolves a catalog-relative media path against the configured media base (null if no base). */
        fun resolveUrl(rel: String?, mediaBase: String?): String? {
            if (rel.isNullOrBlank()) return null
            if (isAbsoluteUrl(rel)) return rel
            val base = mediaBase?.trim()?.trimEnd('/')
            if (base.isNullOrEmpty()) return null
            return "$base/${rel.trimStart('/')}"
        }

        /** True when the configured text looks like an http(s) URL (used by Settings validation). */
        fun isValidRemoteUrl(value: String): Boolean = value.toHttpUrlOrNull() != null
    }
}
