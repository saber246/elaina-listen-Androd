package com.elainalisten.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import com.elainalisten.article.PixivNovel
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
    @ColumnInfo(defaultValue = "0") val pixivTagsChecked: Boolean = false,
    val pixivMetadataAttemptedAt: Long? = null,
    val profileAddedAt: Long? = null,
    val autoTitle: String? = null,
    val manualRemoved: String? = null,
) {
    private fun discoveredTags() = (pixiv.unpackTags() + auto.unpackTags()).distinct().take(8)

    fun tags(): List<String> {
        val added = manual.orEmpty().unpackTags()
        if (manualRemoved == null && manual != null) return added
        val removed = manualRemoved.orEmpty().unpackTags().map(InterestProfile::normalize).toSet()
        return (added + discoveredTags().filter { InterestProfile.normalize(it) !in removed }).distinct()
    }

    fun withTagOverrides(): WorkTags {
        if (manualRemoved != null || manual == null) return this
        val picked = manual.unpackTags().toSet()
        return copy(manualRemoved = discoveredTags().filterNot(picked::contains).packTags())
    }

    fun editTags(added: List<String>, removed: List<String>): WorkTags {
        val current = withTagOverrides()
        val additions = added.mapNotNull(InterestProfile::manualInput).toSet()
        val disabled = current.manualRemoved.orEmpty().unpackTags().toSet()
        return current.copy(
            manual = ((current.manual.orEmpty().unpackTags().toSet() - removed.toSet()) + additions).packTags(),
            manualRemoved = (disabled + (removed.toSet() - additions)).packTags(),
        )
    }

    fun seed(queued: Boolean, liked: Boolean): InterestProfile.Seed {
        val added = manual.orEmpty().unpackTags().toSet()
        val official = pixiv.unpackTags().toSet()
        val title = autoTitle.orEmpty().unpackTags().toSet()
        val tags = tags()
        return InterestProfile.Seed(tags, queued, checkNotNull(profileAddedAt), liked, tags.associateWith { tag ->
            when {
                tag in added -> TagEvidence.Manual
                tag in official -> TagEvidence.Official
                tag in title -> TagEvidence.Title
                else -> TagEvidence.Body
            }
        })
    }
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
    @ColumnInfo(defaultValue = "'Legacy'") val verification: String = "Legacy",
    @ColumnInfo(defaultValue = "''") val recalls: String = "",
    val authorId: String? = null,
    val mirrorKey: String? = null,
    @ColumnInfo(defaultValue = "''") val tagProvenance: String = "",
    @ColumnInfo(defaultValue = "0") val feedbackRule: Int = 0,
    val feedbackTag: String? = null,
    @ColumnInfo(defaultValue = "0") val feedbackAuthorPenalty: Boolean = false,
)

internal fun String.unpackTags(): List<String> = lineSequence().filter(String::isNotBlank).toList()
internal fun Iterable<String>.packTags(): String = joinToString("\n")

internal fun Collection<WorkTags>.pendingPixivMetadata(): List<String> =
    sortedWith(compareBy<WorkTags> { it.pixivMetadataAttemptedAt }.thenBy { it.workKey }).mapNotNull { work ->
        if (!work.workKey.startsWith("pixiv:") || work.pixivTagsChecked ||
            (work.pixiv.isNotBlank() && PixivNovel.validId(work.authorId) != null)) return@mapNotNull null
        PixivNovel.validId(work.workKey.removePrefix("pixiv:"))
    }

@Dao
internal interface RecommendationDao {
    @Query("SELECT * FROM work_tags")
    fun observeWorks(): Flow<List<WorkTags>>

    @Query("SELECT * FROM work_tags")
    suspend fun works(): List<WorkTags>

    @Query("SELECT * FROM work_tags WHERE workKey = :key")
    suspend fun work(key: String): WorkTags?

    @Upsert
    suspend fun putWorks(works: List<WorkTags>)

    @Query("UPDATE work_tags SET pixivMetadataAttemptedAt = :now WHERE workKey = :key")
    suspend fun markMetadataAttempt(key: String, now: Long)

    @Query("DELETE FROM work_tags WHERE workKey = :key")
    suspend fun removeWork(key: String)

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
