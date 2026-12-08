package com.elainalisten.ui

import android.util.Patterns
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.elainalisten.R
import com.elainalisten.article.ReadableArticle
import com.elainalisten.article.ArticleExtractor
import com.elainalisten.article.PixivNovel
import com.elainalisten.article.PixivSeries
import com.elainalisten.ElainaApplication
import com.elainalisten.comic.ui.ComicHome
import com.elainalisten.comic.ui.ComicReader
import com.elainalisten.comic.ui.ComicManagement
import com.elainalisten.browser.BrowserTabs
import com.elainalisten.browser.BrowserSession
import com.elainalisten.browser.WebAddress
import com.elainalisten.data.Bookmark
import com.elainalisten.data.RecommendationRank
import com.elainalisten.data.pendingPixivMetadata
import com.elainalisten.data.InterestProfile
import com.elainalisten.data.RecommendationPreferences
import com.elainalisten.mcp.McpBridge
import com.elainalisten.playback.ReadingViewModel
import com.elainalisten.tts.Voice
import com.elainalisten.tts.DownloadedArticle
import com.elainalisten.ui.theme.AppearancePreferences
import com.elainalisten.ui.theme.themeGold
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.elainalisten.data.PixivCatalog

private enum class HomeInputMode { AddressOrText, Text }
private data class HomeWebReading(val tab: BrowserSession, val navigationVersion: Long)
private val explicitAddress = Regex("[A-Za-z][A-Za-z0-9+.-]*://\\S+")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ElainaApp(
    reading: ReadingViewModel,
    tabs: BrowserTabs,
    mcp: McpBridge,
    appearance: AppearancePreferences,
    openPlayer: StateFlow<Boolean>,
    onPlayerOpened: () -> Unit,
) {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as ElainaApplication
    val navController = rememberNavController()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val limit = stringResource(R.string.browser_tab_limit, BrowserTabs.maxTabs)
    var focusRecommendations by rememberSaveable { mutableStateOf(false) }
    var homeInput by rememberSaveable { mutableStateOf<HomeInputMode?>(null) }
    var inputError by rememberSaveable { mutableStateOf<Int?>(null) }
    var homeWebReading by remember { mutableStateOf<HomeWebReading?>(null) }
    var savedArticleId by rememberSaveable { mutableStateOf<String?>(null) }
    var downloadedArticleId by rememberSaveable { mutableStateOf<String?>(null) }
    var downloadRequest by remember { mutableStateOf<ReadableArticle?>(null) }
    var seriesDownloadRequest by remember { mutableStateOf<PixivCatalog?>(null) }
    var importSeriesId by rememberSaveable { mutableStateOf<String?>(null) }
    var shelfUpdateProgress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var joiningSeries by remember { mutableStateOf(emptySet<String>()) }
    var likingSeries by remember { mutableStateOf(emptySet<String>()) }
    val catalogs by reading.catalogs.collectAsStateWithLifecycle()
    val imports by reading.seriesImports.collectAsStateWithLifecycle()
    val allBookmarks by reading.bookmarks.collectAsStateWithLifecycle()
    val allFavorites by reading.favorites.collectAsStateWithLifecycle()
    val allQueue by reading.queue.collectAsStateWithLifecycle()
    val recommendationLibrary = reading.recommendationLibrary
    val recommendationState = remember { RecommendationViewState() }
    val recommendationPreferences = remember(reading) { RecommendationPreferences(reading.getApplication()) }
    var recommendationLimit by remember { mutableIntStateOf(recommendationPreferences.batchLimit) }
    val novelRecommendations = remember(reading) {
        com.elainalisten.data.NovelRecommendations(reading.getApplication(), recommendationLibrary)
    }
    val interestTags by recommendationLibrary.interests.collectAsStateWithLifecycle(initialValue = emptyList())
    var editingTags by remember { mutableStateOf<Pair<Bookmark, List<String>>?>(null) }
    editingTags?.let { (bookmark, tags) ->
        WorkTagDialog(bookmark.displayName ?: bookmark.title, tags, onSave = { added, removed ->
            editingTags = null
            scope.launch {
                recommendationLibrary.editWork(Bookmark.workKey(bookmark.id, bookmark.url), added, removed)
                recommendationLibrary.refreshCurrent()
            }
        }, onDismiss = { editingTags = null })
    }
    val bookmarksByWork = remember(allBookmarks) {
        allBookmarks.filterNot(Bookmark::isWebsite).associateBy { Bookmark.workKey(it.id, it.url) }
    }
    val savedWorks = bookmarksByWork.keys
    val favorites = remember(allFavorites, bookmarksByWork) {
        allFavorites.associate { favorite ->
            favorite.workKey to (bookmarksByWork[favorite.workKey]?.let(favorite::withBookmarkDetails) ?: favorite.bookmark)
        }
    }
    val queueByWork = remember(allQueue) { allQueue.associateBy { Bookmark.workKey(it.id, it.sourceUrl) } }
    val queuedWorks = queueByWork.keys
    fun isSeriesChapter(article: ReadableArticle): Boolean {
        if (article.pixivSeries != null) return true
        val id = PixivNovel.novelId(article.sourceUrl) ?: return false
        return catalogs.values.any { catalog -> catalog.entries.any { it.id == id } }
    }
    var pendingRemoval by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    pendingRemoval?.let { (title, remove) ->
        ConfirmRemoval(R.string.bookmarks_remove, title, onDismiss = { pendingRemoval = null }) {
            pendingRemoval = null
            remove()
        }
    }
    val backStackEntry by navController.currentBackStackEntryAsState()
    val destination = Destination.entries.firstOrNull {
        it.route == backStackEntry?.destination?.route
    } ?: Destination.Home
    val isTopLevel = destination in topLevelDestinations
    val isComic = destination in listOf(Destination.Comic, Destination.ComicReader, Destination.ComicManagement)

    fun openComic(id: String) {
        navController.navigate("comic-reader/${android.net.Uri.encode(id)}") { launchSingleTop = true }
    }

    fun select(destination: Destination) {
        if (destination != Destination.Browser) homeWebReading = null
        if (destination == Destination.Player) {
            navController.navigate(destination.route) { launchSingleTop = true }
            return
        }
        navController.navigate(destination.route) {
            launchSingleTop = true
            restoreState = destination != Destination.Home
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = isTopLevel
            }
        }
    }

    fun showInput(mode: HomeInputMode) {
        inputError = null
        homeInput = mode
    }

    fun submitHomeInput(input: String) {
        val text = input.trim()
        val isAddress = homeInput == HomeInputMode.AddressOrText &&
            (explicitAddress.matches(text) || Patterns.WEB_URL.matcher(text).matches())
        if (isAddress) {
            val tab = tabs.current
            val address = WebAddress.fromInput(text)
            if (address != null && tab.open(address)) {
                homeInput = null
                homeWebReading = HomeWebReading(tab, tab.manualNavigationVersion)
                select(Destination.Browser)
            } else inputError = R.string.browser_unsupported
            return
        }
        val article = ArticleExtractor.fromText(text, resources.getString(R.string.browser_selection_title))
        if (article == null) {
            inputError = R.string.browser_selection_failed
            return
        }
        homeInput = null
        reading.playArticle(article)
        select(Destination.Player)
    }

    LaunchedEffect(homeWebReading, destination, tabs.current) {
        val request = homeWebReading ?: return@LaunchedEffect
        if (destination != Destination.Browser || tabs.current !== request.tab) {
            homeWebReading = null
            return@LaunchedEffect
        }
        val page = snapshotFlow { request.tab.state }.first { !it.loading }
        if (page.error != null || request.tab.manualNavigationVersion != request.navigationVersion || request.tab.homeVisible) {
            homeWebReading = null
            return@LaunchedEffect
        }
        val extracted = withTimeoutOrNull(20_000) {
            request.tab.extractArticle(resources.getString(R.string.article_title))
        }
        if (request.tab.manualNavigationVersion != request.navigationVersion || page.revision != request.tab.state.revision ||
            request.tab.homeVisible) {
            homeWebReading = null
            return@LaunchedEffect
        }
        homeWebReading = null
        val article = extracted?.article?.takeUnless { it.incomplete }
        if (article != null) {
            reading.playArticle(article)
            select(Destination.Player)
        } else scope.launch {
            snackbar.showSnackbar(resources.getString(when {
                extracted == null -> R.string.browser_extract_timeout
                extracted.pixivFailed -> R.string.pixiv_extract_failed
                else -> R.string.browser_extract_failed
            }))
        }
    }

    fun open(destination: Destination) {
        navController.navigate(destination.route) {
            launchSingleTop = true
        }
    }

    suspend fun queueFeedback(count: Int?) {
        val message = when (count) {
            null -> resources.getString(R.string.queue_catalog_failed)
            0 -> resources.getString(R.string.queue_already_added)
            else -> resources.getString(R.string.queue_added, count)
        }
        snackbar.showSnackbar(message)
    }

    fun enqueue(article: ReadableArticle) {
        scope.launch { queueFeedback(reading.addToQueue(article)) }
    }

    fun enqueueSeries(id: String, article: ReadableArticle? = null) {
        if (id in joiningSeries) return
        joiningSeries = joiningSeries + id
        scope.launch {
            val entries = catalogs[id]?.entries.orEmpty()
            val partial = entries.any { "pixiv:${it.id}" in queuedWorks }
            val count = try {
                reading.addPixivSeries(id, article)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            } finally {
                joiningSeries = joiningSeries - id
            }
            if (partial && count != null && count > 0) snackbar.showSnackbar(resources.getString(R.string.series_added_missing, count))
            else if (count == 0 && entries.any { "pixiv:${it.id}" !in queuedWorks }) {
                snackbar.showSnackbar(resources.getString(R.string.series_queue_unavailable))
            }
            else queueFeedback(count)
        }
    }

    fun saveSeries(id: String, article: ReadableArticle? = null, retryId: String? = null) {
        importSeriesId = id
        if (id in imports) return
        scope.launch {
            val result = reading.savePixivSeries(id, article, retryId) ?: return@launch
            if (result.saved == result.total) importSeriesId = null
            val message = when {
                result.added == 0 -> return@launch
                result.saved > result.added -> resources.getString(R.string.series_added_missing, result.added)
                else -> resources.getString(R.string.series_import_progress, result.saved, result.total)
            }
            snackbar.showSnackbar(message)
        }
    }

    fun updateShelf(series: Map<String, String>) {
        if (shelfUpdateProgress != null) return
        if (series.isEmpty()) {
            scope.launch { snackbar.showSnackbar(resources.getString(R.string.my_update_none)) }
            return
        }
        shelfUpdateProgress = 1 to series.size
        scope.launch {
            var failed = 0
            var added = 0
            try {
                series.entries.forEachIndexed { index, (id, title) ->
                    shelfUpdateProgress = (index + 1) to series.size
                    val result = try {
                        reading.refreshPixivCatalog(id, title)?.let { reading.savePixivSeries(id, null) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    if (result == null || result.saved < result.total) failed++
                    added += result?.added ?: 0
                    if (index < series.size - 1) delay(500)
                }
            } finally {
                shelfUpdateProgress = null
            }
            val message = if (failed == series.size) resources.getString(R.string.my_update_failed)
            else resources.getString(R.string.my_update_result, series.size - failed, added, failed)
            snackbar.showSnackbar(message)
        }
    }

    @Composable
    fun libraryActions(
        article: ReadableArticle? = null,
        series: PixivSeries? = article?.pixivSeries,
        currentWork: String? = null,
    ): ArticleLibraryActions {
        val work = currentWork ?: remember(article) { article?.let { Bookmark.workKey(Bookmark.idFor(it), it.sourceUrl) } }
        val novel = PixivNovel.novelId(article?.sourceUrl)
        val knownSeries = series ?: novel?.let { id ->
            catalogs.values.firstOrNull { catalog -> catalog.entries.any { it.id == id } }
                ?.let { PixivSeries(it.id, it.title, null) }
        }
        val catalog = knownSeries?.let { catalogs[it.id] }
        val entries = catalog?.entries.orEmpty()
        val seriesWorks = entries.map { "pixiv:${it.id}" }.toSet()
        val seriesQueued = seriesWorks.isNotEmpty() && queuedWorks.containsAll(seriesWorks)
        val seriesSaved = seriesWorks.isNotEmpty() && savedWorks.containsAll(seriesWorks)
        return ArticleLibraryActions(
            queue = article?.takeUnless { it.incomplete }?.let {
                LibraryAction(R.string.queue_add, R.string.queue_item_added, R.drawable.ic_queue,
                    {
                        val queued = queueByWork[work]
                        if (queued != null) reading.removeQueueEntry(queued.id) else enqueue(it)
                    }, added = work in queuedWorks)
            },
            save = article?.takeUnless { it.incomplete }?.let {
                val bookmark = bookmarksByWork[work]
                val saved = remember(bookmark?.article, it.pixivFull) {
                    bookmark != null && (!it.pixivFull || bookmark.hasFullPixiv())
                }
                LibraryAction(R.string.bookmarks_save, R.string.bookmarks_saved, R.drawable.ic_bookmark,
                    {
                        if (saved && bookmark != null) pendingRemoval = (bookmark.displayName ?: bookmark.title) to {
                            reading.deleteBookmark(bookmark.id)
                        } else reading.saveBookmark(it)
                    }, added = saved)
            },
            seriesQueue = knownSeries?.let {
                LibraryAction(R.string.queue_add_series, R.string.queue_series_added, R.drawable.ic_queue,
                    {
                        if (seriesQueued) reading.removeQueueWorks(seriesWorks) else enqueueSeries(it.id, article)
                    }, added = seriesQueued, busy = it.id in joiningSeries)
            },
            seriesSave = knownSeries?.let {
                LibraryAction(R.string.bookmarks_save_series, R.string.bookmarks_series_added, R.drawable.ic_bookmark,
                    {
                        if (seriesSaved) pendingRemoval = (catalog?.title ?: it.title) to {
                            reading.removeSavedPixivWorks(seriesWorks)
                        } else saveSeries(it.id, article)
                    }, added = seriesSaved, busy = it.id in imports)
            },
        )
    }

    @Composable
    fun WatchCatalog(series: PixivSeries?) {
        LaunchedEffect(series?.id, series?.title) {
            if (series != null) reading.refreshPixivCatalog(series.id, series.title)
        }
    }

    val shouldOpenPlayer by openPlayer.collectAsStateWithLifecycle()
    LaunchedEffect(shouldOpenPlayer) {
        if (shouldOpenPlayer) {
            select(Destination.Player)
            onPlayerOpened()
        }
    }

    val safeInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    var creativeCreateRequest by remember(backStackEntry) { mutableStateOf(false) }
    var creativeEditing by remember(backStackEntry) { mutableStateOf(false) }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = safeInsets,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            Column {
                if (destination != Destination.ComicReader && (destination != Destination.Creative || !creativeEditing)) TopAppBar(
                    modifier = if (destination == Destination.Browser) Modifier.testTag("browser-top-bar") else Modifier,
                    expandedHeight = if (destination == Destination.Browser) 48.dp else 64.dp,
                    windowInsets = safeInsets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
                    title = {
                        if (destination != Destination.Browser) {
                            Text(stringResource(destination.title), fontWeight = FontWeight.SemiBold)
                        }
                    },
                    navigationIcon = {
                        val previousRoute = navController.previousBackStackEntry?.destination?.route
                        if (!isTopLevel ||
                            (destination == Destination.Browser && previousRoute == Destination.Recommendations.route)) {
                            IconButton(onClick = { navController.popBackStack() }) {
                                Icon(
                                    painterResource(R.drawable.ic_back),
                                    contentDescription = stringResource(R.string.navigate_back),
                                )
                            }
                        }
                    },
                    actions = {
                        if (destination == Destination.Home) {
                            IconButton(onClick = { open(Destination.Creative) }) {
                                Icon(painterResource(Destination.Creative.icon), stringResource(Destination.Creative.title))
                            }
                        }
                        if (destination == Destination.Creative) {
                            IconButton(onClick = { creativeCreateRequest = true }) {
                                Icon(painterResource(R.drawable.ic_add), stringResource(R.string.creative_add))
                            }
                        }
                        if (destination == Destination.Browser) {
                            BrowserTabActions(tabs) { scope.launch { snackbar.showSnackbar(limit) } }
                        }
                        if (destination == Destination.Article || destination == Destination.ReadingArticle ||
                            destination == Destination.SavedArticle || destination == Destination.DownloadArticle) {
                            ReaderAppearanceMenu(appearance)
                        }
                        if (destination == Destination.My || destination == Destination.Browser) {
                            IconButton(onClick = { open(Destination.Settings) }) {
                                Icon(
                                    painterResource(Destination.Settings.icon),
                                    contentDescription = stringResource(Destination.Settings.title),
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                    ),
                )
                if (destination == Destination.Browser && !tabs.collapsed) BrowserAddressBar(tabs.current)
            }
        },
        bottomBar = {
            if (destination != Destination.Player && (destination != Destination.Creative || !creativeEditing)) Column {
                if (!isComic) {
                    val playback by reading.state.collectAsStateWithLifecycle()
                    val cover = playback.bookmarkId?.let { id -> bookmarksByWork[Bookmark.workKey(id, playback.article?.sourceUrl)] }
                    val queued = allQueue.firstOrNull { it.id == playback.queueEntryId }
                    MiniPlayer(playback, reading::togglePlayback,
                        onOpen = { select(Destination.Player) }, onQueue = { open(Destination.Queue) },
                        coverUrl = queued?.coverUrl ?: cover?.coverUrl,
                        coverAttemptedAt = queued?.coverAttemptedAt ?: cover?.coverAttemptedAt)
                }
                if (isTopLevel) NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp,
                    windowInsets = safeInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                ) {
                    topLevelDestinations.forEach { item ->
                        NavigationBarItem(
                            selected = item == destination,
                            onClick = { if (item != destination) select(item) },
                            icon = {
                                Icon(painterResource(item.icon), null, Modifier.size(24.dp))
                            },
                            label = { Text(stringResource(item.title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            modifier = Modifier.testTag("tab-${item.route}"),
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            ),
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = Destination.Home.route,
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).clipToBounds(),
        ) {
            composable(Destination.Home.route) {
                val resume by reading.resume.collectAsStateWithLifecycle()
                val playback by reading.state.collectAsStateWithLifecycle()
                val downloads by reading.downloads.items.collectAsStateWithLifecycle()
                val workProgress by reading.workProgress.collectAsStateWithLifecycle()
                val history = remember(workProgress, bookmarksByWork, favorites) {
                    (favorites + bookmarksByWork).mapNotNull { (key, bookmark) ->
                        workProgress[key]?.let { it.heardAt to it.applyTo(bookmark) }
                            ?: bookmark.takeIf { it.hasListeningProgress() || it.completed }?.let { it.updatedAt to it }
                    }.sortedByDescending { it.first }.map { it.second }
                }
                val draft = resume
                val recent = draft?.bookmark?.let { bookmark ->
                    bookmark.copy(displayName = bookmarksByWork[Bookmark.workKey(bookmark.id, bookmark.url)]?.displayName)
                }
                HomePage(
                    bookmarkCount = bookmarksByWork.size,
                    queueCount = allQueue.count { !it.completed },
                    downloadCount = downloads.size,
                    favoriteCount = favorites.size,
                    recentItems = history.filterNot { it.id == recent?.id }.take(12),
                    recommendationState = recommendationState,
                    recent = recent,
                    onBookmarks = { open(Destination.Bookmarks) },
                    onQueue = { open(Destination.Queue) },
                    onDownloads = { open(Destination.Downloads) },
                    onFavorites = { open(Destination.Favorites) },
                    onRecommendations = { open(Destination.Recommendations) },
                    focusRecommendations = focusRecommendations,
                    onRecommendationsFocused = { focusRecommendations = false },
                    onInput = { showInput(HomeInputMode.AddressOrText) },
                    onRecent = { if (reading.restoreBookmark(it)) select(Destination.Player) },
                    onResume = {
                        if (draft != null) {
                            val sameReading = playback.bookmarkId == draft.bookmark.id && playback.queueEntryId == draft.queueEntryId
                            val ready = if (sameReading) {
                                if (!playback.playRequested) reading.togglePlayback()
                                true
                            } else reading.restoreResume(draft) { open(Destination.Queue) }
                            if (ready) select(Destination.Player)
                        }
                    },
                )
            }
            composable(Destination.Comic.route) {
                ComicHome(app, tabs.current, ::openComic, { select(Destination.Browser) }, { open(Destination.ComicManagement) })
            }
            composable(Destination.ComicReader.route) { entry ->
                ComicReader(app, entry.arguments?.getString("comicId").orEmpty()) { navController.popBackStack() }
            }
            composable(Destination.ComicManagement.route) {
                ComicManagement(app, ::openComic) { select(Destination.Browser) }
            }
            composable(Destination.NovelManagement.route) {
                PageColumn {
                    listOf(Destination.Bookmarks, Destination.Favorites, Destination.Downloads, Destination.Queue)
                        .forEach { item -> PreferenceRow(item.icon, item.title, onClick = { open(item) }) }
                }
            }
            composable(Destination.My.route) {
                val downloads by reading.downloads.items.collectAsStateWithLifecycle()
                val catalogSnapshot = catalogs
                val series by produceState<Map<String, String>?>(null, bookmarksByWork, catalogSnapshot) {
                    value = null
                    value = withContext(Dispatchers.Default) {
                        val catalogIdsByWork = catalogSnapshot.values.flatMap { catalog ->
                            catalog.entries.map { "pixiv:${it.id}" to catalog.id }
                        }.toMap()
                        buildMap {
                            for ((work, bookmark) in bookmarksByWork) {
                                if (!work.startsWith("pixiv:")) continue
                                val catalogId = catalogIdsByWork[work]
                                val legacySeries = if (catalogId == null) bookmark.pixivSeries() else null
                                val id = catalogId ?: legacySeries?.id ?: continue
                                val title = catalogSnapshot[id]?.title ?: legacySeries?.title
                                put(id, title?.takeIf(String::isNotBlank)
                                    ?: resources.getString(R.string.pixiv_series_fallback, id))
                            }
                        }
                    }
                }
                MyPage(
                    books = bookmarksByWork.values.toList(),
                    series = series?.size ?: 0,
                    queue = allQueue.size,
                    downloads = downloads.size,
                    likes = favorites.size,
                    updateProgress = shelfUpdateProgress,
                    onUpdate = series?.let { targets -> { updateShelf(targets) } },
                    onNavigate = {
                        if (it == Destination.Recommendations) {
                            focusRecommendations = true
                            select(Destination.Home)
                        } else open(it)
                    },
                    onBook = { bookmark ->
                        savedArticleId = bookmark.id
                        open(Destination.SavedArticle)
                    })
            }
            composable(Destination.Creative.route) { entry ->
                val active = entry == backStackEntry
                CreativePage(
                    onSettings = { open(Destination.AiSettings) },
                    createRequest = active && creativeCreateRequest,
                    onCreateConsumed = { if (active) creativeCreateRequest = false },
                    onEditorStateChanged = { editing -> if (active) creativeEditing = editing },
                )
            }
            composable(Destination.AiSettings.route) { AiSettingsPage() }
            composable(Destination.Browser.route) {
                val browser = tabs.current
                val page = browser.state
                val directSeries = PixivNovel.seriesId(page.url)
                val novel = PixivNovel.novelId(page.url)
                var episodeSeries by remember(browser, page.revision) { mutableStateOf<PixivSeries?>(null) }
                LaunchedEffect(browser, page.revision, page.loading, page.error) {
                    if (!page.loading && page.error == null && novel != null) episodeSeries = reading.identifyPixivSeries(browser, novel)
                }
                val series = directSeries?.let { PixivSeries(it, browser.currentTitle.orEmpty(), null) } ?: episodeSeries
                WatchCatalog(series.takeIf { !page.loading && page.error == null })
                key(browser) { BrowserPage(
                    browser = browser,
                    collapsed = tabs.collapsed,
                    websites = allBookmarks.filter(Bookmark::isWebsite),
                    onSaveWebsite = reading::saveWebsite,
                    onRemoveWebsite = reading::deleteBookmark,
                    onPinWebsite = reading::pinWebsite,
                    onWebsiteIcon = reading::setWebsiteIcon,
                    seriesActions = libraryActions(series = series),
                    onMessage = { snackbar.showSnackbar(it) },
                    onExtracted = {
                        reading.showArticle(it)
                        open(Destination.Article)
                    },
                    onReadText = {
                        reading.playArticle(it)
                        select(Destination.Player)
                    },
                    onStartAt = { content, chapter, paragraph, fallback ->
                        reading.playArticle(content, chapter, paragraph)
                        select(Destination.Player)
                        if (fallback) scope.launch {
                            snackbar.showSnackbar(resources.getString(R.string.browser_read_from_here_fallback))
                        }
                    },
                ) }
            }
            composable(Destination.Article.route) {
                val article by reading.preview.collectAsStateWithLifecycle()
                article?.let { content ->
                    WatchCatalog(content.pixivSeries)
                    ArticlePage(content, appearance, libraryActions(content), floatingActions = false) { chapter, paragraph ->
                        reading.playArticle(content, chapter, paragraph)
                        navController.popBackStack(Destination.Browser.route, inclusive = false)
                        select(Destination.Player)
                    }
                }
            }
            composable(Destination.Player.route) {
                PlayerPage(reading, onOpenBrowser = { select(Destination.Browser) },
                    onReadOriginal = { open(Destination.ReadingArticle) },
                    onOpenQueue = { open(Destination.Queue) },
                    libraryActions = { article, work -> libraryActions(article, currentWork = work) },
                    onOpenAzure = { open(Destination.Azure) })
            }
            composable(Destination.Queue.route) {
                QueuePage(reading, catalogs, onPlayer = { select(Destination.Player) }, onFailure = {
                    scope.launch { snackbar.showSnackbar(resources.getString(R.string.queue_failed)) }
                }, onDownload = { id ->
                    scope.launch {
                        val article = withTimeoutOrNull(30_000) { reading.queueDownloadSource(id) }
                        if (article != null && !article.incomplete) downloadRequest = article
                        else snackbar.showSnackbar(resources.getString(R.string.queue_failed))
                    }
                })
            }
            composable(Destination.Downloads.route) {
                val progress by reading.workProgress.collectAsStateWithLifecycle()
                DownloadsPage(reading.downloads, catalogs, progress, onPlay = { id, resume ->
                    scope.launch {
                        reading.downloads.article(id)?.let { content ->
                            reading.playDownloaded(content, resumeSaved = resume)
                            select(Destination.Player)
                        }
                    }
                }, onOriginal = { id ->
                    downloadedArticleId = id
                    open(Destination.DownloadArticle)
                })
            }
            composable(Destination.DownloadArticle.route) {
                val id = downloadedArticleId
                val items by reading.downloads.items.collectAsStateWithLifecycle()
                val content by produceState<DownloadedArticle?>(null, id) {
                    value = id?.let { reading.downloads.article(it) }
                }
                content?.let { download ->
                    val canPlay = items.any { it.id == id && it.complete }
                    ArticlePage(download.article, appearance, libraryActions(download.article), reading = reading,
                        seriesChapter = isSeriesChapter(download.article), downloadSource = download,
                        onRead = if (!canPlay) null else {
                            { chapter, paragraph ->
                                reading.readFromOriginal(download.article, chapter, paragraph, download)
                                select(Destination.Player)
                            }
                        })
                }
            }
            composable(Destination.Interests.route) {
                LaunchedEffect(allBookmarks, allFavorites, allQueue) { recommendationLibrary.refreshCurrent() }
                InterestsPage(interestTags,
                    onEdit = { original, tag, weight ->
                        scope.launch { recommendationLibrary.editInterest(original, tag, weight) }
                    },
                    onBlock = { tag, blocked -> scope.launch { recommendationLibrary.updateInterest(tag, blocked) } },
                    onDelete = { tag -> scope.launch { recommendationLibrary.updateInterest(tag, deleted = true) } })
            }
            composable(Destination.Recommendations.route) {
                val workTags by recommendationLibrary.workTags.collectAsStateWithLifecycle(initialValue = emptyList())
                LaunchedEffect(allBookmarks, allFavorites, allQueue) { recommendationLibrary.refreshCurrent() }
                val works = savedWorks + favorites.keys
                val pendingTags = remember(works, workTags) { workTags.filter { it.workKey in works }.pendingPixivMetadata().size }
                RecommendationsPage(works.isNotEmpty(), InterestProfile.suppressedTags(interestTags),
                    onInterests = { open(Destination.Interests) },
                    onOpen = { url -> if (tabs.current.open(url)) open(Destination.Browser) },
                    onFeedback = recommendationLibrary::respond,
                    state = recommendationState,
                    pendingPixivTags = pendingTags,
                    backfill = novelRecommendations::backfillPixivTags,
                    sampleSize = works.size,
                    batchLimit = recommendationLimit,
                    onBatchLimit = {
                        recommendationPreferences.batchLimit = it
                        recommendationLimit = it
                    },
                    onBlock = { recommendationLibrary.updateInterest(it, blocked = true) },
                    excluded = remember(allBookmarks, favorites, allQueue) {
                        (allBookmarks.mapNotNull(Bookmark::url) + favorites.values.mapNotNull(Bookmark::url) +
                            allQueue.mapNotNull { it.sourceUrl })
                            .filter(WebAddress::isAllowed).map(RecommendationRank::key).toSet()
                    },
                    search = { batch, report ->
                        novelRecommendations.search(allBookmarks, favorites.values.toList(), allQueue, catalogs,
                            recommendationLimit, batch, report)
                    })
            }
            composable(Destination.Favorites.route) {
                LaunchedEffect(reading) { reading.backfillLibraryCovers() }
                val progress by reading.workProgress.collectAsStateWithLifecycle()
                FavoritesPage(favorites.values.toList(), progress,
                    onResume = { if (reading.restoreBookmark(it)) select(Destination.Player) },
                    onOpenOriginal = { savedArticleId = it.id; open(Destination.SavedArticle) },
                    onUnlike = { reading.setBookmarkLiked(it, false) },
                    onDownload = { bookmark -> downloadRequest = runCatching(bookmark::readArticle).getOrNull() })
            }
            composable(Destination.ReadingArticle.route) {
                val state by reading.state.collectAsStateWithLifecycle()
                state.article?.let { article ->
                    WatchCatalog(article.pixivSeries)
                    ArticlePage(article, appearance, libraryActions(article),
                        currentParagraph = state.chapterIndex to state.paragraphIndex,
                        currentSentence = state.sentenceRange,
                        onOpenSource = { url -> if (tabs.current.open(url)) select(Destination.Browser) },
                        showStart = false,
                        reading = reading, seriesChapter = isSeriesChapter(article),
                        onRead = { chapter, paragraph ->
                            reading.readFromOriginal(article, chapter, paragraph)
                            select(Destination.Player)
                        })
                }
            }
            composable(Destination.Bookmarks.route) {
                BookmarksPage(reading, catalogs, queuedWorks, favorites.keys, onOpenPlayer = { select(Destination.Player) },
                    onShowFailures = { importSeriesId = it },
                    onDownload = { bookmark -> downloadRequest = runCatching(bookmark::readArticle).getOrNull() },
                    onQueueSeries = { enqueueSeries(it.id) },
                    onLikeSeries = { catalog ->
                        if (catalog.id !in likingSeries) {
                            likingSeries = likingSeries + catalog.id
                            scope.launch {
                                try {
                                    val (added, skipped, unavailable) = reading.likeSeries(catalog)
                                    snackbar.showSnackbar(resources.getString(R.string.library_like_series_result,
                                        added, skipped, unavailable))
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    snackbar.showSnackbar(resources.getString(R.string.library_like_series_failed))
                                } finally {
                                    likingSeries = likingSeries - catalog.id
                                }
                            }
                        }
                    },
                    onDownloadSeries = { seriesDownloadRequest = it },
                    onSetLiked = reading::setBookmarkLiked,
                    onEditTags = { bookmark ->
                        scope.launch {
                            val key = Bookmark.workKey(bookmark.id, bookmark.url)
                            editingTags = bookmark to recommendationLibrary.refreshCurrent()[key]?.tags().orEmpty()
                        }
                    },
                    onAddQueue = { bookmark ->
                        val queued = queueByWork[Bookmark.workKey(bookmark.id, bookmark.url)]
                        if (queued != null) reading.removeQueueEntry(queued.id)
                        else scope.launch {
                            val article = withContext(Dispatchers.Default) { runCatching(bookmark::readArticle).getOrNull() }
                            if (article != null) queueFeedback(reading.addToQueue(article))
                            else snackbar.showSnackbar(resources.getString(R.string.queue_failed))
                        }
                    })
            }
            composable(Destination.SavedArticle.route) {
                val bookmarks by reading.bookmarks.collectAsStateWithLifecycle()
                val saved = bookmarks.firstOrNull { it.id == savedArticleId && !it.isWebsite }
                    ?: favorites.values.firstOrNull { it.id == savedArticleId }
                var lastSaved by remember(savedArticleId) { mutableStateOf(saved) }
                SideEffect { if (saved != null) lastSaved = saved }
                val record = saved ?: lastSaved
                val article = remember(record?.id, record?.article) { record?.let { runCatching(it::readArticle).getOrNull() } }
                article?.let { content ->
                    val state by reading.state.collectAsStateWithLifecycle()
                    val active = state.takeIf { it.article == content }
                    WatchCatalog(content.pixivSeries)
                    ArticlePage(content, appearance, libraryActions(content),
                        currentParagraph = active?.let { it.chapterIndex to it.paragraphIndex },
                        currentSentence = active?.sentenceRange,
                        onOpenSource = { url -> if (tabs.current.open(url)) select(Destination.Browser) },
                        showStart = false,
                        reading = reading, seriesChapter = isSeriesChapter(content),
                        onRead = { chapter, paragraph ->
                            reading.readFromOriginal(content, chapter, paragraph)
                            select(Destination.Player)
                        })
                }
            }
            composable(Destination.Voices.route) {
                val length by reading.segmentLength.collectAsStateWithLifecycle()
                VoicesPage(segmentLength = length, beforePreview = reading::pauseForPreview)
            }
            composable(Destination.Mcp.route) { McpPage(mcp) }
            composable(Destination.Azure.route) {
                AzurePage(onCleared = reading::clearAzurePlayback, onUseOffline = { reading.selectVoice(Voice.Matcha) })
            }
            composable(Destination.Settings.route) {
                SettingsPage(
                    onOpenStorage = { open(Destination.Storage) },
                    onOpenNovels = { open(Destination.NovelManagement) },
                    onOpenComics = { open(Destination.ComicManagement) },
                    onOpenVoices = { open(Destination.Voices) },
                    onOpenAzure = { open(Destination.Azure) },
                    onOpenAi = { open(Destination.AiSettings) },
                    onOpenMcp = { open(Destination.Mcp) },
                    onOpenAbout = { open(Destination.About) },
                    reading = reading,
                    appearance = appearance,
                )
            }
            composable(Destination.Storage.route) {
                StoragePage(onVoices = { open(Destination.Voices) }, onDownloads = { open(Destination.Downloads) },
                    onComics = { open(Destination.ComicManagement) })
            }
            composable(Destination.About.route) { AboutPage() }
        }
    }
    downloadRequest?.let { article ->
        val length by reading.segmentLength.collectAsStateWithLifecycle()
        ArticleDownloadDialog(reading.downloads, article, reading.preferredDownloadVoice(article), length,
            onDismiss = { downloadRequest = null }, onStart = {
                downloadRequest = null
                open(Destination.Downloads)
            })
    }
    seriesDownloadRequest?.let { catalog ->
        val length by reading.segmentLength.collectAsStateWithLifecycle()
        SeriesDownloadDialog(reading.downloads, catalog, onDismiss = { seriesDownloadRequest = null }) { voice ->
            reading.downloadSeries(catalog, voice, length)
            seriesDownloadRequest = null
            open(Destination.Downloads)
        }
    }
    homeInput?.let { mode ->
        ManualReadingDialog(onDismiss = { homeInput = null }, onRead = ::submitHomeInput,
            acceptsAddress = mode == HomeInputMode.AddressOrText, showClipboard = true, error = inputError,
            onEdit = { inputError = null })
    }
    importSeriesId?.let { id ->
        val catalog = catalogs[id]
        val saved = catalog?.entries?.count { "pixiv:${it.id}" in savedWorks } ?: 0
        SeriesImportDialog(catalog, imports[id], saved, onRetry = { saveSeries(id, retryId = it) },
            onDismiss = { importSeriesId = null })
    }
    McpDeletionDialog(mcp)
}
