package com.elainalisten.data

import androidx.room.withTransaction
import com.elainalisten.article.PixivNovel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class RecommendationLibrary(private val database: BookmarkDatabase) {
    private val dao = database.recommendations()
    private val mutex = Mutex()
    val interests = dao.observeInterests()

    suspend fun refresh(bookmarks: List<Bookmark>, queue: List<QueueRow>): Map<String, WorkTags> = mutex.withLock {
        val previous = dao.works().associateBy { it.workKey }
        val queued = queue.map { Bookmark.workKey(it.id, it.sourceUrl) }.toSet()
        val works = bookmarks.filterNot(Bookmark::isWebsite).distinctBy { Bookmark.workKey(it.id, it.url) }
        val rows = withContext(Dispatchers.Default) {
            works.map { bookmark ->
                val key = Bookmark.workKey(bookmark.id, bookmark.url)
                val old = previous[key]
                val fingerprint = "${bookmark.article.length}:${bookmark.article.hashCode()}:${bookmark.title}:${bookmark.displayName}"
                if (old?.fingerprint == fingerprint) return@map old
                val article = runCatching(bookmark::readArticle).getOrNull()
                val official = InterestProfile.clean(article?.officialTags.orEmpty()).ifEmpty { old?.pixiv?.unpackTags().orEmpty() }
                val text = buildString {
                    article?.chapters?.asSequence()?.flatMap { it.paragraphs.asSequence() }?.let { paragraphs ->
                        for (paragraph in paragraphs) {
                            if (length >= 20_000) break
                            append(paragraph.take(20_000 - length))
                            if (length < 20_000) append(' ')
                        }
                    }
                }
                val title = listOfNotNull(bookmark.title, bookmark.displayName, article?.pixivSeries?.title).joinToString(" ")
                val automatic = InterestProfile.derive(title, text).filterNot { it in official }.take(8 - official.size)
                WorkTags(key, official.packTags(), automatic.packTags(), old?.manual,
                    article?.authorId ?: old?.authorId, article?.authorName ?: old?.authorName, fingerprint)
            }
        }
        database.withTransaction {
            dao.putWorks(rows.filter { it != previous[it.workKey] })
            val stored = dao.interests()
            val seeds = works.zip(rows).map { (bookmark, work) ->
                InterestProfile.Seed(work.tags(), bookmark.completed,
                    bookmark.completed || bookmark.positionMs > 0 || bookmark.offsetMs > 0 ||
                        bookmark.chapter > 0 || bookmark.paragraph > 0 || bookmark.part > 0,
                    work.workKey in queued, bookmark.updatedAt)
            }
            val calculated = InterestProfile.calculate(seeds, stored, System.currentTimeMillis())
            if (calculated.toSet() != stored.toSet()) {
                dao.clearCalculatedInterests()
                dao.putInterests(calculated)
            }
        }
        rows.associateBy { it.workKey }
    }

    suspend fun editWork(key: String, tags: String) = mutex.withLock {
        val previous = dao.works().firstOrNull { it.workKey == key } ?: WorkTags(key, "", "")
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
