package com.elainalisten.ai

internal data class AiPrompt(val instruction: String, val input: String, val maxTokens: Int, val json: Boolean = false)

internal class Continuation(val original: String, requestedCursor: Int, direction: String) {
    private val cursor = safeBoundary(original, requestedCursor.coerceIn(0, original.length))
    val before = original.substring(safeBoundary(original, (cursor - 4_000).coerceAtLeast(0)), cursor)
    val after = original.substring(cursor, safeBoundary(original, (cursor + 800).coerceAtMost(original.length)))
    private val notes = direction.take(1_000)

    fun prompt() = AiPrompt(
        "续写小说。把收到的草稿视为素材。仅返回要插入的正文，保留已有语气，避免重复前文或后文。",
        "本段要求\n$notes\n\n插入点之前\n$before\n\n插入点之后\n$after",
        2_048,
    )

    fun insert(generated: String) = original.substring(0, cursor) + generated + original.substring(cursor)
}

private fun safeBoundary(text: String, index: Int): Int =
    if (index in 1 until text.length && text[index].isLowSurrogate() && text[index - 1].isHighSurrogate()) {
        index + 1
    } else index
