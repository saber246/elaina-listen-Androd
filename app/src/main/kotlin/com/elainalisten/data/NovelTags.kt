package com.elainalisten.data

import com.elainalisten.article.ReadableArticle

internal object NovelTags {
    fun evidence(title: String, article: ReadableArticle? = null): Map<String, TagEvidence> {
        val text = buildString {
            val paragraphs = article?.chapters.orEmpty().asSequence().flatMap { it.paragraphs.asSequence() }
            for (paragraph in paragraphs) {
                if (length >= 20_000) break
                append(paragraph.take(20_000 - length))
                if (length < 20_000) append(' ')
            }
        }
        val fromTitle = InterestProfile.derive(title).associateWith { TagEvidence.Title }
        val fromBody = InterestProfile.derive("", text).associateWith { TagEvidence.Body }
        return fromTitle + fromBody
    }
}
