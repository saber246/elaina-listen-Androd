package com.elainalisten.comic.source

import android.content.SharedPreferences
import com.elainalisten.browser.BrowserSession
import com.elainalisten.comic.data.ComicLibraryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class ComicFavoriteSync(
    private val library: ComicLibraryRepository,
    private val settings: SharedPreferences,
) {
    private val sync = Mutex()

    suspend fun pixiv(browser: BrowserSession): Int = sync.withLock {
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
        seen.size
    }

    private suspend fun checkpoint(editor: SharedPreferences.Editor) = withContext(Dispatchers.IO) {
        if (!editor.commit()) throw ComicSourceException("无法保存收藏同步断点，请重试")
    }
}
