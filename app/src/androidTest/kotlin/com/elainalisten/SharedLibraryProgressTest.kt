package com.elainalisten

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.elainalisten.data.Bookmark
import com.elainalisten.data.BookmarkDatabase
import com.elainalisten.data.FavoriteWork
import com.elainalisten.data.QueueEntry
import com.elainalisten.data.WorkProgress
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SharedLibraryProgressTest {
    @Test fun reorderingAndRemovingBookmarksKeepSharedProgressAndIndependentLikes() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "shared-library-${UUID.randomUUID()}.db"
        fun open() = Room.databaseBuilder(context, BookmarkDatabase::class.java, name).build()
        val firstUrl = "https://www.pixiv.net/novel/show.php?id=11"
        val secondUrl = "https://www.pixiv.net/novel/show.php?id=12"
        val first = QueueEntry.fromLink("First", firstUrl)
        val second = QueueEntry.fromLink("Second", secondUrl)
        val saved = Bookmark(first.id, first.title, firstUrl, "{}", 2, 1, 1, 90, 721, "matcha", 1f, 10)
        val progress = WorkProgress.from(saved, 30)
        try {
            val db = open()
            try {
                db.queue().append(listOf(first, second))
                db.bookmarks().insert(saved)
                db.bookmarks().saveFavorite(FavoriteWork(progress.workKey, saved.copy(likedAt = 20)))
                db.progress().checkpoint(progress)
                db.progress().checkpoint(progress.copy(chapter = 9, heardAt = 15))
                db.queue().moveTo(second.id, first.id)
                db.bookmarks().removeBookmark(first.id)
            } finally { db.close() }
            val reopened = open()
            try {
                assertNull(reopened.bookmarks().find(first.id))
                assertNotNull(reopened.bookmarks().findFavorite(progress.workKey))
                assertEquals(listOf(second.id, first.id), reopened.queue().ordered().map { it.id })
                assertEquals(progress, reopened.progress().find(progress.workKey))
            } finally { reopened.close() }
        } finally { context.deleteDatabase(name) }
        Unit
    }
}
