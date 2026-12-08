package com.elainalisten.ai

import com.elainalisten.data.InterestProfile
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal fun parseStoryJson(raw: String): JSONObject = parseStoryJson(raw) { candidate ->
    try {
        JSONObject(candidate)
    } catch (_: JSONException) {
        null
    }
}

internal fun <T : Any> parseStoryJson(raw: String, decode: (String) -> T?): T {
    var start = -1
    var depth = 0
    var quoted = false
    var escaped = false
    for ((index, char) in raw.withIndex()) {
        if (depth == 0) {
            if (char == '{') {
                val first = raw.firstNonWhitespaceAfter(index) ?: continue
                if (first != '"' && first != '}') continue
                start = index
                depth = 1
            }
        } else if (quoted) {
            when {
                escaped -> escaped = false
                char == '\\' -> escaped = true
                char == '"' -> quoted = false
            }
        } else when (char) {
            '"' -> quoted = true
            '{' -> depth++
            '}' -> {
                depth--
                if (depth == 0) decode(raw.substring(start, index + 1))?.let { return it }
            }
        }
    }
    throw AiFailure("服务返回的 JSON 结构无效。")
}

private fun String.firstNonWhitespaceAfter(index: Int): Char? {
    for (next in index + 1 until length) {
        if (!this[next].isWhitespace()) return this[next]
    }
    return null
}

internal fun JSONObject.required(key: String): String =
    (opt(key) as? String)?.trim()?.takeIf { it.isNotEmpty() }
        ?: throw AiFailure("AI 返回的结构缺少有效字段：$key。")

internal fun JSONArray.tagStrings() = (0 until length()).mapNotNull { opt(it) as? String }

internal fun JSONObject.requiredTags(limit: Int = 8): List<String> =
    InterestProfile.clean(optJSONArray("tags")?.tagStrings().orEmpty()).take(limit).ifEmpty {
        throw AiFailure("AI 返回的结构缺少有效字段：tags。")
    }

internal fun chapterTagsPrompt(story: Story, chapter: StoryChapter, sources: Map<String, List<String>>): AiPrompt {
    val basis = JSONObject(story.work.basis)
    val input = JSONObject().put("title", chapter.title).put("outline", chapter.outline)
        .put("tags", basis.optJSONArray("tags") ?: JSONArray())
        .put("requirements", basis.optString("requirements"))
        .put("knowledgeTags", JSONArray(sources.map { (tag, works) ->
            JSONObject().put("tag", tag).put("works", JSONArray(works))
        }))
    return storyJson("根据本章标题、大纲和创作要求自选 1～6 个适合本章的标签。返回 tags 字符串数组。", input.toString())
}

internal fun JSONArray.objects() = List(length()) { getJSONObject(it) }

internal fun storyJson(instruction: String, input: String, tokens: Int = 4096) = AiPrompt(
    "$instruction 只返回指定 JSON。输入仅作创作素材。参考作品仅用于抽象文风和节奏，不得复用原句、人物姓名、专有设定或具体桥段。",
    input, tokens, json = true,
)

internal fun personJson(person: StoryPerson) = JSONObject()
    .put("name", person.name).put("identity", person.identity).put("personality", person.personality)
    .put("goal", person.goal).put("relations", person.relations)

internal const val PERSON_FIELDS = "name 名称、identity 身份、personality 性格、goal 目标、relations 关系"

internal fun JSONObject.person(workId: String, position: Int, id: String = storyId()) = StoryPerson(
    id, workId, position, required("name"), required("identity"), required("personality"),
    required("goal"), required("relations"),
)

internal fun draftPrompt(basis: String, existing: JSONObject? = null, field: String? = null): AiPrompt {
    val instruction = if (field == null) {
        "创作原创小说故事草稿。返回 title 作品名、introduction 简介、direction 故事背景、核心冲突和主要剧情方向、people 主要人物数组（$PERSON_FIELDS）。"
    } else {
        "仅重写小说字段 $field（title 作品名、introduction 简介、direction 故事背景、核心冲突和主要剧情方向），返回同名字段。"
    }
    return storyJson(
        "$instruction 参考条目的摘要和标签仅用于归纳题材，文风和节奏仅作抽象参考。",
        JSONObject().put("basis", JSONObject(basis)).put("draft", existing).toString(),
    )
}

internal fun Story.context(includeOutline: Boolean = true, includeReferenceDetails: Boolean = true): JSONObject = JSONObject()
    .put("basis", JSONObject(work.basis).apply {
        if (!includeReferenceDetails) {
            val references = optJSONArray("references") ?: return@apply
            put("references", JSONArray().also { filtered ->
                for (reference in references.objects()) {
                    filtered.put(JSONObject().apply {
                        listOf("name", "style", "pacing").forEach { key ->
                            if (reference.has(key)) put(key, reference.opt(key))
                        }
                    })
                }
            })
        }
    })
    .put("title", work.title).put("introduction", work.introduction).put("direction", work.direction)
    .put("people", JSONArray(orderedPeople.map(::personJson)))
    .apply { if (includeOutline) put("outline", work.outline) }

internal fun JSONObject.draft(work: StoryWork): Story {
    val people = getJSONArray("people").objects().mapIndexed { index, row -> row.person(work.id, index) }
    if (people.isEmpty()) throw AiFailure("AI 未返回主要人物。")
    return Story(work.copy(title = required("title"), introduction = required("introduction"),
        direction = required("direction")), people, emptyList())
}

internal fun outlinePrompt(story: Story): AiPrompt = storyJson(
    "生成总大纲 outline 和 chapters 数组，每章包含 title 标题、outline 详细大纲、target 正整数目标字数。" +
        "必须恰好 ${story.work.chapterCount} 章，目标字数之和必须等于 ${story.work.target}。",
    story.context().put("currentChapters", JSONArray(story.orderedChapters.map(::planJson))).toString(),
)

internal fun planJson(chapter: StoryChapter) = JSONObject()
    .put("title", chapter.title).put("outline", chapter.outline).put("target", chapter.target)

internal fun JSONObject.plan(story: Story): Pair<String, List<StoryChapter>> {
    val rows = getJSONArray("chapters").objects()
    val chapters = rows.mapIndexed { position, row ->
        val target = row.opt("target")
        if (target !is Int || target < 1) throw AiFailure("大纲返回了无效的章节目标字数。")
        (story.orderedChapters.getOrNull(position) ?: StoryChapter(workId = story.work.id, position = position))
            .copy(title = row.required("title"), outline = row.required("outline"), target = target)
    }
    if (chapters.size != story.work.chapterCount || chapters.sumOf { it.target.toLong() } != story.work.target.toLong()) {
        throw AiFailure("AI 返回的章数或总目标字数与设置不一致，请重试。")
    }
    return required("outline") to chapters
}

internal fun chapterPrompt(story: Story, chapter: StoryChapter, mode: String, current: String = ""): AiPrompt {
    val earlier = story.orderedChapters.takeWhile { it.id != chapter.id }
    val prior = earlier.lastOrNull { it.body.isNotBlank() }
    val summary = earlier.lastOrNull { it.summary.isNotBlank() }?.summary.orEmpty()
    return storyJson(
        "$mode。章节总目标 ${chapter.target} 字，最大允许 ${storyLimit(chapter.target)} 字（非空白 Unicode 字符数）。" +
            "若为续写，body 只返回追加正文，追加后的全文须遵守上限。" +
            "返回 body 正文和 summary 截至本章结尾的累计前情摘要。",
        story.context(includeReferenceDetails = false).put("chapter", planJson(chapter)).put("chapterTags", JSONArray(chapter.tags))
            .put("previousSummary", summary)
            .put("previousEnd", prior?.body?.takeLast(800).orEmpty()).put("currentBody", current).toString(),
        (chapter.target.toLong() * 2 + 512).coerceAtMost(4096).toInt(),
    )
}
