package com.elainalisten.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elainalisten.ElainaApplication
import com.elainalisten.ai.*
import com.elainalisten.data.FavoriteWork
import com.elainalisten.data.InterestProfile
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun StoryReferencePicker(
    dao: StoryDao,
    generation: StoryGenerationController,
    enabled: Boolean,
    onSettings: () -> Unit,
    onBack: () -> Unit,
    onCreated: (String) -> Unit,
) {
    val tags by remember(dao) { dao.tags() }.collectAsStateWithLifecycle(null)
    val suppressedTags by remember(dao) { dao.suppressedInterestTags() }.collectAsStateWithLifecycle(null)
    val suppressed = remember(suppressedTags) { InterestProfile.suppressedTags(suppressedTags.orEmpty()) }
    val favorites by remember(dao) { dao.references() }.collectAsStateWithLifecycle(emptyList())
    val profiles by remember(dao) { dao.profiles() }.collectAsStateWithLifecycle(emptyList())
    val actions = rememberStoryActions()
    var selectedTags by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    var notes by rememberSaveable { mutableStateOf("") }
    var picker by rememberSaveable { mutableStateOf(false) }
    var referenceKeys by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val generated = profiles.filter { it.summary.isNotBlank() }.associateBy { it.workKey }
    val validTags = tags.orEmpty().map { it.tag }
    LaunchedEffect(tags) {
        if (tags != null && selectedTags == null) selectedTags = ArrayList(validTags.take(6))
    }
    val selected = selectedTags.orEmpty().filter { it in validTags }
    val selectedReferences = favorites.mapNotNull { favorite ->
        if (favorite.workKey !in referenceKeys) return@mapNotNull null
        val entry = generated[favorite.workKey] ?: return@mapNotNull null
        JSONObject().put("name", favorite.storyName()).put("summary", entry.summary)
            .put("tags", JSONArray(JSONArray(entry.tags).tagStrings()
                .filterNot { InterestProfile.normalize(it) in suppressed }))
            .put("style", entry.style).put("pacing", entry.pacing)
    }
    if (picker) {
        BackHandler { picker = false }
        FavoriteKnowledgePicker(dao, generation, enabled, favorites, profiles, referenceKeys, { key, checked ->
            referenceKeys = ArrayList(if (checked) referenceKeys + key else referenceKeys - key)
        }) { picker = false }
        return
    }
    StoryScroll {
        StoryHeader("AI 故事生成设置", onBack)
        Text("作品标签", style = MaterialTheme.typography.titleMedium)
        if (tags != null && validTags.isEmpty()) Text("请先前往「我的 → 作品标签」添加标签。")
        for (tag in validTags) {
            StoryCheck(tag, tag in selected, !actions.busy) { checked ->
                selectedTags = ArrayList(if (checked) selected + tag else selected - tag)
            }
        }
        OutlinedButton(onClick = { picker = true }, enabled = !actions.busy) {
            Text("喜欢作品知识库（已生成 ${favorites.count { it.workKey in generated }} 部）")
        }
        StoryField(notes, { notes = it }, "补充要求（视角、感情线、结局、雷点等）")
        Text("生成时向 AI 写作服务发送所选标签、补充要求，以及所选喜欢作品的名称、摘要、标签、文风和叙事节奏。")
        if (!enabled) {
            Text("请先开启 AI 功能。")
            TextButton(onClick = onSettings) { Text("前往 AI 设置") }
        }
        StoryFeedback(actions)
        Button(enabled = enabled && suppressedTags != null && selected.isNotEmpty() && !actions.busy, onClick = {
            val basis = JSONObject().put("tags", JSONArray(selected)).put("references", JSONArray(selectedReferences))
                .put("requirements", notes.trim()).toString()
            actions.run { onCreated(generation.createDraft(basis)) }
        }) { Text("AI 生成故事草稿") }
    }
}

@Composable
internal fun StoryCheck(label: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, change, enabled = enabled)
        Text(label)
    }
}

private data class KnowledgePlan(
    val endpoint: AiEndpoint,
    val items: List<Pair<FavoriteWork, Result<StyleSample>>>,
)

@Composable
private fun FavoriteKnowledgePicker(
    dao: StoryDao,
    generation: StoryGenerationController,
    enabled: Boolean,
    favorites: List<FavoriteWork>,
    profiles: List<FavoriteKnowledgeEntry>,
    referenceKeys: List<String>,
    setReference: (String, Boolean) -> Unit,
    onBack: () -> Unit,
) {
    val app = LocalContext.current.applicationContext as ElainaApplication
    val actions = rememberStoryActions()
    val entries = profiles.associateBy { it.workKey }
    val missing = favorites.filter { entries[it.workKey]?.summary.isNullOrBlank() }
    var pending by remember { mutableStateOf<KnowledgePlan?>(null) }
    var single by remember { mutableStateOf<KnowledgePlan?>(null) }
    var editing by remember { mutableStateOf<FavoriteKnowledgeEntry?>(null) }
    var tagsText by remember { mutableStateOf("") }
    var batchSize by remember { mutableIntStateOf(0) }
    var progress by remember { mutableIntStateOf(0) }
    var stop by remember { mutableStateOf(false) }
    val use = AiUse.Writing
    val back = { if (batchSize > 0) stop = true else onBack() }
    BackHandler(onBack = back)
    StoryScroll {
        StoryHeader("喜欢作品知识库", back)
        if (!enabled) Text("请先开启 AI 功能。")
        Button(enabled = enabled && missing.isNotEmpty() && !actions.busy, onClick = {
            actions.run {
                val items = missing.map { it to generation.prepareSample(it) }
                pending = KnowledgePlan(app.aiSettings.endpoint(use), items)
            }
        }) { Text("一键生成缺失条目（${missing.size} 部）") }
        if (batchSize > 0) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("第 $progress / $batchSize 部")
                TextButton(onClick = {
                    if (stop) actions.cancel() else stop = true
                }) {
                    Text(if (stop) "立即取消" else "取消")
                }
            }
        } else {
            StoryFeedback(actions)
        }
        if (favorites.isEmpty()) Text("喜欢页暂无作品。")
        for (favorite in favorites) key(favorite.workKey) {
            val entry = entries[favorite.workKey]
            val currentHash by produceState<String?>(null, favorite.bookmark.article, entry?.sourceHash) {
                value = null
                if (!entry?.sourceHash.isNullOrEmpty()) {
                    value = generation.prepareSample(favorite).getOrNull()?.hash.orEmpty()
                }
            }
            val generated = !entry?.summary.isNullOrBlank()
            HorizontalDivider()
            Text(favorite.storyName(), style = MaterialTheme.typography.titleMedium)
            Text(when {
                entry == null || entry.sourceHash.isEmpty() && !generated -> "未生成"
                !generated -> "待生成"
                currentHash != null && currentHash != entry.sourceHash -> "正文已变化可重新生成"
                else -> "已生成"
            })
            entry?.lastError?.takeIf { it.isNotBlank() }?.let {
                Text("上次失败原因：$it", color = MaterialTheme.colorScheme.error)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = enabled && !actions.busy, onClick = {
                    actions.run {
                        val sample = generation.sampleForProfile(favorite)
                        single = KnowledgePlan(app.aiSettings.endpoint(use), listOf(favorite to Result.success(sample)))
                    }
                }) { Text(if (entry == null) "生成条目" else "重新生成") }
                if (entry != null && (generated || entry.sourceHash.isNotBlank())) {
                    TextButton(enabled = !actions.busy, onClick = {
                        editing = entry
                        tagsText = JSONArray(entry.tags).tagStrings().joinToString("\n")
                    }) { Text("查看及编辑") }
                }
            }
            StoryCheck("参考此作品", generated && favorite.workKey in referenceKeys, generated && !actions.busy) {
                setReference(favorite.workKey, it)
            }
        }
    }
    pending?.let { plan ->
        AlertDialog(onDismissRequest = { pending = null }, title = { Text("生成缺失条目") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("服务商：${plan.endpoint.name}\n模型：${plan.endpoint.model}")
                for ((favorite, sample) in plan.items) {
                    Text("《${favorite.storyName()}》：${sample.getOrNull()?.text?.length ?: 0} 字符" +
                        if (sample.isFailure) "（本地正文不可用，不发送）" else "")
                }
                Text("总字符数：${plan.items.sumOf { it.second.getOrNull()?.text?.length ?: 0 }}")
                Text("将覆盖已有条目的人工修改。")
            }
        }, confirmButton = {
            TextButton(onClick = {
                pending = null
                actions.run {
                    batchSize = plan.items.size
                    stop = false
                    try {
                        generation.generateMissingProfiles(plan.items, { stop }, { progress = it }) {
                            app.aiClient.complete(use, plan.endpoint, it)
                        }
                    } finally {
                        batchSize = 0
                        progress = 0
                    }
                }
            }) { Text("确认生成") }
        }, dismissButton = { TextButton(onClick = { pending = null }) { Text("取消") } })
    }
    single?.let { plan ->
        val (favorite, prepared) = plan.items.single()
        val sample = prepared.getOrThrow()
        StoryPreview("分析《${favorite.storyName()}》",
            "服务商：${plan.endpoint.name}\n模型：${plan.endpoint.model}\n" +
                "将发送作品名称和以下正文样本，并覆盖已有条目的人工修改。\n\n${sample.text}",
            actions, onDismiss = { single = null }, onConfirm = {
                actions.run {
                    generation.analyzeStyle(favorite.workKey, favorite.storyName(), sample) {
                        app.aiClient.complete(use, plan.endpoint, it)
                    }
                    single = null
                }
            })
    }
    editing?.let { entry ->
        val tagLines = tagsText.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
        val tagsValid = tagLines.size <= 8 && tagLines.all { InterestProfile.manualInput(it) != null }
        val tags = InterestProfile.clean(tagsText.lineSequence().asIterable())
        AlertDialog(onDismissRequest = { if (!actions.busy) editing = null }, title = { Text("编辑知识库条目") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StoryField(entry.summary, { editing = entry.copy(summary = it) }, "摘要")
                    StoryField(tagsText, { tagsText = it }, "标签（每行一个）")
                    Text("每行一个，最多 8 个，每个不超过 12 个字",
                        color = if (tagsValid) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
                    StoryField(entry.style, { editing = entry.copy(style = it) }, "文风")
                    StoryField(entry.pacing, { editing = entry.copy(pacing = it) }, "叙事节奏")
                    StoryFeedback(actions)
                }
            },
            confirmButton = {
                TextButton(enabled = entry.summary.isNotBlank() && entry.summary.codePointCount(0, entry.summary.length) <= 300 &&
                    tagsValid && entry.style.isNotBlank() && entry.pacing.isNotBlank() && !actions.busy, onClick = {
                    actions.run {
                        dao.saveProfile(entry.copy(tags = JSONArray(tags).toString(), updatedAt = System.currentTimeMillis()))
                        editing = null
                    }
                }) { Text("保存") }
            },
            dismissButton = { TextButton(enabled = !actions.busy, onClick = { editing = null }) { Text("取消") } })
    }
}
