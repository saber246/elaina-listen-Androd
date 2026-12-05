package com.elainalisten.data

import java.text.BreakIterator
import java.text.Normalizer
import java.util.Locale
import kotlin.math.pow

internal const val dayMs = 86_400_000L

internal object InterestProfile {
    private val equivalents = listOf(
        listOf("悬疑", "懸疑", "谜案", "謎案", "密室"),
        listOf("推理", "侦探", "偵探", "破案", "凶手"),
        listOf("科幻", "科学幻想", "科學幻想", "星际", "星際", "宇宙飞船", "空间站"),
        listOf("奇幻", "幻想", "魔法", "魔女", "异世界", "異世界", "ファンタジー"),
        listOf("仙侠", "仙俠", "修仙", "修真", "渡劫", "灵根"),
        listOf("武侠", "武俠", "侠客", "俠客", "武林", "剑谱"),
        listOf("言情", "恋爱", "戀愛", "恋愛", "爱情", "愛情", "暗恋", "告白"),
        listOf("历史", "歷史", "架空历史", "朝堂"),
        listOf("校园", "校園", "学園", "教室", "班主任"),
        listOf("职场", "職場", "职员", "实习生"),
        listOf("末世", "丧尸", "末日", "废土"),
        listOf("恐怖", "灵异", "靈異", "怨灵", "鬼魂"),
        listOf("穿越", "时间旅行", "时空穿梭"),
        listOf("重生", "重活一世", "回到过去"),
        listOf("同人", "二次创作", "二次創作", "同人文"),
        listOf("时间循环", "時間迴圈", "時間循環", "时间回环", "タイムループ"),
        listOf("克苏鲁", "克蘇魯", "クトゥルフ"),
        listOf("灾后重建", "災後重建", "灾后复兴", "災後復興"),
        listOf("群像", "群像剧", "群像劇"),
        listOf("长篇", "長篇"), listOf("中篇"), listOf("短篇"),
    )
    private val aliases = equivalents.flatMap { group -> group.map { it to group.first() } }.toMap()
    private val separators = Regex("[\\s\\p{Z}\\p{Cc}]+")
    private val words = Regex("[a-zA-Z][a-zA-Z0-9-]{3,}")
    private val stopWords = setOf("that", "this", "they", "their", "what", "when", "with", "were",
        "have", "will", "from", "then", "there", "would", "could", "about", "your", "just", "into", "said", "some")

    fun normalize(tag: String): String = Normalizer.normalize(tag, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT).replace(separators, "").trim('#').let { aliases[it] ?: it }

    fun manualInput(tag: String): String? = tag.trim().takeIf {
        it.codePointCount(0, it.length) in 1..12 && it.none(Char::isISOControl)
    }

    fun clean(tags: Iterable<String>): List<String> =
        tags.map(::normalize).filter { it.codePointCount(0, it.length) in 1..12 }.distinct().take(8)

    fun synonyms(tag: String): List<String> = equivalents.firstOrNull { it.first() == tag }?.drop(1).orEmpty()

    private val eastAsianScripts = setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
        Character.UnicodeScript.KATAKANA)

    fun derive(title: String, text: String = ""): List<String> {
        val headline = title.lowercase(Locale.ROOT)
        val sample = text.take(20_000).lowercase(Locale.ROOT)
        val titleTags = equivalents.filter { group -> group.any(headline::contains) }.map { it.first() }
        val topics = equivalents.mapNotNull { group ->
            val count = group.sumOf { term ->
                generateSequence(sample.indexOf(term).takeIf { it >= 0 }) { offset ->
                    sample.indexOf(term, offset + term.length).takeIf { it >= 0 }
                }.count()
            }
            if (count >= 2) group.first() to count else null
        }
        val alphabetic = words.findAll(sample).map { it.value }.filterNot(stopWords::contains)
        val repeated = (alphabetic + eastAsianWords(sample)).map(::normalize)
            .groupingBy { it }.eachCount().filterValues { it >= 3 }.toList()
        return clean(titleTags + (topics + repeated).sortedWith(
            compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first }).map { it.first })
    }

    private fun eastAsianWords(text: String): Sequence<String> = sequence {
        val breaks = BreakIterator.getWordInstance(Locale.CHINESE).apply { setText(text) }
        var start = breaks.first()
        var end = breaks.next()
        while (end != BreakIterator.DONE) {
            if (end - start in 2..12) {
                val word = text.substring(start, end)
                if (word.all { Character.UnicodeScript.of(it.code) in eastAsianScripts }) yield(word)
            }
            start = end
            end = breaks.next()
        }
    }

    data class Seed(
        val tags: List<String>,
        val queued: Boolean,
        val addedAt: Long,
        val liked: Boolean = false,
        val evidence: Map<String, TagEvidence> = emptyMap(),
    )

    fun calculate(seeds: List<Seed>, stored: List<InterestTag>, now: Long): List<InterestTag> {
        val scores = mutableMapOf<String, Double>()
        seeds.forEach { seed ->
            val activityWeight = (if (seed.queued) 1.2 else 1.0) *
                .5.pow((now - seed.addedAt).coerceAtLeast(0) / (180.0 * dayMs))
            val weight = if (seed.liked) 2 * activityWeight else activityWeight
            seed.tags.distinct().forEach { tag ->
                scores[tag] = scores.getOrDefault(tag, 0.0) + weight * (seed.evidence[tag]?.confidence ?: 1.0)
            }
        }
        val previous = stored.associateBy { it.tag }
        val suppressed = suppressedTags(stored)
        val maximum = scores.filterKeys { normalize(it) !in suppressed }.values.maxOrNull()?.takeIf { it > 0 } ?: 1.0
        val rows = (scores.keys + previous.keys).map { tag ->
            val row = previous[tag] ?: InterestTag(tag, 0.0)
            if (row.manual) row else row.copy(
                weight = ((scores[tag] ?: 0.0) / maximum + row.adjustment).coerceIn(0.0, 1.0))
        }
        val leaders = rows.filter { !it.deleted && !it.blocked && normalize(it.tag) !in suppressed && it.weight >= .15 }
            .sortedWith(compareByDescending<InterestTag> { it.weight }.thenBy { it.tag }).take(20)
        return (leaders + rows.filter { it.manual || it.blocked || it.deleted || it.adjustment != 0.0 }).distinctBy { it.tag }
    }

    fun suppressedTags(tags: List<InterestTag>): Set<String> {
        val explicitlyKept = tags.filter { it.manual && !it.deleted && !it.blocked }.map { normalize(it.tag) }.toSet()
        return tags.filter { it.blocked || (it.deleted && normalize(it.tag) !in explicitlyKept) }
            .map { normalize(it.tag) }.toSet()
    }
}
