package com.elainalisten.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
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
    val available = listOfNotNull(actions.queue, source, actions.save)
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
        Box(Modifier.fillMaxWidth().weight(1f)) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().testTag("article-body").pointerInput(floatingActions) {
                    if (floatingActions) observePlainTap { tap(null, null) }
                },
                state = list,
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp,
                    bottom = if (returnToPlayback) 64.dp else 10.dp),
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
                }
                visible.chapters.forEachIndexed { chapterIndex, chapter ->
                    val originalChapter = chapterIndex + chapterOffset
                    if (hasHeading(chapter.title)) {
                        item(key = "chapter-$originalChapter") {
                            Text(chapter.title, style = MaterialTheme.typography.titleLarge)
                        }
                    }
                    itemsIndexed(chapter.paragraphs, key = { index, _ -> "paragraph-$originalChapter-$index" }) { index, paragraph ->
                        var menuOpen by remember { mutableStateOf(false) }
                        val interactions = Modifier.pointerInput(originalChapter, index) {
                            detectTapGestures(onTap = { tap(originalChapter, index) }, onLongPress = { menuOpen = true })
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
                            )
                            if (menuOpen) {
                                DropdownMenu(expanded = true, onDismissRequest = { menuOpen = false }) {
                                    if (onRead != null || showTranslated) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.article_read_paragraph)) },
                                            onClick = {
                                                menuOpen = false
                                                if (showTranslated && translationState?.isCompleted(originalChapter, index) == true) checkNotNull(reading).playTranslation(checkNotNull(plan), checkNotNull(translated),
                                                    originalChapter, index, alignPlayback = false, downloadSource)
                                                else onRead?.invoke(originalChapter, index)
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
                                            val copied = try {
                                                val clipboard = app.getSystemService(ClipboardManager::class.java)
                                                clipboard?.setPrimaryClip(ClipData.newPlainText(null, paragraph.trim()))
                                                clipboard != null
                                            } catch (_: Exception) {
                                                false
                                            }
                                            if (copied && Build.VERSION.SDK_INT < 33) {
                                                Toast.makeText(app, R.string.article_copied, Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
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

private suspend fun androidx.compose.ui.input.pointer.PointerInputScope.observePlainTap(onTap: () -> Unit) {
    awaitEachGesture {
        val downAt = awaitFirstDown(pass = PointerEventPass.Final).uptimeMillis
        val up = waitForUpOrCancellation(pass = PointerEventPass.Final)
        if (up != null && up.uptimeMillis - downAt < viewConfiguration.longPressTimeoutMillis) onTap()
    }
}

@Composable
private fun ArticleActions(
    actions: List<LibraryAction>, primary: LibraryAction?, modifier: Modifier, extra: @Composable () -> Unit = {},
) {
    Card(modifier.fillMaxWidth().testTag("article-actions"), colors = filledCardColors()) {
        FlowRow(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            actions.forEach { action -> LibraryActionButton(action, primary = action == primary) }
            extra()
        }
    }
}

@Composable
private fun ReadingParagraph(text: String, highlight: IntRange?, currentCharacter: Int?, followPlayback: Boolean, modifier: Modifier, untranslated: Boolean = false) {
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
    val body = remember(text, highlight, currentCharacter, highlightBackground, highlightText) {
        buildAnnotatedString {
            append(text)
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
