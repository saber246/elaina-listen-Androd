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
import com.elainalisten.comic.data.ComicDownload
import com.elainalisten.comic.data.ComicDownloadRange
import com.elainalisten.comic.data.ComicDownloadEstimate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun ComicManagement(app: ElainaApplication, onOpen: (String) -> Unit, onBrowser: () -> Unit) {
    val works by app.comics.works.collectAsStateWithLifecycle(emptyList())
    val downloads by app.comics.downloads.collectAsStateWithLifecycle(emptyList())
    var mode by remember { mutableStateOf(app.defaultComicMode()) }
    var wnacg by remember {
        mutableStateOf(app.comicSettings.getBoolean("wnacg-enabled", app.comicSettings.getBoolean("eh-enabled", false)))
    }
    var jm by remember { mutableStateOf(app.comicSettings.getBoolean("jm-enabled", false)) }
    var modeDialog by rememberSaveable { mutableStateOf(false) }
    var list by rememberSaveable { mutableIntStateOf(0) }
    val wifi by app.comicDownloads.wifiOnly.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var syncJob by remember { mutableStateOf<Job?>(null) }
    var syncProgress by remember { mutableStateOf<String?>(null) }
    var unavailableRanges by remember { mutableIntStateOf(0) }
    var downloadRanges by remember { mutableStateOf<List<ComicDownloadRange>?>(null) }
    var removal by remember { mutableStateOf<ComicDownload?>(null) }
    var cacheDialog by rememberSaveable { mutableStateOf(false) }
    fun runAction(action: suspend () -> Unit) = scope.launch {
        try {
            action()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            message = comicError(error, "操作失败，请重试")
        }
    }
    LaunchedEffect(Unit) {
        try { app.comicDownloads.reconcile() } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) { message = "无法核对漫画下载，请重试" }
    }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            TextButton(onClick = { modeDialog = true }) { Text("默认阅读方式 · ${mode.label}") }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("仅 Wi-Fi 下载")
                Switch(checked = wifi, onCheckedChange = app.comicDownloads::wifiOnly)
            }
            TextButton(onClick = {
                if (syncJob != null) syncJob?.cancel()
                else {
                    syncJob = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                        try {
                            val results = app.comicSync.all(app.browser) { syncProgress = it }
                            val counts = results.joinToString(" · ") { "${it.label} ${it.count ?: "—"} 部" }
                            val errors = results.mapNotNull { result -> result.error?.let { "${result.label}：$it" } }
                            message = (listOf(counts) + errors).joinToString("；")
                        } catch (error: CancellationException) {
                            message = "同步已取消"
                            throw error
                        } catch (error: Exception) {
                            message = comicError(error, "同步失败，已保存断点")
                        } finally {
                            syncProgress = null
                            syncJob = null
                        }
                    }
                    syncJob?.start()
                }
            }) { Text(if (syncJob == null) "一键同步收藏" else "取消同步") }
            syncProgress?.let { Text(it) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("禁漫 · 成人来源")
                Switch(jm, onCheckedChange = {
                    jm = it
                    app.comicSettings.edit().putBoolean("jm-enabled", it).apply()
                })
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("绅士漫画 · 成人来源")
                Switch(wnacg, onCheckedChange = {
                    wnacg = it
                    app.comicSettings.edit().putBoolean("wnacg-enabled", it).apply()
                })
            }
            TextButton(onClick = onBrowser) { Text("去浏览器") }
            TextButton(onClick = { cacheDialog = true }) { Text("清理漫画缓存") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("书架", "喜欢", "下载").forEachIndexed { index, label ->
                    FilterChip(selected = list == index, onClick = { list = index }, label = { Text(label) })
                }
            }
        }
        if (list == 2) {
            item {
                Button(onClick = { runAction {
                    val available = works.filter { it.source != "local" }
                    val ranges = available.mapNotNull { work ->
                        val range = ComicDownloadRange(work.id)
                        if (app.comicDownloads.allPages(range).isEmpty() && work.source == "pixiv") {
                            try {
                                com.elainalisten.comic.source.PixivComicSource(app.browser).read(work.reference).save(app.comics)
                                kotlinx.coroutines.delay(850)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                return@mapNotNull null
                            }
                        }
                        range.takeIf { app.comicDownloads.allPages(it).isNotEmpty() }
                    }
                    if (ranges.isEmpty()) message = "请先在浏览器打开相应来源，再读取作品图页清单"
                    else {
                        downloadRanges = ranges
                        unavailableRanges = available.size - ranges.size
                    }
                } }) { Text("一键全部下载") }
            }
            if (downloads.isEmpty()) item { Text("列表为空") }
            val byId = works.associateBy(ComicWork::id)
            items(downloads, key = ComicDownload::id) { task ->
                Card {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        TextButton(onClick = { onOpen(task.workId) }) { Text(byId[task.workId]?.title.orEmpty()) }
                        val range = if (task.chapterId == null) "整部" else "章节 ${task.chapterId}"
                        val state = when (task.status) {
                            "complete" -> "已下载"
                            "queued" -> "等待下载"
                            "running" -> "下载中"
                            "paused" -> "已暂停"
                            "space" -> "等待空间"
                            "wifi" -> "等待 Wi-Fi"
                            "network" -> "等待网络"
                            else -> task.error ?: "需补齐"
                        }
                        Text("$range · $state")
                        Row {
                            when (task.status) {
                                "complete" -> Unit
                                "failed", "paused", "incomplete" -> TextButton(onClick = { runAction {
                                    app.comicDownloads.enqueue(listOf(ComicDownloadRange(task.workId, task.chapterId)))
                                } }) { Text("继续") }
                                else -> TextButton(onClick = { runAction { app.comicDownloads.cancel(task) } }) { Text("暂停") }
                            }
                            TextButton(onClick = { removal = task }) { Text("删除下载") }
                        }
                    }
                }
            }
        } else {
            val visible = if (list == 1) works.filter(ComicWork::liked) else works
            if (visible.isEmpty()) item { Text("列表为空") }
            items(visible, key = ComicWork::id) { work ->
                OutlinedButton(onClick = { onOpen(work.id) }, modifier = Modifier.fillMaxWidth()) { Text(work.title) }
            }
        }
    }
    downloadRanges?.let { ranges ->
        ConfirmComicDownload(app, ranges, { downloadRanges = null }, unavailableRanges) {
            downloadRanges = null
            runAction { app.comicDownloads.enqueue(ranges) }
        }
    }
    removal?.let { task ->
        AlertDialog(onDismissRequest = { removal = null }, title = { Text("删除所选范围的下载？") },
            text = { Text("书架与阅读进度会保留。") },
            confirmButton = { TextButton(onClick = {
                removal = null
                runAction { app.comicDownloads.remove(task) }
            }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { removal = null }) { Text("取消") } })
    }
    if (cacheDialog) AlertDialog(onDismissRequest = { cacheDialog = false },
        title = { Text("清理漫画缓存？") },
        confirmButton = { TextButton(onClick = {
            cacheDialog = false
            runAction { app.comicImages.clearCache(); message = "漫画缓存已清理" }
        }) { Text("清理") } },
        dismissButton = { TextButton(onClick = { cacheDialog = false }) { Text("取消") } })
    message?.let {
        AlertDialog(onDismissRequest = { message = null }, text = { Text(it) },
            confirmButton = { TextButton(onClick = { message = null }) { Text("关闭") } })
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

@Composable
internal fun ConfirmComicDownload(
    app: ElainaApplication,
    ranges: List<ComicDownloadRange>,
    onDismiss: () -> Unit,
    unavailable: Int = 0,
    onConfirm: () -> Unit,
) {
    var failed by remember { mutableStateOf(false) }
    val estimate by produceState<ComicDownloadEstimate?>(null, ranges) {
        try { value = app.comicDownloads.estimate(ranges) } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) { failed = true }
    }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("确认下载") },
        text = {
            val summary = estimate
            val summaryText = when {
                failed -> "无法估算，请重试"
                summary == null -> "正在估算"
                summary.pages == 0 -> "所选范围没有新增待下载页"
                else -> "${summary.pages} 页 · ${"%.1f".format(summary.bytes / 1_000_000.0)} MB" +
                    if (summary.unknown > 0) "，另有 ${summary.unknown} 页大小未知" else ""
            }
            Text(if (unavailable > 0) "$summaryText\n另有 $unavailable 部作品的清单暂不可读。" else summaryText)
        }, confirmButton = { TextButton(onClick = onConfirm, enabled = (estimate?.pages ?: 0) > 0) { Text("加入队列") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } })
}
