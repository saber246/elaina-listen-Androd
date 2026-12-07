package com.elainalisten.ai

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import com.elainalisten.article.PageContent
import com.elainalisten.data.FavoriteWork

@Entity(tableName = "favorite_style_profiles")
internal data class FavoriteKnowledgeEntry(
    @PrimaryKey val workKey: String,
    val style: String,
    val pacing: String,
    val sourceHash: String,
    val updatedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "''") val summary: String = "",
    @ColumnInfo(defaultValue = "'[]'") val tags: String = "[]",
    @ColumnInfo(defaultValue = "''") val lastError: String = "",
)

internal fun FavoriteWork.storyName() = bookmark.displayName ?: bookmark.title

internal data class StyleSample(val hash: String, val text: String)

internal fun styleSample(favorite: FavoriteWork): StyleSample {
    val article = try { favorite.bookmark.readArticle() } catch (_: org.json.JSONException) { throw AiFailure("本地正文缺失或无法解码。") }
    if (article.incomplete || article.nextPageUrl != null ||
        (article.pagination?.let { it.hasControl && !it.atEnd } == true) ||
        (article.pixivSeries?.nextNovelId != null && !article.pixivFull)) {
        throw AiFailure("本地正文不完整，无法生成风格档案。")
    }
    val text = article.chapters.flatMap { it.paragraphs }.joinToString("\n")
    if (text.isBlank()) throw AiFailure("本地正文为空。")
    val length = text.codePointCount(0, text.length)
    fun slice(start: Int, count: Int): String {
        val offset = text.offsetByCodePoints(0, start)
        return text.substring(offset, text.offsetByCodePoints(offset, count))
    }
    val sample = if (text.length <= 12000) text else {
        val size = minOf(1999, length / 3)
        listOf(slice(0, size), slice((length - size) / 2, size), slice(length - size, size)).joinToString("\n\n")
    }
    return StyleSample(PageContent.hash(article), sample)
}
