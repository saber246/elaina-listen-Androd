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

    suspend fun refreshCurrent() = refresh(database.bookmarks().observe().first(), database.queue().ordered())

    suspend fun pendingPixivTagIds(): List<String> =
        refreshCurrent().values.pendingPixivMetadata()

    suspend fun refresh(bookmarks: List<Bookmark>, queue: List<QueueRow>): Map<String, WorkTags> = mutex.withLock {
        val previous = dao.works().associateBy { it.workKey }
        val queued = queue.map { Bookmark.workKey(it.id, it.sourceUrl) }.toSet()
        val favorites = database.bookmarks().favorites()
        val works = (bookmarks + favorites.map(FavoriteWork::bookmark)).filterNot(Bookmark::isWebsite)
            .distinctBy { Bookmark.workKey(it.id, it.url) }
        val now = System.currentTimeMillis()
        val rows = withContext(Dispatchers.Default) {
            works.map { bookmark ->
                val key = Bookmark.workKey(bookmark.id, bookmark.url)
                val old = previous[key]
                val fingerprint = "${bookmark.article.length}:${bookmark.article.hashCode()}:${bookmark.title}:${bookmark.displayName}"
                if (old?.fingerprint == fingerprint && old.profileAddedAt != null && old.autoTitle != null) return@map old
                val article = runCatching(bookmark::readArticle).getOrNull()
                val official = InterestProfile.clean(article?.officialTags.orEmpty()).ifEmpty { old?.pixiv?.unpackTags().orEmpty() }
                val title = listOfNotNull(bookmark.title, bookmark.displayName, article?.pixivSeries?.title).joinToString(" ")
                val evidence = NovelTags.evidence(title, article).filterKeys { it !in official }
                val automatic = evidence.keys.take(8 - official.size)
                WorkTags(key, official.packTags(), automatic.packTags(), old?.manual,
                    article?.authorId ?: old?.authorId, article?.authorName ?: old?.authorName, fingerprint,
                    pixivTagsChecked = old?.pixivTagsChecked == true,
                    pixivMetadataAttemptedAt = old?.pixivMetadataAttemptedAt,
                    profileAddedAt = old?.profileAddedAt ?: now,
                    autoTitle = automatic.filter { evidence[it] == TagEvidence.Title }.packTags())
            }
        }
        database.withTransaction {
            dao.putWorks(rows.filter { it != previous[it.workKey] })
            val stored = dao.interests()
            val liked = favorites.map(FavoriteWork::workKey).toSet()
            val seeds = rows.map { work -> work.seed(work.workKey in queued, work.workKey in liked) }
            val calculated = InterestProfile.calculate(seeds, stored, now)
            if (calculated.toSet() != stored.toSet()) {
                dao.clearCalculatedInterests()
                dao.putInterests(calculated)
            }
        }
        rows.associateBy { it.workKey }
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
        excluded: Set<String>, now: Long, batch: Int,
    ): RecommendationSelection = mutex.withLock {
        val preferences = dao.interests()
        val feedback = dao.history().filter { it.status != "SHOWN" && RecommendationRank.recent(it, now) }
        val keys = excluded + feedback.flatMap { listOfNotNull(it.workKey, it.mirrorKey) }
        val selection = RecommendationRank.select(candidates, preferences, authors, series, keys, now, batch)
        if (selection.rows.isNotEmpty()) dao.putRecommendations(selection.rows)
        selection
    }

    suspend fun stillEligible(rows: List<Recommendation>): List<Recommendation> = mutex.withLock {
        val suppressed = dao.interests().filter { it.blocked || it.deleted }.map { it.tag }.toSet()
        val rejected = dao.history().filter { it.status != "SHOWN" }.map { it.workKey }.toSet()
        val urls = database.bookmarks().observe().first().mapNotNull(Bookmark::url) +
            database.bookmarks().favorites().mapNotNull { it.bookmark.url } +
            database.queue().ordered().mapNotNull { it.sourceUrl }
        val excluded = urls.filter(WebAddress::isAllowed).map(RecommendationRank::key).toSet() + rejected
        rows.filter { it.workKey !in excluded && it.tags.unpackTags().none(suppressed::contains) }
    }

    suspend fun respond(key: String, feedback: RecommendationFeedback): Boolean = mutex.withLock {
        database.withTransaction {
            val result = dao.find(key)?.takeIf { it.status == "SHOWN" } ?: return@withTransaction false
            if (feedback == RecommendationFeedback.Want) {
                val queue = database.queue()
                val alreadyQueued = queue.ordered().any {
                    it.sourceUrl?.takeIf(com.elainalisten.browser.WebAddress::isAllowed)
                        ?.let(RecommendationRank::key) == result.workKey
                }
                if (!alreadyQueued) queue.append(listOf(QueueEntry.fromLink(result.title, result.url)))
            }
            dao.putInterests(adjustInterests(dao.interests(), result, feedback))
            dao.putRecommendations(listOf(result.copy(status = feedback.status, feedbackAt = System.currentTimeMillis())))
            true
        }
    }

    suspend fun recordMetadata(
        key: String, tags: List<String>, authorId: String?, authorName: String?, tagsChecked: Boolean = false,
    ) = mutex.withLock {
        val previous = dao.work(key) ?: WorkTags(key, "", "")
        val official = InterestProfile.clean(tags).ifEmpty { previous.pixiv.unpackTags() }
        val auto = previous.auto.unpackTags().filterNot { it in official }.take(8 - official.size)
        dao.putWorks(listOf(previous.copy(pixiv = official.packTags(), auto = auto.packTags(),
            authorId = authorId ?: previous.authorId, authorName = authorName ?: previous.authorName,
            pixivTagsChecked = previous.pixivTagsChecked || tagsChecked)))
    }

    suspend fun editWork(key: String, tags: String) = mutex.withLock {
        val previous = dao.work(key) ?: WorkTags(key, "", "")
        dao.putWorks(listOf(previous.copy(manual = InterestProfile.clean(tags.split(',', '，', '、', '\n')).packTags())))
    }

    suspend fun editInterest(original: String?, name: String, weight: Double) = mutex.withLock {
        val tag = InterestProfile.normalize(name)
        if (tag.isBlank()) return@withLock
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
