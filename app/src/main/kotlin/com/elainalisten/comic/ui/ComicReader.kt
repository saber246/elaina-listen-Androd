package com.elainalisten.comic.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.elainalisten.ElainaApplication
import com.elainalisten.R
import com.elainalisten.comic.data.*
import com.elainalisten.comic.source.LocalComicSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal fun ElainaApplication.defaultComicMode() = runCatching {
    ComicReadingMode.valueOf(getSharedPreferences("comic-settings", 0).getString("mode", "").orEmpty())
}.getOrDefault(ComicReadingMode.RightToLeft)

private data class ComicReading(
    val work: ComicWork,
    val chapters: List<ComicChapter>,
    val progress: ComicProgress?,
)

@Composable
internal fun ComicReader(app: ElainaApplication, id: String, onBack: () -> Unit) {
    var revision by remember { mutableIntStateOf(0) }
    var unavailable by remember { mutableStateOf<String?>(null) }
    val reading by produceState<ComicReading?>(null, id, revision) {
        unavailable = null
        try {
            val work = app.comics.dao.work(id)
            if (work?.source == "pixiv" && app.comics.dao.chapters(id).isEmpty()) {
                com.elainalisten.comic.source.PixivComicSource(app.browser).read(work.reference).save(app.comics)
            }
            val chapters = app.comics.dao.chapters(id)
            value = work?.takeIf { chapters.isNotEmpty() }?.let { ComicReading(it, chapters, app.comics.dao.progress(id)) }
            if (value == null) unavailable = "作品或图页清单不可读"
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            unavailable = comicError(error, "作品或图页清单不可读")
        }
    }
    val loaded = reading
    if (loaded == null) {
        Column {
            TextButton(onClick = onBack) { Text("返回") }
            val message = unavailable
            if (message == null) CircularProgressIndicator()
            else {
                Text(message, Modifier.padding(16.dp))
                TextButton(onClick = { revision++ }) { Text("重试") }
            }
        }
    } else key(id, revision) {
        ComicReaderContent(app, loaded, onBack) { revision++ }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ComicReaderContent(app: ElainaApplication, reading: ComicReading, onBack: () -> Unit, onReload: () -> Unit) {
    val work = reading.work
    var chapterIndex by rememberSaveable {
        mutableIntStateOf(reading.chapters.indexOfFirst { it.chapterId == reading.progress?.chapterId }.coerceAtLeast(0))
    }
    val chapter = reading.chapters[chapterIndex]
    var mode by rememberSaveable { mutableStateOf(work.readingMode ?: app.defaultComicMode()) }
    var liked by remember { mutableStateOf(work.liked) }
    var showCounter by rememberSaveable { mutableStateOf(true) }
    val downloads by app.comics.downloads.collectAsStateWithLifecycle(emptyList())
    var downloadRange by remember { mutableStateOf<ComicDownloadRange?>(null) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var leaving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val directory = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) scope.launch {
            try {
                val imported = LocalComicSource(app.contentResolver).read(uri.toString())
                if (imported.work.id != work.id) error = "请选择原来的图片目录"
                else {
                    imported.save(app.comics)
                    onReload()
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                error = "授权失败，请重新选择原目录"
            }
        }
    }
    var loadAttempt by remember { mutableIntStateOf(0) }
    val pages by produceState<List<ComicPage>?>(null, chapter.chapterId, loadAttempt) {
        value = null
        try {
            value = app.comics.dao.pages(work.id, chapter.chapterId).take(chapter.pageCount)
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            value = emptyList()
        }
    }
    val chapterPages = pages
    key(chapter.chapterId) {
        val previous = reading.progress?.takeIf { it.chapterId == chapter.chapterId }
        var index by rememberSaveable { mutableIntStateOf((previous?.page ?: 0).coerceIn(0, (chapter.pageCount - 1).coerceAtLeast(0))) }
        val list = rememberLazyListState(index)
        var restored by remember(mode) { mutableStateOf(mode != ComicReadingMode.Vertical) }
        fun position(): Pair<Int, Float> {
            if (mode != ComicReadingMode.Vertical || !restored) return index to 0f
            val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == list.firstVisibleItemIndex }
            val fraction = item?.size?.takeIf { it > 0 }?.let {
                (list.firstVisibleItemScrollOffset.toFloat() / it).coerceIn(0f, 1f)
            } ?: 0f
            return list.firstVisibleItemIndex to fraction
        }
        suspend fun save(page: Int, fraction: Float) {
            val entry = chapterPages?.getOrNull(page) ?: return
            app.comics.saveProgress(ComicProgress(work.id, chapter.chapterId, entry.page, fraction, System.currentTimeMillis()))
        }
        fun commitThen(action: () -> Unit) {
            if (leaving) return
            val (page, fraction) = position()
            leaving = true
            scope.launch {
                try {
                    save(page, fraction)
                    action()
                } catch (failure: CancellationException) {
                    throw failure
                } catch (_: Exception) {
                    error = "保存阅读进度失败，请重试"
                } finally {
                    leaving = false
                }
            }
        }
        BackHandler { commitThen(onBack) }
        LaunchedEffect(mode, chapterPages) {
            if (mode == ComicReadingMode.Vertical && !chapterPages.isNullOrEmpty()) {
                val page = index.coerceIn(chapterPages.indices)
                list.scrollToItem(page)
                val fraction = previous?.takeIf { it.page == page }?.fraction ?: 0f
                if (fraction > 0f) {
                    val height = snapshotFlow { list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == page }?.size }
                        .let { sizes -> sizes.first { it != null } } ?: 0
                    list.scrollToItem(page, (height * fraction).roundToInt())
                }
                restored = true
            }
        }
        LaunchedEffect(mode, chapterPages, restored, leaving) {
            if (!restored || leaving || chapterPages.isNullOrEmpty()) return@LaunchedEffect
            snapshotFlow { if (mode == ComicReadingMode.Vertical && list.isScrollInProgress) null else position() }
                .collectLatest { position ->
                    if (position != null) {
                        delay(350)
                        try {
                            save(position.first, position.second)
                        } catch (failure: CancellationException) {
                            throw failure
                        } catch (_: Exception) {
                            error = "保存阅读进度失败，请重试"
                        }
                    }
                }
        }
        Column(Modifier.fillMaxSize()) {
            TopAppBar(
                title = { Text("${work.title} · ${chapter.title}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = { commitThen(onBack) }, enabled = !leaving) {
                    Icon(painterResource(R.drawable.ic_back), "返回")
                } },
                actions = { IconButton(onClick = { settings = true }) { Icon(painterResource(R.drawable.ic_settings), "阅读设置") } },
                windowInsets = WindowInsets(0),
            )
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                when {
                    chapterPages == null -> CircularProgressIndicator()
                    chapterPages.isEmpty() -> TextButton(onClick = { loadAttempt++ }) { Text("图页清单不可读，重试") }
                    mode == ComicReadingMode.Vertical -> LazyColumn(Modifier.fillMaxSize(), state = list) {
                        itemsIndexed(chapterPages, key = { _, page -> page.page }) { _, page ->
                            val ratio = page.width?.toFloat()?.div(page.height ?: page.width)?.coerceIn(0.06f, 8f) ?: 0.7f
                            ComicImage(page, Modifier.fillMaxWidth().aspectRatio(ratio), onTap = { showCounter = !showCounter },
                                onAuthorize = { directory.launch(null) }.takeIf { work.source == "local" })
                        }
                    }
                    else -> {
                        val selected = chapterPages[index.coerceIn(chapterPages.indices)]
                        key(selected.page) {
                            ComicImage(selected, Modifier.fillMaxSize(), onTap = { x ->
                                if (x in 0.3f..0.7f) showCounter = !showCounter
                                else if (!leaving) {
                                    val advance = (x < 0.3f) == (mode == ComicReadingMode.RightToLeft)
                                    val next = index + if (advance) 1 else -1
                                    if (next in chapterPages.indices) index = next
                                    else {
                                        val nextChapter = chapterIndex + if (advance) 1 else -1
                                        if (nextChapter in reading.chapters.indices) commitThen { chapterIndex = nextChapter }
                                    }
                                }
                            }, onAuthorize = { directory.launch(null) }.takeIf { work.source == "local" })
                        }
                    }
                }
            }
            if (showCounter) {
                val current = position().first + 1
                Text("$current / ${chapter.pageCount}", Modifier.align(Alignment.CenterHorizontally).padding(8.dp))
            }
        }
        if (settings) AlertDialog(
            onDismissRequest = { settings = false },
            title = { Text("阅读设置") },
            text = { Column {
                ComicReadingMode.entries.forEach { option ->
                    TextButton(onClick = {
                        val (page, _) = position()
                        commitThen {
                            scope.launch {
                                try {
                                    app.comics.dao.setReadingMode(work.id, option)
                                    index = page
                                    mode = option
                                    settings = false
                                } catch (failure: CancellationException) {
                                    throw failure
                                } catch (_: Exception) { error = "保存阅读设置失败，请重试" }
                            }
                        }
                    }) { Text(if (option == mode) "${option.label} ✓" else option.label) }
                }
                if (work.source != "local") {
                    val completed = downloads.filter { it.workId == work.id && it.status == "complete" }
                    if (completed.any { it.chapterId == null }) Text("整部可离线阅读")
                    else {
                        val names = reading.chapters.filter { entry -> completed.any { it.chapterId == entry.chapterId } }
                            .joinToString("、") { it.title }
                        if (names.isNotEmpty()) Text("已下载章节 · $names")
                        TextButton(onClick = { settings = false; downloadRange = ComicDownloadRange(work.id) }) { Text("下载整部") }
                        TextButton(onClick = { settings = false; downloadRange = ComicDownloadRange(work.id, chapter.chapterId) }) {
                            Text("下载本章")
                        }
                    }
                }
                if (reading.chapters.size > 1) {
                    Row {
                        TextButton(enabled = chapterIndex > 0, onClick = { commitThen { chapterIndex--; settings = false } }) {
                            Text("上一章")
                        }
                        TextButton(enabled = chapterIndex < reading.chapters.lastIndex,
                            onClick = { commitThen { chapterIndex++; settings = false } }) { Text("下一章") }
                    }
                }
                TextButton(onClick = {
                    scope.launch {
                        try {
                            app.comics.dao.setLiked(work.id, !liked)
                            liked = !liked
                        } catch (failure: CancellationException) {
                            throw failure
                        } catch (_: Exception) { error = "保存喜欢状态失败，请重试" }
                    }
                }) { Text(if (liked) "取消喜欢" else "喜欢") }
            } },
            confirmButton = { TextButton(onClick = { settings = false }) { Text("关闭") } },
        )
    }
    downloadRange?.let { range ->
        ConfirmComicDownload(app, listOf(range), { downloadRange = null }) {
            downloadRange = null
            scope.launch {
                try { app.comicDownloads.enqueue(listOf(range)) } catch (failure: CancellationException) {
                    throw failure
                } catch (_: Exception) { error = "无法加入下载队列，请重试" }
            }
        }
    }
    error?.let { message -> AlertDialog(onDismissRequest = { error = null }, text = { Text(message) },
        confirmButton = { TextButton(onClick = { error = null }) { Text("关闭") } }) }
}

@Composable
private fun ComicImage(page: ComicPage, modifier: Modifier, onTap: (Float) -> Unit, onAuthorize: (() -> Unit)?) {
    val app = LocalContext.current.applicationContext as ElainaApplication
    var zoom by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var attempt by remember { mutableIntStateOf(0) }
    var failure by remember { mutableStateOf<String?>(null) }
    val image by produceState<Any?>(null, page, attempt) {
        value = try { app.comicImages.image(page) } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            failure = comicError(error, "图片不可读")
            null
        }
    }
    val tap by rememberUpdatedState(onTap)
    BoxWithConstraints(modifier.clipToBounds(), contentAlignment = Alignment.Center) {
        val maxX = constraints.maxWidth / 2f
        val maxY = constraints.maxHeight / 2f
        val transform = rememberTransformableState { _, change, movement, _ ->
            zoom = (zoom * change).coerceIn(1f, 4f)
            offset = Offset(
                (offset.x + movement.x).coerceIn(-maxX * (zoom - 1), maxX * (zoom - 1)),
                (offset.y + movement.y).coerceIn(-maxY * (zoom - 1), maxY * (zoom - 1)),
            )
        }
        key(attempt) {
            AsyncImage(model = image,
                contentDescription = "第 ${page.page + 1} 页", contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
                    .transformable(transform, canPan = { zoom > 1f })
                    .pointerInput(page.page) {
                        detectTapGestures(onTap = { tap(it.x / size.width.coerceAtLeast(1)) },
                            onDoubleTap = {
                                zoom = if (zoom > 1f) 1f else 2f
                                offset = Offset.Zero
                            })
                    }
                    .graphicsLayer {
                        scaleX = zoom
                        scaleY = zoom
                        translationX = offset.x
                        translationY = offset.y
                    },
                onSuccess = { failure = null },
                onError = { if (image != null) failure = "图片不可读" },
            )
        }
        failure?.let { message -> Card {
            Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(message)
                TextButton(onClick = { failure = null; attempt++ }) { Text("重试") }
                if (onAuthorize != null) TextButton(onClick = onAuthorize) { Text("重新授权目录") }
            }
        } }
    }
}
