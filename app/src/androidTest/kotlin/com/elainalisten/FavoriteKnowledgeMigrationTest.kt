package com.elainalisten

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.elainalisten.ai.StoryMigration
import com.elainalisten.data.BookmarkDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.UUID

class FavoriteKnowledgeMigrationTest {
    @Test
    fun updatingFrom19KeepsTheExistingStyleProfile() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val name = "knowledge-migration-${UUID.randomUUID()}.db"
        val file = context.getDatabasePath(name)
        val schema = instrumentation.context.assets.open("com.elainalisten.data.BookmarkDatabase/19.json")
            .bufferedReader().use { JSONObject(it.readText()).getJSONObject("database") }
        file.parentFile?.mkdirs()
        try {
            SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
                val entities = schema.getJSONArray("entities")
                for (i in 0 until entities.length()) {
                    val entity = entities.getJSONObject(i)
                    val table = entity.getString("tableName")
                    old.execSQL(entity.getString("createSql").replace("${'$'}{TABLE_NAME}", table))
                    val indices = entity.optJSONArray("indices") ?: continue
                    for (j in 0 until indices.length()) {
                        old.execSQL(indices.getJSONObject(j).getString("createSql").replace("${'$'}{TABLE_NAME}", table))
                    }
                }
                val setup = schema.getJSONArray("setupQueries")
                for (i in 0 until setup.length()) old.execSQL(setup.getString(i))
                old.execSQL("""INSERT INTO favorite_style_profiles (workKey,style,pacing,sourceHash,updatedAt)
                    VALUES ('work','旧文风','旧节奏','hash',42)""")
                old.version = 19
            }
            val db = Room.databaseBuilder(context, BookmarkDatabase::class.java, name).addMigrations(StoryMigration).build()
            try {
                val entry = db.stories().profiles().first().single()
                assertEquals("旧文风", entry.style)
                assertEquals("旧节奏", entry.pacing)
                assertEquals("hash", entry.sourceHash)
                assertEquals(42L, entry.updatedAt)
                assertEquals("", entry.summary)
                assertEquals("[]", entry.tags)
            } finally {
                db.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
