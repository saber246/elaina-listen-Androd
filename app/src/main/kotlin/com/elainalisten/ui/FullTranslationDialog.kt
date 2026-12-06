package com.elainalisten.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elainalisten.ElainaApplication
import com.elainalisten.R
import com.elainalisten.ai.AiFailure
import com.elainalisten.ai.AiUse
import com.elainalisten.ai.FullTranslationPlan
import com.elainalisten.ai.FullTranslationState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@Composable
internal fun FullTranslationDialog(
    app: ElainaApplication,
    plan: FullTranslationPlan,
    state: FullTranslationState?,
    @StringRes title: Int,
    onClose: () -> Unit,
) {
    val endpoint = remember(plan) { app.aiSettings.endpoint(AiUse.Translation) }
    val enabled by app.aiSettings.enabled.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var confirmed by remember(plan) { mutableStateOf(false) }
    var tried by remember(plan) { mutableStateOf(false) }
    var request by remember(plan) { mutableStateOf<Job?>(null) }
    var problem by remember(plan) { mutableStateOf<String?>(null) }
    val storageError = stringResource(R.string.full_translation_storage_error)
    val cancelled = stringResource(R.string.full_translation_cancelled)
    val busy = request != null
    val total = plan.paragraphs.size
    val done = state?.done ?: 0
    val complete = state?.complete == true
    val chapter = plan.chapter?.let { plan.article.chapters[it].title }
    AlertDialog(
        onDismissRequest = { if (busy) request?.cancel() else onClose() },
        title = { Text(stringResource(title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(plan.article.title, style = MaterialTheme.typography.titleMedium)
                Text(if (chapter == null) stringResource(R.string.full_translation_scope_work, total)
                    else stringResource(R.string.full_translation_scope_chapter, chapter, total))
                Text(stringResource(R.string.full_translation_provider,
                    endpoint.name, endpoint.url.toHttpUrlOrNull()?.host.orEmpty(), endpoint.model))
                Text(stringResource(R.string.full_translation_disclosure))
                if (state?.stale == true && !complete) Text(stringResource(R.string.full_translation_stale))
                if (plan.restricted) Text(stringResource(R.string.full_translation_restricted))
                if (!enabled && !complete) Text(stringResource(R.string.full_translation_disabled))
                if (!complete) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(confirmed, { confirmed = it }, enabled = !busy)
                        Text(stringResource(R.string.full_translation_terms))
                    }
                }
                if (busy || tried || done > 0) {
                    Text(stringResource(R.string.full_translation_progress, done, total))
                    if (total > 0) LinearProgressIndicator(progress = { done.toFloat() / total }, Modifier.fillMaxWidth())
                    val fragments = state?.fragments ?: 0
                    if (!complete && fragments > 0) Text(stringResource(R.string.full_translation_fragments, fragments))
                }
                problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (complete) {
                TextButton(onClick = onClose) { Text(stringResource(R.string.dismiss)) }
            } else {
                Button(enabled = enabled && confirmed && !busy && state != null && total > 0 && !plan.restricted,
                    modifier = Modifier.testTag("send-full-translation"),
                    onClick = {
                        tried = true
                        problem = null
                        request = scope.launch {
                            try {
                                app.fullTranslations.translate(plan, endpoint)
                            } catch (failure: CancellationException) {
                                problem = cancelled
                                throw failure
                            } catch (failure: AiFailure) {
                                problem = failure.description
                            } catch (_: Exception) {
                                problem = storageError
                            } finally {
                                request = null
                            }
                        }
                    }) {
                    Text(stringResource(if (tried || done > 0) R.string.full_translation_retry else R.string.full_translation_send))
                }
            }
        },
        dismissButton = {
            if (!complete) TextButton(onClick = { if (busy) request?.cancel() else onClose() }) {
                Text(stringResource(if (busy) R.string.full_translation_cancel else R.string.dismiss))
            }
        },
    )
}
