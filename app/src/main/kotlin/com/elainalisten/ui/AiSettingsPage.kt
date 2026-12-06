package com.elainalisten.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elainalisten.ElainaApplication
import com.elainalisten.ai.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AiSettingsPage() {
    val app = LocalContext.current.applicationContext as ElainaApplication
    val enabled by app.aiSettings.enabled.collectAsStateWithLifecycle()
    PageColumn {
        Switch(checked = enabled, onCheckedChange = app.aiSettings::enable)
        Text(if (enabled) "AI 已开启" else "AI 已关闭")
        HelpButton("写作和翻译使用各自配置的托管服务，服务商可能按用量计费。测试连接仅发送固定问候。")
        AiEndpointForm(app, AiUse.Writing)
        AiEndpointForm(app, AiUse.Translation)
    }
}

@Composable
private fun AiEndpointForm(app: ElainaApplication, use: AiUse) {
    val settings = app.aiSettings
    var saved by remember { mutableStateOf(settings.endpoint(use)) }
    var name by remember { mutableStateOf(saved.name) }
    var address by remember { mutableStateOf(saved.url) }
    var model by remember { mutableStateOf(saved.model) }
    var secret by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val enabled by settings.enabled.collectAsStateWithLifecycle()
    val endpoint = AiEndpoint(name.trim(), address.trim(), model.trim())

    fun save(clear: Boolean) {
        val entered = secret.trim()
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { settings.save(use, endpoint, if (clear) "" else entered, clear) }
                saved = endpoint
                secret = ""
                status = if (clear) "已移除 Key。" else "已保存设置。"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                status = "设置保存失败，请检查地址、模型和 Key。"
            } finally {
                busy = false
            }
        }
    }

    Card(Modifier.fillMaxWidth(), colors = filledCardColors()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(use.label, style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("服务商名称") },
                singleLine = true, enabled = !busy)
            OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(),
                label = { Text("HTTPS Chat Completions 地址") }, singleLine = true, enabled = !busy)
            OutlinedTextField(model, { model = it }, Modifier.fillMaxWidth(), label = { Text("模型") },
                singleLine = true, enabled = !busy)
            if (endpoint.isDeepSeek) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val models = if (use == AiUse.Writing) listOf("deepseek-flash", "deepseek-v4-pro") else listOf("deepseek-flash")
                    models.forEach { option ->
                        FilterChip(model == option, { model = option }, label = { Text(option) }, enabled = !busy)
                    }
                }
            }
            OutlinedTextField(secret, { secret = it }, Modifier.fillMaxWidth(),
                label = { Text("API Key（留空保留原地址的 Key）") },
                singleLine = true, enabled = !busy, visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { save(false) }, enabled = !busy && endpoint.valid()) { Text("保存") }
                TextButton(onClick = { save(true) }, enabled = !busy && endpoint == saved) { Text("移除 Key") }
                TextButton(onClick = {
                    busy = true
                    scope.launch {
                        try {
                            app.aiClient.test(use, saved)
                            status = "连接成功。"
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: AiFailure) {
                            status = error.description
                        } finally {
                            busy = false
                        }
                    }
                }, enabled = enabled && !busy && endpoint == saved && secret.isBlank()) { Text("测试连接") }
            }
            if (status.isNotBlank()) Text(status)
        }
    }
}
