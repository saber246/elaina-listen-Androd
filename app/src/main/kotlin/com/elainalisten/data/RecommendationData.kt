package com.elainalisten.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "work_tags")
internal data class WorkTags(
    @PrimaryKey val workKey: String,
    val pixiv: String,
    val auto: String,
    val manual: String? = null,
    val authorId: String? = null,
    val authorName: String? = null,
    val fingerprint: String? = null,
) {
    fun tags(): List<String> = manual?.unpackTags() ?: (pixiv.unpackTags() + auto.unpackTags()).distinct().take(8)
}

@Entity(tableName = "user_interest_tags")
internal data class InterestTag(
    @PrimaryKey val tag: String,
    val weight: Double,
    val manual: Boolean = false,
    val blocked: Boolean = false,
    val deleted: Boolean = false,
    val adjustment: Double = 0.0,
)

@Entity(tableName = "recommendations")
internal data class Recommendation(
    @PrimaryKey val workKey: String,
    val title: String,
    val url: String,
    val source: String,
    val tags: String,
    val matches: String,
    val authorName: String?,
    val sameAuthor: Boolean,
    val sameSeries: Boolean,
    val score: Int,
    val status: String = "SHOWN",
    val shownAt: Long,
    val feedbackAt: Long? = null,
    val batch: Int,
)

internal fun String.unpackTags(): List<String> = lineSequence().filter(String::isNotBlank).toList()
internal fun Iterable<String>.packTags(): String = joinToString("\n")

@Dao
internal interface RecommendationDao {
    @Query("SELECT * FROM work_tags")
    suspend fun works(): List<WorkTags>

    @Upsert
    suspend fun putWorks(works: List<WorkTags>)

    @Query("SELECT * FROM user_interest_tags ORDER BY weight DESC, tag")
    fun observeInterests(): Flow<List<InterestTag>>

    @Query("SELECT * FROM user_interest_tags")
    suspend fun interests(): List<InterestTag>

    @Upsert
    suspend fun putInterests(rows: List<InterestTag>)

    @Query("DELETE FROM user_interest_tags WHERE manual = 0 AND blocked = 0 AND deleted = 0 AND adjustment = 0")
    suspend fun clearCalculatedInterests()

    @Query("SELECT * FROM recommendations")
    suspend fun history(): List<Recommendation>

    @Query("SELECT * FROM recommendations WHERE workKey = :key")
    suspend fun find(key: String): Recommendation?

    @Upsert
    suspend fun putRecommendations(rows: List<Recommendation>)
}
