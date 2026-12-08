package com.elainalisten.ai

import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.elainalisten.data.FavoriteWork
import com.elainalisten.data.InterestTag
import kotlinx.coroutines.flow.Flow

@Dao
internal abstract class StoryDao {
    @Transaction
    @Query("SELECT * FROM story_works ORDER BY updatedAt DESC")
    abstract fun stories(): Flow<List<Story>>

    @Transaction
    @Query("SELECT * FROM story_works WHERE id = :id")
    abstract suspend fun find(id: String): Story?

    @Query("SELECT * FROM user_interest_tags WHERE blocked = 0 AND deleted = 0 ORDER BY weight DESC, tag")
    abstract fun tags(): Flow<List<InterestTag>>

    @Query("SELECT * FROM user_interest_tags")
    abstract suspend fun interestTags(): List<InterestTag>

    @Query("SELECT * FROM user_interest_tags WHERE blocked = 1 OR deleted = 1")
    abstract fun suppressedInterestTags(): Flow<List<InterestTag>>

    @Query("SELECT * FROM favorite_works ORDER BY likedAt DESC, workKey")
    abstract fun references(): Flow<List<FavoriteWork>>

    @Query("SELECT * FROM favorite_style_profiles")
    abstract fun profiles(): Flow<List<FavoriteKnowledgeEntry>>

    @Query("SELECT * FROM favorite_style_profiles WHERE workKey = :workKey")
    abstract suspend fun profile(workKey: String): FavoriteKnowledgeEntry?

    @Transaction
    open suspend fun recordProfileFailure(workKey: String, error: String) {
        val previous = profile(workKey) ?: FavoriteKnowledgeEntry(workKey, "", "", "")
        saveProfile(previous.copy(lastError = error))
    }

    @Upsert abstract suspend fun saveProfile(profile: FavoriteKnowledgeEntry)
    @Insert abstract suspend fun insert(work: StoryWork)
    @Update abstract suspend fun update(work: StoryWork)
    @Upsert abstract suspend fun savePeople(people: List<StoryPerson>)
    @Upsert abstract suspend fun saveChapters(chapters: List<StoryChapter>)
    @Delete abstract suspend fun deletePeople(people: List<StoryPerson>)
    @Delete abstract suspend fun deleteChapters(chapters: List<StoryChapter>)
    @Query("DELETE FROM story_works WHERE id = :id")
    abstract suspend fun delete(id: String)

    @Query("UPDATE story_works SET stage = 'Paused' WHERE stage = 'Running'")
    abstract suspend fun recover()

    @Transaction
    open suspend fun create(story: Story) {
        insert(story.work)
        savePeople(story.people)
    }

    suspend fun saveBody(workId: String, chapterId: String, body: StoryBody, manual: Boolean) {
        val count = storyWords(body.body)
        edit(workId) { latest ->
            val saved = latest.chapters.firstOrNull { it.id == chapterId } ?: throw AiFailure("章节已删除。")
            if (!manual && count > storyLimit(saved.target)) throw AiFailure("候选超过当前最大允许字数。")
            val replacement = saved.copy(body = body.body, summary = body.summary, words = count,
                manual = manual, error = "")
            val updated = latest.copy(chapters = latest.chapters.map { if (it.id == chapterId) replacement else it })
            if (updated.pending == null && latest.work.stage != StoryStage.Running.name &&
                latest.work.stage != StoryStage.Outline.name) updated.copy(work = updated.work.copy(stage = StoryStage.Done.name))
            else updated
        }
    }

    @Transaction
    open suspend fun edit(id: String, change: (Story) -> Story) {
        val old = find(id) ?: throw AiFailure("作品已经删除。")
        val new = change(old)
        update(new.work.copy(updatedAt = System.currentTimeMillis()))
        val peopleIds = new.people.map { it.id }.toSet()
        val chapterIds = new.chapters.map { it.id }.toSet()
        deletePeople(old.people.filter { it.id !in peopleIds })
        deleteChapters(old.chapters.filter { it.id !in chapterIds })
        savePeople(new.people.filter { it !in old.people })
        saveChapters(new.chapters.filter { it !in old.chapters })
    }
}

internal val StoryMigration = object : Migration(18, 19) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("DROP TABLE outline_chapters")
        db.execSQL("DROP TABLE outline_projects")
        db.execSQL("DROP TABLE creative_projects")
        db.execSQL("""CREATE TABLE story_works (
            id TEXT NOT NULL PRIMARY KEY, title TEXT NOT NULL, introduction TEXT NOT NULL,
            direction TEXT NOT NULL, basis TEXT NOT NULL, chapterCount INTEGER NOT NULL,
            target INTEGER NOT NULL, outline TEXT NOT NULL, stage TEXT NOT NULL, updatedAt INTEGER NOT NULL)""")
        db.execSQL("""CREATE TABLE story_people (
            id TEXT NOT NULL PRIMARY KEY, workId TEXT NOT NULL, position INTEGER NOT NULL, name TEXT NOT NULL,
            identity TEXT NOT NULL, personality TEXT NOT NULL, goal TEXT NOT NULL, relations TEXT NOT NULL,
            FOREIGN KEY(workId) REFERENCES story_works(id) ON DELETE CASCADE)""")
        db.execSQL("CREATE INDEX index_story_people_workId ON story_people(workId)")
        db.execSQL("""CREATE TABLE story_chapters (
            id TEXT NOT NULL PRIMARY KEY, workId TEXT NOT NULL, position INTEGER NOT NULL, title TEXT NOT NULL,
            outline TEXT NOT NULL, target INTEGER NOT NULL, body TEXT NOT NULL, summary TEXT NOT NULL,
            words INTEGER NOT NULL, manual INTEGER NOT NULL, error TEXT NOT NULL,
            FOREIGN KEY(workId) REFERENCES story_works(id) ON DELETE CASCADE)""")
        db.execSQL("CREATE INDEX index_story_chapters_workId ON story_chapters(workId)")
        db.execSQL("""CREATE TABLE favorite_style_profiles (
            workKey TEXT NOT NULL PRIMARY KEY, style TEXT NOT NULL, pacing TEXT NOT NULL,
            sourceHash TEXT NOT NULL, updatedAt INTEGER NOT NULL)""")
    }
}
