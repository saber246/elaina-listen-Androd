package com.elainalisten

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.elainalisten.data.BookmarkDatabase
import com.elainalisten.data.Recommendation
import com.elainalisten.data.RecommendationFeedback
import com.elainalisten.data.RecommendationLibrary
import com.elainalisten.data.InterestTag
import com.elainalisten.data.WorkTags
import java.util.UUID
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
            assertEquals(.65, library.readInterests().single().weight, .001)
            val other = row.copy(workKey = "pixiv:52", url = "https://www.pixiv.net/novel/show.php?id=52")
            library.publish(listOf(other))
            assertTrue(library.respond(other.workKey, RecommendationFeedback.Dismiss))
            assertEquals(.55, library.readInterests().single().weight, .001)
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
                if (version == 9) {
                    db.execSQL("INSERT INTO work_tags (workKey,pixiv,auto,manual) VALUES ('one','科幻','','悬疑')")
                }
                db.version = schema.getInt("version")
            }
            val db = Room.databaseBuilder(context, BookmarkDatabase::class.java, name).build()
            try {
                val saved = checkNotNull(db.bookmarks().find("one"))
                assertEquals("https://example.test/cover.jpg", saved.coverUrl)
                assertEquals(513L, saved.positionMs)
                assertEquals(null, saved.likedAt)
                db.bookmarks().setLiked("one", 25)
                assertEquals(saved.copy(likedAt = 25), db.bookmarks().find("one"))
                val dao = db.recommendations()
                assertTrue(dao.history().isEmpty())
                if (version == 9) {
                    val tags = checkNotNull(dao.work("one"))
                    assertEquals(listOf("悬疑"), tags.tags())
                    assertEquals("科幻", tags.pixiv)
                    assertTrue(!tags.pixivTagsChecked)
                }
                dao.putWorks(listOf(WorkTags("one", "", "奇幻")))
                dao.putInterests(listOf(InterestTag("奇幻", .8)))
                assertEquals(listOf("奇幻"), dao.works().single().tags())
                assertEquals(.8, dao.interests().single().weight, .001)
            } finally { db.close() }
        } finally { context.deleteDatabase(name) }
        Unit
    }
}
