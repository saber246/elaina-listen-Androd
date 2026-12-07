package com.elainalisten.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.elainalisten.ai.*
import org.json.JSONObject

@Composable
internal fun StoryDraftPage(
    dao: StoryDao, generation: StoryGenerationController, story: Story, enabled: Boolean, onBack: () -> Unit,
) {
    val work = story.work
    val actions = rememberStoryActions()
    var title by rememberSaveable(work.title) { mutableStateOf(work.title) }
    var introduction by rememberSaveable(work.introduction) { mutableStateOf(work.introduction) }
    var direction by rememberSaveable(work.direction) { mutableStateOf(work.direction) }
    var count by rememberSaveable(work.chapterCount) { mutableStateOf(work.chapterCount.toString()) }
    var target by rememberSaveable(work.target) { mutableStateOf(work.target.toString()) }
    var candidate by remember { mutableStateOf<Pair<Story, String?>?>(null) }
    var plan by remember { mutableStateOf<Pair<String, List<StoryChapter>>?>(null) }
    val chapters = count.toIntOrNull() ?: 0
    val goal = target.toIntOrNull() ?: 0
    val valid = chapters > 0 && goal >= chapters && title.isNotBlank()
    fun current() = story.copy(work = work.copy(title = title, introduction = introduction, direction = direction,
        chapterCount = chapters, target = goal))
    fun rewrite(field: String? = null) {
        val base = current()
        actions.run {
            val result = generation.json(draftPrompt(work.basis, base.context(false), field))
            val rewritten = when (field) {
                "title" -> base.copy(work = base.work.copy(title = result.required(field)))
                "introduction" -> base.copy(work = base.work.copy(introduction = result.required(field)))
                "direction" -> base.copy(work = base.work.copy(direction = result.required(field)))
                else -> result.draft(base.work)
            }
            candidate = rewritten to field
        }
    }
    StoryScroll {
        StoryHeader("故事草稿", onBack)
        StoryFeedback(actions)
        StoryField(title, { title = it }, "作品名称")
        TextButton(enabled = enabled && !actions.busy, onClick = { rewrite("title") }) { Text("AI 重写作品名") }
        StoryField(introduction, { introduction = it }, "作品简介")
        TextButton(enabled = enabled && !actions.busy, onClick = { rewrite("introduction") }) { Text("AI 重写简介") }
        StoryField(direction, { direction = it }, "故事背景、核心冲突和主要剧情方向")
        TextButton(enabled = enabled && !actions.busy, onClick = { rewrite("direction") }) { Text("AI 重写故事方向") }
        TextButton(enabled = enabled && !actions.busy, onClick = { rewrite() }) { Text("AI 重做整份草稿与人物") }
        StoryPeople(dao, generation, current(), enabled)
        StoryField(count, { count = it }, "章节数量")
        StoryField(target, { target = it }, "目标总字数")
        if (valid) Text("预计每章平均 ${goal / chapters} 字") else Text("请填写作品名称、有效章数和目标字数。总字数至少等于章数。")
        OutlinedButton(enabled = valid && !actions.busy, onClick = {
            val edited = current().work
            actions.run { dao.edit(work.id) { it.copy(work = edited) } }
        }) { Text("保存草稿") }
        Text("AI 重写发送标签、参考风格档案、补充要求和当前草稿及人物。生成大纲另发送章数与目标字数。")
        Button(enabled = enabled && valid && !actions.busy, onClick = {
            val edited = current().work
            actions.run {
                dao.edit(work.id) { it.copy(work = edited) }
                val latest = checkNotNull(dao.find(work.id))
                plan = generation.json(outlinePrompt(latest)).plan(latest)
            }
        }) { Text("AI 生成故事大纲") }
    }
    candidate?.let { (result, field) ->
        val description = when (field) {
            "title" -> result.work.title
            "introduction" -> result.work.introduction
            "direction" -> result.work.direction
            else -> listOf(result.work.title, result.work.introduction, result.work.direction,
                result.orderedPeople.joinToString("\n\n", transform = ::personDescription)).joinToString("\n\n")
        }
        StoryPreview("草稿候选", description, actions,
            onDismiss = { candidate = null }, onConfirm = {
                actions.run {
                    dao.edit(work.id) { latest ->
                        val revised = when (field) {
                            "title" -> latest.work.copy(title = result.work.title)
                            "introduction" -> latest.work.copy(introduction = result.work.introduction)
                            "direction" -> latest.work.copy(direction = result.work.direction)
                            else -> latest.work.copy(title = result.work.title, introduction = result.work.introduction,
                                direction = result.work.direction)
                        }
                        latest.copy(work = revised, people = if (field == null) result.people else latest.people)
                    }
                    if (field == null || field == "title") title = result.work.title
                    if (field == null || field == "introduction") introduction = result.work.introduction
                    if (field == null || field == "direction") direction = result.work.direction
                    candidate = null
                }
            })
    }
    plan?.let { (overall, chaptersPlan) ->
        StoryPreview("故事大纲候选", planDescription(overall, chaptersPlan), actions, onDismiss = { plan = null },
            onConfirm = {
                actions.run {
                    dao.edit(work.id) {
                        it.copy(work = it.work.copy(outline = overall, stage = StoryStage.Outline.name), chapters = chaptersPlan)
                    }
                    plan = null
                }
            })
    }
}

internal fun personDescription(person: StoryPerson) =
    "${person.name}\n身份：${person.identity}\n性格：${person.personality}\n目标：${person.goal}\n关系：${person.relations}"

@Composable
internal fun StoryPeople(dao: StoryDao, generation: StoryGenerationController, story: Story, enabled: Boolean) {
    val actions = rememberStoryActions()
    var editing by remember { mutableStateOf<StoryPerson?>(null) }
    var removing by remember { mutableStateOf<StoryPerson?>(null) }
    var request by remember { mutableStateOf(false) }
    var role by remember { mutableStateOf("") }
    var candidate by remember { mutableStateOf<StoryPerson?>(null) }
    val workId = story.work.id
    val people = story.orderedPeople
    fun store(person: StoryPerson) {
        actions.run {
            dao.edit(workId) { latest ->
                val current = latest.orderedPeople
                val rows = if (current.any { it.id == person.id }) current.map { if (it.id == person.id) person.copy(position = it.position) else it }
                    else current + person.copy(position = current.size)
                latest.copy(people = rows)
            }
            candidate = null
            editing = null
        }
    }
    fun move(id: String, step: Int) {
        actions.run {
            dao.edit(workId) { latest ->
                latest.copy(people = latest.orderedPeople.moveStoryRow({ it.id == id }, step)
                    .mapIndexed { index, person -> person.copy(position = index) })
            }
        }
    }
    fun generate(person: StoryPerson?, role: String) {
        actions.run {
            val latest = checkNotNull(dao.find(workId)).copy(work = story.work)
            val input = latest.context().put("role", role).put("person", person?.let(::personJson))
            candidate = generation.json(storyJson(
                if (person == null) "为小说补充一个新角色。返回 $PERSON_FIELDS。" else "重写指定一个角色。返回 $PERSON_FIELDS。",
                input.toString(), 1536,
            )).person(workId, person?.position ?: people.size, person?.id ?: storyId())
            request = false
        }
    }
    Text("人物", style = MaterialTheme.typography.titleMedium)
    StoryFeedback(actions)
    for ((index, person) in people.withIndex()) key(person.id) {
        HorizontalDivider()
        Text(personDescription(person))
        Row {
            TextButton(onClick = { editing = person }, enabled = !actions.busy) { Text("编辑") }
            TextButton(onClick = { move(person.id, -1) }, enabled = index > 0 && !actions.busy) { Text("上移") }
            TextButton(onClick = { move(person.id, 1) }, enabled = index < people.lastIndex && !actions.busy) { Text("下移") }
            TextButton(onClick = { removing = person }, enabled = !actions.busy) { Text("删除") }
        }
        TextButton(onClick = { generate(person, "") }, enabled = enabled && !actions.busy) { Text("AI 重写人物") }
    }
    Row {
        TextButton(onClick = { editing = StoryPerson(workId = workId, position = people.size) }, enabled = !actions.busy) { Text("新增人物") }
        TextButton(onClick = { role = ""; request = true }, enabled = enabled && !actions.busy) { Text("AI 新增人物") }
    }
    Text("AI 人物请求发送创作依据、故事草稿、当前人物、已有总大纲和指定角色定位。")
    editing?.let { person ->
        AlertDialog(onDismissRequest = { if (!actions.busy) editing = null }, title = { Text("编辑人物") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StoryField(person.name, { editing = person.copy(name = it) }, "名称")
                    StoryField(person.identity, { editing = person.copy(identity = it) }, "身份")
                    StoryField(person.personality, { editing = person.copy(personality = it) }, "性格")
                    StoryField(person.goal, { editing = person.copy(goal = it) }, "目标")
                    StoryField(person.relations, { editing = person.copy(relations = it) }, "关系")
                    StoryFeedback(actions)
                }
            },
            confirmButton = { TextButton(onClick = { store(person) }, enabled = person.name.isNotBlank() && !actions.busy) { Text("保存") } },
            dismissButton = { TextButton(onClick = { editing = null }, enabled = !actions.busy) { Text("取消") } })
    }
    removing?.let { person ->
        AlertDialog(onDismissRequest = { removing = null }, title = { Text("删除 ${person.name}？") },
            confirmButton = { TextButton(onClick = {
                actions.run {
                    dao.edit(workId) { latest ->
                        latest.copy(people = latest.orderedPeople.filter { it.id != person.id }
                            .mapIndexed { index, row -> row.copy(position = index) })
                    }
                    removing = null
                }
            }, enabled = !actions.busy) { Text("删除") } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("取消") } })
    }
    if (request) AlertDialog(onDismissRequest = { if (!actions.busy) request = false }, title = { Text("AI 新增人物") },
        text = { Column { StoryField(role, { role = it }, "角色定位（可选）"); StoryFeedback(actions) } },
        confirmButton = { TextButton(onClick = { generate(null, role) }, enabled = !actions.busy) { Text("生成候选") } },
        dismissButton = { TextButton(onClick = { request = false }, enabled = !actions.busy) { Text("取消") } })
    candidate?.let { person ->
        StoryPreview("人物候选", personDescription(person), actions, { candidate = null }, { store(person) })
    }
}

internal fun <T> List<T>.moveStoryRow(matches: (T) -> Boolean, step: Int): List<T> {
    val from = indexOfFirst(matches)
    val to = from + step
    if (from < 0 || to !in indices) return this
    return toMutableList().apply { add(to, removeAt(from)) }
}
