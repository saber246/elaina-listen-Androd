package com.elainalisten.comic.data

import android.content.Context
import android.graphics.BitmapFactory
import com.elainalisten.comic.source.ComicSourceException
import com.elainalisten.comic.source.PixivComicSource
import com.elainalisten.comic.source.JmComicSource
import com.elainalisten.comic.source.WnacgComicSource
import com.elainalisten.comic.source.comicHttps
import com.elainalisten.comic.image.JmPageRestoration
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

internal class ComicImages(
    private val context: Context,
    private val findWork: suspend (String) -> ComicWork? = { null },
) {
    private val pages = context.cacheDir.resolve("comic-pages")
    private val covers = context.cacheDir.resolve("comic-covers")
    private val downloads = context.filesDir.resolve("comic-downloads")
    private val fixedCovers = downloads.resolve("comic-covers")
    private val files = Mutex()
    private val settings = context.getSharedPreferences("comic-settings", 0)
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).build()

    private fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        .joinToString("") { "%02x".format(it) }

    fun relativePath(page: ComicPage): String =
        "${digest(page.workId)}/${digest("${page.chapterId}/${page.page}/${page.reference}")}.img"

    fun hasDownload(page: ComicPage): Boolean = downloads.resolve(relativePath(page)).valid()

    private fun fixedCover(work: ComicWork) = fixedCovers.resolve(digest(work.id) + ".img")

    suspend fun cover(work: ComicWork): Any? {
        val reference = work.cover ?: return null
        if (work.source == "local") return reference
        return withContext(Dispatchers.IO) {
            files.withLock {
                fixedCover(work).takeIf { it.valid() } ?: cached(reference, covers, wnacgHost(work))
            }
        }
    }

    suspend fun image(page: ComicPage): Any = if (page.workId.startsWith("local:")) page.reference
    else withContext(Dispatchers.IO) {
        files.withLock {
            val file = downloads.resolve(relativePath(page)).takeIf { it.valid() } ?: cached(page.reference, pages, wnacgHost(page))
            val strips = JmComicSource.strips(page.reference)
            if (strips == null || strips == 0) file else JmPageRestoration.decode(file, strips)
        }
    }

    suspend fun pin(page: ComicPage): String = withContext(Dispatchers.IO) {
        files.withLock {
            val path = relativePath(page)
            val file = downloads.resolve(path)
            pin(page.reference, pages, file, wnacgHost(page))
            val strips = JmComicSource.strips(page.reference)
            if (strips != null && strips > 0) {
                try {
                    JmPageRestoration.decode(file, strips, maxWidth = 480).recycle()
                } catch (error: kotlinx.coroutines.CancellationException) {
                    throw error
                } catch (error: Exception) {
                    delete(file)
                    throw ComicSourceException("禁漫图页切块还原失败，请重试")
                }
            }
            path
        }
    }

    suspend fun pinCover(work: ComicWork) = withContext(Dispatchers.IO) {
        val reference = work.cover ?: return@withContext
        files.withLock { pin(reference, covers, fixedCover(work), wnacgHost(work)) }
    }

    suspend fun remove(work: ComicWork, images: List<ComicPage>, removeCover: Boolean) = withContext(Dispatchers.IO) {
        files.withLock {
            images.forEach { delete(downloads.resolve(relativePath(it))) }
            if (removeCover) delete(fixedCover(work))
        }
    }

    suspend fun clearCache() = withContext(Dispatchers.IO) {
        files.withLock {
            for (folder in listOf(pages, covers)) folder.listFiles()?.filter(File::isFile)?.forEach(::delete)
        }
    }

    suspend fun usage(): Pair<Long, Long> = withContext(Dispatchers.IO) {
        fun File.size() = walkTopDown().filter(File::isFile).sumOf(File::length)
        pages.size() + covers.size() to downloads.size()
    }

    fun canFit(bytes: Long): Boolean = context.filesDir.usableSpace >= bytes.coerceAtLeast(0L) + 16L * 1024 * 1024

    private fun wnacgHost(work: ComicWork?): String? =
        work?.takeIf { it.source == "wnacg" }?.reference?.let(::comicHttps)?.host
            ?.takeIf(WnacgComicSource::isWorkHost)

    private suspend fun wnacgHost(page: ComicPage): String? =
        if (page.workId.startsWith("wnacg:")) wnacgHost(findWork(page.workId)) else null

    private suspend fun pin(reference: String, folder: File, target: File, wnacgHost: String?) {
        if (target.valid()) return
        target.parentFile?.mkdirs()
        val cached = cachePath(reference, folder)
        if (cached.valid()) {
            Files.move(cached.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } else transfer(reference, target, wnacgHost)
    }

    private suspend fun cached(reference: String, folder: File, wnacgHost: String?): File {
        folder.mkdirs()
        val target = cachePath(reference, folder)
        if (!target.valid()) transfer(reference, target, wnacgHost)
        target.setLastModified(System.currentTimeMillis())
        trim(target)
        return target
    }

    private fun cachePath(reference: String, folder: File) = folder.resolve(digest(reference) + ".img")

    private fun trim(active: File) {
        val entries = listOf(pages, covers).flatMap { it.listFiles().orEmpty().filter(File::isFile) }
        var size = entries.sumOf(File::length)
        for (file in entries.sortedBy(File::lastModified)) {
            if (size <= 500L * 1024 * 1024) break
            if (file == active) continue
            val bytes = file.length()
            if (file.delete()) size -= bytes
        }
    }

    private suspend fun transfer(reference: String, target: File, wnacgHost: String?) {
        val uri = comicHttps(reference) ?: throw ComicSourceException("此图页地址不可用")
        val request = Request.Builder().url(reference.substringBefore('#'))
        when {
            wnacgHost != null -> {
                if (!settings.getBoolean("wnacg-enabled", settings.getBoolean("eh-enabled", false))) {
                    throw ComicSourceException("请先在漫画管理开启绅士漫画")
                }
                if (!WnacgComicSource.isImage(uri)) throw ComicSourceException("绅士漫画图页地址不可用")
                request.header("Referer", "https://$wnacgHost/")
            }
            PixivComicSource.isPixivImage(reference) -> request.header("Referer", "https://www.pixiv.net/")
            JmComicSource.isImage(uri) && settings.getBoolean("jm-enabled", false) -> Unit
            else -> throw ComicSourceException("此图页地址不可用")
        }
        val temporary = File(target.parentFile, target.name + ".part")
        try {
            client.newCall(request.build()).execute().use { response ->
                if (response.code in setOf(401, 403)) throw ComicSourceException("图片访问失效，请回浏览器重新打开作品后导入")
                if (!response.isSuccessful) throw IOException("图片下载失败")
                val body = response.body ?: throw IOException("图片响应为空")
                val expected = body.contentLength()
                if (!canFit(expected)) throw ComicSpaceException()
                val copied = body.byteStream().use { input ->
                    temporary.outputStream().buffered().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            kotlin.coroutines.coroutineContext.ensureActive()
                            val count = input.read(buffer)
                            if (count == -1) break
                            total += count
                            if (total > 256L * 1024 * 1024) throw IOException("图片过大")
                            output.write(buffer, 0, count)
                        }
                        total
                    }
                }
                if (expected >= 0 && expected != copied) throw IOException("图片响应不完整")
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(temporary.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("图片格式不可读")
            kotlin.coroutines.coroutineContext.ensureActive()
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            temporary.delete()
        }
    }

    private fun File.valid() = isFile && length() > 0

    private fun delete(file: File) {
        if (file.exists() && !file.delete()) throw IOException("无法清理漫画文件")
    }
}

internal class ComicSpaceException : IOException("存储空间不足")
