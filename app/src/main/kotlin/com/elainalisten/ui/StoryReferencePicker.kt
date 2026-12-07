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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elainalisten.ai.*
import com.elainalisten.data.FavoriteWork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    val favorites by remember(dao) { dao.references() }.collectAsStateWithLifecycle(emptyList())
    val profiles by remember(dao) { dao.profiles() }.collectAsStateWithLifecycle(emptyList())
    val actions = rememberStoryActions()
    var selectedTags by rememberSaveable { mutableStateOf<ArrayList<String>?>(null) }
    var notes by rememberSaveable { mutableStateOf("") }
    var picker by rememberSaveable { mutableStateOf(false) }
    val dimensions = remember { mutableStateMapOf<String, Int>() }
    val validTags = tags.orEmpty().map { it.tag }
    LaunchedEffect(tags) {
        if (tags != null && selectedTags == null) selectedTags = ArrayList(validTags.take(6))
    }
    val selected = selectedTags.orEmpty().filter { it in validTags }
    val selectedReferences = favorites.mapNotNull { favorite ->
        val mask = dimensions[favorite.workKey] ?: return@mapNotNull null
        val profile = profiles.firstOrNull { it.workKey == favorite.workKey } ?: return@mapNotNull null
        JSONObject().put("name", favorite.storyName()).apply {
            if (mask and 1 != 0) put("style", profile.style)
            if (mask and 2 != 0) put("pacing", profile.pacing)
        }
    }
    if (picker) {
        BackHandler { picker = false }
        FavoriteStylePicker(dao, generation, enabled, favorites, profiles, dimensions) { picker = false }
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
            Text("喜欢作品参考（已选 ${selectedReferences.size} 部）")
        }
        StoryField(notes, { notes = it }, "补充要求（视角、感情线、结局、雷点等）")
        Text("生成时向 AI 写作服务发送所选标签、补充要求，以及所选喜欢作品的名称和勾选的风格档案。")
        if (!enabled) TextButton(onClick = onSettings) { Text("前往 AI 设置") }
        StoryFeedback(actions)
        Button(enabled = enabled && selected.isNotEmpty() && !actions.busy, onClick = {
            val basis = JSONObject().put("tags", JSONArray(selected)).put("references", JSONArray(selectedReferences))
                .put("requirements", notes.trim()).toString()
            actions.run { onCreated(generation.createDraft(basis)) }
        }) { Text("AI 生成故事草稿") }
    }
}

private fun FavoriteWork.storyName() = bookmark.displayName ?: bookmark.title

@Composable
internal fun StoryCheck(label: String, checked: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, change, enabled = enabled)
        Text(label)
    }
}

@Composable
private fun FavoriteStylePicker(
    dao: StoryDao,
    generation: StoryGenerationController,
    enabled: Boolean,
    favorites: List<FavoriteWork>,
    profiles: List<FavoriteStyleProfile>,
    dimensions: MutableMap<String, Int>,
    onBack: () -> Unit,
) {
    val actions = rememberStoryActions()
    var pending by remember { mutableStateOf<Pair<FavoriteWork, StyleSample>?>(null) }
    var editing by remember { mutableStateOf<FavoriteStyleProfile?>(null) }
    StoryScroll {
        StoryHeader("喜欢作品参考", onBack)
        if (favorites.isEmpty()) Text("喜欢页暂无作品。")
        StoryFeedback(actions)
        for (favorite in favorites) key(favorite.workKey) {
            val profile = profiles.firstOrNull { it.workKey == favorite.workKey }
            val currentHash by produceState<String?>(null, favorite.bookmark.article, profile?.sourceHash) {
                if (!profile?.sourceHash.isNullOrEmpty()) value = withContext(Dispatchers.Default) {
                    runCatching { styleSample(favorite).hash }.getOrDefault("")
                }
            }
            val outdated = currentHash != null && currentHash != profile?.sourceHash
            val mask = dimensions[favorite.workKey] ?: 0
            HorizontalDivider()
            Text(favorite.storyName(), style = MaterialTheme.typography.titleMedium)
            Text(when {
                profile == null -> "未生成风格档案"
                outdated -> "风格档案可能已过期"
                else -> "已有风格档案"
            })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(enabled = enabled && !actions.busy, onClick = {
                    actions.run {
                        val sample = withContext(Dispatchers.Default) { styleSample(favorite) }
                        pending = favorite to sample
                    }
                }) { Text(if (profile == null) "生成风格档案" else "重新生成") }
                if (profile != null) TextButton(onClick = { editing = profile }) { Text("查看及编辑") }
            }
            if (profile != null) {
                StoryCheck("参考此作品", mask != 0) {
                    if (it) dimensions[favorite.workKey] = 3 else dimensions.remove(favorite.workKey)
                }
                if (mask != 0) {
                    StoryCheck("文风", mask and 1 != 0, mask != 1) { dimensions[favorite.workKey] = mask xor 1 }
                    StoryCheck("叙事节奏", mask and 2 != 0, mask != 2) { dimensions[favorite.workKey] = mask xor 2 }
                }
            }
        }
    }
    pending?.let { (favorite, sample) ->
        StoryPreview("分析《${favorite.storyName()}》",
            "向 AI 写作服务发送作品名称以及以下本地正文样本（短文为全文，长文取开头、中部、结尾，最多 12000 字符）：\n\n${sample.text}",
            actions, onDismiss = { pending = null }, onConfirm = {
                actions.run {
                    generation.analyzeStyle(favorite.workKey, favorite.storyName(), sample)
                    pending = null
                }
            })
    }
    editing?.let { profile ->
        AlertDialog(onDismissRequest = { if (!actions.busy) editing = null }, title = { Text("编辑风格档案") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    StoryField(profile.style, { editing = profile.copy(style = it) }, "文风")
                    StoryField(profile.pacing, { editing = profile.copy(pacing = it) }, "叙事节奏")
                    StoryFeedback(actions)
                }
            },
            confirmButton = {
                TextButton(enabled = profile.style.isNotBlank() && profile.pacing.isNotBlank() && !actions.busy, onClick = {
                    actions.run { dao.saveProfile(profile.copy(updatedAt = System.currentTimeMillis())); editing = null }
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("取消") } })
    }
}
