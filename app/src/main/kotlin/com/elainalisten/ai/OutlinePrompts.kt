package com.elainalisten.ai

import org.json.JSONObject

internal fun outlinePrompt(title: String, premise: String, count: Int) = AiPrompt(
    "根据构想生成小说人物设定与逐章事件计划。只返回 JSON 对象：" +
        """{"characters":"人物及关系","chapters":["章节标题：本章事件"]}。chapters 恰好包含 $count 项，每项一行。""",
    "题目\n$title\n\n构想\n$premise",
    3_072,
    json = true,
)

internal fun parseOutline(response: String, count: Int): Pair<String, String> = parseGeneratedJson(response) {
    val characters = requiredText("characters", 4_000)
    val array = getJSONArray("chapters")
    require(array.length() == count)
    val plan = List(count) { index ->
        array.getString(index).trim().replace(Regex("[\\r\\n]+"), " ").also {
            require(it.isNotBlank() && it.length <= 600)
        }
    }
    characters to plan.joinToString("\n")
}

internal fun chapterPrompt(project: OutlineProject, chapter: OutlineChapter, previous: OutlineChapter?) = AiPrompt(
    "按目标章节计划写中文小说并延续前情。只返回 JSON 对象：" +
        """{"body":"本章正文","summary":"保留此前关键线索并纳入本章的累计摘要，不超过 1200 字"}。""",
    buildString {
        appendLine("题目：${project.title.take(200)}")
        appendLine("人物设定：${project.characters.take(4_000)}")
        appendLine("目标第 ${chapter.number + 1} 章：${chapter.plan.take(600)}")
        previous?.let {
            appendLine("前情摘要：${it.summary.orEmpty().take(1_600)}")
            appendLine("上一章末尾：${it.body.orEmpty().takeLast(1_200)}")
        }
    },
    4_096,
    json = true,
)

internal fun parseChapter(response: String): Pair<String, String> = parseGeneratedJson(response) {
    requiredText("body", 24_000) to requiredText("summary", 1_600)
}

private fun JSONObject.requiredText(key: String, maximum: Int): String =
    (get(key) as String).trim().also { require(it.isNotBlank() && it.length <= maximum) }

private inline fun <T> parseGeneratedJson(value: String, read: JSONObject.() -> T): T = try {
    JSONObject(value).read()
} catch (_: Exception) {
    throw AiFailure("服务返回的结构不完整，请重试。")
}
