package com.elainalisten.comic.source

import com.elainalisten.browser.BrowserSession
import com.elainalisten.comic.data.ComicChapter
import com.elainalisten.comic.data.ComicPage
import com.elainalisten.comic.data.ComicWork
import com.elainalisten.comic.image.JmPageRestoration
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

internal class JmComicSource(private val browser: BrowserSession) : ComicSource {
    override fun identify(reference: String): String? {
        val link = comicHttps(reference)?.takeIf { isJmHost(it.host) } ?: return null
        return albumId(link) ?: photoId(link)
    }

    override suspend fun read(reference: String): ComicImport {
        val address = comicHttps(reference)?.takeIf { identify(reference) != null }
            ?: throw ComicSourceException("请在浏览器打开禁漫作品")
        val origin = "https://${address.host}"
        val startingPhoto = photoId(address)
        val startingPage = document(address.toString())
        val album = if (startingPhoto != null) {
            val original = startingPage.select("a[href]").asSequence().map { it.absUrl("href") }
                .mapNotNull(::comicHttps).firstOrNull { it.host == address.host && albumId(it) != null }
            original ?: throw ComicSourceException("请在浏览器打开禁漫作品目录页")
        } else address
        val id = albumId(album) ?: throw ComicSourceException("禁漫作品编号不可读")
        val index = if (startingPhoto == null) startingPage else document(album.toString())
        val title = index.selectFirst("#book-name")?.text()?.takeIf(String::isNotBlank)
            ?: throw ComicSourceException("请在浏览器确认禁漫作品可访问")
        val workId = "jm:$id"
        val chapters = mutableListOf<ComicChapter>()
        val pages = mutableListOf<ComicPage>()
        val links = index.select("[data-album], .episode a[href], a[href^=/photo/]").mapNotNull { element ->
            val link = comicHttps(element.absUrl("href"))?.takeIf { it.host == address.host }
            val chapter = link?.let(::photoId) ?: element.attr("data-album").takeIf { digits.matches(it) }
            chapter?.let { Triple(it, link?.toString() ?: "$origin/photo/$it", element.text().trim()) }
        }.distinctBy { it.first }.ifEmpty { listOf(Triple(id, "$origin/photo/$id", "")) }
        if (links.size > 200) throw ComicSourceException("作品章节过多，请在浏览器按章节阅读")
        for ((order, entry) in links.withIndex()) {
            val (chapter, chapterUrl, label) = entry
            val photo = if (startingPhoto == chapter) startingPage else document(chapterUrl)
            val threshold = photo.select("script").firstNotNullOfOrNull { script ->
                scramble.find(script.data())?.groupValues?.get(1)?.toLongOrNull()
            } ?: throw ComicSourceException("禁漫图页规则已变化，请回浏览器重试")
            val sources = photo.select("img[id^=album_photo][data-original]").mapNotNull { img ->
                val image = comicHttps(img.absUrl("data-original"))?.takeIf { isImage(it) } ?: return@mapNotNull null
                image to img.attr("data-page").toIntOrNull()
            }.distinctBy { it.first }.sortedBy { it.second ?: Int.MAX_VALUE }
            if (sources.isEmpty()) throw ComicSourceException("禁漫没有返回完整图页，请确认浏览器仍可访问")
            val chapterPages = sources.mapIndexed { page, (uri, _) ->
                val filename = uri.path.substringAfterLast('/').substringBeforeLast('.')
                val count = JmPageRestoration.count(chapter.toLong(), threshold, filename)
                ComicPage(workId, chapter, page, "$uri#jm-strips=$count")
            }
            pages += chapterPages
            chapters += ComicChapter(workId, chapter, label.ifBlank { if (links.size == 1) title else "第 ${order + 1} 章" },
                order, chapterPages.size, chapterUrl)
            if (order != links.lastIndex) delay(850)
        }
        val cover = index.selectFirst("meta[property=og:image]")?.absUrl("content")
            ?.takeIf { comicHttps(it)?.let(::isImage) == true }
        val author = index.selectFirst("[itemprop=author], .tag-block a[href*=/author/]")?.text()?.takeIf(String::isNotBlank)
        return ComicImport(ComicWork(workId, "jm", id, title, author, album.toString(), cover, 1,
            System.currentTimeMillis()), chapters, pages)
    }

    private suspend fun document(url: String): Document {
        val html = browser.readComicHtml(url) ?: throw ComicSourceException("请在浏览器登录禁漫并确认页面可以正常打开")
        return withContext(Dispatchers.Default) { Jsoup.parse(html, url) }
    }

    companion object {
        private val digits = Regex("[0-9]{1,15}")
        private val album = Regex("/album/([0-9]{1,15})(?:/.*)?")
        private val photo = Regex("/photo/([0-9]{1,15})(?:/.*)?")
        private val scramble = Regex("""\b(?:var|let|const)\s+scramble_id\s*=\s*([0-9]+)""")
        private val domains = setOf("18comic.vip", "18comic.org", "18comic.one", "jmcomic.me", "jmcomic1.me")
        private val imageDomains = domains + setOf("cdn-msp.com", "cdn-msp2.com", "cdn-msp3.com")
        private fun albumId(uri: URI) = album.matchEntire(uri.path)?.groupValues?.get(1)
        private fun photoId(uri: URI) = photo.matchEntire(uri.path)?.groupValues?.get(1)

        fun isJmHost(host: String) = host.removePrefix("www.").lowercase() in domains

        fun isImage(uri: URI): Boolean =
            (uri.host.lowercase() in imageDomains || imageDomains.any { uri.host.endsWith(".$it", ignoreCase = true) }) &&
                (uri.path.startsWith("/media/photos/") || uri.path.startsWith("/media/albums/"))

        fun strips(reference: String): Int? = comicHttps(reference)?.fragment?.removePrefix("jm-strips=")
            ?.toIntOrNull()?.takeIf { it == 0 || it in 2..20 }
    }
}

internal fun comicHttps(value: String): URI? = runCatching { URI(value) }.getOrNull()?.takeIf {
    it.scheme == "https" && it.host != null && it.userInfo == null && it.port in setOf(-1, 443)
}
