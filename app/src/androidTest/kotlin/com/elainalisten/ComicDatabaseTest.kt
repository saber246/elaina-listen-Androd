package com.elainalisten

import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.elainalisten.comic.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ComicDatabaseTest {
    @Test
    fun reopenAndRetryPreserveLocalState() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "comic-test-${UUID.randomUUID()}.db"
        val work = ComicWork("pixiv:123", "pixiv", "123", "Title", null, "source", null, 0, 1)
        val chapter = ComicChapter(work.id, "main", "Chapter", 0, 1, "source")
        val page = ComicPage(work.id, chapter.chapterId, 0, "image")
        val progress = ComicProgress(work.id, chapter.chapterId, 0, 0.45f, 3)
        try {
            withDatabase(context, name) { db ->
                val dao = db.comics()
                val library = ComicLibraryRepository(dao)
                library.save(work, listOf(chapter), listOf(page))
                dao.setLiked(work.id, true)
                dao.setReadingMode(work.id, ComicReadingMode.Vertical)
                dao.putPages(listOf(page.copy(localPath = "p/0", complete = true)))
                dao.putDownload(ComicDownload("task", work.id, null, "queued", 2, null))
                library.saveProgress(progress)
                library.save(work.copy(title = "Updated"), listOf(chapter), listOf(page))
                assertTrue(runCatching {
                    db.withTransaction {
                        dao.setLiked(work.id, false)
                        dao.insertWork(work)
                    }
                }.isFailure)
                try {
                    db.withTransaction {
                        library.saveProgress(progress.copy(fraction = 0.9f))
                        throw CancellationException("cancel write")
                    }
                } catch (_: CancellationException) {
                    assertEquals(progress, dao.progress(work.id))
                }
            }
            withDatabase(context, name) { db ->
                val dao = db.comics()
                assertEquals(progress, dao.progress(work.id))
                assertEquals("Updated", dao.work(work.id)?.title)
                assertTrue(dao.work(work.id)?.liked == true)
                assertEquals(ComicReadingMode.Vertical, dao.work(work.id)?.readingMode)
                assertEquals("p/0", dao.pages(work.id, chapter.chapterId).single().localPath)
                assertEquals("task", dao.downloads().first().single().id)
            }
        } finally {
            context.deleteDatabase(name)
        }
    }

    private suspend fun withDatabase(
        context: android.content.Context,
        name: String,
        block: suspend (ComicDatabase) -> Unit,
    ) {
        val database = ComicDatabase.open(context, name)
        try {
            block(database)
        } finally {
            database.close()
        }
    }
}
