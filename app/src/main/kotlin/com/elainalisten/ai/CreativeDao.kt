package com.elainalisten.ai

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import java.util.UUID
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "creative_projects")
internal data class CreativeProject(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val title: String = "",
    val body: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
)

@Dao
internal interface CreativeDao {
    @Query("DELETE FROM creative_projects WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM creative_projects ORDER BY updatedAt DESC, id")
    fun projects(): Flow<List<CreativeProject>>

    @Upsert
    suspend fun save(project: CreativeProject)
}
