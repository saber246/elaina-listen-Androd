package com.elainalisten.browser

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import com.elainalisten.article.ArticleExtractor
import com.elainalisten.article.PageSnapshot
import com.elainalisten.article.ReadableArticle
import com.elainalisten.data.RecommendationRejection
import java.io.IOException
import java.net.URI
import java.net.SocketTimeoutException
import java.util.Base64
import java.net.URLEncoder
import java.util.concurrent.FutureTask
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.jsoup.Jsoup

internal class RecommendationHttpError(val status: Int) : IOException()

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
        return action(ready ?: throw SocketTimeoutException())
    } finally {
        view.stopLoading()
        view.destroy()
    }
}

internal suspend fun readRecommendedPage(url: String, title: String): ReadableArticle? = withContext(Dispatchers.IO) {
    if (!WebAddress.isAllowed(url)) return@withContext null
    try {
        val response = Jsoup.connect(url).timeout(8_000).maxBodySize(1_000_000)
            .ignoreHttpErrors(true).followRedirects(false).execute()
        if (response.statusCode() != 200) return@withContext null
        val page = response.parse()
        ArticleExtractor.extract(PageSnapshot(url, page.title(), page.outerHtml()), title)
    } catch (_: IOException) {
        null
    }
}

internal data class WebNovelHit(val title: String, val url: String, val snippet: String)

// A cancelled batch stops waiting even if an in-flight socket takes until its own timeout to close.
private suspend fun <T> recommendationHttp(block: () -> T): T = suspendCancellableCoroutine { continuation ->
    val task = FutureTask { continuation.resumeWith(runCatching(block)) }
    continuation.invokeOnCancellation { task.cancel(true) }
    Dispatchers.IO.dispatch(EmptyCoroutineContext, task)
}

internal suspend fun probeNovelPage(url: String): WebNovelEvidence = recommendationHttp {
    val response = Jsoup.connect(url).timeout(5_000).maxBodySize(1_000_000)
        .ignoreHttpErrors(true).followRedirects(false).execute()
    if (response.statusCode() != 200) {
        WebNovelEvidence.Rejected(RecommendationRejection.Unreadable)
    } else {
        val page = response.parse()
        verifyNovelPage(PageSnapshot(url, page.title(), page.outerHtml()))
    }
}

internal suspend fun searchNovelPages(query: String, userAgent: String): List<WebNovelHit> = recommendationHttp {
    val reply = Jsoup.connect("https://cn.bing.com/search?q=${searchEncode(query)}&count=10").userAgent(userAgent)
        .timeout(7_000).maxBodySize(500_000).ignoreHttpErrors(true).followRedirects(false).execute()
    if (reply.statusCode() != 200) throw RecommendationHttpError(reply.statusCode())
    val page = reply.parse()
    if (page.selectFirst("#b_captcha, #captcha_c, form[action*=challenge]") != null) throw RecommendationHttpError(429)
    page.select("li.b_algo").take(24).mapNotNull { row ->
        val link = row.selectFirst(".b_algoheader a, h2 a, a:has(h2)") ?: return@mapNotNull null
        val href = link.absUrl("href")
        val target = runCatching {
            val uri = URI(href)
            if (uri.host in setOf("cn.bing.com", "www.bing.com") && uri.path.startsWith("/ck/")) {
                uri.rawQuery.orEmpty().split('&').firstOrNull { it.startsWith("u=a1") }?.removePrefix("u=a1")
                    ?.let { String(Base64.getUrlDecoder().decode(it), Charsets.UTF_8) }.orEmpty()
            } else href
        }.getOrNull()?.takeIf(WebAddress::isAllowed) ?: return@mapNotNull null
        WebNovelHit(link.text().take(180), target, row.selectFirst(".b_caption p, p.b_lineclamp2")?.text().orEmpty().take(400))
    }
}
