package com.elainalisten.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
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

private data class CreativeListItem(
    val id: String,
    val title: String,
    val updatedAt: Long,
    val outline: Boolean,
    val open: () -> Unit,
    val rename: suspend (String) -> Unit,
    val delete: suspend () -> Unit,
)

@Composable
internal fun CreativePage(onSettings: () -> Unit) {
    val app = LocalContext.current.applicationContext as ElainaApplication
    val dao = app.database.creative()
    val projects by remember(dao) { dao.projects() }.collectAsStateWithLifecycle(emptyList())
    val outlines = app.database.outlines()
    val planned by remember(outlines) { outlines.projects() }.collectAsStateWithLifecycle(emptyList())
    var opened by remember { mutableStateOf<CreativeProject?>(null) }
    var openedOutline by remember { mutableStateOf<OutlineProject?>(null) }
    val scope = rememberCoroutineScope()
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<CreativeListItem?>(null) }
    var removing by remember { mutableStateOf<CreativeListItem?>(null) }
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }

    fun update(work: suspend () -> Unit) {
        busy = true
        failed = false
        scope.launch {
            try {
                work()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }

    val current = opened
    val outline = openedOutline
    if (current != null) {
        key(current.id) { ContinuationEditor(app, current, onClose = { opened = null }, onSettings) }
        return
    }
    if (outline != null) {
        key(outline.id) { OutlinePage(app, outline, onClose = { openedOutline = null }) }
        return
    }
    val recent = projects.map {
        CreativeListItem(it.id, it.title, it.updatedAt, false, { opened = it },
            { title -> dao.save(it.copy(title = title, updatedAt = System.currentTimeMillis())) },
            { dao.delete(it.id) })
    } + planned.map {
        CreativeListItem(it.id, it.title, it.updatedAt, true, { openedOutline = it },
            { title -> outlines.find(it.id)?.let { project ->
                outlines.store(project.copy(title = title, updatedAt = System.currentTimeMillis()))
            } },
            { outlines.delete(it.id) })
    }
    val date = remember { java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT) }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Box {
                    IconButton(onClick = { adding = true }, enabled = !busy) {
                        Icon(painterResource(R.drawable.ic_add), stringResource(R.string.creative_add))
                    }
                    DropdownMenu(adding, onDismissRequest = { adding = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.creative_new_draft)) }, onClick = {
                            adding = false
                            update { opened = CreativeProject().also { dao.save(it) } }
                        })
                        DropdownMenuItem(text = { Text(stringResource(R.string.creative_new_outline)) }, onClick = {
                            adding = false
                            update { openedOutline = OutlineProject().also { outlines.saveDraft(it) } }
                        })
                    }
                }
            }
        }
        if (recent.isEmpty()) item { Text(stringResource(R.string.creative_empty)) }
        if (failed) item { Text(stringResource(R.string.creative_update_failed), color = MaterialTheme.colorScheme.error) }
        items(recent.sortedByDescending { it.updatedAt }, key = { (if (it.outline) "outline-" else "draft-") + it.id }) { entry ->
            Card(onClick = entry.open, enabled = !busy, modifier = Modifier.fillMaxWidth(), colors = filledCardColors()) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(entry.title.ifBlank { stringResource(if (entry.outline) R.string.creative_unnamed_outline
                            else R.string.creative_unnamed_draft) }, style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(if (entry.outline) R.string.creative_type_outline else R.string.creative_type_draft),
                            style = MaterialTheme.typography.labelMedium)
                        Text(date.format(java.util.Date(entry.updatedAt)), style = MaterialTheme.typography.bodySmall)
                    }
                    LibraryCardMenu("creative-menu-" + entry.id,
                        LibraryMenuAction(R.string.creative_rename) { name = entry.title; editing = entry },
                        LibraryMenuAction(R.string.creative_delete) { removing = entry }, enabled = !busy)
                }
            }
        }
    }
    editing?.let { entry ->
        AlertDialog(onDismissRequest = { editing = null }, title = { Text(stringResource(R.string.creative_rename)) },
            text = { OutlinedTextField(name, { name = it.take(200) }, singleLine = true) },
            confirmButton = { TextButton(onClick = {
                val title = name.trim()
                editing = null
                update { entry.rename(title) }
            }) { Text(stringResource(R.string.creative_save)) } },
            dismissButton = { TextButton(onClick = { editing = null }) { Text(stringResource(R.string.dismiss)) } })
    }
    removing?.let { entry ->
        ConfirmRemoval(R.string.creative_delete, stringResource(if (entry.outline) R.string.creative_delete_outline
            else R.string.creative_delete_draft), onDismiss = { removing = null }) {
            removing = null
            update { entry.delete() }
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

    val context = LocalContext.current
    val unnamed = stringResource(R.string.creative_unnamed_draft)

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
                val saved = if (separate) CreativeProject(title = context.getString(R.string.creative_copy_title, name.ifBlank { unnamed }), body = body)
                else project.copy(title = name, body = body, updatedAt = System.currentTimeMillis())
                dao.save(saved)
                afterSave()
                status = if (separate) context.getString(R.string.creative_saved_separate) else context.getString(R.string.creative_saved_here)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status = context.getString(R.string.creative_save_failed)
            } finally {
                busy = false
            }
        }
    }

    androidx.activity.compose.BackHandler(!busy) { onClose() }
    PageColumn {
        TextButton(onClick = onClose, enabled = !busy) { Text(stringResource(R.string.creative_back)) }
        OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.creative_title)) },
            singleLine = true, enabled = !busy)
        OutlinedTextField(draft, { draft = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.creative_body)) },
            minLines = 5, maxLines = 14, enabled = !busy)
        OutlinedTextField(direction, { direction = it.take(1_000) }, Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.creative_direction)) }, maxLines = 4, enabled = !busy)
        var details by remember { mutableStateOf(false) }
        TextButton(onClick = { details = !details }) { Text(stringResource(R.string.creative_data_details)) }
        if (details) Text(stringResource(R.string.creative_data_scope, endpoint.name))
        if (!enabled) TextButton(onClick = onSettings) { Text(stringResource(R.string.creative_enable)) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { generate(Continuation(draft.text, draft.selection.start, direction), endpoint) },
                enabled = enabled && !busy && draft.text.isNotBlank()) { Text(stringResource(R.string.creative_cursor)) }
            Button(onClick = { generate(Continuation(draft.text, draft.text.length, direction), endpoint) },
                enabled = enabled && !busy && draft.text.isNotBlank()) { Text(stringResource(R.string.creative_end)) }
            TextButton(onClick = { save(draft.text, false) }, enabled = !busy && draft.text.isNotBlank()) {
                Text(stringResource(R.string.creative_save_draft))
            }
        }
        if (busy) Text(stringResource(R.string.creative_busy))
        if (status.isNotBlank()) Text(status)
    }
    preview?.let { candidate ->
        AlertDialog(
            onDismissRequest = { if (!busy) preview = null },
            title = { Text(stringResource(R.string.creative_preview)) },
            text = {
                androidx.compose.foundation.layout.Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(candidate.text)
                    if (status.isNotBlank()) Text(status)
                    TextButton(onClick = { generate(candidate.request, candidate.endpoint) }, enabled = !busy && enabled) {
                        Text(stringResource(R.string.creative_retry))
                    }
                    TextButton(onClick = { save(candidate.request.insert(candidate.text), true) { preview = null } },
                        enabled = !busy) { Text(stringResource(R.string.creative_copy)) }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val merged = candidate.request.insert(candidate.text)
                    save(merged, false) {
                        draft = TextFieldValue(merged, TextRange(merged.length))
                        preview = null
                    }
                }, enabled = !busy && draft.text == candidate.request.original) { Text(stringResource(R.string.creative_insert)) }
            },
            dismissButton = { TextButton(onClick = { preview = null }, enabled = !busy) { Text(stringResource(R.string.creative_close)) } },
        )
    }
}

private data class ContinuationPreview(val request: Continuation, val endpoint: AiEndpoint, val text: String)
