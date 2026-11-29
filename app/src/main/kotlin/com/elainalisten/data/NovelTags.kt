package com.elainalisten.data

import org.json.JSONException
import org.json.JSONObject

internal data class TaggedNovel(val bookmark: Bookmark, val tags: List<String>)

internal data class CollectionTaste(val works: List<TaggedNovel> = emptyList()) {
    val tagCounts = works.flatMap(TaggedNovel::tags).groupingBy { it }.eachCount()
    val popularTags: List<String> = tagCounts.entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }).map { it.key }
}

internal object NovelTags {
    private data class Rule(val label: String, val clues: List<String>)

    private val rules = listOf(
        Rule("悬疑", listOf("懸疑", "谜案", "謎案", "未解之谜", "神秘失踪", "密室", "連環命案", "连环命案")),
        Rule("推理", listOf("侦探", "偵探", "破案", "凶手", "不在场证明", "不在場證明", "案发现场")),
        Rule("科幻", listOf("科學幻想", "人工智能", "星际", "星際", "太空船", "宇宙飞船", "空間站", "空间站", "赛博朋克")),
        Rule("奇幻", listOf("魔法", "精灵族", "龍族", "龙族", "魔女", "巫师", "巫師", "異世界", "异世界")),
        Rule("仙侠", listOf("仙俠", "修仙", "修真", "渡劫", "飞升", "飛升", "灵根", "靈根")),
        Rule("武侠", listOf("武俠", "侠客", "俠客", "内功", "內功", "武林", "剑谱", "劍譜")),
        Rule("言情", listOf("戀愛", "恋爱", "愛情", "爱情", "情书", "情書", "告白", "暗恋", "暗戀", "初恋", "初戀")),
        Rule("历史", listOf("歷史", "架空历史", "朝堂", "皇朝", "史官", "大明王朝", "大唐王朝")),
        Rule("校园", listOf("校園", "同班同学", "同班同學", "教室", "班主任", "社团活动", "社團活動")),
        Rule("职场", listOf("職場", "面试", "面試", "部门经理", "部門經理", "实习生", "實習生")),
        Rule("末世", listOf("丧尸", "喪屍", "末日", "废土", "廢土", "避难所", "避難所")),
        Rule("恐怖", listOf("灵异", "靈異", "闹鬼", "鬧鬼", "鬼魂", "怨灵", "怨靈", "诡异", "詭異")),
        Rule("穿越", listOf("穿到异世", "时间旅行", "時間旅行", "时空穿梭", "時空穿梭")),
        Rule("重生", listOf("重活一世", "回到过去", "回到過去", "重来一世", "重來一世")),
        Rule("同人", listOf("同人文", "二次创作", "二次創作", "原作改编", "原作改編")),
    )

    fun profile(bookmarks: List<Bookmark>): CollectionTaste =
        CollectionTaste(bookmarks.filterNot(Bookmark::isWebsite).map { TaggedNovel(it, tagsFor(it)) })

    fun tagsFor(bookmark: Bookmark): List<String> {
        val stored = try {
            JSONObject(bookmark.article)
        } catch (_: JSONException) {
            null
        }
        val title = listOfNotNull(bookmark.title, bookmark.displayName,
            stored?.optJSONObject("series")?.optString("title")).joinToString("\n").take(500)
        val sample = sample(stored)
        val topics = rules.mapNotNull { rule ->
            val titleHit = title.contains(rule.label) || rule.clues.any(title::contains)
            val textHits = rule.clues.count(sample::contains) + if (sample.contains(rule.label)) 1 else 0
            rule.label.takeIf { titleHit || textHits >= 2 }
        }
        val length = listOf("短篇", "中篇", "长篇").firstOrNull { title.contains(it) || title.contains(it.replace("长", "長")) }
        return topics + listOfNotNull(length)
    }

    private fun sample(stored: JSONObject?): String = buildString {
        val chapters = stored?.optJSONArray("chapters") ?: return@buildString
        for (chapterIndex in 0 until minOf(chapters.length(), 3)) {
            if (length >= 4_000) return@buildString
            val chapter = chapters.optJSONObject(chapterIndex) ?: continue
            appendLine(chapter.optString("title").take(120))
            val paragraphs = chapter.optJSONArray("paragraphs") ?: continue
            for (index in 0 until minOf(paragraphs.length(), 12)) {
                if (length >= 4_000) return@buildString
                appendLine(paragraphs.optString(index).take(minOf(500, 4_000 - length)))
            }
        }
    }
}
