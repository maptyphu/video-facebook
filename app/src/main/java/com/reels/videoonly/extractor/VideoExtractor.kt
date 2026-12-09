package com.reels.videoonly.extractor

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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

    private val urlRegex = Regex("https?://[^\\s\"'<>]+")
    private val directVideoRegex = Regex("\\.(mp4|m3u8|webm|mpd)(\\?|$)", RegexOption.IGNORE_CASE)

    private val htmlVideoPatterns = listOf(
        Regex("\"browser_native_hd_url\":\"([^\"]+)\""),
        Regex("\"playable_url_quality_hd\":\"([^\"]+)\""),
        Regex("\"browser_native_sd_url\":\"([^\"]+)\""),
        Regex("\"playable_url\":\"([^\"]+)\""),
        Regex("<meta[^>]+property=\"og:video(?::secure_url|:url)?\"[^>]+content=\"([^\"]+)\""),
        Regex("hd_src:\"([^\"]+)\""),
        Regex("sd_src:\"([^\"]+)\"")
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

        // 1. Primary: Hidden WebView background extraction (JS enabled, mobile UA)
        val webViewResult = withTimeoutOrNull(18_000L) {
            extractWithHiddenWebView(context.applicationContext, cleanUrl)
        }
        if (webViewResult != null) return webViewResult

        // 2. Fallback: Direct HTTP HTML parsing
        return withContext(Dispatchers.IO) {
            extractViaHttp(cleanUrl)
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

                wv.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    userAgentString = MOBILE_USER_AGENT
                    mediaPlaybackRequiresUserGesture = false
                    loadsImagesAutomatically = false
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
                                /"playable_url":"([^"]+)"/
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
                            } else if (attempts < 20) {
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
                        if (!finished && isLikelyPlayableVideoRequest(reqUrl)) {
                            mainHandler.post {
                                cleanupAndResume(ExtractionResult(videoUrl = reqUrl, title = null))
                            }
                        }
                        return super.shouldInterceptRequest(view, request)
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        super.onPageFinished(view, url)
                        if (!finished) {
                            mainHandler.removeCallbacks(runnable)
                            mainHandler.postDelayed(runnable, 350L)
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
            // evaluateJavascript returns a JSON-encoded string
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

    private fun isLikelyPlayableVideoRequest(url: String): Boolean {
        val lower = url.lowercase()
        if (!lower.startsWith("http")) return false
        val isMp4 = lower.contains(".mp4") || lower.contains("mime_type=video")
        if (!isMp4) return false
        // Skip segmented DASH byte-range chunks if possible
        if (lower.contains("bytestart=") || lower.contains("byteend=")) return false
        return lower.contains("fbcdn.net") || lower.contains("fbsbx.com") || directVideoRegex.containsMatchIn(lower)
    }

    private fun extractViaHttp(pageUrl: String): ExtractionResult? {
        val html = fetchHtml(pageUrl) ?: return null
        val rawVideo = htmlVideoPatterns.firstNotNullOfOrNull {
            it.find(html)?.groupValues?.get(1)
        }?.let { unescapeUrl(it) } ?: return null

        val title = htmlTitlePattern.find(html)?.groupValues?.get(1)
            ?.let { unescapeUrl(it).take(120) }
            ?.takeIf { it.isNotBlank() }
        val thumb = htmlThumbPattern.find(html)?.groupValues?.get(1)
            ?.let { unescapeUrl(it) }
            ?.takeIf { it.startsWith("http") }

        return ExtractionResult(videoUrl = rawVideo, title = title, thumbnailUrl = thumb)
    }

    private fun fetchHtml(url: String): String? {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", MOBILE_USER_AGENT)
            setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            connectTimeout = 15_000
            readTimeout = 15_000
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
