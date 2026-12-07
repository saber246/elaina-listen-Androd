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
import androidx.room.migration.AutoMigrationSpec
import androidx.sqlite.db.SupportSQLiteDatabase
import com.elainalisten.article.Chapter
import com.elainalisten.article.Pagination
import com.elainalisten.article.PixivNovel
import com.elainalisten.article.PixivSeries
import com.elainalisten.article.ReadableArticle
import com.elainalisten.ai.StoryDao
import com.elainalisten.ai.StoryWork
import com.elainalisten.ai.StoryPerson
import com.elainalisten.ai.StoryChapter
import com.elainalisten.ai.FavoriteKnowledgeEntry
import com.elainalisten.ai.StoryMigration
import com.elainalisten.ai.SavedTranslation
import com.elainalisten.ai.TranslationDao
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
    fun hasListeningProgress(): Boolean =
        positionMs > 0 || offsetMs > 0 || chapter > 0 || paragraph > 0 || part > 0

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
            article.contentRating?.let { stored.put("contentRating", it) }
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
                saved.optString("authorName").takeIf(String::isNotBlank),
                saved.optInt("contentRating", -1).takeIf { it >= 0 })
        }

        private fun decodeSeries(saved: JSONObject): PixivSeries? = saved.optJSONObject("series")?.let {
            PixivSeries(it.getString("id"), it.optString("title"), it.optString("next").takeIf(String::isNotBlank),
                it.optInt("number").takeIf { number -> number > 0 })
        }
    }
}

@Entity(tableName = "bookmark_folders", indices = [Index(value = ["name"], unique = true)])
internal data class BookmarkFolder(@PrimaryKey val id: String, val name: String)

@Entity(tableName = "favorite_works")
internal data class FavoriteWork(
    @PrimaryKey val workKey: String,
    @Embedded val bookmark: Bookmark,
) {
    fun withBookmarkDetails(current: Bookmark): Bookmark = bookmark.copy(
        title = current.title,
        displayName = current.displayName, characterCount = current.characterCount,
        coverUrl = current.coverUrl, coverAttemptedAt = current.coverAttemptedAt,
        completed = bookmark.completed || current.completed,
    )
}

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

    @Query("""SELECT url FROM bookmarks WHERE isWebsite = 0 AND url LIKE 'https://%'
        UNION SELECT url FROM favorite_works WHERE url LIKE 'https://%'
        UNION SELECT COALESCE(sourceUrl, snapshotUrl) FROM listening_queue
        WHERE COALESCE(sourceUrl, snapshotUrl) LIKE 'https://%'""")
    suspend fun savedCoverSources(): List<String>

    @Query("""SELECT coverUrl, coverAttemptedAt FROM (
        SELECT coverUrl, coverAttemptedAt FROM bookmarks WHERE url = :url AND isWebsite = 0
        UNION ALL SELECT coverUrl, coverAttemptedAt FROM favorite_works WHERE url = :url
        UNION ALL SELECT coverUrl, coverAttemptedAt FROM listening_queue WHERE COALESCE(sourceUrl, snapshotUrl) = :url
        ) WHERE coverAttemptedAt IS NOT NULL ORDER BY coverUrl IS NULL, coverAttemptedAt DESC LIMIT 1""")
    suspend fun findCover(url: String): LibraryCover?

    @Query("UPDATE bookmarks SET coverUrl = :cover, coverAttemptedAt = :attemptedAt WHERE url = :url AND isWebsite = 0")
    suspend fun updateCover(url: String, cover: String?, attemptedAt: Long)

    @Query("UPDATE favorite_works SET coverUrl = :cover, coverAttemptedAt = :attemptedAt WHERE url = :url")
    suspend fun updateFavoriteCover(url: String, cover: String?, attemptedAt: Long)

    @Query("SELECT id, url FROM bookmarks WHERE isWebsite = 0 AND url LIKE '%pixiv.net/%'")
    suspend fun pixivKeys(): List<BookmarkKey>

    @Query("SELECT id, url FROM bookmarks WHERE isWebsite = 0")
    suspend fun novelKeys(): List<BookmarkKey>

    @Query("UPDATE bookmarks SET displayName = :name WHERE id = :id AND isWebsite = 0")
    suspend fun rename(id: String, name: String)

    @Upsert
    suspend fun insert(bookmark: Bookmark)

    @Update
    suspend fun checkpoint(bookmark: Bookmark)

    @Query("SELECT * FROM favorite_works ORDER BY likedAt DESC, workKey")
    fun observeFavorites(): Flow<List<FavoriteWork>>

    @Query("SELECT * FROM favorite_works")
    suspend fun favorites(): List<FavoriteWork>

    @Query("SELECT * FROM favorite_works WHERE workKey = :key")
    suspend fun findFavorite(key: String): FavoriteWork?

    @Upsert
    suspend fun saveFavorite(favorite: FavoriteWork)

    @Query("DELETE FROM favorite_works WHERE workKey = :key")
    suspend fun unlike(key: String)

    @Query("""UPDATE favorite_works SET article = :article, characterCount = COALESCE(:characterCount, characterCount),
        chapter = :chapter, paragraph = :paragraph, part = :part,
        offsetMs = :offsetMs, positionMs = :positionMs, voiceId = :voiceId, speed = :speed,
        segmentLength = :segmentLength, updatedAt = :updatedAt, completed = completed OR :completed
        WHERE workKey = :key AND (:fullPixiv OR workKey NOT LIKE 'pixiv:%' OR instr(article, '"pixivFull":true') = 0)""")
    suspend fun checkpointFavorite(key: String, chapter: Int, paragraph: Int, part: Int, offsetMs: Long,
        positionMs: Long, voiceId: String, speed: Float, segmentLength: Int, updatedAt: Long, completed: Boolean,
        article: String, characterCount: Int?, fullPixiv: Boolean)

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

    @Transaction
    suspend fun removeBookmark(id: String): Int {
        val bookmark = find(id) ?: return 0
        if (!bookmark.isWebsite) {
            val key = Bookmark.workKey(bookmark.id, bookmark.url)
            findFavorite(key)?.let { favorite ->
                saveFavorite(favorite.copy(bookmark = favorite.withBookmarkDetails(bookmark)))
            }
        }
        return delete(id)
    }
}

internal data class BookmarkKey(val id: String, val url: String?)

private const val coverSchemaVersion = 8
private const val recommendationSchemaVersion = coverSchemaVersion + 1
private const val likesSchemaVersion = recommendationSchemaVersion + 1
private const val favoritesSchemaVersion = likesSchemaVersion + 1

internal class PreserveLikedWorks : AutoMigrationSpec {
    override fun onPostMigrate(db: SupportSQLiteDatabase) {
        val columns = """id, title, url, article, chapter, paragraph, part, offsetMs, positionMs, voiceId,
            speed, updatedAt, segmentLength, isWebsite, folderId, websitePinned, websiteIcon, displayName,
            completed, characterCount, coverUrl, coverAttemptedAt, likedAt"""
        db.query("SELECT id, url FROM bookmarks WHERE isWebsite = 0 AND likedAt IS NOT NULL ORDER BY likedAt DESC, id").use { rows ->
            while (rows.moveToNext()) {
                val id = rows.getString(0)
                val key = Bookmark.workKey(id, rows.getString(1))
                db.execSQL("""INSERT OR IGNORE INTO favorite_works (workKey, $columns)
                    SELECT ?, $columns FROM bookmarks WHERE id = ?""", arrayOf(key, id))
            }
        }
    }
}

internal class SeedSharedProgress : AutoMigrationSpec {
    override fun onPostMigrate(db: SupportSQLiteDatabase) = migrateWorkProgress(db)
}

@Database(entities = [Bookmark::class, BookmarkFolder::class, ReadingResume::class, QueueEntry::class, QueueCursor::class,
    StoredPixivCatalog::class, WorkTags::class, InterestTag::class, Recommendation::class, FavoriteWork::class,
    StoryWork::class, StoryPerson::class, StoryChapter::class, FavoriteKnowledgeEntry::class, SavedTranslation::class, WorkProgress::class],
    version = 20,
    exportSchema = true, autoMigrations = [
        AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3), AutoMigration(from = 3, to = 4),
        AutoMigration(from = 4, to = 5), AutoMigration(from = 5, to = 6),
        AutoMigration(from = 6, to = 7), AutoMigration(from = 7, to = 8),
        AutoMigration(from = coverSchemaVersion, to = recommendationSchemaVersion),
        AutoMigration(from = recommendationSchemaVersion, to = likesSchemaVersion),
        AutoMigration(from = likesSchemaVersion, to = favoritesSchemaVersion, spec = PreserveLikedWorks::class),
        AutoMigration(from = favoritesSchemaVersion, to = 12),
        AutoMigration(from = 12, to = 13),
        AutoMigration(from = 13, to = 14),
        AutoMigration(from = 14, to = 15),
        AutoMigration(from = 15, to = 16),
        AutoMigration(from = 16, to = 17),
        AutoMigration(from = 17, to = 18, spec = SeedSharedProgress::class),
        AutoMigration(from = 19, to = 20),
    ])
internal abstract class BookmarkDatabase : RoomDatabase() {
    abstract fun bookmarks(): BookmarkDao
    abstract fun queue(): ListeningQueueDao
    abstract fun pixivCatalogs(): PixivCatalogDao
    abstract fun recommendations(): RecommendationDao
    abstract fun stories(): StoryDao
    abstract fun translations(): TranslationDao
    abstract fun progress(): WorkProgressDao

    companion object {
        fun open(context: Context): BookmarkDatabase =
            Room.databaseBuilder(context, BookmarkDatabase::class.java, "reading-bookmarks.db").addMigrations(StoryMigration).build()
    }
}
