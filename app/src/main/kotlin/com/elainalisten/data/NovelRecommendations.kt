package com.elainalisten.data

import android.content.Context
import android.webkit.WebSettings
import com.elainalisten.article.PixivNovel
import com.elainalisten.browser.PixivPageReader
import com.elainalisten.browser.RecommendationHttpError
import com.elainalisten.browser.WebAddress
import com.elainalisten.browser.probeNovelPage
import com.elainalisten.browser.searchNovelPages
import com.elainalisten.browser.withPixivSearchSession
import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal class NovelRecommendations(
    private val context: Context,
    private val library: RecommendationLibrary,
    private val withPixivSession: suspend (suspend (PixivPageReader?) -> Unit) -> Unit =
        { action -> withPixivSearchSession(context, action) },
) {
    private val pixivSession = Mutex()

    suspend fun backfillPixivTags(onNotice: (RecommendationNotice) -> Unit) = pixivSession.withLock {
        val ids = library.pendingPixivTagIds().take(5)
        if (ids.isEmpty()) return@withLock
        try {
            val completed = withTimeoutOrNull(15_000) {
                withPixivSession { reader ->
                    if (reader == null) throw RecommendationHttpError(401)
                    for ((index, id) in ids.withIndex()) {
                        if (index > 0) delay(800)
                        val detail = try {
                            reader.readPixivMetadata(id)
                        } catch (failure: RecommendationHttpError) {
                            if (failure.sourceNotice(RecommendationOrigin.Pixiv) != null) throw failure
                            null
                        } catch (_: IOException) {
                            null
                        }
                        if (detail == null) onNotice(RecommendationNotice.Incomplete)
                        saveMetadata(id, detail)
                    }
                }
                true
            }
            if (completed == null) onNotice(RecommendationNotice.Timeout)
        } catch (failure: RecommendationHttpError) {
            onNotice(failure.sourceNotice(RecommendationOrigin.Pixiv) ?: RecommendationNotice.Incomplete)
        } catch (_: SocketTimeoutException) {
            onNotice(RecommendationNotice.Timeout)
        } catch (_: IOException) {
            onNotice(RecommendationNotice.Incomplete)
        } finally {
            library.refreshCurrent()
        }
    }

    suspend fun search(
        bookmarks: List<Bookmark>,
        favorites: List<Bookmark>,
        queue: List<QueueRow>,
        catalogs: Map<String, PixivCatalog>,
        onBatch: (Int, List<Recommendation>) -> Unit,
        onUpdate: (RecommendationReport) -> Unit,
    ) {
        val saved = (bookmarks + favorites).filterNot(Bookmark::isWebsite)
            .distinctBy { Bookmark.workKey(it.id, it.url) }
        if (saved.isEmpty()) return
        val works = library.refresh(bookmarks, queue).values
        val interests = library.readInterests()
        val urls = (saved.mapNotNull(Bookmark::url) + queue.mapNotNull { it.sourceUrl }).filter(WebAddress::isAllowed)
        val hosts = urls.map(RecommendationRank::host).toSet()
        val now = System.currentTimeMillis()
        val excluded = urls.map(RecommendationRank::key).toSet() + library.history()
            .filter { RecommendationRank.recent(it, now) }.flatMap { listOfNotNull(it.workKey, it.mirrorKey) }
        val series = saved.mapNotNull { it.pixivSeries()?.id }.toSet()
        val authors = RecommendationPlan.authors(works, favorites.map { Bookmark.workKey(it.id, it.url) }.toSet())
        val pending = works.pendingPixivMetadata().firstOrNull()
        val plans = RecommendationPlan.build(interests, works, authors, series, catalogs, pending)

        var updatedMetadata = false
        val pixiv = PixivRecommendationSource({ action -> pixivSession.withLock { withPixivSession(action) } }) { id, detail ->
            saveMetadata(id, detail)
            if (detail != null) updatedMetadata = true
        }
        val web = WebRecommendationSource({ query -> searchNovelPages(query, WebSettings.getDefaultUserAgent(context)) }, ::probeNovelPage)
        RecommendationRun(pixiv, web).search(plans, { batch, candidates, previous ->
            library.selectAndPublish(candidates, authors.toSet(), series, hosts, excluded + previous, now, batch)
        }, onBatch, onUpdate, library::stillEligible)
        if (updatedMetadata) library.refreshCurrent()
    }

    private suspend fun saveMetadata(id: String, detail: PixivMetadata?) {
        require(PixivNovel.validId(id) != null)
        if (detail == null) library.markMetadataAttempt(id)
        else library.recordMetadata("pixiv:$id", detail.tags, detail.authorId, detail.authorName, tagsChecked = true)
    }
}
