package com.maitouch.dx.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Default media routes of the original MaiTouch DX deployment (https://mai.miam1ku.cn), ported
 * from the web bundle (`Vt` / `Nt` + `Vs(media_route)`):
 *  - [CN]   `https://pan.MiaM1ku.cn/op/d/Public/maimai`     (China Mobile EOS; its WAF rejects
 *           non-browser User-Agents with HTTP 403, so every request must carry [BROWSER_UA])
 *  - [INTL] `https://panint.MiaM1ku.cn/op/d/Public/maimai`  (international nginx mirror)
 *
 * The web PWA auto-detects the route; native probes CN first, then falls back to INTL. The
 * detected base is stored into `PlayerSettings.remoteLibraryUrl`, so a user-provided custom URL
 * still wins (it is never overwritten once non-blank).
 */
object MediaRoutes {
    const val CN = "https://pan.MiaM1ku.cn/op/d/Public/maimai"
    const val INTL = "https://panint.MiaM1ku.cn/op/d/Public/maimai"

    /** Browser UA accepted by both routes (okhttp / ExoPlayer defaults get 403 on CN). */
    const val BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

    /** Small text file that exists on both routes and is not cached by the WAF. */
    private const val PROBE_PATH = "/music011030/maidata.txt"

    private val probeClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .build()

    /** Returns the first reachable route (CN first, then INTL), or null when the network is down. */
    suspend fun detect(): String? = withContext(Dispatchers.IO) {
        for (base in listOf(CN, INTL)) {
            val ok = runCatching {
                val request = Request.Builder()
                    .url(base + PROBE_PATH)
                    .header("User-Agent", BROWSER_UA)
                    .header("Range", "bytes=0-1023")
                    .build()
                probeClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use false
                    val body = response.body?.string().orEmpty()
                    body.contains("&title") || body.contains("&inote")
                }
            }.getOrDefault(false)
            if (ok) return@withContext base
        }
        null
    }
}
