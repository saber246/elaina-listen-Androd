package com.elainalisten.data

import androidx.room.withTransaction
import com.elainalisten.article.PixivNovel
import com.elainalisten.browser.WebAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class RecommendationLibrary(private val database: BookmarkDatabase) {
    private val dao = database.recommendations()
    private val mutex = Mutex()
    val interests = dao.observeInterests()
    val workTags = dao.observeWorks()

    suspend fun pendingPixivTagIds(): List<String> =
        refreshCurrent().values.pendingPixivMetadata()

    suspend fun refreshCurrent(): Map<String, WorkTags> = mutex.withLock {
        val previous = dao.works().associateBy { it.workKey }
        val bookmarks = database.bookmarks().observe().first()
        val favorites = database.bookmarks().favorites()
        val works = (bookmarks + favorites.map(FavoriteWork::bookmark)).filterNot(Bookmark::isWebsite)
            .distinctBy { Bookmark.workKey(it.id, it.url) }
        val now = System.currentTimeMillis()
        val rows = withContext(Dispatchers.Default) {
            works.map { bookmark ->
                val key = Bookmark.workKey(bookmark.id, bookmark.url)
                val old = previous[key]?.withTagOverrides()
                val fingerprint = "2:${bookmark.article.length}:${bookmark.article.hashCode()}:${bookmark.title}:${bookmark.displayName}"
                if (old?.fingerprint == fingerprint && old.profileAddedAt != null && old.autoTitle != null) return@map old
                val article = runCatching(bookmark::readArticle).getOrNull()
                val savedTags = old?.pixiv?.unpackTags().orEmpty()
                val articleTags = InterestProfile.clean(article?.officialTags.orEmpty())
                val official = (if (old?.pixivTagsChecked == true) savedTags.ifEmpty { articleTags }
                    else articleTags.ifEmpty { savedTags }).take(8)
                val title = listOfNotNull(bookmark.title, bookmark.displayName, article?.pixivSeries?.title).joinToString(" ")
                val evidence = NovelTags.evidence(title, article).filterKeys { it !in official }
                val automatic = evidence.keys.take(8 - official.size)
                WorkTags(key, official.packTags(), automatic.packTags(), old?.manual,
                    article?.authorId ?: old?.authorId, article?.authorName ?: old?.authorName, fingerprint,
                    pixivTagsChecked = old?.pixivTagsChecked == true,
                    pixivMetadataAttemptedAt = old?.pixivMetadataAttemptedAt,
                    profileAddedAt = old?.profileAddedAt ?: now,
                    autoTitle = automatic.filter { evidence[it] == TagEvidence.Title }.packTags(),
                    manualRemoved = old?.manualRemoved)
            }
        }
        database.withTransaction {
            val liked = database.bookmarks().favorites().map(FavoriteWork::workKey).toSet()
            val activeKeys = savedWorkKeys(liked)
            for (key in previous.keys - activeKeys) {
                val row = previous.getValue(key).withTagOverrides()
                if (row.manual == null && row.manualRemoved == null) {
                    dao.removeWork(key)
                } else {
                    val kept = WorkTags(workKey = key, pixiv = "", auto = "", manual = row.manual,
                        manualRemoved = row.manualRemoved)
                    if (kept != row) dao.putWorks(listOf(kept))
                }
            }
            val activeRows = rows.filter { it.workKey in activeKeys }
            dao.putWorks(activeRows.filter { it != previous[it.workKey] })
            recalculateInterests(activeRows, liked, now)
            activeRows.associateBy { it.workKey }
        }
    }

    private suspend fun savedWorkKeys(
        liked: Set<String>? = null,
    ): Set<String> {
        val favorites = liked ?: database.bookmarks().favorites().map(FavoriteWork::workKey).toSet()
        return favorites + database.bookmarks().novelKeys().map { Bookmark.workKey(it.id, it.url) }
    }

    private suspend fun recalculateInterests(rows: List<WorkTags>, liked: Set<String>, now: Long) {
        val stored = dao.interests()
        val queued = database.queue().ordered().map { Bookmark.workKey(it.id, it.sourceUrl) }.toSet()
        val seeds = rows.filter { it.profileAddedAt != null }
            .map { work -> work.seed(work.workKey in queued, work.workKey in liked) }
        val calculated = InterestProfile.calculate(seeds, stored, now)
        if (calculated.toSet() != stored.toSet()) {
            dao.clearCalculatedInterests()
            dao.putInterests(calculated)
        }
    }

    suspend fun readInterests() = dao.interests()
    suspend fun history() = dao.history()

    suspend fun markMetadataAttempt(id: String) = mutex.withLock {
        dao.markMetadataAttempt("pixiv:$id", System.currentTimeMillis())
    }

    suspend fun publish(rows: List<Recommendation>) = mutex.withLock {
        if (rows.isNotEmpty()) dao.putRecommendations(rows)
    }

    suspend fun selectAndPublish(
        candidates: List<NovelCandidate>, authors: Set<String>, series: Set<String>,
        excluded: Set<String>, now: Long, batch: Int, limit: Int = defaultRecommendationLimit,
    ): RecommendationSelection = mutex.withLock {
        database.withTransaction {
            val preferences = dao.interests()
            val history = dao.history()
            val feedback = RankingFeedback.from(history, System.currentTimeMillis())
            val recentActions = history.filter { it.status != "SHOWN" && RecommendationRank.recent(it, now) }
            val keys = excluded + currentRestrictedLinks() + recentActions.flatMap { listOfNotNull(it.workKey, it.mirrorKey) }
            val selection = RecommendationRank.select(candidates, preferences, authors, series, keys, now, batch, limit, feedback)
            if (selection.rows.isNotEmpty()) dao.putRecommendations(selection.rows)
            selection
        }
    }

    suspend fun stillEligible(rows: List<Recommendation>): List<Recommendation> = mutex.withLock {
        val suppressed = InterestProfile.suppressedTags(dao.interests())
        val rejected = dao.history().filter { it.status != "SHOWN" }.map { it.workKey }.toSet()
        val excluded = currentRestrictedLinks() + rejected
        rows.filter { it.workKey !in excluded && it.tags.unpackTags().none { tag -> InterestProfile.normalize(tag) in suppressed } }
    }

    private suspend fun currentRestrictedLinks(): Set<String> {
        val urls = database.bookmarks().novelKeys().mapNotNull(BookmarkKey::url) +
            database.bookmarks().favorites().mapNotNull { it.bookmark.url } +
            database.queue().ordered().mapNotNull { it.sourceUrl }
        return urls.filter(WebAddress::isAllowed).map(RecommendationRank::key).toSet()
    }

    suspend fun respond(key: String, feedback: RecommendationFeedback): Boolean = mutex.withLock {
        database.withTransaction {
            val result = dao.find(key)?.takeIf { it.status == "SHOWN" } ?: return@withTransaction false
            if (feedback == RecommendationFeedback.Want) {
                val queue = database.queue()
                val mirrors = result.mirrorKey?.let { fingerprint ->
                    dao.history().filter { it.mirrorKey == fingerprint }.map { it.workKey }.toSet()
                }.orEmpty()
                val alreadyQueued = queue.ordered().any {
                    val key = it.sourceUrl?.takeIf(WebAddress::isAllowed)?.let(RecommendationRank::key)
                    key == result.workKey || key in mirrors
                }
                if (!alreadyQueued) queue.append(listOf(QueueEntry.fromLink(result.title, result.url)))
            }
            dao.putInterests(adjustInterests(dao.interests(), result, feedback))
            dao.putRecommendations(listOf(result.copy(status = feedback.status, feedbackAt = System.currentTimeMillis(),
                feedbackRule = 1)))
            true
        }
    }

    suspend fun recordMetadata(
        key: String, tags: List<String>, authorId: String?, authorName: String?, tagsChecked: Boolean = false,
    ) = mutex.withLock {
        database.withTransaction {
            if (key !in savedWorkKeys()) return@withTransaction
            val previous = (dao.work(key) ?: WorkTags(key, "", "")).withTagOverrides()
            val official = InterestProfile.clean(tags).ifEmpty { previous.pixiv.unpackTags().take(8) }
            val auto = previous.auto.unpackTags().filterNot { it in official }.take(8 - official.size)
            dao.putWorks(listOf(previous.copy(pixiv = official.packTags(), auto = auto.packTags(),
                authorId = authorId ?: previous.authorId, authorName = authorName ?: previous.authorName,
                pixivTagsChecked = previous.pixivTagsChecked || tagsChecked)))
        }
    }

    suspend fun editWork(key: String, added: List<String>, removed: List<String>) = mutex.withLock {
        database.withTransaction {
            if (added.isEmpty() && removed.isEmpty()) return@withTransaction
            val liked = database.bookmarks().favorites().map(FavoriteWork::workKey).toSet()
            val activeKeys = savedWorkKeys(liked)
            if (key !in activeKeys) return@withTransaction
            val previous = dao.work(key) ?: WorkTags(key, "", "")
            dao.putWorks(listOf(previous.editTags(added, removed)))
            recalculateInterests(dao.works().filter { it.workKey in activeKeys }, liked, System.currentTimeMillis())
        }
    }

    suspend fun editInterest(original: String?, name: String, weight: Double) = mutex.withLock {
        val tag = if (name == original) name else InterestProfile.manualInput(name) ?: return@withLock
        database.withTransaction {
            val existing = dao.interests().associateBy { it.tag }
            val row = existing[tag] ?: InterestTag(tag, weight)
            val updated = row.copy(weight = weight.coerceIn(0.0, 1.0), manual = true, deleted = false)
            val removed = original?.takeIf { it != tag }?.let(existing::get)?.copy(deleted = true)
            dao.putInterests(listOfNotNull(updated, removed))
        }
    }

    suspend fun updateInterest(tag: String, blocked: Boolean? = null, deleted: Boolean = false) = mutex.withLock {
        val row = dao.interests().firstOrNull { it.tag == tag } ?: InterestTag(tag, 0.0)
        dao.putInterests(listOf(row.copy(blocked = blocked ?: row.blocked, deleted = deleted || row.deleted)))
    }
}
