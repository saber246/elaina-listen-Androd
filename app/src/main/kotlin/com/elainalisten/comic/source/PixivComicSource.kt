package com.elainalisten.comic.source

import com.elainalisten.article.PixivNovel
import com.elainalisten.browser.BrowserSession
import com.elainalisten.comic.data.ComicPage
import com.elainalisten.comic.data.ComicWork
import java.net.URI
import org.json.JSONObject

internal class PixivComicSource(private val browser: BrowserSession) : ComicSource {
    override fun identify(reference: String): String? {
        if (!PixivNovel.isOrigin(reference)) return null
        val path = runCatching { URI(reference).path }.getOrNull() ?: return null
        return artwork.matchEntire(path)?.groupValues?.get(1)
    }

    override suspend fun read(reference: String): ComicImport {
        val id = identify(reference) ?: throw ComicSourceException("请先在浏览器打开 Pixiv 作品")
        val body = browser.readPixivComic("/ajax/illust/$id")?.optJSONObject("body")
            ?: throw ComicSourceException("无法读取作品，请在浏览器确认访问权限")
        if (body.optString("id") != id || body.optInt("illustType") == 2) {
            throw ComicSourceException("此作品类型暂无静态图页")
        }
        val items = browser.readPixivComic("/ajax/illust/$id/pages")?.optJSONArray("body")
            ?: throw ComicSourceException("Pixiv 未返回图页清单")
        val workId = "pixiv:$id"
        val pages = List(items.length()) { index ->
            val item = items.getJSONObject(index)
            val image = item.optJSONObject("urls")?.optString("original")?.takeIf(::isPixivImage)
                ?: throw ComicSourceException("Pixiv 返回了无效的图片地址")
            ComicPage(workId, "main", index, image, item.optInt("width").takeIf { it > 0 },
                item.optInt("height").takeIf { it > 0 })
        }
        val work = metadata(id, body, pages.firstOrNull()?.reference)
        return singleChapter(work, pages)
    }

    companion object {
        private val artwork = Regex("/(?:[a-z]{2}/)?artworks/([0-9]{1,20})/?")

        fun isPixivImage(url: String): Boolean = runCatching {
            val uri = URI(url)
            uri.scheme == "https" && uri.userInfo == null && uri.port in setOf(-1, 443) &&
                uri.host?.endsWith(".pximg.net", ignoreCase = true) == true
        }.getOrDefault(false)

        fun metadata(id: String, body: JSONObject, fallback: String? = null, favorite: Boolean = false): ComicWork {
            val cover = (body.optJSONObject("urls")?.optString("small") ?: body.optString("url"))
                .takeIf(::isPixivImage) ?: fallback
            return ComicWork("pixiv:$id", "pixiv", id, body.optString("title").ifBlank { id },
                body.optString("userName").takeIf(String::isNotBlank), "https://www.pixiv.net/artworks/$id",
                cover, body.optInt("xRestrict"), System.currentTimeMillis(), sourceFavorite = favorite)
        }
    }
}
