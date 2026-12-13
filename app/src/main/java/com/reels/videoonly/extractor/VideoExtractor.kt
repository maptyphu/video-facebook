package com.reels.videoonly.extractor

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.resume

data class ExtractionResult(
    val videoUrl: String,
    val title: String? = null,
    val thumbnailUrl: String? = null
)

object VideoExtractor {
    const val MOBILE_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"

    private const val DESKTOP_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/128.0.0.0 Safari/537.36"

    private val urlRegex = Regex("https?://[^\\s\"'<>]+")
    private val directVideoRegex = Regex("\\.(mp4|m3u8|webm|mpd)(\\?|$)", RegexOption.IGNORE_CASE)

    private val htmlVideoPatterns = listOf(
        Regex("\"browser_native_hd_url\":\"([^\"]+)\""),
        Regex("\"playable_url_quality_hd\":\"([^\"]+)\""),
        Regex("\"browser_native_sd_url\":\"([^\"]+)\""),
        Regex("\"playable_url\":\"([^\"]+)\""),
        Regex("\"hd_src_no_ratelimit\":\"([^\"]+)\""),
        Regex("\"sd_src_no_ratelimit\":\"([^\"]+)\""),
        Regex("\"hd_src\":\"([^\"]+)\""),
        Regex("\"sd_src\":\"([^\"]+)\""),
        Regex("\"base_url\":\"(https:[^\"]*fbcdn[^\"]*\\.mp4[^\"]*)\""),
        Regex("<meta[^>]+property=\"og:video(?::secure_url|:url)?\"[^>]+content=\"([^\"]+)\""),
        Regex("\"playAddr\":\"([^\"]+)\""),
        Regex("\"downloadAddr\":\"([^\"]+)\"")
    )
    private val htmlTitlePattern =
        Regex("<meta[^>]+property=\"og:title\"[^>]+content=\"([^\"]*)\"")
    private val htmlThumbPattern =
        Regex("<meta[^>]+property=\"og:image\"[^>]+content=\"([^\"]*)\"")

    fun extractFirstUrl(rawText: String?): String? {
        if (rawText.isNullOrBlank()) return null
        return urlRegex.find(rawText)?.value?.trimEnd('.', ',', ')', ']', '"', '\'')
    }

    suspend fun extract(context: Context, sourceUrl: String): ExtractionResult? {
        val cleanUrl = sourceUrl.trim()
        if (cleanUrl.isEmpty()) return null

        if (directVideoRegex.containsMatchIn(cleanUrl)) {
            return ExtractionResult(videoUrl = cleanUrl, title = null)
        }

        val lower = cleanUrl.lowercase()

        // 1. YouTube fast InnerTube extraction
        if (isYouTubeUrl(lower)) {
            val ytResult = withContext(Dispatchers.IO) { extractYouTube(cleanUrl) }
            if (ytResult != null) return ytResult
        }

        // 2. Fast HTTP HTML / JSON extraction (follows redirects for fb.watch, share/r, vm.tiktok.com)
        val httpResult = withContext(Dispatchers.IO) { extractViaHttp(cleanUrl) }
        if (httpResult != null) return httpResult

        // 3. Hidden WebView background extraction (JS enabled, cookies enabled, network + DOM)
        return withTimeoutOrNull(20_000L) {
            extractWithHiddenWebView(context.applicationContext, cleanUrl)
        }
    }

    private fun isYouTubeUrl(lowerUrl: String): Boolean =
        lowerUrl.contains("youtube.com/") || lowerUrl.contains("youtu.be/")

    private fun extractYouTubeVideoId(url: String): String? {
        val uri = try { Uri.parse(url) } catch (_: Throwable) { return null }
        val host = uri.host?.lowercase() ?: return null
        if (host.contains("youtu.be")) {
            return uri.pathSegments.firstOrNull()?.takeIf { it.isNotBlank() }
        }
        uri.getQueryParameter("v")?.takeIf { it.isNotBlank() }?.let { return it }
        val segments = uri.pathSegments
        for (marker in listOf("shorts", "embed", "live", "v")) {
            val idx = segments.indexOf(marker)
            if (idx >= 0 && idx + 1 < segments.size) {
                return segments[idx + 1].takeIf { it.isNotBlank() }
            }
        }
        return null
    }

    private fun extractYouTube(url: String): ExtractionResult? {
        val videoId = extractYouTubeVideoId(url) ?: return null
        val iosPayload = JSONObject().apply {
            put("videoId", videoId)
            put(
                "context",
                JSONObject().put(
                    "client",
                    JSONObject().apply {
                        put("clientName", "IOS")
                        put("clientVersion", "19.29.1")
                        put("deviceModel", "iPhone16,2")
                        put("hl", "vi")
                        put("gl", "VN")
                    }
                )
            )
        }
        val iosResult = callInnerTube(
            iosPayload,
            "com.google.ios.youtube/19.29.1 (iPhone16,2; U; CPU iOS 17_5_1 like Mac OS X;)"
        )
        if (iosResult != null) return iosResult

        val androidPayload = JSONObject().apply {
            put("videoId", videoId)
            put(
                "context",
                JSONObject().put(
                    "client",
                    JSONObject().apply {
                        put("clientName", "ANDROID")
                        put("clientVersion", "19.29.37")
                        put("androidSdkVersion", 34)
                        put("hl", "vi")
                        put("gl", "VN")
                    }
                )
            )
        }
        return callInnerTube(
            androidPayload,
            "com.google.android.youtube/19.29.37 (Linux; U; Android 14) gzip"
        )
    }

    private fun callInnerTube(payload: JSONObject, userAgent: String): ExtractionResult? {
        return try {
            val conn = (URL("https://www.youtube.com/youtubei/v1/player?prettyPrint=false")
                .openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("User-Agent", userAgent)
                connectTimeout = 12_000
                readTimeout = 12_000
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) {
                conn.disconnect()
                return null
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()

            val json = JSONObject(body)
            val streamingData = json.optJSONObject("streamingData") ?: return null

            var playableUrl = streamingData.optString("hlsManifestUrl", "").takeIf { it.startsWith("http") }
            if (playableUrl == null) {
                val formats = streamingData.optJSONArray("formats") ?: JSONArray()
                var bestHeight = -1
                for (i in 0 until formats.length()) {
                    val fmt = formats.optJSONObject(i) ?: continue
                    val u = fmt.optString("url", "")
                    val h = fmt.optInt("height", 0)
                    if (u.startsWith("http") && h >= bestHeight) {
                        bestHeight = h
                        playableUrl = u
                    }
                }
            }
            if (playableUrl == null) return null

            val details = json.optJSONObject("videoDetails")
            val title = details?.optString("title", "")?.takeIf { it.isNotBlank() }?.take(120)
            val thumbs = details?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")
            val thumbUrl = if (thumbs != null && thumbs.length() > 0) {
                thumbs.optJSONObject(thumbs.length() - 1)?.optString("url", "")
                    ?.takeIf { it.startsWith("http") }
            } else {
                "https://i.ytimg.com/vi/${details?.optString("videoId")}/hqdefault.jpg"
            }
            ExtractionResult(videoUrl = playableUrl, title = title, thumbnailUrl = thumbUrl)
        } catch (_: Throwable) {
            null
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun extractWithHiddenWebView(
        appContext: Context,
        pageUrl: String
    ): ExtractionResult? = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { continuation ->
            val mainHandler = Handler(Looper.getMainLooper())
            var finished = false
            var webView: WebView? = null
            var pollRunnable: Runnable? = null

            fun cleanupAndResume(result: ExtractionResult?) {
                if (finished) return
                finished = true
                pollRunnable?.let { mainHandler.removeCallbacks(it) }
                webView?.let { wv ->
                    wv.stopLoading()
                    wv.loadUrl("about:blank")
                    wv.destroy()
                }
                webView = null
                if (continuation.isActive) {
                    continuation.resume(result)
                }
            }

            continuation.invokeOnCancellation {
                mainHandler.post { cleanupAndResume(null) }
            }

            try {
                val wv = WebView(appContext)
                webView = wv

                CookieManager.getInstance().apply {
                    setAcceptCookie(true)
                    setAcceptThirdPartyCookies(wv, true)
                }

                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    userAgentString = MOBILE_USER_AGENT
                    mediaPlaybackRequiresUserGesture = false
                    loadsImagesAutomatically = true
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    cacheMode = WebSettings.LOAD_DEFAULT
                }

                wv.webChromeClient = WebChromeClient()

                val domInspectScript = """
                    (function() {
                        var videoUrl = null;
                        var videos = document.querySelectorAll('video');
                        for (var i = 0; i < videos.length; i++) {
                            var v = videos[i];
                            var src = v.currentSrc || v.src;
                            if (src && src.indexOf('http') === 0) {
                                videoUrl = src;
                                break;
                            }
                            var sources = v.querySelectorAll('source');
                            for (var j = 0; j < sources.length; j++) {
                                var s = sources[j].src;
                                if (s && s.indexOf('http') === 0) {
                                    videoUrl = s;
                                    break;
                                }
                            }
                            if (videoUrl) break;
                        }
                        if (!videoUrl) {
                            var meta = document.querySelector('meta[property="og:video:secure_url"], meta[property="og:video"]');
                            if (meta && meta.content && meta.content.indexOf('http') === 0) {
                                videoUrl = meta.content;
                            }
                        }
                        if (!videoUrl && document.documentElement) {
                            var html = document.documentElement.innerHTML;
                            var patterns = [
                                /"browser_native_hd_url":"([^"]+)"/,
                                /"playable_url_quality_hd":"([^"]+)"/,
                                /"browser_native_sd_url":"([^"]+)"/,
                                /"playable_url":"([^"]+)"/,
                                /"hd_src_no_ratelimit":"([^"]+)"/,
                                /"sd_src_no_ratelimit":"([^"]+)"/,
                                /"base_url":"(https:[^"]*fbcdn[^"]*\.mp4[^"]*)"/,
                                /"playAddr":"([^"]+)"/,
                                /"downloadAddr":"([^"]+)"/
                            ];
                            for (var k = 0; k < patterns.length; k++) {
                                var m = html.match(patterns[k]);
                                if (m && m[1]) {
                                    videoUrl = m[1].replace(/\\u0025/g, '%').replace(/\\\//g, '/');
                                    break;
                                }
                            }
                        }
                        var titleMeta = document.querySelector('meta[property="og:title"]');
                        var title = (titleMeta && titleMeta.content) ? titleMeta.content : (document.title || '');
                        var thumbMeta = document.querySelector('meta[property="og:image"], meta[name="twitter:image"]');
                        var thumb = (thumbMeta && thumbMeta.content) ? thumbMeta.content : '';
                        if (!thumb && videos.length > 0 && videos[0].poster) {
                            thumb = videos[0].poster;
                        }
                        return JSON.stringify({ videoUrl: videoUrl, title: title, thumbnailUrl: thumb });
                    })();
                """.trimIndent()

                var attempts = 0
                val runnable = object : Runnable {
                    override fun run() {
                        if (finished) return
                        attempts++
                        wv.evaluateJavascript(domInspectScript) { rawJson ->
                            if (finished) return@evaluateJavascript
                            val parsed = parseJsResult(rawJson)
                            if (parsed != null) {
                                cleanupAndResume(parsed)
                            } else if (attempts < 24) {
                                mainHandler.postDelayed(this, 600L)
                            } else {
                                cleanupAndResume(null)
                            }
                        }
                    }
                }
                pollRunnable = runnable

                wv.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?
                    ): android.webkit.WebResourceResponse? {
                        val reqUrl = request?.url?.toString() ?: return null
                        if (!finished) {
                            val cleanVideoUrl = extractPlayableNetworkUrl(reqUrl)
                            if (cleanVideoUrl != null) {
                                mainHandler.post {
                                    cleanupAndResume(ExtractionResult(videoUrl = cleanVideoUrl, title = null))
                                }
                            }
                        }
                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (!finished) {
                            mainHandler.removeCallbacks(runnable)
                            mainHandler.postDelayed(runnable, 400L)
                        }
                    }
                }

                wv.loadUrl(pageUrl)
                mainHandler.postDelayed(runnable, 1_500L)
            } catch (_: Throwable) {
                cleanupAndResume(null)
            }
        }
    }

    private fun parseJsResult(rawJson: String?): ExtractionResult? {
        if (rawJson.isNullOrBlank() || rawJson == "null") return null
        return try {
            val jsonString = if (rawJson.startsWith("\"") && rawJson.endsWith("\"")) {
                JSONObject("{\"v\":$rawJson}").getString("v")
            } else {
                rawJson
            }
            val obj = JSONObject(jsonString)
            val videoUrl = obj.optString("videoUrl", "").trim()
            if (videoUrl.startsWith("http")) {
                val title = obj.optString("title", "").trim().takeIf { it.isNotBlank() }?.take(120)
                val thumb = obj.optString("thumbnailUrl", "").trim()
                    .takeIf { it.startsWith("http") }
                    ?.let { unescapeUrl(it) }
                ExtractionResult(
                    videoUrl = unescapeUrl(videoUrl),
                    title = title,
                    thumbnailUrl = thumb
                )
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractPlayableNetworkUrl(url: String): String? {
        val lower = url.lowercase()
        if (!lower.startsWith("http")) return null
        if (lower.contains("mime_type=audio") || lower.contains("audio_only")) return null
        val isVideo = lower.contains(".mp4") || lower.contains("mime_type=video") ||
            lower.contains("video/mp4") || lower.contains(".m3u8")
        if (!isVideo) return null

        val isKnownVideoCdn = lower.contains("fbcdn.net") ||
            lower.contains("fbsbx.com") ||
            lower.contains("tiktokcdn") ||
            lower.contains("tiktokv.com") ||
            directVideoRegex.containsMatchIn(lower)
        if (!isKnownVideoCdn) return null

        // Strip Facebook DASH bytestart/byteend query parameters to get full MP4 URL
        return if (lower.contains("bytestart=") || lower.contains("byteend=")) {
            stripByteRangeParams(url)
        } else {
            url
        }
    }

    private fun stripByteRangeParams(rawUrl: String): String {
        return try {
            val uri = Uri.parse(rawUrl)
            val builder = uri.buildUpon().clearQuery()
            for (name in uri.queryParameterNames) {
                if (name != "bytestart" && name != "byteend") {
                    uri.getQueryParameter(name)?.let { value ->
                        builder.appendQueryParameter(name, value)
                    }
                }
            }
            builder.build().toString()
        } catch (_: Throwable) {
            rawUrl
        }
    }

    private fun extractViaHttp(pageUrl: String): ExtractionResult? {
        val candidates = mutableListOf(pageUrl)
        if (pageUrl.contains("facebook.com", ignoreCase = true)) {
            val desktop = pageUrl
                .replace("://m.facebook.com", "://www.facebook.com", ignoreCase = true)
                .replace("://mbasic.facebook.com", "://www.facebook.com", ignoreCase = true)
            if (desktop != pageUrl) candidates.add(desktop)
        }

        for (target in candidates) {
            val ua = if (target.contains("://www.facebook.com", ignoreCase = true)) {
                DESKTOP_USER_AGENT
            } else {
                MOBILE_USER_AGENT
            }
            val html = fetchHtml(target, ua) ?: continue
            val rawVideo = htmlVideoPatterns.firstNotNullOfOrNull {
                it.find(html)?.groupValues?.get(1)
            }?.let { unescapeUrl(it) } ?: continue

            if (!rawVideo.startsWith("http")) continue

            val title = htmlTitlePattern.find(html)?.groupValues?.get(1)
                ?.let { unescapeUrl(it).take(120) }
                ?.takeIf { it.isNotBlank() }
            val thumb = htmlThumbPattern.find(html)?.groupValues?.get(1)
                ?.let { unescapeUrl(it) }
                ?.takeIf { it.startsWith("http") }

            return ExtractionResult(videoUrl = rawVideo, title = title, thumbnailUrl = thumb)
        }
        return null
    }

    private fun fetchHtml(url: String, userAgent: String): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            setRequestProperty("Accept-Language", "en-US,en;q=0.9,vi;q=0.8")
            setRequestProperty("Sec-Fetch-Mode", "navigate")
            connectTimeout = 12_000
            readTimeout = 12_000
            instanceFollowRedirects = true
        }
        return try {
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun unescapeUrl(input: String): String {
        return Regex("\\\\u([0-9a-fA-F]{4})")
            .replace(input) { it.groupValues[1].toInt(16).toChar().toString() }
            .replace("\\/", "/")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#039;", "'")
    }
}
