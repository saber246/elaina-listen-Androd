package com.elainalisten.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "work_progress")
internal data class WorkProgress(
    @PrimaryKey val workKey: String,
    val chapter: Int,
    val paragraph: Int,
    val part: Int,
    val offsetMs: Long,
    val positionMs: Long,
    val voiceId: String,
    val speed: Float,
    val segmentLength: Int,
    val completed: Boolean,
    val heardAt: Long,
) {
    fun applyTo(bookmark: Bookmark): Bookmark = bookmark.copy(
        chapter = chapter, paragraph = paragraph, part = part, offsetMs = offsetMs, positionMs = positionMs,
        voiceId = voiceId, speed = speed, segmentLength = segmentLength, completed = completed,
    )

    companion object {
        fun from(bookmark: Bookmark, heardAt: Long) = WorkProgress(
            Bookmark.workKey(bookmark.id, bookmark.url), bookmark.chapter, bookmark.paragraph, bookmark.part,
            bookmark.offsetMs, bookmark.positionMs, bookmark.voiceId, bookmark.speed, bookmark.segmentLength,
            bookmark.completed, heardAt,
        )
    }
}

@Dao
internal interface WorkProgressDao {
    @Query("SELECT * FROM work_progress")
    fun observe(): Flow<List<WorkProgress>>

    @Query("SELECT * FROM work_progress WHERE workKey = :key")
    suspend fun find(key: String): WorkProgress?

    @Upsert
    suspend fun put(progress: WorkProgress)

    @Transaction
    suspend fun checkpoint(candidate: WorkProgress) {
        val previous = find(candidate.workKey)
        val latest = candidate.takeIf { previous == null || it.heardAt >= previous.heardAt } ?: previous!!
        put(latest.copy(completed = candidate.completed || previous?.completed == true))
    }
}

internal fun migrateWorkProgress(db: SupportSQLiteDatabase) {
    val rows = mutableMapOf<String, WorkProgress>()
    val data = "chapter, paragraph, part, offsetMs, positionMs, voiceId, speed, segmentLength, completed"
    val listened = "(chapter > 0 OR paragraph > 0 OR part > 0 OR offsetMs > 0 OR positionMs > 0 OR completed = 1)"
    val selectors = listOf(
        "SELECT id, COALESCE(sourceUrl, snapshotUrl), $data, 0 FROM listening_queue WHERE voiceId IS NOT NULL AND $listened",
        "SELECT id, url, $data, updatedAt FROM bookmarks WHERE isWebsite = 0 AND $listened",
        "SELECT id, url, $data, updatedAt FROM favorite_works WHERE $listened",
        "SELECT id, url, $data, updatedAt FROM reading_resume WHERE isWebsite = 0 AND $listened",
    )
    for (query in selectors) db.query(query).use { cursor ->
        while (cursor.moveToNext()) {
            val key = Bookmark.workKey(cursor.getString(0), cursor.getString(1))
            val row = WorkProgress(key, cursor.getInt(2), cursor.getInt(3), cursor.getInt(4), cursor.getLong(5),
                cursor.getLong(6), cursor.getString(7), cursor.getFloat(8), cursor.getInt(9),
                cursor.getInt(10) != 0, cursor.getLong(11))
            val previous = rows[key]
            val latest = row.takeIf { previous == null || row.heardAt >= previous.heardAt } ?: previous!!
            rows[key] = latest.copy(completed = row.completed || previous?.completed == true)
        }
    }
    for (row in rows.values) db.execSQL(
        "INSERT INTO work_progress (workKey, $data, heardAt) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
        arrayOf<Any>(row.workKey, row.chapter, row.paragraph, row.part, row.offsetMs, row.positionMs,
            row.voiceId, row.speed, row.segmentLength, if (row.completed) 1 else 0, row.heardAt),
    )
}
