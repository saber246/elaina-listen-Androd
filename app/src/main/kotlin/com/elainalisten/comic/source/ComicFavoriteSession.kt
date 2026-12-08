package com.elainalisten.comic.source

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.elainalisten.browser.PixivPageReader
import java.net.SocketTimeoutException
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

@SuppressLint("SetJavaScriptEnabled")
internal suspend fun <T> withComicSession(
    context: Context,
    origin: String,
    action: suspend (PixivPageReader) -> T,
): T = withContext(Dispatchers.Main) {
    val view = WebView(context)
    try {
        view.settings.apply {
            javaScriptEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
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
                view.loadDataWithBaseURL("$origin/", "<!doctype html><title></title>", "text/html", "UTF-8", null)
            }
        }
        action(ready ?: throw SocketTimeoutException("收藏同步会话启动超时"))
    } finally {
        view.stopLoading()
        view.destroy()
    }
}
