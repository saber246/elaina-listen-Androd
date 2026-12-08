package com.elainalisten.comic.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.elainalisten.ElainaApplication
import com.elainalisten.browser.BrowserSession
import com.elainalisten.browser.RecommendationHttpError
import com.elainalisten.comic.data.ComicWork
import com.elainalisten.comic.source.LocalComicSource
import com.elainalisten.comic.source.JmComicSource
import com.elainalisten.comic.source.WnacgComicSource
import com.elainalisten.comic.source.ComicSourceException
import com.elainalisten.comic.source.PixivComicSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun ComicHome(
    app: ElainaApplication,
    browser: BrowserSession,
    onOpen: (String) -> Unit,
    onBrowser: () -> Unit,
    onManage: () -> Unit,
) {
    val works by app.comics.works.collectAsStateWithLifecycle(emptyList())
    val recent by app.comics.recent.collectAsStateWithLifecycle(emptyList())
    val downloads by app.comics.downloads.collectAsStateWithLifecycle(emptyList())
    val scope = rememberCoroutineScope()
    var importMenu by rememberSaveable { mutableStateOf(false) }
    var failure by rememberSaveable { mutableStateOf<String?>(null) }
    var operation by remember { mutableStateOf<Job?>(null) }
    fun startImport(action: suspend () -> Unit) {
        if (operation != null) return
        operation = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                failure = comicError(error, "无法导入作品，请检查来源后重试")
            } finally {
                operation = null
            }
        }
        operation?.start()
    }
    val directory = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) startImport { LocalComicSource(app.contentResolver).read(uri.toString()).save(app.comics) }
    }
    val completed = downloads.filter { it.status == "complete" && it.chapterId == null }.map { it.workId }.toSet()
    LazyVerticalGrid(columns = GridCells.Fixed(3), contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = onManage) { Text("漫画管理") }
                Button(onClick = { importMenu = true }, enabled = operation == null) { Text("导入") }
            }
        }
        if (operation != null) item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("正在读取作品")
                TextButton(onClick = { operation?.cancel() }) { Text("取消") }
            }
        }
        if (recent.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            val byId = works.associateBy(ComicWork::id)
            Text("继续阅读", style = MaterialTheme.typography.titleMedium)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(recent.mapNotNull { entry -> byId[entry.workId]?.let { it to entry } }, key = { it.first.id }) {
                    (work, progress) ->
                    val chapters by produceState(emptyList(), work.id) { value = app.comics.dao.chapters(work.id) }
                    val chapter = chapters.firstOrNull { it.chapterId == progress.chapterId }
                    Card(onClick = { onOpen(work.id) }, shape = RoundedCornerShape(16.dp)) {
                        Row(Modifier.width(240.dp).padding(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            ComicCover(work, Modifier.size(45.dp, 64.dp))
                            Column {
                                Text(work.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                chapter?.let {
                                    Text(it.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${((progress.page + 1) * 100 / it.pageCount.coerceAtLeast(1))}%")
                                }
                            }
                        }
                    }
                }
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) { Text("书架", style = MaterialTheme.typography.titleMedium) }
        if (works.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("书架还没有漫画")
                TextButton(onClick = onBrowser) { Text("去浏览器") }
            }
        }
        items(works, key = ComicWork::id) { work ->
            Card(onClick = { onOpen(work.id) }, shape = RoundedCornerShape(16.dp)) {
                ComicCover(work, Modifier.fillMaxWidth().aspectRatio(0.7f))
                Text(work.title, Modifier.padding(horizontal = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                val flags = listOfNotNull("喜欢".takeIf { work.liked }, "已下载".takeIf { work.id in completed },
                    "成人".takeIf { work.rating > 0 })
                if (flags.isNotEmpty()) Text(flags.joinToString(" · "), Modifier.padding(8.dp),
                    style = MaterialTheme.typography.labelSmall)
            }
        }
    }
    if (importMenu) AlertDialog(
        onDismissRequest = { importMenu = false },
        title = { Text("导入漫画") },
        text = { Column {
            TextButton(onClick = {
                importMenu = false
                directory.launch(null)
            }) { Text("选择本地图片目录") }
            TextButton(onClick = {
                importMenu = false
                startImport {
                    val url = browser.state.url
                    val jm = JmComicSource(browser)
                    val wnacg = WnacgComicSource(browser)
                    val source = when {
                        jm.identify(url) != null -> {
                            if (!app.comicSettings.getBoolean("jm-enabled", false)) throw ComicSourceException("请先在漫画管理开启禁漫")
                            jm
                        }
                        wnacg.identify(url) != null -> {
                            if (!app.comicSettings.getBoolean("wnacg-enabled", app.comicSettings.getBoolean("eh-enabled", false))) throw ComicSourceException("请先在漫画管理开启绅士漫画")
                            wnacg
                        }
                        else -> PixivComicSource(browser)
                    }
                    source.read(url).save(app.comics)
                }
            }) { Text("导入当前浏览器作品") }
        } },
        confirmButton = { TextButton(onClick = { importMenu = false }) { Text("关闭") } },
    )
    failure?.let { message -> AlertDialog(onDismissRequest = { failure = null }, text = { Text(message) },
        confirmButton = { TextButton(onClick = { failure = null }) { Text("关闭") } }) }
}

@Composable
internal fun ComicCover(work: ComicWork, modifier: Modifier) {
    val app = LocalContext.current.applicationContext as ElainaApplication
    val image by produceState<Any?>(null, work.id, work.cover) {
        value = try { app.comicImages.cover(work) } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) { null }
    }
    AsyncImage(model = image, contentDescription = null,
        modifier = modifier, contentScale = ContentScale.Crop)
}

internal fun comicError(error: Exception, fallback: String): String = when (error) {
    is com.elainalisten.comic.source.ComicSourceException -> error.message ?: fallback
    is RecommendationHttpError -> when (error.status) {
        401, 403 -> "请在浏览器重新登录并确认访问权限"
        429 -> "来源请求过于频繁，请稍后重试"
        else -> fallback
    }
    else -> fallback
}
