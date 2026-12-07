package com.elainalisten.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.room.withTransaction
import com.elainalisten.ElainaApplication
import com.elainalisten.ai.*

@Composable
internal fun StoryChapterPage(
    dao: StoryDao, generation: StoryGenerationController, story: Story, chapter: StoryChapter,
    enabled: Boolean, onBack: () -> Unit,
) {
    val database = (LocalContext.current.applicationContext as ElainaApplication).database
    val actions = rememberStoryActions()
    var baseline by rememberSaveable { mutableStateOf(chapter.body) }
    var body by rememberSaveable { mutableStateOf(chapter.body) }
    var leave by remember { mutableStateOf(false) }
    var candidate by remember { mutableStateOf<StoryBody?>(null) }
    var continuing by remember { mutableStateOf(false) }
    val dirty = body != baseline
    val limit = storyLimit(chapter.target)
    val words = remember(body) { storyWords(body) }

    LaunchedEffect(chapter.body) {
        if (!dirty) {
            baseline = chapter.body
            body = chapter.body
        }
    }
    fun back() {
        if (dirty) leave = true else onBack()
    }
    BackHandler(onBack = ::back)
    fun save(value: String, aiSummary: String? = null, close: Boolean = false) {
        actions.run {
            if (aiSummary == null) {
                database.withTransaction {
                    val saved = dao.find(story.work.id)?.chapters?.firstOrNull { it.id == chapter.id }
                        ?: throw AiFailure("章节已删除。")
                    dao.saveBody(story.work.id, chapter.id, StoryBody(value, saved.summary), manual = true)
                }
            } else {
                dao.saveBody(story.work.id, chapter.id, StoryBody(value, aiSummary), manual = false)
            }
            baseline = value
            body = value
            candidate = null
            if (close) onBack()
        }
    }
    fun generate(append: Boolean) {
        continuing = append
        val original = body
        actions.run {
            val latest = checkNotNull(dao.find(story.work.id))
            val current = latest.chapters.firstOrNull { it.id == chapter.id }
                ?: throw AiFailure("章节已删除。")
            candidate = generation.previewChapter(latest, current, original, append)
        }
    }

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StoryHeader(chapter.title, ::back)
        val tags = remember(chapter.tags) { org.json.JSONArray(chapter.tags).tagStrings() }
        if (tags.isNotEmpty()) Text("本章标签：${tags.joinToString("、")}")
        Text(if (dirty) "有未保存修改" else "已保存")
        StoryFeedback(actions)
        OutlinedTextField(body, { body = it }, Modifier.fillMaxWidth().weight(1f),
            label = { Text("章节正文") }, readOnly = actions.busy)
        Text("实际 $words 字 · 目标 ${chapter.target} 字")
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(enabled = dirty && !actions.busy, onClick = { save(body) }) { Text("保存") }
            TextButton(enabled = enabled && !actions.busy && body.isNotBlank(), onClick = { generate(true) }) {
                Text("AI 续写")
            }
            TextButton(enabled = enabled && !actions.busy, onClick = { generate(false) }) { Text("AI 重写") }
        }
        Text("AI 请求发送创作依据、草稿、人物、总大纲、本章大纲与编辑区正文、目标字数、前情摘要及上一章结尾。")
    }
    if (leave) AlertDialog(
        onDismissRequest = { leave = false }, title = { Text("正文尚未保存") },
        text = { StoryFeedback(actions) },
        confirmButton = { TextButton(enabled = !actions.busy, onClick = { save(body, close = true) }) {
            Text("保存并返回")
        } },
        dismissButton = {
            Row {
                TextButton(enabled = !actions.busy, onClick = onBack) { Text("不保存") }
                TextButton(enabled = !actions.busy, onClick = { leave = false }) { Text("继续编辑") }
            }
        },
    )
    candidate?.let { result ->
        val actual = storyWords(result.body)
        StoryPreview("正文候选", "实际 $actual 字 · 目标 ${chapter.target} 字 · 上限 $limit 字" +
            (if (actual > limit) "\n候选超出上限，请重试。" else "") + "\n\n" + result.body,
            actions, onDismiss = { candidate = null }, onConfirm = {
                save(result.body, aiSummary = result.summary)
            }, onRetry = { generate(continuing) }, valid = actual <= limit)
    }
}
