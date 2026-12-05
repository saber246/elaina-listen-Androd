package com.elainalisten.data

import android.content.Context
import android.graphics.Bitmap
import android.util.AtomicFile
import androidx.core.graphics.drawable.toBitmap
import coil.ImageLoader
import coil.disk.DiskCache
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.elainalisten.browser.WebAddress
import java.io.IOException
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import org.jsoup.Jsoup

internal data class LibraryCover(val coverUrl: String?, val coverAttemptedAt: Long?)

internal class CoverImages(private val context: Context, testClient: OkHttpClient? = null) {
    private val folder = context.filesDir.resolve("saved-work-covers")
    private val writes = Mutex()
    private val revisions = MutableStateFlow(0L)
    val savedRevision = revisions.asStateFlow()

    val loader = ImageLoader.Builder(context)
        .diskCache { DiskCache.Builder().directory(context.cacheDir.resolve("library-covers")).build() }
        .okHttpClient {
            testClient ?: OkHttpClient.Builder().followSslRedirects(false)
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

    private fun destination(source: String): File = folder.resolve("${Bookmark.idForUrl(source.substringBefore('#'))}.jpg")

    fun savedCover(source: String): File? = destination(source).takeIf { it.isFile && it.length() > 0 }

    suspend fun persist(source: String, image: String, attemptedAt: Long?): File? = withContext(Dispatchers.IO) {
        if (!WebAddress.isAllowed(image)) return@withContext null
        writes.withLock {
            savedCover(source)?.let { return@withLock it }
            val builder = request(image, attemptedAt).size(360, 480).allowHardware(false)
            val cacheKey = if (attemptedAt == null) image else "$image#$attemptedAt"
            val cached = loader.diskCache?.openSnapshot(cacheKey)?.use { snapshot ->
                loader.execute(ImageRequest.Builder(context).data(snapshot.data.toFile()).size(360, 480)
                    .allowHardware(false).diskCachePolicy(CachePolicy.DISABLED).build()) as? SuccessResult
            }
            val result = cached ?: loader.execute(builder.build()) as? SuccessResult ?: return@withLock null
            try {
                if (!folder.isDirectory && !folder.mkdirs()) return@withLock null
                val file = destination(source)
                val atomic = AtomicFile(file)
                val stream = atomic.startWrite()
                try {
                    check(result.drawable.toBitmap(config = Bitmap.Config.ARGB_8888)
                        .compress(Bitmap.CompressFormat.JPEG, 82, stream))
                    atomic.finishWrite(stream)
                } catch (failure: Exception) {
                    atomic.failWrite(stream)
                    throw failure
                }
                revisions.update { it + 1 }
                file
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
    }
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
