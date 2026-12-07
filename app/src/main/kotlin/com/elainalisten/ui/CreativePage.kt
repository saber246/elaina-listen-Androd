package com.elainalisten.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import com.elainalisten.R
import com.elainalisten.ai.*
import kotlinx.coroutines.*

@Composable
internal fun CreativePage(
    onSettings: () -> Unit,
    createRequest: Boolean,
    onCreateConsumed: () -> Unit,
    onEditorStateChanged: (Boolean) -> Unit,
) {
    val app = LocalContext.current.applicationContext as ElainaApplication
    val dao = app.database.stories()
    val generation = app.storyGeneration
    val enabled by app.aiSettings.enabled.collectAsStateWithLifecycle()
    val stories by remember(dao) { dao.stories() }.collectAsStateWithLifecycle(emptyList())
    var creating by rememberSaveable { mutableStateOf(false) }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    var chapterId by rememberSaveable { mutableStateOf<String?>(null) }
    var outline by rememberSaveable { mutableStateOf(false) }
    var rename by remember { mutableStateOf<StoryWork?>(null) }
    var remove by remember { mutableStateOf<StoryWork?>(null) }
    var name by remember { mutableStateOf("") }
    val actions = rememberStoryActions()

    SideEffect { onEditorStateChanged(creating || opened != null) }
    LaunchedEffect(createRequest) {
        if (createRequest) {
            creating = true
            onCreateConsumed()
        }
    }
    fun closeWork() {
        opened = null
        chapterId = null
        outline = false
    }
    BackHandler(creating || opened != null) {
        when {
            creating -> creating = false
            outline -> outline = false
            else -> closeWork()
        }
    }

    if (creating) {
        StoryReferencePicker(dao, generation, enabled, onSettings, { creating = false }) {
            opened = it
            creating = false
        }
        return
    }
    if (opened != null) {
        val story = stories.firstOrNull { it.work.id == opened } ?: return
        val chapter = story.chapters.firstOrNull { it.id == chapterId }
        key(story.work.id) {
            when {
                chapter != null -> key(chapter.id) {
                    StoryChapterPage(dao, generation, story, chapter, enabled) { chapterId = null }
                }
                story.work.stage == StoryStage.Draft.name -> StoryDraftPage(dao, generation, story, enabled, ::closeWork)
                outline || story.work.stage == StoryStage.Outline.name ->
                    StoryOutlinePage(dao, generation, story, enabled, {
                        if (story.work.stage == StoryStage.Outline.name) closeWork() else outline = false
                    }) { outline = false }
                else -> StoryGenerationPage(generation, story, enabled, ::closeWork, { outline = true }) { chapterId = it }
            }
        }
        return
    }

    val date = remember { java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT) }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (stories.isEmpty()) item { Text("还没有创作作品") }
        if (actions.error != null) item { StoryFeedback(actions) }
        items(stories, key = { it.work.id }) { story ->
            Card(onClick = { opened = story.work.id }, modifier = Modifier.fillMaxWidth(), colors = filledCardColors()) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(story.work.title, style = MaterialTheme.typography.titleMedium)
                        Text(StoryStage.valueOf(story.work.stage).label)
                        Text("${story.chapters.count { it.body.isNotBlank() || it.manual }} / ${story.chapters.size} 章 · 实际 ${story.words} 字")
                        Text(date.format(java.util.Date(story.work.updatedAt)), style = MaterialTheme.typography.bodySmall)
                    }
                    LibraryCardMenu("creative-menu-" + story.work.id,
                        LibraryMenuAction(R.string.creative_rename) { name = story.work.title; rename = story.work },
                        LibraryMenuAction(R.string.creative_delete) { remove = story.work }, enabled = !actions.busy)
                }
            }
        }
    }
    rename?.let { work ->
        AlertDialog(onDismissRequest = { rename = null }, title = { Text("重命名") },
            text = { StoryField(name, { name = it }, "作品名称") },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = {
                actions.run { dao.edit(work.id) { it.copy(work = it.work.copy(title = name.trim())) }; rename = null }
            }) { Text("保存") } },
            dismissButton = { TextButton(onClick = { rename = null }) { Text("取消") } })
    }
    remove?.let { work ->
        ConfirmRemoval(R.string.creative_delete, "删除《${work.title}》将同时删除其人物、大纲和全部章节正文。", {
            remove = null
        }) {
            remove = null
            generation.cancel(work.id)
            actions.run { dao.delete(work.id) }
        }
    }
}

internal class StoryActions(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    private var job: Job? = null

    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        job = scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                error = storyError(failure)
            } finally {
                busy = false
            }
        }
    }

    fun cancel() { job?.cancel() }
}

@Composable
internal fun rememberStoryActions(): StoryActions {
    val scope = rememberCoroutineScope()
    return remember(scope) { StoryActions(scope) }
}

@Composable
internal fun StoryFeedback(actions: StoryActions) {
    actions.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    if (actions.busy) Row(verticalAlignment = Alignment.CenterVertically) {
        Text("正在处理…")
        TextButton(onClick = actions::cancel) { Text("取消") }
    }
}

@Composable
internal fun StoryHeader(title: String, onBack: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onBack) { Text("返回") }
        Text(title, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
internal fun StoryField(value: String, change: (String) -> Unit, label: String) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), label = { Text(label) })
}

@Composable
internal fun StoryScroll(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

@Composable
internal fun StoryPreview(
    title: String,
    text: String,
    actions: StoryActions,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onRetry: (() -> Unit)? = null,
    valid: Boolean = true,
) {
    AlertDialog(onDismissRequest = { if (!actions.busy) onDismiss() }, title = { Text(title) },
        text = {
            Column {
                Text(text, Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()))
                StoryFeedback(actions)
            }
        },
        confirmButton = { TextButton(onClick = onConfirm, enabled = valid && !actions.busy) { Text("确认写入") } },
        dismissButton = {
            Row {
                if (onRetry != null) TextButton(onClick = onRetry, enabled = !actions.busy) { Text("重试") }
                TextButton(onClick = onDismiss, enabled = !actions.busy) { Text("取消") }
            }
        })
}
