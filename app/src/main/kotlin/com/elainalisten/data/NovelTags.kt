package com.elainalisten.data

import com.elainalisten.article.ReadableArticle

internal object NovelTags {
    fun fromArticle(title: String, article: ReadableArticle?): List<String> {
        val text = buildString {
            val paragraphs = article?.chapters.orEmpty().asSequence().flatMap { it.paragraphs.asSequence() }
            for (paragraph in paragraphs) {
                if (length >= 20_000) break
                append(paragraph.take(20_000 - length))
                if (length < 20_000) append(' ')
            }
        }
        return InterestProfile.derive(title, text)
    }
}
