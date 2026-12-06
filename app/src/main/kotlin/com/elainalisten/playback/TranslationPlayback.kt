package com.elainalisten.playback

import com.elainalisten.article.ReadableArticle
import com.elainalisten.data.Bookmark
import com.elainalisten.tts.Voice
import org.json.JSONObject

internal data class TranslationPlayback(
    val id: String,
    val original: ReadableArticle,
    val chapter: Int?,
    val origin: OriginalPlayback,
) {
    fun originalChapter(translatedChapter: Int) = chapter ?: translatedChapter
    fun translatedChapter(originalChapter: Int) = if (chapter == null) originalChapter else 0

    fun encodeResume(translated: String): String = JSONObject(translated).put("translationOrigin", JSONObject()
        .put("title", original.title)
        .put("url", original.sourceUrl)
        .put("article", Bookmark.encodeArticle(original))
        .put("chapter", chapter)
        .put("bookmarkId", origin.bookmarkId)
        .put("voice", origin.voice.id)
        .put("segmentLength", origin.segmentLength)
        .put("queueId", origin.queueId)
        .put("downloadOnly", origin.downloadOnly)).toString()

    companion object {
        fun decodeResume(bookmark: Bookmark): TranslationPlayback? {
            val data = JSONObject(bookmark.article).optJSONObject("translationOrigin") ?: return null
            val source = Bookmark.decodeArticle(data.getString("title"),
                data.optString("url").takeIf(String::isNotBlank), data.getString("article"))
            return TranslationPlayback(bookmark.id, source, data.optInt("chapter", -1).takeIf { it >= 0 },
                OriginalPlayback(data.getString("bookmarkId"), Voice.fromId(data.getString("voice")),
                    data.getInt("segmentLength"), data.optString("queueId").takeIf(String::isNotBlank),
                    data.optBoolean("downloadOnly")))
        }
    }
}

internal data class OriginalPlayback(
    val bookmarkId: String,
    val voice: Voice,
    val segmentLength: Int,
    val queueId: String? = null,
    val downloadOnly: Boolean = false,
)
