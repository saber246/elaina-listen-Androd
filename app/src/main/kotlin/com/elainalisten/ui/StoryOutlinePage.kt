package com.elainalisten.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.elainalisten.ai.*
import org.json.JSONArray

internal fun planDescription(overall: String, chapters: List<StoryChapter>): String =
    overall + chapters.mapIndexed { index, row ->
        "第 ${index + 1} 章 · ${row.title}（目标 ${row.target} 字）\n${row.outline}"
    }.joinToString("\n\n", prefix = "\n\n")

@Composable
internal fun StoryOutlinePage(
    dao: StoryDao, generation: StoryGenerationController, story: Story, enabled: Boolean,
    onBack: () -> Unit, onStart: () -> Unit,
) {
    val work = story.work
    val actions = rememberStoryActions()
    val rows = story.orderedChapters
    val total = rows.sumOf { it.target.toLong() }
    val running = work.stage == StoryStage.Running.name
    var tab by remember { mutableIntStateOf(0) }
    var overall by remember(work.outline) { mutableStateOf(work.outline) }
    var editing by remember { mutableStateOf<StoryChapter?>(null) }
    var targetText by remember { mutableStateOf("") }
    var after by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<StoryChapter?>(null) }
    var preview by remember { mutableStateOf<Triple<String, String, suspend () -> Unit>?>(null) }

    suspend fun updateRows(change: (List<StoryChapter>) -> List<StoryChapter>) {
        dao.edit(work.id) { latest ->
            val result = change(latest.orderedChapters).mapIndexed { index, row -> row.copy(position = index) }
            val sum = result.sumOf { it.target.toLong() }
            if (sum > Int.MAX_VALUE) throw AiFailure("目标总字数超出可保存范围。")
            latest.copy(work = latest.work.copy(chapterCount = result.size, target = sum.toInt()), chapters = result)
        }
    }
    fun edit(chapter: StoryChapter, anchor: String? = null) {
        editing = chapter
        after = anchor
        targetText = chapter.target.toString()
    }
    fun saveEdited(chapter: StoryChapter, anchor: String?) {
        actions.run {
            updateRows { current ->
                if (current.any { it.id == chapter.id }) current.map {
                    if (it.id == chapter.id) it.copy(title = chapter.title, outline = chapter.outline, target = chapter.target) else it
                } else {
                    val index = anchor?.let { id -> current.indexOfFirst { it.id == id } + 1 } ?: current.size
                    current.toMutableList().apply { add(index, chapter) }
                }
            }
            editing = null
        }
    }
    fun rewriteOverall() {
        actions.run {
            val latest = checkNotNull(dao.find(work.id))
            val input = latest.context().put("outline", overall).put("chapters", JSONArray(latest.orderedChapters.map(::planJson)))
            val value = generation.json(storyJson("仅重写总大纲，返回 outline。", input.toString())).required("outline")
            preview = Triple("总大纲候选", value) {
                dao.edit(work.id) { it.copy(work = it.work.copy(outline = value)) }
                overall = value
            }
        }
    }
    fun replacePlan() {
        actions.run {
            val latest = checkNotNull(dao.find(work.id))
            val (value, proposed) = generation.json(outlinePrompt(latest.copy(work = latest.work.copy(outline = overall)))).plan(latest)
            preview = Triple("整份大纲候选", planDescription(value, proposed)) {
                dao.edit(work.id) { saved ->
                    if (saved.orderedChapters.map { it.id } != latest.orderedChapters.map { it.id }) {
                        throw AiFailure("章节结构已变化，请重新生成候选。")
                    }
                    val chapters = if (saved.chapters.isEmpty()) proposed else saved.orderedChapters.zip(proposed).map { (old, plan) ->
                        old.copy(title = plan.title, outline = plan.outline, target = plan.target)
                    }
                    saved.copy(work = saved.work.copy(outline = value), chapters = chapters)
                }
                overall = value
            }
        }
    }
    fun rewriteChapter(chapter: StoryChapter) {
        val target = targetText.toIntOrNull()?.takeIf { it > 0 } ?: return
        actions.run {
            val latest = checkNotNull(dao.find(work.id))
            val input = latest.context().put("selected", planJson(chapter.copy(target = target)))
                .put("chapters", JSONArray(latest.orderedChapters.map(::planJson)))
                .put("position", latest.orderedChapters.indexOfFirst { it.id == chapter.id }.takeIf { it >= 0 }?.plus(1)
                    ?: (after?.let { id -> latest.orderedChapters.indexOfFirst { it.id == id } + 2 } ?: (latest.chapters.size + 1)))
            val result = generation.json(storyJson("为指定位置的一章生成 title 和详细 outline。", input.toString(), 2048))
            val proposed = chapter.copy(title = result.required("title"), outline = result.required("outline"))
            preview = Triple("章节大纲候选", "${proposed.title}\n\n${proposed.outline}") { editing = proposed }
        }
    }
    Column(Modifier.fillMaxSize()) {
        StoryHeader("故事大纲", onBack)
        TabRow(selectedTabIndex = tab) {
            listOf("总大纲", "章节大纲", "人物").forEachIndexed { index, name ->
                Tab(selected = index == tab, onClick = { tab = index }, text = { Text(name) })
            }
        }
        StoryScroll {
            Text("${rows.size} 章 · 目标 $total 字 · 实际 ${story.words} 字")
            StoryFeedback(actions)
            when (tab) {
                0 -> {
                    StoryField(overall, { overall = it }, "总大纲")
                    OutlinedButton(enabled = !actions.busy, onClick = {
                        val value = overall
                        actions.run { dao.edit(work.id) { it.copy(work = it.work.copy(outline = value)) } }
                    }) { Text("保存总大纲") }
                    TextButton(enabled = enabled && !actions.busy, onClick = ::rewriteOverall) { Text("AI 重写总大纲") }
                    TextButton(enabled = enabled && !actions.busy && rows.isNotEmpty(), onClick = ::replacePlan) {
                        Text("AI 重新生成整份大纲")
                    }
                    Text("AI 大纲请求发送创作依据、当前草稿、人物、大纲及章节目标。")
                    Text("正文请求另发送前情摘要和上一章结尾。只生成尚无正文且未手动编辑的章节。")
                    Button(enabled = enabled && !actions.busy && !running && rows.isNotEmpty() &&
                        overall.isNotBlank() && rows.all { it.title.isNotBlank() && it.outline.isNotBlank() }, onClick = {
                        val value = overall
                        actions.run {
                            dao.edit(work.id) { it.copy(work = it.work.copy(outline = value)) }
                            generation.start(work.id)
                            onStart()
                        }
                    }) { Text("确认大纲 · 生成全部正文") }
                }
                1 -> {
                    for ((index, row) in rows.withIndex()) key(row.id) {
                        HorizontalDivider()
                        Text("第 ${index + 1} 章 · ${row.title}（目标 ${row.target} 字）")
                        Text(row.outline)
                        Row {
                            TextButton(onClick = { edit(row) }, enabled = !actions.busy) { Text("编辑") }
                            TextButton(onClick = {
                                actions.run { updateRows { it.moveStoryRow({ chapter -> chapter.id == row.id }, -1) } }
                            }, enabled = index > 0 && !actions.busy) { Text("上移") }
                            TextButton(onClick = {
                                actions.run { updateRows { it.moveStoryRow({ chapter -> chapter.id == row.id }, 1) } }
                            }, enabled = index < rows.lastIndex && !actions.busy) { Text("下移") }
                            TextButton(onClick = {
                                if (row.body.isNotBlank() || row.manual || running) removing = row
                                else actions.run { updateRows { list -> list.filterNot { it.id == row.id } } }
                            }, enabled = !actions.busy) { Text("删除") }
                        }
                        TextButton(onClick = { edit(StoryChapter(workId = work.id, position = index + 1), row.id) }) {
                            Text("在此章后插入")
                        }
                    }
                    OutlinedButton(onClick = { edit(StoryChapter(workId = work.id, position = rows.size)) }) {
                        Text("末尾新增章节")
                    }
                }
                else -> StoryPeople(dao, generation, story, enabled)
            }
        }
    }
    editing?.let { chapter ->
        if (preview == null) AlertDialog(onDismissRequest = { if (!actions.busy) editing = null },
            title = { Text("编辑章节大纲") }, text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StoryField(chapter.title, { editing = chapter.copy(title = it) }, "章节标题")
                    StoryField(chapter.outline, { editing = chapter.copy(outline = it) }, "详细大纲")
                    StoryField(targetText, { targetText = it }, "目标字数")
                    Text("保存后总目标 ${total - (rows.find { it.id == chapter.id }?.target ?: 0) + (targetText.toIntOrNull() ?: 0)} 字")
                    TextButton(onClick = { rewriteChapter(chapter) }, enabled = enabled && !actions.busy &&
                        (targetText.toIntOrNull() ?: 0) > 0) {
                        Text(if (rows.any { it.id == chapter.id }) "AI 重写本章大纲" else "AI 生成新章大纲")
                    }
                    Text("请求发送创作依据、草稿、人物、总大纲、章节大纲及目标字数。")
                    StoryFeedback(actions)
                }
            }, confirmButton = {
                val target = targetText.toIntOrNull()
                TextButton(enabled = target != null && target > 0 && !actions.busy, onClick = {
                    saveEdited(chapter.copy(target = checkNotNull(target)), after)
                }) { Text("保存") }
            }, dismissButton = { TextButton(onClick = { editing = null }, enabled = !actions.busy) { Text("取消") } })
    }
    removing?.let { chapter ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text("删除《${chapter.title}》？") },
            text = { Text("删除将同时移除本章大纲和本章正文。") },
            confirmButton = { TextButton(enabled = !actions.busy, onClick = {
                actions.run { updateRows { it.filterNot { row -> row.id == chapter.id } }; removing = null }
            }) { Text("删除章节") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("取消") } })
    }
    preview?.let { (title, value, confirm) ->
        StoryPreview(title, value, actions, { preview = null }, { actions.run { confirm(); preview = null } })
    }
}
