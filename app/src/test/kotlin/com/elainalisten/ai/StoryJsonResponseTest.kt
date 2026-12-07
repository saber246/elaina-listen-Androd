package com.elainalisten.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class StoryJsonResponseTest {
    private val json = """{"body":"正文 {引号\"和括号}","nested":{"summary":"摘要"}}"""

    @Test
    fun acceptsJsonFence() {
        assertEquals(json, parseStoryJson("```json\n$json\n```") { it.takeIf(json::equals) })
    }

    @Test
    fun rejectsPlainText() {
        val failure = assertThrows(AiFailure::class.java) {
            parseStoryJson("只有文字")
        }
        assertEquals("服务返回的 JSON 结构无效。", failure.description)
    }

    @Test
    fun acceptsExplanationAroundJson() {
        assertEquals(json, parseStoryJson("输出如下 {说明：\n$json\n以上为正文。") { it.takeIf(json::equals) })
    }
}
