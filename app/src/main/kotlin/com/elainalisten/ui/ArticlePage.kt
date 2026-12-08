package com.elainalisten.ui

import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.contextmenu.provider.LocalTextContextMenuToolbarProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuDataProvider
import androidx.compose.foundation.text.contextmenu.provider.TextContextMenuProvider
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalTextToolbar
import androidx.compose.ui.platform.TextToolbar
import androidx.compose.ui.platform.TextToolbarStatus
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import com.elainalisten.ai.translationSelection
import com.elainalisten.ui.theme.themedOutlinedButtonColors
import kotlinx.coroutines.awaitCancellation
import kotlin.math.roundToInt
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.DragInteraction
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
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Card
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.elainalisten.R
import com.elainalisten.ElainaApplication
import com.elainalisten.ai.FullTranslationPlan
import com.elainalisten.ai.SavedTranslation
import com.elainalisten.article.ReadableArticle
import com.elainalisten.data.Bookmark
import com.elainalisten.playback.ReadingViewModel
import com.elainalisten.tts.DownloadedArticle
import com.elainalisten.ui.theme.AppearancePreferences
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

@Composable
internal fun ArticlePage(
    article: ReadableArticle,
    appearance: AppearancePreferences,
    actions: ArticleLibraryActions = ArticleLibraryActions(),
    currentParagraph: Pair<Int, Int>? = null,
    currentSentence: IntRange? = null,
    onOpenSource: ((String) -> Unit)? = null,
    floatingActions: Boolean = true,
    showStart: Boolean = true,
    reading: ReadingViewModel? = null,
    seriesChapter: Boolean = article.pixivSeries != null,
    downloadSource: DownloadedArticle? = null,
    onRead: ((chapter: Int, paragraph: Int) -> Unit)? = null,
) {
    MaterialTheme(colorScheme = readerColors(appearance)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground) {
            ArticleContent(article, actions, currentParagraph, currentSentence, onOpenSource, floatingActions,
                showStart, reading, seriesChapter, downloadSource, onRead)
        }
    }
}

@Composable
private fun ArticleContent(
    article: ReadableArticle,
    actions: ArticleLibraryActions,
    currentParagraph: Pair<Int, Int>?,
    currentSentence: IntRange?,
    onOpenSource: ((String) -> Unit)?,
    floatingActions: Boolean,
    showStart: Boolean,
    reading: ReadingViewModel?,
    seriesChapter: Boolean,
    downloadSource: DownloadedArticle?,
    onRead: ((chapter: Int, paragraph: Int) -> Unit)?,
) {
    val app = LocalContext.current.applicationContext as ElainaApplication
    val playback = reading?.state?.collectAsStateWithLifecycle()?.value?.takeIf { it.article == article }
    val translationAvailable = floatingActions && reading != null && !article.incomplete && article.chapters.isNotEmpty()
    var selectedChapter by remember(article) { mutableIntStateOf(playback?.chapterIndex ?: currentParagraph?.first ?: 0) }
    var selectedParagraph by remember(article) { mutableIntStateOf(0) }
    val scope = selectedChapter.takeIf { seriesChapter }?.coerceIn(0, article.chapters.lastIndex.coerceAtLeast(0))
    val loadedPlan by produceState<FullTranslationPlan?>(null, article, scope, translationAvailable) {
        value = if (translationAvailable) withContext(Dispatchers.Default) { FullTranslationPlan(article, scope) } else null
    }
    val plan = loadedPlan?.takeIf { it.article == article && it.chapter == scope && translationAvailable }
    val translationData: Triple<com.elainalisten.ai.FullTranslationState, ReadableArticle?, ReadableArticle?>? = if (plan != null) {
        val flow = remember(plan) {
            app.database.translations().forWork(plan.workId).map { rows ->
                val progress = plan.state(rows)
                Triple(progress, plan.translated(progress), plan.partial(progress))
            }.flowOn(Dispatchers.Default)
        }
        androidx.compose.runtime.key(plan) {
            flow.collectAsStateWithLifecycle(initialValue = null).value
        }
    } else null
    val translationState = translationData?.first
    val translated = translationData?.second
    val partial = translationData?.third
    val hasPartial = (translationState?.done ?: 0) > 0
    fun Boolean?.orFalse() = this == true
    val playingThisTranslation = plan != null && playback?.translationId == plan.trackId
    var displayTranslation by rememberSaveable(article) { mutableStateOf<Boolean?>(null) }
    val showTranslated = hasPartial && (displayTranslation ?: playingThisTranslation)
    val visible = if (showTranslated) checkNotNull(partial) else article
    val chapterOffset = if (showTranslated) plan?.chapter ?: 0 else 0
    val translationTitle = if (seriesChapter) R.string.full_translation_chapter else R.string.full_translation_work
    var confirmTranslation by remember(plan) { mutableStateOf(false) }
    var request by remember(plan) { mutableStateOf<Job?>(null) }
    var tried by remember(plan) { mutableStateOf(false) }
    var problem by remember(plan) { mutableStateOf<String?>(null) }
    val translationScope = androidx.compose.runtime.rememberCoroutineScope()
    val storageError = stringResource(R.string.full_translation_storage_error)
    val cancelled = stringResource(R.string.full_translation_cancelled)
    fun startTranslation() {
        if (request != null || plan == null || translationState == null) return
        tried = true
        problem = null
        val playbackPosition = playback?.let { it.chapterIndex to it.paragraphIndex }
            ?.takeIf { playback?.translationId == null && plan.paragraphs.any { item -> item.chapter == it.first && item.paragraph == it.second } }
        val chosen = playbackPosition ?: (selectedChapter to selectedParagraph)
            .takeIf { pair -> plan.paragraphs.any { it.chapter == pair.first && it.paragraph == pair.second } }
            ?: plan.paragraphs.firstOrNull()?.let { it.chapter to it.paragraph }
        request = translationScope.launch {
            try {
                app.fullTranslations.translate(plan, app.aiSettings.endpoint(com.elainalisten.ai.AiUse.Translation), chosen)
            } catch (failure: CancellationException) {
                if (request?.isCancelled == true) problem = cancelled
                throw failure
            } catch (failure: com.elainalisten.ai.AiFailure) {
                problem = failure.description
            } catch (_: Exception) {
                problem = storageError
            } finally {
                request = null
            }
        }
    }
    val originalAnchor = playback?.let { it.chapterIndex to it.paragraphIndex } ?: currentParagraph
    val matchesPlayback = if (showTranslated) playingThisTranslation else playback?.translationId == null
    val visibleAnchor = originalAnchor?.takeIf { matchesPlayback }
        ?.let { (chapter, paragraph) -> (chapter - chapterOffset) to paragraph }
    val visibleSentence = (playback?.sentenceRange ?: currentSentence).takeIf { matchesPlayback }
    var followPlayback by rememberSaveable(article) { mutableStateOf(true) }
    val canStopFollowing by rememberUpdatedState(originalAnchor != null && followPlayback)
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
    val bodySelection = remember(article, showTranslated, chapterOffset) { SelectionState() }
    val selectedTexts = bodySelection.selectedTexts
    val hasSelection = selectedTexts.any { it.isNotEmpty() }
    var longPressed by remember(bodySelection) { mutableStateOf<Pair<Int, Int>?>(null) }
    BackHandler(enabled = hasSelection) { bodySelection.clear() }

    fun readParagraph(chapter: Int, paragraph: Int) {
        if (showTranslated && translationState?.isCompleted(chapter, paragraph) == true) {
            checkNotNull(reading).playTranslation(checkNotNull(plan), checkNotNull(translated),
                chapter, paragraph, alignPlayback = false, downloadSource)
        } else onRead?.invoke(chapter, paragraph)
    }

    val translationTarget = remember(selectedTexts, article, workId, onlyParagraph, showTranslated) {
        val id = workId
        val snippet = selectedTexts.singleOrNull()
        val location = snippet?.paragraphLocation()
        if (id == null || showTranslated || snippet == null || location == null || snippet.isEmpty()) null
        else {
            val (chapter, index) = location
            val paragraph = article.chapters[chapter].paragraphs[index]
            val start = snippet.getStringAnnotations(ParagraphOffset, 0, 1).firstOrNull()?.item?.toIntOrNull()
            val end = start?.plus(snippet.length)
            if (start == null || end == null || translationSelection(paragraph, start, end, onlyParagraph) == null) null
            else TranslationTarget(id, chapter, index, paragraph, onlyParagraph, TextRange(start, end))
        }
    }

    val copyScope = rememberCoroutineScope()
    val hasBody = remember(article, visible, chapterOffset) {
        article.chapters.withIndex().any { (chapter, original) ->
            val displayed = visible.chapters.getOrNull(chapter - chapterOffset)
            original.paragraphs.withIndex().any { (index, paragraph) ->
                (displayed?.paragraphs?.getOrNull(index) ?: paragraph).isNotBlank()
            }
        }
    }
    val copyAll = LibraryAction(R.string.article_copy_all, R.string.article_copy_all, R.drawable.ic_copy, {
        bodySelection.clear()
        copyScope.launch {
            val text = withContext(Dispatchers.Default) {
                article.chapters.asSequence().withIndex().flatMap { (chapter, original) ->
                    val displayed = visible.chapters.getOrNull(chapter - chapterOffset)
                    original.paragraphs.asSequence().mapIndexed { index, paragraph ->
                        displayed?.paragraphs?.getOrNull(index) ?: paragraph
                    }
                }.joinToString("\n\n")
            }
            if (text.isNotBlank()) copyArticleText(app, text)
        }
    }, busy = !hasBody)
    val available = listOfNotNull(actions.queue, source, actions.save, copyAll)
    var actionsShown by remember(article, floatingActions) { mutableStateOf(false) }
    var fromParagraph by remember(article) { mutableStateOf(false) }
    val tap by rememberUpdatedState<(Int?, Int?) -> Unit>({ chapter, paragraph ->
        fromParagraph = chapter != null
        if (chapter != null) {
            selectedChapter = chapter
            selectedParagraph = paragraph ?: 0
        }
        if (floatingActions && (available.isNotEmpty() || translationAvailable && fromParagraph)) actionsShown = !actionsShown
    })
    fun hasHeading(title: String) = title != visible.title || visible.chapters.size > 1
    val chapterStarts = remember(visible) {
        visible.chapters.runningFold(1) { first, chapter ->
            first + chapter.paragraphs.size + if (hasHeading(chapter.title)) 1 else 0
        }
    }
    val target = visibleAnchor?.let { (chapter, paragraph) ->
        visible.chapters.getOrNull(chapter)?.let {
            chapterStarts[chapter] + paragraph + if (hasHeading(it.title)) 1 else 0
        }
    }
    val initial = if (visibleAnchor == (0 to 0)) 0 else target ?: 0
    val list = rememberLazyListState(initialFirstVisibleItemIndex = initial)
    LaunchedEffect(list, article) {
        list.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start && canStopFollowing) followPlayback = false
        }
    }
    LaunchedEffect(target, visible, followPlayback) {
        if (followPlayback && target != null && !(visibleAnchor == (0 to 0) && list.firstVisibleItemIndex == 0) &&
            list.layoutInfo.visibleItemsInfo.none { it.index == target }) {
            list.scrollToItem(target)
        }
    }
    val returnToPlayback = target != null && !followPlayback
    Column(Modifier.fillMaxSize()) {
        if (hasPartial && plan != null && reading != null) {
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                FilterChip(!showTranslated, { displayTranslation = false },
                    label = { Text(stringResource(R.string.full_translation_original)) })
                FilterChip(showTranslated, { displayTranslation = true },
                    label = { Text(stringResource(R.string.full_translation_result)) })
                if (showTranslated && translated != null && !playingThisTranslation) {
                    TextButton(onClick = {
                        reading.playTranslation(plan, translated, selectedChapter, selectedParagraph,
                            alignPlayback = true, downloadSource, resumeSaved = true)
                    }) { Text(stringResource(R.string.reader_listen_translation)) }
                } else if (!showTranslated && playback?.translationId != null) {
                    TextButton(onClick = {
                        val (chapter, paragraph) = originalAnchor ?: (selectedChapter to selectedParagraph)
                        reading.readFromOriginal(article, chapter, paragraph, downloadSource, resumeSaved = true)
                    }) { Text(stringResource(R.string.reader_listen_original)) }
                }
            }
            if (request != null && showTranslated) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                    Text(stringResource(R.string.full_translation_progress, translationState?.done ?: 0, translationState?.total ?: 0),
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    androidx.compose.material3.LinearProgressIndicator(
                        progress = { (translationState?.done ?: 0).toFloat() / (translationState?.total ?: 1).coerceAtLeast(1) },
                        modifier = Modifier.fillMaxWidth())
                }
            }
        }
        val body: @Composable () -> Unit = {
            LazyColumn(
                modifier = Modifier.fillMaxSize().testTag("article-body").pointerInput(floatingActions, bodySelection) {
                    observePlainTap(bodySelection) { if (floatingActions) tap(null, null) }
                },
                state = list,
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp,
                    bottom = if (returnToPlayback) 64.dp else 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "article-header") { DisableSelection {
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
                        if (translationState?.stale == true && !translationState.complete) {
                            Text(stringResource(R.string.full_translation_stale), color = MaterialTheme.colorScheme.error)
                        }
                        if (onRead != null || showTranslated) {
                            if (showStart) Button(onClick = {
                                if (showTranslated && translationState?.isCompleted(chapterOffset, 0) == true) {
                                    checkNotNull(reading).playTranslation(checkNotNull(plan), checkNotNull(translated),
                                        chapterOffset, 0, alignPlayback = false, downloadSource)
                                } else if (showTranslated) {
                                    onRead?.invoke(chapterOffset, 0)
                                } else onRead?.invoke(0, 0)
                            }) { Text(stringResource(R.string.article_start)) }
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
                } }
                visible.chapters.forEachIndexed { chapterIndex, chapter ->
                    val originalChapter = chapterIndex + chapterOffset
                    if (hasHeading(chapter.title)) {
                        item(key = "chapter-$originalChapter") {
                            DisableSelection { Text(chapter.title, style = MaterialTheme.typography.titleLarge) }
                        }
                    }
                    itemsIndexed(chapter.paragraphs, key = { index, _ -> "paragraph-$originalChapter-$index" }) { index, paragraph ->
                        var menuOpen by remember { mutableStateOf(false) }
                        val interactions = Modifier.pointerInput(originalChapter, index, bodySelection) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                val wasSelecting = bodySelection.selectedTexts.any { it.isNotEmpty() }
                                val press = awaitLongPressOrCancellation(down.id)
                                if (press != null) {
                                    longPressed = originalChapter to index
                                } else if (!wasSelecting) {
                                    val up = currentEvent.changes.singleOrNull()
                                    if (up != null && !up.pressed && up.previousPressed && !up.isConsumed &&
                                        up.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                                        up.consume()
                                        tap(originalChapter, index)
                                    }
                                }
                            }
                        }.semantics {
                            onLongClick(label = menuLabel) {
                                menuOpen = true
                                true
                            }
                        }
                        val highlight = visibleSentence.takeIf { visibleAnchor == (chapterIndex to index) }
                        val currentCharacter = playback?.currentCharacter.takeIf { highlight != null }
                        Box {
                            ReadingParagraph(
                                paragraph, highlight, currentCharacter, followPlayback,
                                interactions.testTag("article-paragraph-$chapterIndex-$index"),
                                showTranslated && translationState?.isCompleted(originalChapter, index) == false,
                                originalChapter, index, annotateOffsets = !showTranslated,
                            )
                            if (menuOpen) {
                                DropdownMenu(expanded = true, onDismissRequest = { menuOpen = false }) {
                                    if (onRead != null || showTranslated) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.article_read_paragraph)) },
                                            onClick = {
                                                menuOpen = false
                                                readParagraph(originalChapter, index)
                                            },
                                        )
                                    }
                                    if (!showTranslated) DropdownMenuItem(
                                        text = { Text("选字并翻译") },
                                        enabled = workId != null,
                                        onClick = {
                                            menuOpen = false
                                            selection = TranslationTarget(checkNotNull(workId), originalChapter, index, paragraph, onlyParagraph)
                                        },
                                    )
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.article_copy_paragraph)) },
                                        onClick = {
                                            menuOpen = false
                                            copyArticleText(app, paragraph.trim())
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            ArticleSelectionArea(bodySelection, content = body) {
                TextButton(onClick = {
                    val text = bodySelection.selectedTexts.joinToString("\n") { it.text }
                    bodySelection.clear()
                    if (text.isNotEmpty()) copyArticleText(app, text)
                }) { Text(stringResource(R.string.article_copy_selection)) }
                TextButton(enabled = translationTarget != null, onClick = {
                    bodySelection.clear()
                    selection = translationTarget
                }) { Text(stringResource(R.string.article_translate_selection)) }
                val anchor = selectedTexts.firstOrNull { it.isNotEmpty() }?.paragraphLocation() ?: longPressed
                if (anchor != null && (onRead != null || showTranslated)) {
                    TextButton(onClick = {
                        bodySelection.clear()
                        readParagraph(anchor.first, anchor.second)
                    }) { Text(stringResource(R.string.article_read_selection)) }
                }
            }
            if (floatingActions && actionsShown && (available.isNotEmpty() || fromParagraph && plan != null && !translationState?.complete.orFalse())) {
                ArticleActions(available, actions.queue,
                    Modifier.align(Alignment.TopCenter).padding(horizontal = 20.dp, vertical = 6.dp)) {
                    if (fromParagraph && plan != null && !translationState?.complete.orFalse()) {
                        TextButton(enabled = translationState != null && plan.paragraphs.isNotEmpty(),
                            onClick = { confirmTranslation = true }, modifier = Modifier.testTag("full-translation-action")) {
                            Text(stringResource(translationTitle))
                        }
                    }
                }
            }
            if (returnToPlayback) {
                FilledTonalButton(onClick = { followPlayback = true },
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp)) {
                    Text(stringResource(R.string.reader_return_to_playback))
                }
            }
        }
    }
    if (confirmTranslation && plan != null && translationState != null) {
        FullTranslationDialog(app, plan, translationState, translationTitle,
            busy = request != null, tried = tried, problem = problem,
            onStart = ::startTranslation, onCancel = { request?.cancel() },
            onCollapse = { confirmTranslation = false; displayTranslation = true },
            onClose = { confirmTranslation = false })
    }
    selection?.let { TranslationDialog(app, article, it, onClose = { selection = null }) }
    savedTranslation?.let { saved ->
        TranslationComparison(saved.original, saved.translation, onClose = { savedTranslation = null })
    }
}

private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.observePlainTap(
    selection: SelectionState,
    onTap: () -> Unit,
) {
    awaitEachGesture {
        val downAt = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).uptimeMillis
        val wasSelecting = selection.selectedTexts.any { it.isNotEmpty() }
        val up = waitForUpOrCancellation(pass = PointerEventPass.Final)
        if (up != null && up.uptimeMillis - downAt < viewConfiguration.longPressTimeoutMillis) {
            if (wasSelecting) selection.clear() else onTap()
        }
    }
}

private fun copyArticleText(context: Context, text: String) {
    val clipboard = try {
        context.getSystemService(ClipboardManager::class.java)?.also {
            it.setPrimaryClip(ClipData.newPlainText(null, text))
        }
    } catch (_: Exception) {
        null
    }
    if (clipboard != null && Build.VERSION.SDK_INT < 33) {
        Toast.makeText(context, R.string.article_copied, Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun ArticleSelectionArea(
    selection: SelectionState,
    content: @Composable () -> Unit,
    toolbarContent: @Composable () -> Unit,
) {
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val toolbar = remember(selection) { ArticleTextToolbar() }
    CompositionLocalProvider(
        LocalTextToolbar provides toolbar,
        LocalTextContextMenuToolbarProvider provides toolbar,
        LocalTextSelectionColors provides TextSelectionColors(Color(0xFF8E7100), Color(0x99FFF176)),
    ) {
        SelectionContainer(selection, Modifier.onGloballyPositioned { coordinates = it }, content)
    }

    val layout = coordinates?.takeIf { it.isAttached } ?: return
    val provider = toolbar.dataProvider
    val bounds = if (provider != null) {
        val local = provider.contentBounds(layout)
        Rect(layout.localToWindow(local.topLeft), layout.localToWindow(local.bottomRight))
    } else {
        toolbar.rootBounds?.let { root ->
            val origin = layout.localToWindow(Offset.Zero) -
                layout.localToRoot(Offset.Zero)
            root.translate(origin)
        }
    }
    if (bounds == null || selection.selectedTexts.none { it.isNotEmpty() }) return
    Popup(popupPositionProvider = remember(bounds) { ArticleToolbarPosition(bounds) }) {
        Surface(shape = MaterialTheme.shapes.medium, tonalElevation = 6.dp, shadowElevation = 4.dp) {
            Row { toolbarContent() }
        }
    }
}

private class ArticleTextToolbar : TextToolbar, TextContextMenuProvider {
    var rootBounds by mutableStateOf<Rect?>(null)
        private set
    var dataProvider by mutableStateOf<TextContextMenuDataProvider?>(null)
        private set

    override val status get() = if (rootBounds == null) TextToolbarStatus.Hidden else TextToolbarStatus.Shown

    override fun showMenu(
        rect: Rect,
        onCopyRequested: (() -> Unit)?,
        onPasteRequested: (() -> Unit)?,
        onCutRequested: (() -> Unit)?,
        onSelectAllRequested: (() -> Unit)?,
    ) {
        rootBounds = rect
    }

    override fun hide() {
        rootBounds = null
    }

    override suspend fun showTextContextMenu(dataProvider: TextContextMenuDataProvider) {
        this.dataProvider = dataProvider
        try {
            awaitCancellation()
        } finally {
            if (this.dataProvider === dataProvider) this.dataProvider = null
        }
    }
}

private class ArticleToolbarPosition(private val selectionBounds: Rect) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val x = (selectionBounds.center.x - popupContentSize.width / 2f).roundToInt()
        val above = selectionBounds.top.roundToInt() - popupContentSize.height
        val y = if (above >= 0) above else selectionBounds.bottom.roundToInt()
        return IntOffset(
            x.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            y.coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0)),
        )
    }
}

private const val ParagraphLocation = "article-paragraph-location"
private const val ParagraphOffset = "article-paragraph-offset"

private fun AnnotatedString.paragraphLocation(): Pair<Int, Int>? {
    val location = getStringAnnotations(ParagraphLocation, 0, length).singleOrNull()?.item ?: return null
    return location.substringBefore(':').toInt() to location.substringAfter(':').toInt()
}

@Composable
private fun ArticleActions(
    actions: List<LibraryAction>, primary: LibraryAction?, modifier: Modifier, extra: @Composable () -> Unit = {},
) {
    Card(modifier.fillMaxWidth().testTag("article-actions"), colors = filledCardColors()) {
        FlowRow(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            actions.forEach { action ->
                if (action.label == R.string.article_copy_all && !action.enabled) {
                    OutlinedButton(onClick = action.onClick, enabled = false, colors = themedOutlinedButtonColors()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(painterResource(action.icon), null, Modifier.size(16.dp))
                            Text(stringResource(action.label))
                        }
                    }
                } else LibraryActionButton(action, primary = action == primary)
            }
            extra()
        }
    }
}

@Composable
private fun ReadingParagraph(text: String, highlight: IntRange?, currentCharacter: Int?, followPlayback: Boolean, modifier: Modifier, untranslated: Boolean, chapter: Int, paragraph: Int, annotateOffsets: Boolean) {
    val requester = remember { BringIntoViewRequester() }
    var layout by remember(text) { mutableStateOf<TextLayoutResult?>(null) }
    val bounds = layout?.let { measured ->
        if (highlight != null && highlight.first >= 0 && highlight.last < text.length) {
            val firstLine = measured.getLineForOffset(highlight.first)
            val lastLine = measured.getLineForOffset(highlight.last)
            Rect(0f, measured.getLineTop(firstLine), 1f, measured.getLineBottom(lastLine))
        } else null
    }
    LaunchedEffect(highlight, bounds, followPlayback) {
        if (followPlayback && bounds != null) requester.bringIntoView(bounds)
    }
    val highlightBackground = MaterialTheme.colorScheme.tertiaryContainer
    val highlightText = MaterialTheme.colorScheme.onTertiaryContainer
    val selectableText = remember(text, chapter, paragraph, annotateOffsets) {
        buildAnnotatedString {
            append(text)
            addStringAnnotation(ParagraphLocation, "$chapter:$paragraph", 0, text.length)
            if (annotateOffsets) {
                // A selected slice rebases its ranges. Keep the source offset for repeated words.
                text.indices.forEach { addStringAnnotation(ParagraphOffset, it.toString(), it, it + 1) }
            }
        }
    }
    val body = remember(selectableText, highlight, currentCharacter, highlightBackground, highlightText) {
        buildAnnotatedString {
            append(selectableText)
            if (highlight != null && !highlight.isEmpty() && highlight.first >= 0 && highlight.last < text.length) {
                val start = highlight.first
                val end = highlight.last + 1
                addStyle(SpanStyle(color = highlightText, background = highlightBackground), start, end)
                if (currentCharacter != null && currentCharacter in highlight) {
                    val count = text.codePointCount(start, end)
                    val width = minOf(3, count)
                    val index = text.codePointCount(start, currentCharacter)
                    val yellowStart = text.offsetByCodePoints(start, (index - 1).coerceIn(0, count - width))
                    val yellowEnd = text.offsetByCodePoints(yellowStart, width)
                    addStyle(SpanStyle(color = Color(0xFF252100), background = Color(0xFFFFF176)), yellowStart, yellowEnd)
                }
            }
        }
    }
    val highlighted = if (highlight == null) Modifier else Modifier.testTag("highlighted-sentence")
    val displayText = if (untranslated) buildAnnotatedString { append(body); addStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant), 0, body.length) } else body
    Text(displayText, modifier.fillMaxWidth().padding(vertical = 3.dp).then(highlighted).bringIntoViewRequester(requester),
        style = MaterialTheme.typography.bodyLarge, onTextLayout = { layout = it })
}
