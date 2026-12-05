package com.elainalisten.ui

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.elainalisten.R
import com.elainalisten.ElainaApplication
import com.elainalisten.ai.SavedTranslation
import com.elainalisten.article.ReadableArticle
import com.elainalisten.data.Bookmark
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ArticlePage(
    article: ReadableArticle,
    actions: ArticleLibraryActions = ArticleLibraryActions(),
    currentParagraph: Pair<Int, Int>? = null,
    currentSentence: IntRange? = null,
    onOpenSource: ((String) -> Unit)? = null,
    floatingActions: Boolean = true,
    showStart: Boolean = true,
    onRead: ((chapter: Int, paragraph: Int) -> Unit)? = null,
) {
    val app = LocalContext.current.applicationContext as ElainaApplication
    var workId by remember(article) { mutableStateOf<String?>(null) }
    LaunchedEffect(article) { workId = withContext(Dispatchers.Default) { Bookmark.idFor(article) } }
    var selection by remember(article) { mutableStateOf<TranslationTarget?>(null) }
    var savedTranslation by remember(article) { mutableStateOf<SavedTranslation?>(null) }
    val onlyParagraph = remember(article) {
        article.incomplete || article.chapters.asSequence().flatMap { it.paragraphs.asSequence() }
            .filter(String::isNotBlank).take(2).count() <= 1
    }
    val menuLabel = stringResource(R.string.article_paragraph_menu)
    val source = if (onOpenSource != null && article.sourceUrl != null) LibraryAction(
        R.string.read_source_site, R.string.read_source_site, R.drawable.ic_browser, { onOpenSource(article.sourceUrl) },
    ) else null
    val available = listOfNotNull(actions.queue, source, actions.save)
    var actionsShown by remember(article, floatingActions) { mutableStateOf(false) }
    val tap by rememberUpdatedState<() -> Unit>({
        if (floatingActions && available.isNotEmpty()) actionsShown = !actionsShown
    })
    fun hasHeading(title: String) = title != article.title || article.chapters.size > 1
    val chapterStarts = remember(article) {
        article.chapters.runningFold(1) { first, chapter ->
            first + chapter.paragraphs.size + if (hasHeading(chapter.title)) 1 else 0
        }
    }
    val target = currentParagraph?.let { (chapter, paragraph) ->
        article.chapters.getOrNull(chapter)?.let {
            chapterStarts[chapter] + paragraph + if (hasHeading(it.title)) 1 else 0
        }
    }
    val initial = if (currentParagraph == (0 to 0)) 0 else target ?: 0
    val list = rememberLazyListState(initialFirstVisibleItemIndex = initial)
    LaunchedEffect(target, article) {
        if (target != null && !(currentParagraph == (0 to 0) && list.firstVisibleItemIndex == 0) &&
            list.layoutInfo.visibleItemsInfo.none { it.index == target }) {
            list.scrollToItem(target)
        }
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("article-body").pointerInput(floatingActions) {
                if (floatingActions) observePlainTap { tap() }
            },
            state = list,
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "article-header") {
                Column(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(article.title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (article.incomplete) {
                        Text(stringResource(R.string.pixiv_partial), color = MaterialTheme.colorScheme.error)
                    } else if (article.pixivFull) {
                        val total = remember(article) { article.characterCount }
                        Text(stringResource(R.string.pixiv_full_count, total), color = MaterialTheme.colorScheme.primary)
                    }
                    article.pixivSeries?.title?.takeIf(String::isNotBlank)?.let {
                        Text(stringResource(R.string.pixiv_series_title, it), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (onRead != null) {
                        if (showStart) Button(onClick = { onRead(0, 0) }) { Text(stringResource(R.string.article_start)) }
                        Text(
                            stringResource(R.string.article_long_press),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                    if (!floatingActions && available.isNotEmpty()) {
                        ArticleActions(available, actions.queue, Modifier)
                    }
                    workId?.let { id ->
                        val dao = app.database.translations()
                        val saved by remember(id) { dao.forWork(id) }.collectAsStateWithLifecycle(emptyList())
                        if (saved.isNotEmpty()) SavedTranslationsEntry(saved) { savedTranslation = it }
                    }
                }
            }
            article.chapters.forEachIndexed { chapterIndex, chapter ->
                if (hasHeading(chapter.title)) {
                    item(key = "chapter-$chapterIndex") {
                        Text(chapter.title, style = MaterialTheme.typography.titleLarge)
                    }
                }
                itemsIndexed(chapter.paragraphs, key = { index, _ -> "paragraph-$chapterIndex-$index" }) { index, paragraph ->
                    var menuOpen by remember { mutableStateOf(false) }
                    val interactions = Modifier.pointerInput(chapterIndex, index) {
                        detectTapGestures(onTap = { tap() }, onLongPress = { menuOpen = true })
                    }.semantics {
                        onLongClick(label = menuLabel) {
                            menuOpen = true
                            true
                        }
                    }
                    val highlight = currentSentence.takeIf { currentParagraph == (chapterIndex to index) }
                    Box {
                        ReadingParagraph(paragraph, highlight, interactions.testTag("article-paragraph-$chapterIndex-$index"))
                        if (menuOpen) {
                            DropdownMenu(expanded = true, onDismissRequest = { menuOpen = false }) {
                                if (onRead != null) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.article_read_paragraph)) },
                                        onClick = {
                                            menuOpen = false
                                            onRead(chapterIndex, index)
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("选字并翻译") },
                                    enabled = workId != null,
                                    onClick = {
                                        menuOpen = false
                                        selection = TranslationTarget(checkNotNull(workId), chapterIndex, index, paragraph, onlyParagraph)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        if (floatingActions && actionsShown && available.isNotEmpty()) {
            ArticleActions(available, actions.queue, Modifier.align(Alignment.TopCenter).padding(horizontal = 20.dp, vertical = 6.dp))
        }
    }
    selection?.let { TranslationDialog(app, article, it, onClose = { selection = null }) }
    savedTranslation?.let { saved ->
        TranslationComparison(saved.original, saved.translation, onClose = { savedTranslation = null })
    }
}

private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.observePlainTap(onTap: () -> Unit) {
    awaitEachGesture {
        val downAt = awaitFirstDown(pass = PointerEventPass.Final).uptimeMillis
        val up = waitForUpOrCancellation(pass = PointerEventPass.Final)
        if (up != null && up.uptimeMillis - downAt < viewConfiguration.longPressTimeoutMillis) onTap()
    }
}

@Composable
private fun ArticleActions(actions: List<LibraryAction>, primary: LibraryAction?, modifier: Modifier) {
    OutlinedCard(modifier.fillMaxWidth().testTag("article-actions")) {
        FlowRow(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            actions.forEach { action -> LibraryActionButton(action, primary = action == primary) }
        }
    }
}

@Composable
private fun ReadingParagraph(text: String, highlight: IntRange?, modifier: Modifier) {
    val requester = remember { BringIntoViewRequester() }
    var layout by remember(text) { mutableStateOf<TextLayoutResult?>(null) }
    LaunchedEffect(highlight, layout) {
        val measured = layout ?: return@LaunchedEffect
        if (highlight != null && highlight.last < text.length) {
            val firstLine = measured.getLineForOffset(highlight.first)
            val lastLine = measured.getLineForOffset(highlight.last)
            requester.bringIntoView(Rect(0f, measured.getLineTop(firstLine), 1f, measured.getLineBottom(lastLine)))
        }
    }
    val highlightBackground = MaterialTheme.colorScheme.tertiaryContainer
    val highlightText = MaterialTheme.colorScheme.onTertiaryContainer
    val body = remember(text, highlight, highlightBackground, highlightText) {
        buildAnnotatedString {
            if (highlight == null || highlight.first < 0 || highlight.last >= text.length) {
                append(text)
            } else {
                append(text.substring(0, highlight.first))
                withStyle(SpanStyle(color = highlightText, background = highlightBackground)) {
                    append(text.substring(highlight))
                }
                append(text.substring(highlight.last + 1))
            }
        }
    }
    val highlighted = if (highlight == null) Modifier else Modifier.testTag("highlighted-sentence")
    Text(body, modifier.fillMaxWidth().padding(vertical = 3.dp).then(highlighted).bringIntoViewRequester(requester),
        style = MaterialTheme.typography.bodyLarge, onTextLayout = { layout = it })
}
