package com.elainalisten.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elainalisten.ElainaApplication
import com.elainalisten.ai.*
import com.elainalisten.article.ReadableArticle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class TranslationTarget(
    val workId: String,
    val chapter: Int,
    val paragraph: Int,
    val text: String,
    val onlyParagraph: Boolean,
    val initialSelection: TextRange = TextRange.Zero,
)

@Composable
internal fun TranslationDialog(
    app: ElainaApplication,
    article: ReadableArticle,
    target: TranslationTarget,
    onClose: () -> Unit,
    translate: suspend (AiEndpoint, AiPrompt) -> String = { endpoint, prompt ->
        app.aiClient.complete(AiUse.Translation, endpoint, prompt)
    },
) {
    val enabled by app.aiSettings.enabled.collectAsStateWithLifecycle()
    val use = AiUse.Translation
    val endpoint = remember { app.aiSettings.endpoint(use) }
    val restricted = remember(article) { translationRestricted(article) }
    var field by remember { mutableStateOf(TextFieldValue(target.text, target.initialSelection)) }
    var reviewed by remember { mutableStateOf<String?>(null) }
    var conditionsConfirmed by remember { mutableStateOf(false) }
    var translated by remember { mutableStateOf<SavedTranslation?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val selected = translationSelection(target.text, field.selection.start, field.selection.end, target.onlyParagraph)
    val original = reviewed
    val result = translated
    if (result != null) {
        TranslationComparison(result.original, result.translation, onClose = { if (!busy) onClose() },
            onSave = {
                busy = true
                scope.launch {
                    try {
                        app.database.translations().save(result)
                        onClose()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        status = "译文保存失败，可以重试。"
                    } finally {
                        busy = false
                    }
                }
            }, busy = busy, status = status)
        return
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (original == null) "选择要翻译的文字" else "确认发送选段") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (original == null) {
                    OutlinedTextField(field, { field = field.copy(selection = it.selection) },
                        Modifier.fillMaxWidth().testTag("translation-selection"),
                        readOnly = true, minLines = 3, maxLines = 8)
                    Text("在文字上长按，再拖动选区。每次最多 $translationLimit 字符，仅可发送作品的一部分。")
                    if (!enabled) Text("AI 已关闭。请在「AI 服务设置」开启并配置翻译接口。")
                    if (restricted) Text("这部作品标有 R-18 或 R-18G。当前没有已核实允许处理此类内容的接口。")
                } else {
                    Text("${endpoint.name} · ${endpoint.url.toHttpUrlOrNull()?.host.orEmpty()} · ${endpoint.model}")
                    Text("以下是将发送的全部原文。服务商可能按用量计费。")
                    Text(original, Modifier.testTag("translation-send-text"))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(conditionsConfirmed, { conditionsConfirmed = it }, enabled = !busy,
                            modifier = Modifier.testTag("translation-terms"))
                        Text("我确认服务条款允许发送这段选文")
                    }
                }
                if (busy) Text("正在翻译…")
                if (status.isNotBlank()) Text(status, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            if (original == null) {
                Button(onClick = { reviewed = selected },
                    enabled = selected != null && enabled && !restricted) { Text("预览发送内容") }
            } else {
                Button(onClick = {
                    busy = true
                    status = ""
                    scope.launch {
                        try {
                            val text = translate(endpoint, translationPrompt(original))
                            translated = SavedTranslation(target.workId, target.chapter, target.paragraph,
                                original, text, endpoint.name, endpoint.model)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: AiFailure) {
                            status = failure.description
                        } finally {
                            busy = false
                        }
                    }
                }, enabled = enabled && conditionsConfirmed && !restricted && !busy,
                    modifier = Modifier.testTag("translation-send")) { Text("确认翻译") }
            }
        },
        dismissButton = {
            TextButton(onClick = {
                if (original != null && !busy) {
                    reviewed = null
                    conditionsConfirmed = false
                    status = ""
                } else onClose()
            }) { Text(if (original != null && !busy) "重新选择" else "取消") }
        },
    )
}

@Composable
internal fun SavedTranslationsEntry(saved: List<SavedTranslation>, onSelect: (SavedTranslation) -> Unit) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text("已保存译文（${saved.size}）") }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text("已保存译文") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                saved.forEach { item ->
                    TextButton(onClick = { open = false; onSelect(item) }) {
                        Text("第 ${item.chapter + 1} 章 · ${item.original.take(36)}")
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text("关闭") } },
    )
}

@Composable
internal fun TranslationComparison(
    original: String,
    translation: String,
    onClose: () -> Unit,
    onSave: (() -> Unit)? = null,
    busy: Boolean = false,
    status: String = "",
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("原文与简体中文译文") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("原文", style = MaterialTheme.typography.titleSmall)
                Text(original)
                Text("译文", style = MaterialTheme.typography.titleSmall)
                Text(translation)
                if (status.isNotBlank()) Text(status)
            }
        },
        confirmButton = {
            if (onSave != null) Button(onClick = onSave, enabled = !busy) { Text("保存译文") }
            else TextButton(onClick = onClose) { Text("关闭") }
        },
        dismissButton = if (onSave == null) null else {
            { TextButton(onClick = onClose, enabled = !busy) { Text("关闭") } }
        },
    )
}
