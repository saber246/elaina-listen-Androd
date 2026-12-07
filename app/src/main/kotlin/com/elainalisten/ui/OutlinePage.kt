package com.elainalisten.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.dp
import com.elainalisten.ai.*

@Composable
internal fun StoryGenerationPage(
    generation: StoryGenerationController, story: Story, enabled: Boolean,
    onBack: () -> Unit, onOutline: () -> Unit, onChapter: (String) -> Unit,
) {
    val active by generation.activeChapters.collectAsState()
    val stage = StoryStage.valueOf(story.work.stage)
    val running = stage == StoryStage.Running
    val completed = story.chapters.count { it.body.isNotBlank() || it.manual }
    StoryScroll {
        StoryHeader(story.work.title, onBack)
        Text(stage.label)
        Text("$completed / ${story.chapters.size} 章 · 实际 ${story.words} 字 · 目标 ${story.work.target} 字")
        val current = active[story.work.id]
        if (current != null) {
            val chapter = story.orderedChapters.firstOrNull { it.id == current }
            if (chapter != null) Text("当前章节：第 ${chapter.position + 1} 章 · ${chapter.title}")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = onOutline) { Text("编辑大纲") }
            if (running) {
                TextButton(onClick = { generation.pause(story.work.id) }) { Text("暂停") }
                TextButton(onClick = { generation.cancel(story.work.id) }) { Text("取消生成") }
            } else if (story.pending != null) {
                Button(onClick = { generation.start(story.work.id) }, enabled = enabled) {
                    Text(if (story.pending?.error.isNullOrBlank()) "继续生成" else "重试并继续")
                }
            }
        }
        Text("继续生成会发送创作依据、草稿、人物、总大纲、本章大纲和目标字数、前情摘要及上一章结尾。")
        for ((index, chapter) in story.orderedChapters.withIndex()) {
            HorizontalDivider()
            TextButton(onClick = { onChapter(chapter.id) }) { Text("第 ${index + 1} 章 · ${chapter.title}") }
            val status = when {
                chapter.manual -> "已手动编辑"
                chapter.body.isNotBlank() -> "已完成"
                chapter.id == current -> "生成中"
                chapter.error.isNotBlank() -> "生成失败：${chapter.error}"
                else -> "待生成"
            }
            Text("$status · 实际 ${chapter.words} 字 / 目标 ${chapter.target} 字")
            if (chapter.error.isNotBlank() && chapter.body.isBlank() && !chapter.manual && !running) {
                TextButton(enabled = enabled, onClick = { generation.start(story.work.id, chapter.id) }) {
                    Text("重试本章")
                }
            }
        }
    }
}
