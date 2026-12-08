package com.elainalisten.comic.source

import android.content.Context
import android.content.SharedPreferences
import com.elainalisten.browser.BrowserSession
import com.elainalisten.browser.PixivPageReader
import com.elainalisten.comic.data.ComicLibraryRepository
import com.elainalisten.comic.data.ComicWork
import java.io.IOException
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal data class ComicSyncResult(val label: String, val count: Int?, val error: String?)

internal class ComicFavoriteSync(
    private val context: Context,
    private val library: ComicLibraryRepository,
    private val settings: SharedPreferences,
) {
    private val sync = Mutex()

    suspend fun pixiv(browser: BrowserSession): Int = sync.withLock { pixivLocked(browser) }

    private suspend fun pixivLocked(browser: BrowserSession): Int {
        val account = browser.pixivComicAccount() ?: throw ComicSourceException("请在浏览器登录 Pixiv 并打开收藏页")
        val cursor = "pixiv:$account:"
        var visibility = settings.getInt(cursor + "visibility", 0)
        var offset = settings.getInt(cursor + "offset", 0)
        val seen = settings.getStringSet(cursor + "seen", emptySet()).orEmpty().toMutableSet()
        while (visibility < 2) {
            if (browser.pixivComicAccount() != account) throw ComicSourceException("请在浏览器恢复同步时使用的 Pixiv 登录")
            val access = if (visibility == 0) "show" else "hide"
            val result = browser.readPixivComic("/ajax/user/$account/illusts/bookmarks?tag=&offset=$offset&limit=24&rest=$access")
                ?.optJSONObject("body") ?: throw ComicSourceException("无法读取收藏，请检查 Pixiv 登录状态后重试")
            val works = result.optJSONArray("works") ?: throw ComicSourceException("Pixiv 收藏页结构已变化")
            val total = result.optInt("total", -1)
            if (total < 0 || works.length() == 0 && offset < total) throw ComicSourceException("Pixiv 收藏分页暂不可用")
            val page = buildList {
                for (index in 0 until works.length()) {
                    val item = works.getJSONObject(index)
                    val id = item.optString("id")
                    if (!id.matches(Regex("[0-9]{1,20}"))) throw ComicSourceException("Pixiv 收藏作品编号不可读")
                    val metadata = PixivComicSource.metadata(id, item, favorite = true)
                    if (item.optBoolean("isMasked") || item.optInt("illustType") == 2) continue
                    add(metadata)
                }
            }
            library.dao.mergeFavoritePage(page)
            seen.addAll(page.map { it.id })
            offset += works.length()
            if (offset >= total) {
                visibility++
                offset = 0
            }
            checkpoint(settings.edit().putInt(cursor + "visibility", visibility).putInt(cursor + "offset", offset)
                .putStringSet(cursor + "seen", seen.toSet()))
            delay(1200)
        }
        val previous = settings.getStringSet(cursor + "completed", emptySet()).orEmpty()
        val previousFromOtherAccounts = settings.all.entries
            .filter { (key, _) -> key.startsWith("pixiv:") && key.endsWith(":completed") && key != cursor + "completed" }
            .flatMap { (_, value) -> (value as? Set<*>)?.filterIsInstance<String>().orEmpty() }
            .toSet()
        (previous - seen - previousFromOtherAccounts).chunked(400).forEach { library.dao.clearSourceFavorites(it) }
        checkpoint(settings.edit().remove(cursor + "visibility").remove(cursor + "offset").remove(cursor + "seen")
            .putStringSet(cursor + "completed", seen))
        return seen.size
    }

    suspend fun jm(): Int = sync.withLock { jmLocked() }

    suspend fun wnacg(): Int = sync.withLock { wnacgLocked() }

    suspend fun all(browser: BrowserSession, onProgress: (String) -> Unit): List<ComicSyncResult> = sync.withLock {
        suspend fun result(label: String, action: suspend () -> Int): ComicSyncResult {
            onProgress("正在同步：$label")
            return try {
                ComicSyncResult(label, action(), null)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                ComicSyncResult(label, null, error.message?.takeIf(String::isNotBlank) ?: "同步失败，请重试")
            }
        }
        listOf(result("Pixiv") { pixivLocked(browser) }, result(JM_LABEL, ::jmLocked), result(WNACG_LABEL, ::wnacgLocked))
    }

    private suspend fun jmLocked() = withComicSession(context, JM_ORIGIN) { reader ->
        val loginMessage = "请先在浏览器登录禁漫后重试"
        val home = document(reader, JM_ORIGIN, "/", loginMessage)
        val account = withContext(Dispatchers.Default) {
            home.select(JM_USER_LINKS).firstNotNullOfOrNull { anchor ->
                sameOrigin(anchor.absUrl("href"), JM_ORIGIN)?.rawPath
                    ?.let(JM_USER_PATH::matchEntire)?.groupValues?.get(1)
            }
        } ?: throw ComicSourceException(loginMessage)
        syncHtml(reader, JM_ORIGIN, JM_LABEL, "jm:$account:", "/user/$account/favorite/albums",
            identify = { link ->
                comicHttps(link)?.takeIf { JmComicSource.isJmHost(it.host) }
                    ?.let { JM_ALBUM_PATH.matchEntire(it.path)?.groupValues?.get(1) }
            },
            metadata = { id, anchor -> favorite("jm", id, "$JM_ORIGIN/album/$id", anchor) })
    }

    private suspend fun wnacgLocked() = withComicSession(context, WNACG_ORIGIN) { reader ->
        syncHtml(reader, WNACG_ORIGIN, WNACG_LABEL, "wnacg:", "/users-users_fav.html",
            identify = WnacgComicSource::workId,
            metadata = { id, anchor ->
                favorite("wnacg", id, WnacgComicSource.indexUrl(WNACG_ORIGIN, id), anchor)
            })
    }

    private suspend fun syncHtml(
        reader: PixivPageReader,
        origin: String,
        label: String,
        cursor: String,
        firstPath: String,
        identify: (String) -> String?,
        metadata: (String, Element) -> ComicWork,
    ): Int {
        var number = settings.getInt(cursor + "page", 1)
        var path = settings.getString(cursor + "path", firstPath).orEmpty()
        val seen = settings.getStringSet(cursor + "seen", emptySet()).orEmpty().toMutableSet()
        val visited = settings.getStringSet(cursor + "visited", emptySet()).orEmpty().toMutableSet()
        var complete = settings.getBoolean(cursor + "complete", false)
        while (path.isNotEmpty() && number <= MAX_FAVORITE_PAGES && seen.size < MAX_FAVORITES) {
            if (path in visited) throw ComicSourceException("${label}收藏分页重复，请在浏览器确认页面可访问")
            val doc = document(reader, origin, path, "请先在浏览器登录${label}并确认收藏页可访问")
            val (page, next) = withContext(Dispatchers.Default) {
                val links = doc.select(LINKS)
                val works = links.mapNotNull { anchor ->
                    identify(anchor.absUrl("href"))?.let { metadata(it, anchor) }
                }.groupBy(ComicWork::id).values.map { matches ->
                    matches.firstOrNull { it.title != it.sourceId } ?: matches.first()
                }
                val nextPath = links.firstNotNullOfOrNull { anchor ->
                    if (!NEXT_PAGE.matches(anchor.text())) return@firstNotNullOfOrNull null
                    val uri = sameOrigin(anchor.absUrl("href"), origin) ?: return@firstNotNullOfOrNull null
                    uri.rawPath.takeIf { it.startsWith("/") && !it.startsWith("//") }
                        ?.let { it + (uri.rawQuery?.let { query -> "?$query" } ?: "") }
                }
                works to nextPath
            }
            if (page.isEmpty()) throw ComicSourceException("${label}：未读到收藏，请在浏览器确认登录与页面可访问")
            val newWorks = page.filterNot { it.id in seen }
            val remaining = MAX_FAVORITES - seen.size
            val accepted = newWorks.take(remaining).map { work ->
                val previous = library.dao.work(work.id)
                if (previous == null) work else work.copy(
                    title = work.title.takeUnless { it == work.sourceId } ?: previous.title,
                    author = work.author ?: previous.author,
                    cover = work.cover ?: previous.cover,
                    reference = if (work.source == "wnacg") previous.reference else work.reference,
                )
            }
            withContext(NonCancellable) {
                library.dao.mergeFavoritePage(accepted)
                seen.addAll(accepted.map(ComicWork::id))
                complete = next == null && newWorks.size <= remaining
                visited += path
                path = next.orEmpty()
                number++
                checkpoint(settings.edit().putInt(cursor + "page", number).putString(cursor + "path", path)
                    .putStringSet(cursor + "seen", seen.toSet()).putStringSet(cursor + "visited", visited.toSet())
                    .putBoolean(cursor + "complete", complete))
            }
            if (path.isNotEmpty() && number <= MAX_FAVORITE_PAGES && seen.size < MAX_FAVORITES) delay(1050)
        }
        if (seen.isEmpty()) throw ComicSourceException("${label}：未读到收藏，请在浏览器确认登录与页面可访问")
        val previous = settings.getStringSet(cursor + "completed", emptySet()).orEmpty()
        if (complete) {
            val otherAccounts = if (cursor.startsWith("jm:")) {
                settings.all.entries.filter { (key, _) ->
                    key.startsWith("jm:") && key.endsWith(":completed") && key != cursor + "completed"
                }.flatMap { (_, value) -> (value as? Set<*>)?.filterIsInstance<String>().orEmpty() }.toSet()
            } else emptySet()
            (previous - seen - otherAccounts).chunked(400).forEach { library.dao.clearSourceFavorites(it) }
        }
        checkpoint(settings.edit().remove(cursor + "page").remove(cursor + "path").remove(cursor + "seen")
            .remove(cursor + "visited").remove(cursor + "complete")
            .putStringSet(cursor + "completed", if (complete) seen else previous + seen))
        return seen.size
    }

    private suspend fun document(reader: PixivPageReader, origin: String, path: String, errorMessage: String): Document {
        val html = try {
            reader.html(path, origin)
        } catch (_: IOException) {
            throw ComicSourceException(errorMessage)
        } ?: throw ComicSourceException(errorMessage)
        return withContext(Dispatchers.Default) { Jsoup.parse(html, origin + path) }
    }

    private fun sameOrigin(value: String, origin: String): URI? {
        val url = comicHttps(value) ?: return null
        return url.takeIf { url.host.equals(URI(origin).host, ignoreCase = true) }
    }

    private fun favorite(source: String, id: String, url: String, anchor: Element): ComicWork {
        val image = anchor.parents().asSequence().filter { it.tagName() in COVER_ANCESTORS }
            .firstNotNullOfOrNull { it.selectFirst(COVER_IMAGE) }
        val cover = image?.absUrl("src")?.takeIf { comicHttps(it) != null }
        val title = anchor.text().ifBlank { anchor.attr("title") }
            .ifBlank { image?.attr("alt").orEmpty() }.ifBlank { id }
        return ComicWork("$source:$id", source, id, title, null, url, cover, 1, System.currentTimeMillis(),
            sourceFavorite = true)
    }

    private suspend fun checkpoint(editor: SharedPreferences.Editor) = withContext(Dispatchers.IO) {
        if (!editor.commit()) throw ComicSourceException("无法保存收藏同步断点，请重试")
    }

    companion object {
        private const val JM_LABEL = "禁漫"
        private const val WNACG_LABEL = "绅士漫画"
        private const val JM_ORIGIN = "https://18comic.vip"
        private const val WNACG_ORIGIN = "https://www.wnacg.com"
        private const val JM_USER_LINKS = "a[href^=/user/]"
        private val JM_USER_PATH = Regex("""/user/([\p{L}\p{N}_%-]+)(?:/.*)?""")
        private val JM_ALBUM_PATH = Regex("""/album/(\d+)/?""")
        private const val LINKS = "a[href]"
        private val NEXT_PAGE = Regex("下一頁|下一页|Next|next|»|›")
        private val COVER_ANCESTORS = setOf("div", "li", "tr")
        private const val COVER_IMAGE = "img"
        private const val MAX_FAVORITE_PAGES = 20
        private const val MAX_FAVORITES = 500
    }
}
