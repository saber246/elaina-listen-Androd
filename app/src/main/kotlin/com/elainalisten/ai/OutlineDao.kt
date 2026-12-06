package com.elainalisten.ai

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import java.util.UUID
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "outline_projects")
internal data class OutlineProject(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val premise: String = "",
    val characters: String = "",
    val plan: String = "",
    val confirmed: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
) {
    fun chapterPlans() = plan.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
}

@Entity(
    tableName = "outline_chapters",
    primaryKeys = ["projectId", "number"],
    foreignKeys = [ForeignKey(
        entity = OutlineProject::class, parentColumns = ["id"], childColumns = ["projectId"],
        onDelete = ForeignKey.CASCADE,
    )],
)
internal data class OutlineChapter(
    val projectId: String,
    val number: Int,
    val plan: String,
    val body: String? = null,
    val summary: String? = null,
    val failure: String? = null,
)

@Dao
internal interface OutlineDao {
    @Query("DELETE FROM outline_projects WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM outline_projects ORDER BY updatedAt DESC, id")
    fun projects(): Flow<List<OutlineProject>>

    @Query("SELECT * FROM outline_projects WHERE id = :id")
    suspend fun find(id: String): OutlineProject?

    @Query("SELECT * FROM outline_chapters WHERE projectId = :id ORDER BY number")
    fun chapters(id: String): Flow<List<OutlineChapter>>

    @Query("SELECT * FROM outline_chapters WHERE projectId = :id ORDER BY number")
    suspend fun readChapters(id: String): List<OutlineChapter>

    @Upsert
    suspend fun store(project: OutlineProject)

    @Insert
    suspend fun insertChapters(chapters: List<OutlineChapter>)

    @Transaction
    suspend fun saveDraft(project: OutlineProject) {
        check(find(project.id)?.confirmed != true)
        store(project.copy(confirmed = false, updatedAt = System.currentTimeMillis()))
    }

    @Transaction
    suspend fun confirm(project: OutlineProject) {
        if (find(project.id)?.confirmed == true) return
        val plans = project.chapterPlans()
        require(project.title.isNotBlank() && project.characters.isNotBlank() && plans.size in 1..12)
        store(project.copy(confirmed = true, updatedAt = System.currentTimeMillis()))
        insertChapters(plans.mapIndexed { number, plan -> OutlineChapter(project.id, number, plan) })
    }

    @Query("UPDATE outline_chapters SET failure = :reason WHERE projectId = :id AND number = :number AND body IS NULL")
    suspend fun fail(id: String, number: Int, reason: String)

    @Query("""UPDATE outline_chapters SET body = :body, summary = :summary, failure = NULL
        WHERE projectId = :id AND number = :number AND body IS NULL""")
    suspend fun complete(id: String, number: Int, body: String, summary: String): Int

    @Query("UPDATE outline_projects SET updatedAt = :now WHERE id = :id")
    suspend fun touch(id: String, now: Long)
}
