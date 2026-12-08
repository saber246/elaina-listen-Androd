package com.elainalisten.comic.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

internal enum class ComicReadingMode(val label: String) {
    RightToLeft("从右到左"), LeftToRight("从左到右"), Vertical("上下连续滚动")
}

@Entity(tableName = "comic_works", indices = [Index(value = ["source", "sourceId"], unique = true)])
internal data class ComicWork(
    @PrimaryKey val id: String,
    val source: String,
    val sourceId: String,
    val title: String,
    val author: String?,
    val reference: String,
    val cover: String?,
    val rating: Int,
    val shelvedAt: Long,
    val liked: Boolean = false,
    val sourceFavorite: Boolean = false,
    val readingMode: ComicReadingMode? = null,
)

@Entity(
    tableName = "comic_chapters",
    primaryKeys = ["workId", "chapterId"],
    foreignKeys = [ForeignKey(ComicWork::class, ["id"], ["workId"], onDelete = ForeignKey.CASCADE)],
)
internal data class ComicChapter(
    val workId: String,
    val chapterId: String,
    val title: String,
    val order: Int,
    val pageCount: Int,
    val reference: String,
)

@Entity(
    tableName = "comic_pages",
    primaryKeys = ["workId", "chapterId", "page"],
    foreignKeys = [ForeignKey(ComicChapter::class, ["workId", "chapterId"],
        ["workId", "chapterId"], onDelete = ForeignKey.CASCADE)],
)
internal data class ComicPage(
    val workId: String,
    val chapterId: String,
    val page: Int,
    val reference: String,
    val width: Int? = null,
    val height: Int? = null,
    val estimatedBytes: Long? = null,
    val localPath: String? = null,
    val complete: Boolean = false,
)

@Entity(
    tableName = "comic_progress",
    foreignKeys = [ForeignKey(ComicPage::class, ["workId", "chapterId", "page"],
        ["workId", "chapterId", "page"], onDelete = ForeignKey.CASCADE)],
    indices = [Index(value = ["workId", "chapterId", "page"])],
)
internal data class ComicProgress(
    @PrimaryKey val workId: String,
    val chapterId: String,
    val page: Int,
    val fraction: Float,
    val readAt: Long,
)

@Entity(
    tableName = "comic_downloads",
    foreignKeys = [ForeignKey(ComicWork::class, ["id"], ["workId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("workId")],
)
internal data class ComicDownload(
    @PrimaryKey val id: String,
    val workId: String,
    val chapterId: String?,
    val status: String,
    val queuedAt: Long,
    val estimatedBytes: Long?,
    val error: String? = null,
)

@Dao
internal interface ComicDao {
    @Query("SELECT * FROM comic_works ORDER BY shelvedAt DESC, id")
    fun works(): Flow<List<ComicWork>>

    @Query("SELECT * FROM comic_progress ORDER BY readAt DESC, workId")
    fun recent(): Flow<List<ComicProgress>>

    @Query("DELETE FROM comic_works WHERE id = :id")
    suspend fun removeWork(id: String)

    @Query("SELECT * FROM comic_works WHERE id = :id")
    suspend fun work(id: String): ComicWork?

    @Query("SELECT * FROM comic_chapters WHERE workId = :id ORDER BY `order`, chapterId")
    suspend fun chapters(id: String): List<ComicChapter>

    @Query("SELECT * FROM comic_pages WHERE workId = :id AND chapterId = :chapter ORDER BY page")
    suspend fun pages(id: String, chapter: String): List<ComicPage>

    @Query("SELECT * FROM comic_progress WHERE workId = :id")
    suspend fun progress(id: String): ComicProgress?

    @Query("SELECT * FROM comic_downloads ORDER BY queuedAt, id")
    fun downloads(): Flow<List<ComicDownload>>

    @Query("DELETE FROM comic_downloads WHERE id = :id")
    suspend fun deleteDownload(id: String)

    @Query("UPDATE comic_works SET sourceFavorite = 0 WHERE id IN (:ids)")
    suspend fun clearSourceFavorites(ids: List<String>)

    @Query("""UPDATE comic_pages SET localPath = :path, complete = :complete
        WHERE workId = :id AND chapterId = :chapter AND page = :page AND reference = :reference""")
    suspend fun markPage(id: String, chapter: String, page: Int, reference: String, path: String?, complete: Boolean): Int

    @Transaction
    suspend fun mergeFavoritePage(works: List<ComicWork>) {
        works.forEach { merge(it, emptyList(), emptyList()) }
    }

    @Upsert suspend fun putWork(work: ComicWork)
    @Upsert suspend fun putChapters(chapters: List<ComicChapter>)
    @Upsert suspend fun putPages(pages: List<ComicPage>)
    @Upsert suspend fun putProgress(progress: ComicProgress)
    @Upsert suspend fun putDownload(download: ComicDownload)

    @Insert suspend fun insertWork(work: ComicWork)

    @Query("UPDATE comic_works SET liked = :liked WHERE id = :id")
    suspend fun setLiked(id: String, liked: Boolean)

    @Query("UPDATE comic_works SET readingMode = :mode WHERE id = :id")
    suspend fun setReadingMode(id: String, mode: ComicReadingMode?)

    @Transaction
    suspend fun merge(work: ComicWork, chapters: List<ComicChapter>, pages: List<ComicPage>) {
        val previous = work(work.id)
        putWork(if (previous == null) work else work.copy(
            shelvedAt = previous.shelvedAt,
            liked = previous.liked,
            readingMode = previous.readingMode,
            sourceFavorite = work.sourceFavorite || previous.sourceFavorite,
        ))
        putChapters(chapters)
        chapters.forEach { chapter ->
            val previousPages = pages(work.id, chapter.chapterId).associateBy(ComicPage::page)
            putPages(pages.filter { it.chapterId == chapter.chapterId }.map { page ->
                previousPages[page.page]?.takeIf { it.reference == page.reference }?.let {
                    page.copy(localPath = it.localPath, complete = it.complete)
                } ?: page
            })
        }
    }
}

@Database(
    entities = [ComicWork::class, ComicChapter::class, ComicPage::class, ComicProgress::class, ComicDownload::class],
    version = 1,
    exportSchema = true,
)
internal abstract class ComicDatabase : RoomDatabase() {
    abstract fun comics(): ComicDao

    companion object {
        fun open(context: Context, name: String = "comic-library.db"): ComicDatabase =
            Room.databaseBuilder(context.applicationContext, ComicDatabase::class.java, name).build()
    }
}
