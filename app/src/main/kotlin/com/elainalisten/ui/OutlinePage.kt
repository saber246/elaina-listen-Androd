package com.elainalisten.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.elainalisten.R
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elainalisten.ElainaApplication
import com.elainalisten.ai.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun OutlinePage(
    app: ElainaApplication,
    initial: OutlineProject,
    onClose: () -> Unit,
) {
    val dao = app.database.outlines()
    var project by remember { mutableStateOf(initial) }
    var chapterCount by remember { mutableStateOf("3") }
    var status by remember { mutableStateOf("") }
    var job by remember { mutableStateOf<Job?>(null) }
    var reading by remember { mutableStateOf<OutlineChapter?>(null) }
    val chapterFlow = remember(initial.id) { dao.chapters(initial.id) }
    val chapters by chapterFlow.collectAsStateWithLifecycle(emptyList())
    val enabled by app.aiSettings.enabled.collectAsStateWithLifecycle()
    val endpoint = app.aiSettings.endpoint(AiUse.Writing)
    val scope = rememberCoroutineScope()
    val busy = job != null
    val context = LocalContext.current

    fun run(work: suspend () -> Unit) {
        status = ""
        job = scope.launch {
            try {
                work()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: AiFailure) {
                status = failure.description
            } catch (_: Exception) {
                status = context.getString(R.string.outline_update_failed)
            } finally {
                job = null
            }
        }
    }

    fun writeChapters(retryOnly: Boolean) {
        val confirmed = project
        run {
            val saved = dao.readChapters(confirmed.id)
            val first = saved.indexOfFirst { it.body == null }
            if (first < 0) return@run
            var previous = saved.getOrNull(first - 1)
            for (chapter in saved.drop(first)) {
                if (chapter.body != null) {
                    previous = chapter
                    continue
                }
                status = context.getString(R.string.outline_writing, chapter.number + 1)
                val result = try {
                    parseChapter(app.aiClient.complete(AiUse.Writing, endpoint, chapterPrompt(confirmed, chapter, previous)))
                } catch (failure: AiFailure) {
                    dao.fail(confirmed.id, chapter.number, failure.description)
                    throw failure
                }
                val (body, summary) = result
                check(dao.complete(confirmed.id, chapter.number, body, summary) == 1)
                dao.touch(confirmed.id, System.currentTimeMillis())
                previous = chapter.copy(body = body, summary = summary)
                if (retryOnly) break
            }
            status = if (retryOnly) context.getString(R.string.outline_chapter_saved) else context.getString(R.string.outline_all_saved)
        }
    }

    BackHandler { if (busy) job?.cancel() else onClose() }
    PageColumn {
        TextButton(onClick = onClose, enabled = !busy) { Text(stringResource(R.string.outline_back)) }
        if (!project.confirmed) {
            OutlinedTextField(project.title, { project = project.copy(title = it.take(200)) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.outline_title)) }, singleLine = true, enabled = !busy)
            OutlinedTextField(project.premise, { project = project.copy(premise = it.take(4_000)) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.outline_premise)) }, maxLines = 6, enabled = !busy)
            OutlinedTextField(chapterCount, { chapterCount = it.filter(Char::isDigit).take(2) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.outline_count)) }, singleLine = true, enabled = !busy)
            val count = chapterCount.toIntOrNull()?.takeIf { it in 1..12 }
            Text(stringResource(R.string.outline_data_scope, endpoint.name))
            Button(onClick = {
                val input = project
                run {
                    val (characters, plan) = parseOutline(
                        app.aiClient.complete(AiUse.Writing, endpoint, outlinePrompt(input.title, input.premise, checkNotNull(count))),
                        checkNotNull(count),
                    )
                    val draft = input.copy(characters = characters, plan = plan)
                    dao.saveDraft(draft)
                    project = draft
                }
            }, enabled = enabled && !busy && project.title.isNotBlank() && project.premise.isNotBlank() && count != null) {
                Text(stringResource(R.string.outline_generate))
            }
            OutlinedTextField(project.characters, { project = project.copy(characters = it.take(4_000)) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.outline_characters)) }, minLines = 2, maxLines = 8, enabled = !busy)
            OutlinedTextField(project.plan, { project = project.copy(plan = it.take(7_212)) }, Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.outline_plan)) }, minLines = 3, maxLines = 10, enabled = !busy)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { val draft = project; run { dao.saveDraft(draft); status = context.getString(R.string.outline_draft_saved) } },
                    enabled = !busy && project.title.isNotBlank()) { Text(stringResource(R.string.outline_save)) }
                Button(onClick = {
                    val draft = project
                    run {
                        dao.confirm(draft)
                        project = checkNotNull(dao.find(draft.id))
                    }
                }, enabled = !busy && project.title.isNotBlank() && project.characters.isNotBlank() &&
                    project.chapterPlans().let { it.size in 1..12 && it.all { line -> line.length <= 600 } }) {
                    Text(stringResource(R.string.outline_confirm))
                }
            }
        } else {
            Text(project.title, style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.outline_characters), style = MaterialTheme.typography.titleMedium)
            Text(project.characters)
            val next = chapters.firstOrNull { it.body == null }
            if (next != null) {
                Text(stringResource(R.string.outline_chapter_scope, endpoint.name))
                Button(onClick = { writeChapters(retryOnly = next.failure != null) }, enabled = enabled && !busy) {
                    Text(if (next.failure != null) stringResource(R.string.outline_retry, next.number + 1) else stringResource(R.string.outline_continue, next.number + 1))
                }
            }
            chapters.forEach { chapter ->
                Card(Modifier.fillMaxWidth(), colors = filledCardColors()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.outline_chapter_plan, chapter.number + 1, chapter.plan), style = MaterialTheme.typography.titleMedium)
                        Text(if (chapter.body != null) stringResource(R.string.outline_complete) else chapter.failure ?: stringResource(R.string.outline_pending))
                        if (chapter.body != null) TextButton(onClick = { reading = chapter }) { Text(stringResource(R.string.outline_read)) }
                    }
                }
            }
        }
        if (busy) TextButton(onClick = { job?.cancel() }) { Text(stringResource(R.string.outline_cancel)) }
        if (status.isNotBlank()) Text(status)
    }

    reading?.let { chapter ->
        AlertDialog(
            onDismissRequest = { reading = null },
            title = { Text(stringResource(R.string.outline_chapter, chapter.number + 1)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(chapter.body.orEmpty())
                    Text(stringResource(R.string.outline_summary), style = MaterialTheme.typography.titleSmall)
                    Text(chapter.summary.orEmpty())
                }
            },
            confirmButton = { TextButton(onClick = { reading = null }) { Text(stringResource(R.string.outline_close)) } },
        )
    }
}
