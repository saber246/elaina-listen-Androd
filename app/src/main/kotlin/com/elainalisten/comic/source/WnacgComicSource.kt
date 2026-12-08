package com.elainalisten.comic.source

import com.elainalisten.browser.BrowserSession
import com.elainalisten.comic.data.ComicChapter
import com.elainalisten.comic.data.ComicPage
import com.elainalisten.comic.data.ComicWork
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

internal class WnacgComicSource(private val readHtml: suspend (String) -> String?) : ComicSource {
    constructor(browser: BrowserSession) : this(browser::readComicHtml)

    override fun identify(reference: String): String? = workId(reference)

    override suspend fun read(reference: String): ComicImport {
        val aid = identify(reference) ?: throw ComicSourceException("请在浏览器打开绅士漫画作品")
        val host = requireNotNull(comicHttps(reference)).host.lowercase()
        val origin = "https://$host"
        val url = indexUrl(origin, aid)
        val first = document(url)
        val title = first.selectFirst(TITLE)?.text()?.takeIf(String::isNotBlank) ?: throw accessError()
        val author = first.select(AUTHOR).text().takeIf(String::isNotBlank)
        val cover = first.selectFirst(COVER)?.absUrl("src")?.takeIf(String::isNotBlank)
        val work = ComicWork("wnacg:$aid", "wnacg", aid, title, author, url, cover, 1, System.currentTimeMillis())
        if (first.selectFirst(COLLECTION) == null) {
            return singleChapter(work, galleryPages(work.id, "main", url))
        }

        val chapterIds = linkedMapOf<String, String>()
        fun addChapters(page: Document) {
            page.select(CHAPTERS).forEach { chapter ->
                val id = chapter.attr("data-chid")
                if (DIGITS.matches(id)) chapterIds.putIfAbsent(id, chapter.text())
            }
        }
        addChapters(first)
        val lastPage = first.select(PAGINATOR).mapNotNull { link ->
            val address = comicHttps(link.absUrl("href")) ?: return@mapNotNull null
            if (!address.host.equals(host, ignoreCase = true)) return@mapNotNull null
            val match = INDEX_PAGE.matchEntire(address.path) ?: return@mapNotNull null
            match.groupValues[1].takeIf { it == aid }?.let { match.groupValues[2].toIntOrNull() }
        }.maxOrNull() ?: 1
        for (number in 2..lastPage) {
            addChapters(document("${url.removeSuffix(".html")}-page-$number.html"))
        }
        if (chapterIds.isEmpty()) throw ComicSourceException("绅士漫画合集未返回章节")

        val pages = mutableListOf<ComicPage>()
        val chapters = chapterIds.entries.mapIndexed { order, (id, label) ->
            val chapterUrl = indexUrl(origin, id)
            val chapterPages = galleryPages(work.id, id, chapterUrl)
            pages += chapterPages
            ComicChapter(work.id, id, label.ifBlank { "第 ${order + 1} 章" }, order, chapterPages.size, chapterUrl)
        }
        return ComicImport(work, chapters, pages)
    }

    private suspend fun galleryPages(work: String, chapter: String, url: String): List<ComicPage> {
        val galleryUrl = url.replace("-index-", "-gallery-")
        val html = html(galleryUrl)
        return withContext(Dispatchers.Default) {
            val images = GALLERY_IMAGE.findAll(html).take(MAX_PAGES + 1).toList()
            if (images.isEmpty() || images.size > MAX_PAGES) throw ComicSourceException("绅士漫画图页数量不可读")
            images.mapIndexed { index, match -> ComicPage(work, chapter, index, "https:${match.value}") }
        }
    }

    private suspend fun document(url: String): Document {
        val html = html(url)
        return withContext(Dispatchers.Default) { Jsoup.parse(html, url) }
    }

    private suspend fun html(url: String): String = try {
        readHtml(url) ?: throw accessError()
    } catch (_: IOException) {
        throw accessError()
    }

    private fun accessError() = ComicSourceException("请在浏览器登录绅士漫画并确认作品可访问")

    companion object {
        private val DOMAINS = setOf("wnacg.com", "wn01.cfd")
        private val WORK_PATH = Regex("""/photos-(?:index|slide|list|gallery)(?:-page-\d+)?-aid-(\d+)(?:-sid-\d+)?(?:-page-\d+)?\.html""")
        private val INDEX_PAGE = Regex("""/photos-index-aid-(\d+)-page-(\d+)\.html""")
        private val DIGITS = Regex("""\d+""")
        private val GALLERY_IMAGE = Regex("""//[^\s"'\\]+\.(?:jpeg|jpg|png|webp|gif)(?:\?[^\s"'\\]*)?""", RegexOption.IGNORE_CASE)
        private val IMAGE_PATH = Regex("""\.(?:jpeg|jpg|png|webp|gif)$""", RegexOption.IGNORE_CASE)
        private const val TITLE = "h2"
        private const val AUTHOR = "div.uwuinfo p"
        private const val COVER = "div.uwthumb img"
        private const val COLLECTION = "div.uwconn label:contains(章節：)"
        private const val CHAPTERS = "div.sr_compact a.tagshow[data-chid]"
        private const val PAGINATOR = "div.f_left.paginator a[href]"
        private const val MAX_PAGES = 2000

        fun isWorkHost(host: String): Boolean = host.lowercase().removePrefix("www.") in DOMAINS

        fun workId(reference: String): String? = comicHttps(reference)
            ?.takeIf { isWorkHost(it.host) }
            ?.let { WORK_PATH.matchEntire(it.path)?.groupValues?.get(1) }

        fun indexUrl(origin: String, aid: String) = "$origin/photos-index-aid-$aid.html"

        fun isImage(uri: URI): Boolean {
            val url = comicHttps(uri.toString()) ?: return false
            val host = url.host.lowercase()
            return DOMAINS.any { host == it || host.endsWith(".$it") } && IMAGE_PATH.containsMatchIn(url.path)
        }
    }
}
