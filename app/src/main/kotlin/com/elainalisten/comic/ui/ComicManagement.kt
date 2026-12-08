package com.elainalisten.comic.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elainalisten.ElainaApplication
import com.elainalisten.comic.data.ComicReadingMode
import com.elainalisten.comic.data.ComicWork

@Composable
internal fun ComicManagement(app: ElainaApplication, onOpen: (String) -> Unit) {
    val works by app.comics.works.collectAsStateWithLifecycle(emptyList())
    val downloads by app.comics.downloads.collectAsStateWithLifecycle(emptyList())
    var mode by remember { mutableStateOf(app.defaultComicMode()) }
    var modeDialog by rememberSaveable { mutableStateOf(false) }
    var list by rememberSaveable { mutableIntStateOf(0) }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            TextButton(onClick = { modeDialog = true }) { Text("默认阅读方式 · ${mode.label}") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("书架", "喜欢", "下载").forEachIndexed { index, label ->
                    FilterChip(selected = list == index, onClick = { list = index }, label = { Text(label) })
                }
            }
        }
        val visible = when (list) {
            1 -> works.filter(ComicWork::liked)
            2 -> works.filter { work -> downloads.any { it.workId == work.id } }
            else -> works
        }
        if (visible.isEmpty()) item { Text("列表为空") }
        items(visible, key = ComicWork::id) { work ->
            OutlinedButton(onClick = { onOpen(work.id) }, modifier = Modifier.fillMaxWidth()) { Text(work.title) }
        }
    }
    if (modeDialog) AlertDialog(onDismissRequest = { modeDialog = false }, title = { Text("默认阅读方式") },
        text = { Column {
            ComicReadingMode.entries.forEach { option ->
                TextButton(onClick = {
                    app.getSharedPreferences("comic-settings", 0).edit().putString("mode", option.name).apply()
                    mode = option
                    modeDialog = false
                }) { Text(option.label) }
            }
        } }, confirmButton = { TextButton(onClick = { modeDialog = false }) { Text("关闭") } })
}
