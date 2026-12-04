package com.elainalisten.data

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Index
import androidx.room.Insert
import androidx.room.Transaction
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.Upsert
import com.elainalisten.article.Chapter
import com.elainalisten.article.Pagination
import com.elainalisten.article.PixivNovel
import com.elainalisten.article.PixivSeries
import com.elainalisten.article.ReadableArticle
import java.security.MessageDigest
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject

@Entity(tableName = "bookmarks")
internal data class Bookmark(
    @PrimaryKey val id: String,
    val title: String,
    val url: String?,
    val article: String,
    val chapter: Int,
    val paragraph: Int,
    val part: Int,
    val offsetMs: Long,
    val positionMs: Long,
    val voiceId: String,
    val speed: Float,
    val updatedAt: Long,
    @ColumnInfo(defaultValue = "80") val segmentLength: Int = 80,
    @ColumnInfo(defaultValue = "0") val isWebsite: Boolean = false,
    val folderId: String? = null,
    @ColumnInfo(defaultValue = "0") val websitePinned: Boolean = false,
    val websiteIcon: String? = null,
    val displayName: String? = null,
    @ColumnInfo(defaultValue = "0") val completed: Boolean = false,
    val characterCount: Int? = null,
    val coverUrl: String? = null,
    val coverAttemptedAt: Long? = null,
    val likedAt: Long? = null,
) {
    fun readArticle(): ReadableArticle = decodeArticle(title, url, article)

    fun hasFullPixiv(): Boolean = runCatching { JSONObject(article).optBoolean("pixivFull") }.getOrDefault(false)

    fun pixivSeries(): PixivSeries? = runCatching { decodeSeries(JSONObject(article)) }.getOrNull()

    companion object {
        fun websiteId(url: String): String = digest("website:$url")

        fun idFor(article: ReadableArticle): String {
            return article.sourceUrl?.let(::idForUrl) ?: digest("text:${encodeArticle(article)}")
        }

        fun idForUrl(url: String): String = digest("web:${PixivNovel.novelId(url)?.let(PixivNovel::url) ?: url}")

        fun workKey(id: String, url: String?): String = PixivNovel.novelId(url)?.let { "pixiv:$it" } ?: id

        private fun digest(value: String) = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        fun encodeArticle(article: ReadableArticle): String {
            val chapters = JSONArray()
            article.chapters.forEach { chapter ->
                chapters.put(JSONObject().put("title", chapter.title).put("paragraphs", JSONArray(chapter.paragraphs)))
            }
            val stored = JSONObject().put("chapters", chapters).put("next", article.nextPageUrl.orEmpty())
            article.pagination?.let { page ->
                stored.put("pagination", JSONObject().put("current", page.current).put("total", page.total)
                    .put("hasControl", page.hasControl))
            }
            article.pixivSeries?.let { series ->
                stored.put("series", JSONObject().put("id", series.id).put("title", series.title)
                    .put("next", series.nextNovelId).put("number", series.number))
            }
            if (article.officialTags.isNotEmpty()) stored.put("officialTags", JSONArray(article.officialTags))
            article.authorId?.let { stored.put("authorId", it) }
            article.authorName?.let { stored.put("authorName", it) }
            if (article.incomplete) stored.put("incomplete", true)
            if (article.pixivFull) stored.put("pixivFull", true)
            article.paginationSnapshotHash?.let { stored.put("pageHash", it) }
            return stored.toString()
        }

        fun decodeArticle(title: String, url: String?, encoded: String): ReadableArticle {
            val saved = JSONObject(encoded)
            val items = saved.getJSONArray("chapters")
            val chapters = List(items.length()) { index ->
                val chapter = items.getJSONObject(index)
                val paragraphs = chapter.getJSONArray("paragraphs")
                Chapter(chapter.getString("title"), List(paragraphs.length(), paragraphs::getString))
            }
            val page = saved.optJSONObject("pagination")?.let {
                Pagination(it.optInt("current").takeIf { value -> value > 0 },
                    it.optInt("total").takeIf { value -> value > 0 }, it.optBoolean("hasControl"))
            }
            return ReadableArticle(title, url, chapters, saved.optString("next").takeIf(String::isNotBlank),
                page, decodeSeries(saved), saved.optBoolean("incomplete"), saved.optBoolean("pixivFull"),
                saved.optString("pageHash").takeIf(String::isNotBlank),
                saved.optJSONArray("officialTags")?.let { tags ->
                    List(tags.length()) { tags.optString(it) }.filter(String::isNotBlank)
                }.orEmpty(), saved.optString("authorId").takeIf(String::isNotBlank),
                saved.optString("authorName").takeIf(String::isNotBlank))
        }

        private fun decodeSeries(saved: JSONObject): PixivSeries? = saved.optJSONObject("series")?.let {
            PixivSeries(it.getString("id"), it.optString("title"), it.optString("next").takeIf(String::isNotBlank),
                it.optInt("number").takeIf { number -> number > 0 })
        }
    }
}

@Entity(tableName = "bookmark_folders", indices = [Index(value = ["name"], unique = true)])
internal data class BookmarkFolder(@PrimaryKey val id: String, val name: String)

@Entity(tableName = "reading_resume")
internal data class ReadingResume(
    @PrimaryKey val slot: Int = 0,
    @Embedded val bookmark: Bookmark,
    val queueEntryId: String? = null,
)

@Dao
internal interface BookmarkDao {
    @Query("SELECT * FROM reading_resume WHERE slot = 0")
    fun observeResume(): Flow<ReadingResume?>

    @Upsert
    suspend fun putResume(resume: ReadingResume)

    @Query("SELECT * FROM bookmarks ORDER BY updatedAt DESC")
    fun observe(): Flow<List<Bookmark>>

    @Query("SELECT * FROM bookmarks WHERE isWebsite = 0 ORDER BY updatedAt DESC, id LIMIT :limit OFFSET :offset")
    suspend fun list(limit: Int, offset: Int): List<Bookmark>

    @Query("SELECT * FROM bookmarks WHERE id = :id")
    suspend fun find(id: String): Bookmark?

    @Query("SELECT * FROM bookmarks WHERE characterCount IS NULL AND isWebsite = 0 LIMIT 8")
    suspend fun missingCharacterCounts(): List<Bookmark>

    @Query("UPDATE bookmarks SET characterCount = :count WHERE id = :id AND characterCount IS NULL")
    suspend fun backfillCharacterCount(id: String, count: Int)

    @Query("""SELECT url FROM (
        SELECT url, coverUrl, coverAttemptedAt FROM bookmarks WHERE isWebsite = 0
        UNION ALL SELECT COALESCE(sourceUrl, snapshotUrl), coverUrl, coverAttemptedAt FROM listening_queue
        ) WHERE url LIKE 'https://%' AND coverUrl IS NULL AND (coverAttemptedAt IS NULL OR coverAttemptedAt <= :retryBefore)
        GROUP BY url ORDER BY MIN(COALESCE(coverAttemptedAt, 0)), url LIMIT :limit""")
    suspend fun missingCovers(retryBefore: Long, limit: Int): List<String>

    @Query("""SELECT coverUrl, coverAttemptedAt FROM (
        SELECT coverUrl, coverAttemptedAt FROM bookmarks WHERE url = :url AND isWebsite = 0
        UNION ALL SELECT coverUrl, coverAttemptedAt FROM listening_queue WHERE COALESCE(sourceUrl, snapshotUrl) = :url
        ) WHERE coverAttemptedAt IS NOT NULL ORDER BY coverUrl IS NULL, coverAttemptedAt DESC LIMIT 1""")
    suspend fun findCover(url: String): LibraryCover?

    @Query("UPDATE bookmarks SET coverUrl = :cover, coverAttemptedAt = :attemptedAt WHERE url = :url AND isWebsite = 0")
    suspend fun updateCover(url: String, cover: String?, attemptedAt: Long)

    @Query("SELECT id, url FROM bookmarks WHERE isWebsite = 0 AND url LIKE '%pixiv.net/%'")
    suspend fun pixivKeys(): List<BookmarkKey>

    @Query("UPDATE bookmarks SET displayName = :name WHERE id = :id AND isWebsite = 0")
    suspend fun rename(id: String, name: String)

    @Upsert
    suspend fun insert(bookmark: Bookmark)

    @Update
    suspend fun checkpoint(bookmark: Bookmark)

    @Query("UPDATE bookmarks SET likedAt = :likedAt WHERE id = :id AND isWebsite = 0")
    suspend fun setLiked(id: String, likedAt: Long?)

    @Query("SELECT folderId FROM bookmarks WHERE id = :id")
    suspend fun folderOf(id: String): String?

    @Query("UPDATE bookmarks SET websitePinned = :pinned WHERE id = :id AND isWebsite = 1")
    suspend fun pinWebsite(id: String, pinned: Boolean)

    @Query("UPDATE bookmarks SET websiteIcon = :icon WHERE id = :id AND isWebsite = 1 AND websiteIcon IS NULL")
    suspend fun setWebsiteIcon(id: String, icon: String)

    @Query("SELECT * FROM bookmark_folders ORDER BY name COLLATE NOCASE, id")
    fun observeFolders(): Flow<List<BookmarkFolder>>

    @Query("SELECT * FROM bookmark_folders WHERE id = :id")
    suspend fun findFolder(id: String): BookmarkFolder?

    @Query("SELECT COUNT(*) FROM bookmark_folders WHERE name = :name COLLATE NOCASE AND id != :except")
    suspend fun folderNameInUse(name: String, except: String): Int

    @Insert
    suspend fun insertFolder(folder: BookmarkFolder)

    @Update
    suspend fun updateFolder(folder: BookmarkFolder)

    @Query("UPDATE bookmarks SET folderId = :folderId WHERE id = :id")
    suspend fun move(id: String, folderId: String?)

    @Query("UPDATE bookmarks SET folderId = NULL WHERE folderId = :id")
    suspend fun unfile(id: String)

    @Query("DELETE FROM bookmark_folders WHERE id = :id")
    suspend fun deleteFolder(id: String)

    @Transaction
    suspend fun removeFolder(id: String) {
        unfile(id)
        deleteFolder(id)
    }

    @Query("DELETE FROM bookmarks WHERE id = :id")
    suspend fun delete(id: String): Int
}

internal data class BookmarkKey(val id: String, val url: String?)

private const val coverSchemaVersion = 8
private const val recommendationSchemaVersion = coverSchemaVersion + 1
private const val likesSchemaVersion = recommendationSchemaVersion + 1

@Database(entities = [Bookmark::class, BookmarkFolder::class, ReadingResume::class, QueueEntry::class, QueueCursor::class,
    StoredPixivCatalog::class, WorkTags::class, InterestTag::class, Recommendation::class],
    version = likesSchemaVersion,
    exportSchema = true, autoMigrations = [
        AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4),
        AutoMigration(from = 4, to = 5), AutoMigration(from = 5, to = 6),
        AutoMigration(from = 6, to = 7), AutoMigration(from = 7, to = 8),
        AutoMigration(from = coverSchemaVersion, to = recommendationSchemaVersion),
        AutoMigration(from = recommendationSchemaVersion, to = likesSchemaVersion),
    ])
internal abstract class BookmarkDatabase : RoomDatabase() {
    abstract fun bookmarks(): BookmarkDao
    abstract fun queue(): ListeningQueueDao
    abstract fun pixivCatalogs(): PixivCatalogDao
    abstract fun recommendations(): RecommendationDao

    companion object {
        fun open(context: Context): BookmarkDatabase =
            Room.databaseBuilder(context, BookmarkDatabase::class.java, "reading-bookmarks.db").build()
    }
}
