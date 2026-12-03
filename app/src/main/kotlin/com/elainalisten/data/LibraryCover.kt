package com.elainalisten.data

import android.content.Context
import coil.ImageLoader
import coil.disk.DiskCache
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.elainalisten.browser.WebAddress
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.jsoup.Jsoup

internal data class LibraryCover(val coverUrl: String?, val coverAttemptedAt: Long?)

internal class CoverImages(private val context: Context) {
    val loader = ImageLoader.Builder(context)
        .diskCache { DiskCache.Builder().directory(context.cacheDir.resolve("library-covers")).build() }
        .okHttpClient {
            OkHttpClient.Builder().followSslRedirects(false)
                .addNetworkInterceptor { chain ->
                    val request = chain.request()
                    if (!WebAddress.isAllowed(request.url.toString())) throw IOException("Invalid cover URL")
                    val image = request.newBuilder().removeHeader("Referer")
                    if (request.url.host.endsWith(".pximg.net")) image.header("Referer", "https://www.pixiv.net/")
                    chain.proceed(image.build())
                }.build()
        }.build()

    fun request(url: String?, attemptedAt: Long?): ImageRequest.Builder {
        val safeUrl = url?.takeIf(WebAddress::isAllowed)
        return ImageRequest.Builder(context).data(safeUrl).apply {
            if (safeUrl != null && attemptedAt != null) {
                val key = "$safeUrl#$attemptedAt"
                diskCacheKey(key)
                memoryCacheKey(key)
            }
        }
    }

    suspend fun load(url: String, attemptedAt: Long): Boolean =
        loader.execute(request(url, attemptedAt).size(180, 240).build()) is SuccessResult
}

internal suspend fun fetchOpenGraphCover(source: String): String? = withContext(Dispatchers.IO) {
    var address = source
    try {
        repeat(5) {
            if (!WebAddress.isAllowed(address)) return@withContext null
            val response = Jsoup.connect(address).timeout(4_000).maxBodySize(512 * 1024)
                .followRedirects(false).ignoreHttpErrors(true).execute()
            when (response.statusCode()) {
                200 -> return@withContext response.parse().select("meta[property=og:image][content]")
                    .firstNotNullOfOrNull { it.absUrl("content").takeIf(WebAddress::isAllowed) }
                301, 302, 303, 307, 308 -> {
                    val location = response.header("Location") ?: return@withContext null
                    address = response.url().toURI().resolve(location).toString()
                }
                else -> return@withContext null
            }
        }
    } catch (_: IOException) {
        return@withContext null
    } catch (_: IllegalArgumentException) {
        return@withContext null
    }
    null
}
