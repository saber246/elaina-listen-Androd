package com.elainalisten

import com.elainalisten.ai.StoryMigration

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.elainalisten.article.ArticleExtractor
import com.elainalisten.data.Bookmark
import com.elainalisten.data.NovelCandidate
import com.elainalisten.data.RecallType
import com.elainalisten.data.BookmarkDatabase
import com.elainalisten.data.Recommendation
import com.elainalisten.data.RecommendationFeedback
import com.elainalisten.data.RecommendationLibrary
import com.elainalisten.data.InterestTag
import com.elainalisten.data.WorkTags
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendationMigrationTest {
    @Test
    fun feedbackPersistsAndWantAddsOnlyOneQueueEntry() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, BookmarkDatabase::class.java).build()
        try {
            val library = RecommendationLibrary(db)
            library.editInterest(null, "奇幻", .6)
            val row = Recommendation("pixiv:51", "故事", "https://www.pixiv.net/novel/show.php?id=51",
                "pixiv.net", "奇幻", "奇幻", null, false, false, 70, shownAt = 1L, batch = 1)
            library.publish(listOf(row))
            assertTrue(library.respond(row.workKey, RecommendationFeedback.Want))
            assertTrue(!library.respond(row.workKey, RecommendationFeedback.Want))
            assertEquals("WANT", library.history().single().status)
            assertEquals(row.url, db.queue().ordered().single().sourceUrl)
            assertEquals(.6, library.readInterests().single().weight, .001)
            val other = row.copy(workKey = "pixiv:52", url = "https://www.pixiv.net/novel/show.php?id=52")
            library.publish(listOf(other))
            assertTrue(library.respond(other.workKey, RecommendationFeedback.Dismiss))
            assertEquals(.6, library.readInterests().single().weight, .001)
            library.updateInterest("奇幻", blocked = true)
            assertTrue(library.readInterests().single().blocked)
            library.updateInterest("奇幻", blocked = false)
            assertTrue(!library.readInterests().single().blocked)
        } finally { db.close() }
        Unit
    }

    @Test
    fun coverSchemaUpgradesAndPreservesBookmarkCoverAndProgress() = verifyUpgrade(8)

    @Test
    fun recommendationSchemaUpgradesAndPreservesTags() = verifyUpgrade(9)

    @Test
    fun existingLikesMigrateAndKeepTheirProgressWithoutTheBookmark() = verifyUpgrade(10)

    @Test
    fun v11UpgradeKeepsBookmarkProgressAndExistingFeedback() = verifyUpgrade(11)

    @Test
    fun v12UpgradeKeepsVerificationAndBookmarkProgress() = verifyUpgrade(12)

    @Test
    fun v13UpgradeKeepsLegacyManualTagsIncludingLongNames() = verifyUpgrade(13)

    @Test
    fun v14UpgradeKeepsBookmarksQueueAndResume() = verifyUpgrade(14)

    @Test
    fun v15UpgradeReplacesLegacyDrafts() = verifyUpgrade(15)

    @Test
    fun v16UpgradeReplacesLegacyChapters() = verifyUpgrade(16)

    @Test
    fun v17PhoneUpgradeKeepsSavedTranslationsAndSeedsSharedProgress() = verifyUpgrade(17)

    @Test
    fun v18UpgradeKeepsExistingLibraryDataAndReplacesCreationTables() = verifyUpgrade(18)

    @Test
    fun lateMetadataCannotReviveRemovedTagsAndPruningKeepsFeedback() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, BookmarkDatabase::class.java).build()
        try {
            val library = RecommendationLibrary(db)
            val url = "https://www.pixiv.net/novel/show.php?id=71"
            val article = checkNotNull(ArticleExtractor.fromText("文字样本。", "奇幻物语", url))
            db.bookmarks().insert(Bookmark("saved", article.title, url, Bookmark.encodeArticle(article),
                0, 0, 0, 0, 0, "matcha", 1f, 1))
            library.refreshCurrent()
            library.editWork("pixiv:71", emptyList(), listOf("奇幻"))
            library.recordMetadata("pixiv:71", listOf("奇幻", "悬疑"), "7", null, true)
            library.refreshCurrent()
            assertEquals(listOf("悬疑"), db.recommendations().work("pixiv:71")?.tags())
            library.updateInterest("悬疑", deleted = true)
            val late = NovelCandidate("另一篇", "https://www.pixiv.net/novel/show.php?id=72", listOf("悬疑"),
                recalls = setOf(RecallType.TAG_SEARCH))
            assertTrue(library.selectAndPublish(listOf(late), emptySet(), emptySet(), emptySet(), 0, 1).rows.isEmpty())
            val past = Recommendation("past", "以前推荐", "https://example.test/old", "example.test", "科幻", "科幻",
                null, false, false, 50, status = "DISMISSED", shownAt = 1, feedbackAt = 2, batch = 1)
            library.publish(listOf(past))
            db.recommendations().putInterests(listOf(InterestTag("科幻", 0.0, adjustment = -.1)))
            db.bookmarks().removeBookmark("saved")
            library.refreshCurrent()
            library.recordMetadata("pixiv:71", listOf("奇幻"), "7", null, true)
            assertTrue(db.recommendations().work("pixiv:71")?.tags().orEmpty().isEmpty())
            assertTrue(library.readInterests().any { it.tag == "悬疑" && it.deleted })
            assertTrue(library.readInterests().any { it.tag == "科幻" && it.adjustment == -.1 })
            assertEquals(past, library.history().single())
        } finally { db.close() }
        Unit
    }

    private fun verifyUpgrade(version: Int) = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val schema = instrumentation.context.assets.open("com.elainalisten.data.BookmarkDatabase/$version.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        val name = "recommendation-migration-${UUID.randomUUID()}.db"
        val file = context.getDatabasePath(name)
        file.parentFile?.mkdirs()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { db ->
                val entities = schema.getJSONArray("entities")
                for (index in 0 until entities.length()) {
                    val entity = entities.getJSONObject(index)
                    val table = entity.getString("tableName")
                    db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                    val indices = entity.optJSONArray("indices")
                    for (i in 0 until (indices?.length() ?: 0)) {
                        db.execSQL(checkNotNull(indices).getJSONObject(i).getString("createSql").replace("\${TABLE_NAME}", table))
                    }
                }
                val setup = schema.getJSONArray("setupQueries")
                for (index in 0 until setup.length()) db.execSQL(setup.getString(index))
                db.execSQL("""INSERT INTO bookmarks
                    (id,title,article,chapter,paragraph,part,offsetMs,positionMs,voiceId,speed,updatedAt,coverUrl,coverAttemptedAt)
                    VALUES ('one','story','{}',1,2,3,4,513,'matcha',1,10,'https://example.test/cover.jpg',20)""")
                db.execSQL("""INSERT INTO reading_resume
                    (slot,id,title,article,chapter,paragraph,part,offsetMs,positionMs,voiceId,speed,updatedAt)
                    VALUES (0,'resume','current story','{}',2,3,1,50,1046,'matcha',1,11)""")
                if (version >= 14) {
                    db.execSQL("""INSERT INTO listening_queue
                        (id,position,title,chapter,paragraph,part,offsetMs,positionMs,voiceId,speed,segmentLength,completed)
                        VALUES ('queued',0,'queue story',1,2,3,40,950,'matcha',1,80,0)""")
                }
                if (version >= 15) {
                    db.execSQL("INSERT INTO creative_projects (id,title,body,updatedAt) VALUES ('draft','草稿','原稿',1)")
                }
                if (version >= 16) {
                    db.execSQL("""INSERT INTO outline_projects (id,title,premise,characters,plan,confirmed,updatedAt)
                        VALUES ('outline','大纲','城堡','旅人','开场',1,2)""")
                    db.execSQL("""INSERT INTO outline_chapters (projectId,number,plan,body,summary)
                        VALUES ('outline',0,'开场','已完成章节','前情摘要')""")
                }
                if (version >= 17) {
                    db.execSQL("""INSERT INTO saved_translations
                        (workId,chapter,paragraph,original,translation,service,model,savedAt)
                        VALUES ('one',0,0,'朝','早晨','fixture','fixture',12)""")
                }
                if (version == 18) {
                    db.execSQL("""INSERT INTO favorite_works
                        (workKey,id,title,article,chapter,paragraph,part,offsetMs,positionMs,voiceId,speed,updatedAt,likedAt)
                        SELECT id,id,title,article,chapter,paragraph,part,offsetMs,positionMs,voiceId,speed,updatedAt,25
                        FROM bookmarks WHERE id = 'one'""")
                    db.execSQL("INSERT INTO user_interest_tags VALUES ('科幻',0.7,1,0,0,0)")
                    db.execSQL("""INSERT INTO work_progress
                        (workKey,chapter,paragraph,part,offsetMs,positionMs,voiceId,speed,segmentLength,completed,heardAt)
                        VALUES ('one',1,2,3,4,513,'matcha',1,80,0,10),
                               ('resume',2,3,1,50,1046,'matcha',1,80,0,11),
                               ('queued',1,2,3,40,950,'matcha',1,80,0,12)""")
                }
                if (version >= 9) {
                    db.execSQL("INSERT INTO work_tags (workKey,pixiv,auto,manual) VALUES ('one','科幻','','悬疑')")
                }
                if (version == 10) db.execSQL("UPDATE bookmarks SET likedAt = 25 WHERE id = 'one'")
                if (version >= 11) {
                    db.execSQL("""INSERT INTO recommendations
                        (workKey,title,url,source,tags,matches,sameAuthor,sameSeries,score,status,shownAt,feedbackAt,batch)
                        VALUES ('past','旧推荐','https://example.test/old','example.test','悬疑','悬疑',0,0,50,'DISMISSED',50,51,1)""")
                }
                if (version >= 12) db.execSQL("UPDATE recommendations SET verification = 'ReadableWeb', recalls = 'TAG_SEARCH'")
                if (version == 13) db.execSQL("UPDATE work_tags SET manual = '旧版留下的一条很长的自定义小说标签' WHERE workKey = 'one'")
                db.version = schema.getInt("version")
            }
            val db = Room.databaseBuilder(context, BookmarkDatabase::class.java, name).addMigrations(StoryMigration).build()
            try {
                val saved = checkNotNull(db.bookmarks().find("one"))
                assertEquals("https://example.test/cover.jpg", saved.coverUrl)
                assertEquals(513L, saved.positionMs)
                val resume = checkNotNull(db.bookmarks().observeResume().first()).bookmark
                assertEquals("resume", resume.id)
                assertEquals(2, resume.chapter)
                assertEquals(1046L, resume.positionMs)
                assertEquals(513L, db.progress().find("one")?.positionMs)
                assertEquals(1046L, db.progress().find("resume")?.positionMs)
                if (version >= 14) {
                    val queued = checkNotNull(db.queue().find("queued"))
                    assertEquals(950L, queued.positionMs)
                    assertEquals("matcha", queued.voiceId)
                    assertEquals(950L, db.progress().find("queued")?.positionMs)
                }
                assertTrue(db.stories().stories().first().isEmpty())
                if (version >= 17) {
                    assertEquals("早晨", db.translations().forWork("one").first().single().translation)
                }
                if (version == 10) {
                    val bookmarks = db.bookmarks()
                    assertEquals(saved, bookmarks.findFavorite("one")?.bookmark)
                    assertEquals(1, bookmarks.removeBookmark("one"))
                    assertEquals(null, bookmarks.find("one"))
                    assertEquals(saved, bookmarks.findFavorite("one")?.bookmark)
                    bookmarks.checkpointFavorite("one", 1, 2, 3, 4, 180_000, "matcha", 1f, 80, 90,
                        true, saved.article, null, false)
                    val updated = checkNotNull(bookmarks.findFavorite("one")?.bookmark)
                    assertEquals(180_000L, updated.positionMs)
                    assertTrue(updated.completed)
                } else {
                    assertEquals(null, saved.likedAt)
                    if (version == 18) {
                        assertEquals(25L, db.bookmarks().findFavorite("one")?.bookmark?.likedAt)
                        assertEquals(.7, db.recommendations().interests().single { it.tag == "科幻" }.weight, .001)
                    } else {
                        assertTrue(db.bookmarks().favorites().isEmpty())
                    }
                }
                val dao = db.recommendations()
                if (version >= 11) {
                    val previous = dao.history().single()
                    assertEquals("DISMISSED", previous.status)
                    assertEquals(51L, previous.feedbackAt)
                    assertEquals(if (version >= 12) "ReadableWeb" else "Legacy", previous.verification)
                    assertEquals(if (version >= 12) "TAG_SEARCH" else "", previous.recalls)
                    assertEquals(0, previous.feedbackRule)
                } else {
                    assertTrue(dao.history().isEmpty())
                }
                if (version >= 9) {
                    val tags = checkNotNull(dao.work("one"))
                    assertEquals(listOf(if (version == 13) "旧版留下的一条很长的自定义小说标签" else "悬疑"), tags.tags())
                    assertEquals("科幻", tags.pixiv)
                    assertTrue(!tags.pixivTagsChecked)
                }
                dao.putWorks(listOf(WorkTags("one", "", "奇幻")))
                dao.putInterests(listOf(InterestTag("奇幻", .8)))
                assertEquals(listOf("奇幻"), dao.works().single().tags())
                assertEquals(.8, dao.interests().single { it.tag == "奇幻" }.weight, .001)
            } finally { db.close() }
        } finally { context.deleteDatabase(name) }
        Unit
    }
}
