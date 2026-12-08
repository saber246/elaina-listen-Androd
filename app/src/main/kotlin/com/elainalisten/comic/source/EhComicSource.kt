package com.elainalisten.comic.source

import com.elainalisten.browser.BrowserSession
import com.elainalisten.comic.data.ComicPage
import com.elainalisten.comic.data.ComicWork
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

internal class EhComicSource(private val readHtml: suspend (String) -> String?) : ComicSource {
    constructor(browser: BrowserSession) : this(browser::readComicHtml)
    override fun identify(reference: String): String? =
        gallery(comicHttps(reference))?.groupValues?.get(1)

    override suspend fun read(reference: String): ComicImport {
        val address = comicHttps(reference)
        val match = gallery(address) ?: throw ComicSourceException("请在浏览器打开绅士漫画目录页")
        val host = requireNotNull(address).host.lowercase()
        val id = match.groupValues[1]
        val url = "https://$host/g/$id/${match.groupValues[2]}/"
        val first = document(url)
        val title = (first.selectFirst("#gn")?.text()?.takeIf(String::isNotBlank) ?: first.selectFirst("#gj")?.text())
            ?.takeIf(String::isNotBlank) ?: throw accessError()
        val size = first.select("#gdd td.gdt2").firstNotNullOfOrNull { cell ->
            dimension.matchEntire(cell.text().trim())?.groupValues?.get(1)?.toIntOrNull()
        }?.takeIf { it in 1..6000 } ?: throw ComicSourceException("绅士漫画页数不可读，请在浏览器确认作品")
        val links = sortedMapOf<Int, String>()
        var page = first
        for (index in 0 until 200) {
            val count = links.size
            page.select("#gdt a[href]").forEach { element ->
                val link = comicHttps(element.absUrl("href")) ?: return@forEach
                val matchPage = imagePage(link) ?: return@forEach
                if (link.host == host && matchPage.groupValues[1] == id) {
                    val ordinal = matchPage.groupValues[2].toIntOrNull() ?: return@forEach
                    if (ordinal in 1..size) links[ordinal] = link.toString()
                }
            }
            if (links.size == size) break
            if (links.size == count) break
            delay(950)
            page = document("$url?p=${index + 1}")
        }
        if (links.size != size) throw ComicSourceException("图页清单不完整，请回浏览器确认分页可访问后重试")
        val rawCover = first.selectFirst("#gd1 img")?.absUrl("src")?.takeIf { comicHttps(it)?.let(::isImage) == true }
        val work = ComicWork("eh:$id", "eh", id, title, null, url, rawCover ?: links.values.first(), 1, System.currentTimeMillis())
        return singleChapter(work, links.values.mapIndexed { index, pageUrl -> ComicPage(work.id, "main", index, pageUrl) })
    }

    suspend fun image(reference: String): String {
        val page = comicHttps(reference)?.takeIf { imagePage(it) != null } ?: throw accessError()
        val image = document(page.toString()).selectFirst("img#img")?.absUrl("src")
        return image?.takeIf { comicHttps(it)?.let(::isImage) == true } ?: throw accessError()
    }

    private suspend fun document(url: String): Document {
        val html = readHtml(url) ?: throw accessError()
        return withContext(Dispatchers.Default) { Jsoup.parse(html, url) }
    }

    private fun accessError() = ComicSourceException("请在浏览器打开原站点，完成登录或站点验证后重试")

    companion object {
        private val hosts = setOf("e-hentai.org", "exhentai.org")
        private val gallery = Regex("/g/([0-9]{1,15})/([a-fA-F0-9]{5,32})/?")
        private val page = Regex("/s/[a-fA-F0-9]{5,32}/([0-9]{1,15})-([0-9]{1,6})/?")
        private val dimension = Regex("([0-9]+) pages?", RegexOption.IGNORE_CASE)

        private fun gallery(uri: URI?) = uri?.takeIf { it.host.lowercase() in hosts }?.let { gallery.matchEntire(it.path) }

        fun imagePage(uri: URI) = uri.takeIf { it.host.lowercase() in hosts }?.let { page.matchEntire(it.path) }

        fun isImage(uri: URI) = uri.host.lowercase().let {
            it == "ehgt.org" || it.endsWith(".ehgt.org") || it.endsWith(".hath.network") ||
                (it in hosts && uri.path.startsWith("/img/"))
        }
    }
}
