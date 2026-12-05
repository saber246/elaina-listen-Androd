package com.elainalisten.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elainalisten.ElainaApplication
import com.elainalisten.R
import com.elainalisten.ai.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun CreativePage(onSettings: () -> Unit) {
    val app = LocalContext.current.applicationContext as ElainaApplication
    val dao = app.database.creative()
    val projects by remember(dao) { dao.projects() }.collectAsStateWithLifecycle(emptyList())
    val outlines = app.database.outlines()
    val planned by remember(outlines) { outlines.projects() }.collectAsStateWithLifecycle(emptyList())
    var opened by remember { mutableStateOf<CreativeProject?>(null) }
    var openedOutline by remember { mutableStateOf<OutlineProject?>(null) }
    val current = opened
    val outline = openedOutline
    if (current != null) {
        key(current.id) { ContinuationEditor(app, current, onClose = { opened = null }, onSettings) }
    } else if (outline != null) {
        key(outline.id) { OutlinePage(app, outline, onClose = { openedOutline = null }) }
    } else {
        PageColumn {
            Button(onClick = { opened = CreativeProject() }) { Text(stringResource(R.string.ai_continue)) }
            Button(onClick = { openedOutline = OutlineProject() }) { Text("从大纲开始") }
            TextButton(onClick = onSettings) { Text(stringResource(R.string.ai_settings)) }
            Text("最近项目", style = MaterialTheme.typography.titleMedium)
            if (projects.isEmpty() && planned.isEmpty()) Text("还没有本机项目。")
            val recent = projects.map { Triple(it.updatedAt, it.title.ifBlank { "未命名草稿" }, { opened = it }) } +
                planned.map { Triple(it.updatedAt, it.title.ifBlank { "未命名大纲" }, { openedOutline = it }) }
            recent.sortedByDescending { it.first }.forEach { (_, title, open) ->
                TextButton(onClick = open) { Text(title) }
            }
        }
    }
}

@Composable
private fun ContinuationEditor(
    app: ElainaApplication,
    project: CreativeProject,
    onClose: () -> Unit,
    onSettings: () -> Unit,
) {
    var title by remember { mutableStateOf(project.title) }
    var draft by remember { mutableStateOf(TextFieldValue(project.body, TextRange(project.body.length))) }
    var direction by remember { mutableStateOf("") }
    var preview by remember { mutableStateOf<ContinuationPreview?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val enabled by app.aiSettings.enabled.collectAsStateWithLifecycle()
    val endpoint = app.aiSettings.endpoint(AiUse.Writing)
    val dao = app.database.creative()

    fun generate(request: Continuation, destination: AiEndpoint) {
        busy = true
        status = ""
        scope.launch {
            try {
                preview = ContinuationPreview(request, destination, app.aiClient.complete(AiUse.Writing, destination, request.prompt()))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: AiFailure) {
                status = failure.description
            } finally {
                busy = false
            }
        }
    }

    fun save(body: String, separate: Boolean, afterSave: () -> Unit = {}) {
        val name = title.trim()
        busy = true
        scope.launch {
            try {
                val saved = if (separate) CreativeProject(title = "${name.ifBlank { "未命名草稿" }} · 续写", body = body)
                else project.copy(title = name, body = body, updatedAt = System.currentTimeMillis())
                dao.save(saved)
                afterSave()
                status = if (separate) "已另存为本机草稿。" else "已保存到本机。"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status = "保存失败，编辑内容仍保留在此页。"
            } finally {
                busy = false
            }
        }
    }

    androidx.activity.compose.BackHandler(!busy) { onClose() }
    PageColumn {
        TextButton(onClick = onClose, enabled = !busy) { Text("返回最近项目") }
        OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("标题") },
            singleLine = true, enabled = !busy)
        OutlinedTextField(draft, { draft = it }, Modifier.fillMaxWidth(), label = { Text("草稿正文") },
            minLines = 5, maxLines = 14, enabled = !busy)
        OutlinedTextField(direction, { direction = it.take(1_000) }, Modifier.fillMaxWidth(),
            label = { Text("这段要发生什么（可选）") }, maxLines = 4, enabled = !busy)
        Text("生成时将本段要求、插入点前最多 4000 字符和后最多 800 字符发送给 ${endpoint.name}。")
        if (!enabled) TextButton(onClick = onSettings) { Text("开启 AI 并配置服务") }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { generate(Continuation(draft.text, draft.selection.start, direction), endpoint) },
                enabled = enabled && !busy && draft.text.isNotBlank()) { Text("从光标处续写") }
            Button(onClick = { generate(Continuation(draft.text, draft.text.length, direction), endpoint) },
                enabled = enabled && !busy && draft.text.isNotBlank()) { Text("从章末续写") }
            TextButton(onClick = { save(draft.text, false) }, enabled = !busy && draft.text.isNotBlank()) {
                Text("保存草稿")
            }
        }
        if (busy) Text("处理中…")
        if (status.isNotBlank()) Text(status)
    }
    preview?.let { candidate ->
        AlertDialog(
            onDismissRequest = { if (!busy) preview = null },
            title = { Text("续写预览") },
            text = {
                androidx.compose.foundation.layout.Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(candidate.text)
                    if (status.isNotBlank()) Text(status)
                    TextButton(onClick = { generate(candidate.request, candidate.endpoint) }, enabled = !busy && enabled) {
                        Text("重试")
                    }
                    TextButton(onClick = { save(candidate.request.insert(candidate.text), true) { preview = null } },
                        enabled = !busy) { Text("另存为草稿") }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val merged = candidate.request.insert(candidate.text)
                    save(merged, false) {
                        draft = TextFieldValue(merged, TextRange(merged.length))
                        preview = null
                    }
                }, enabled = !busy && draft.text == candidate.request.original) { Text("确认插入") }
            },
            dismissButton = { TextButton(onClick = { preview = null }, enabled = !busy) { Text("关闭") } },
        )
    }
}

private data class ContinuationPreview(val request: Continuation, val endpoint: AiEndpoint, val text: String)
