package com.elainalisten

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.elainalisten.data.BookmarkDatabase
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
    fun coverSchemaUpgradesAndPreservesBookmarkCoverAndProgress() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val schema = instrumentation.context.assets.open("com.elainalisten.data.BookmarkDatabase/8.json")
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
                db.version = schema.getInt("version")
            }
            val db = Room.databaseBuilder(context, BookmarkDatabase::class.java, name).build()
            try {
                val saved = checkNotNull(db.bookmarks().find("one"))
                assertEquals("https://example.test/cover.jpg", saved.coverUrl)
                assertEquals(513L, saved.positionMs)
                val dao = db.recommendations()
                assertTrue(dao.history().isEmpty())
                dao.putWorks(listOf(WorkTags("one", "", "奇幻")))
                dao.putInterests(listOf(InterestTag("奇幻", .8)))
                assertEquals(listOf("奇幻"), dao.works().single().tags())
                assertEquals(.8, dao.interests().single().weight, .001)
            } finally { db.close() }
        } finally { context.deleteDatabase(name) }
        Unit
    }
}
