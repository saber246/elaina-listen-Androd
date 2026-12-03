package com.elainalisten.browser

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.jsoup.Jsoup

internal class RecommendationHttpError(val status: Int) : IOException()
internal class PixivLoginRequired : IOException()

internal fun searchEncode(text: String): String = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

internal const val pixivOrigin = "https://www.pixiv.net"

@SuppressLint("SetJavaScriptEnabled")
internal suspend fun <T> withPixivSearchSession(context: Context, action: suspend (PixivPageReader?) -> T): T {
    val cookies = CookieManager.getInstance().getCookie("$pixivOrigin/").orEmpty()
    if (cookies.split(';').none { it.trim().startsWith("PHPSESSID=") && it.substringAfter('=').isNotBlank() }) {
        return action(null)
    }
    val view = WebView(context)
    try {
        view.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            blockNetworkImage = true
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
        val ready = withTimeoutOrNull(3_000) {
            suspendCancellableCoroutine { continuation ->
                view.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        if (continuation.isActive) continuation.resume(PixivPageReader { script ->
                            withTimeoutOrNull(3_000) {
                                suspendCancellableCoroutine { evaluation ->
                                    view.evaluateJavascript(script) { raw ->
                                        if (evaluation.isActive) evaluation.resume(runCatching { JSONObject(raw) }.getOrNull())
                                    }
                                }
                            }
                        })
                    }
                }
                view.loadDataWithBaseURL("$pixivOrigin/", "<!doctype html><title></title>", "text/html", "UTF-8", null)
            }
        }
        return action(ready)
    } finally {
        view.stopLoading()
        view.destroy()
    }
}

internal data class WebNovelHit(val title: String, val url: String, val snippet: String)

internal suspend fun searchNovelPages(query: String): List<WebNovelHit> = withContext(Dispatchers.IO) {
    val reply = Jsoup.connect("https://html.duckduckgo.com/html/?q=${searchEncode(query)}")
        .timeout(7_000).maxBodySize(500_000).ignoreHttpErrors(true).followRedirects(false).execute()
    if (reply.statusCode() != 200) throw RecommendationHttpError(reply.statusCode())
    val page = reply.parse()
    if (page.selectFirst("#challenge-form, .anomaly-modal") != null) throw RecommendationHttpError(429)
    page.select(".result").take(24).mapNotNull { row ->
        val link = row.selectFirst("a.result__a") ?: return@mapNotNull null
        val href = link.absUrl("href")
        val target = runCatching {
            val uri = URI(href)
            if (uri.host in setOf("duckduckgo.com", "html.duckduckgo.com") && uri.path.startsWith("/l/")) {
                uri.rawQuery.orEmpty().split('&').firstOrNull { it.startsWith("uddg=") }
                    ?.substringAfter('=')?.let { URLDecoder.decode(it, "UTF-8") }.orEmpty()
            } else href
        }.getOrNull()?.takeIf(WebAddress::isAllowed) ?: return@mapNotNull null
        WebNovelHit(link.text().take(180), target, row.selectFirst(".result__snippet")?.text().orEmpty().take(400))
    }
}
