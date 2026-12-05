package com.elainalisten

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.elainalisten.ai.*
import com.elainalisten.data.BookmarkDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OutlineWorkflowTest {
    @Test fun confirmationAndRetryPreserveCompletedChaptersAndSendBoundedContext() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, BookmarkDatabase::class.java).build()
        try {
            val dao = db.outlines()
            val project = OutlineProject(title = "虚构故事", characters = "主角林", plan = "出发\n找到图书")
            dao.saveDraft(project)
            assertTrue(dao.chapters(project.id).first().isEmpty())
            dao.confirm(project)
            var chapters = dao.chapters(project.id).first()
            assertEquals(listOf("出发", "找到图书"), chapters.map(OutlineChapter::plan))
            assertEquals(1, dao.complete(project.id, 0, "旧原文".repeat(2000) + "尾段", "林出发了"))
            assertEquals(0, dao.complete(project.id, 0, "替换", "替换"))
            dao.fail(project.id, 1, "暂时失败")
            chapters = dao.chapters(project.id).first()
            assertEquals("暂时失败", chapters[1].failure)
            val prompt = chapterPrompt(project, chapters[1], chapters[0])
            assertTrue(prompt.input.contains("林出发了"))
            assertTrue(prompt.input.contains("尾段"))
            assertFalse(prompt.input.contains("旧原文".repeat(1000)))
            assertEquals(1, dao.complete(project.id, 1, "找到了书。", "林找到了书"))
            assertEquals(listOf("林出发了", "林找到了书"), dao.chapters(project.id).first().map(OutlineChapter::summary))
        } finally { db.close() }
    }
}
