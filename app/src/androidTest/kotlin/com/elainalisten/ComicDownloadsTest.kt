package com.elainalisten

import androidx.test.platform.app.InstrumentationRegistry
import com.elainalisten.comic.data.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.util.UUID

class ComicDownloadsTest {
    @Test
    fun omittedPagesAreDeduplicatedAndMissingDownloadsNeedRepair() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "comic-download-test-${UUID.randomUUID()}.db"
        val db = ComicDatabase.open(context, name)
        try {
            val dao = db.comics()
            val work = ComicWork("pixiv:test", "pixiv", "test", "Fixture", null, "fixture", null, 0, 1)
            val first = ComicChapter(work.id, "a", "A", 0, 2, "a")
            val second = ComicChapter(work.id, "b", "B", 1, 1, "b")
            val pages = listOf(
                ComicPage(work.id, "a", 0, "missing", localPath = "gone", complete = true),
                ComicPage(work.id, "a", 1, "unknown"),
                ComicPage(work.id, "b", 0, "known", estimatedBytes = 2048),
            )
            ComicLibraryRepository(dao).save(work, listOf(first, second), pages)
            val images = ComicImages(context)
            val queue = ComicDownloads(context, dao, images)
            val all = ComicDownloadRange(work.id)
            val chapter = ComicDownloadRange(work.id, "a")
            dao.putDownload(ComicDownload(chapter.id, work.id, chapter.chapterId, "complete", 1, null))
            assertEquals(ComicDownloadEstimate(2, 2048, 1), queue.estimate(listOf(all, chapter)))
            queue.reconcile()
            assertFalse(dao.pages(work.id, "a").first().complete)
            assertEquals("incomplete", dao.downloads().first().single().status)
            assertEquals(ComicDownloadEstimate(3, 2048, 2), queue.estimate(listOf(all, chapter)))
            queue.close()
        } finally {
            db.close()
            context.deleteDatabase(name)
        }
    }
}
