package com.elainalisten.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.elainalisten.R
import com.elainalisten.browser.WebAddress
import com.elainalisten.data.Bookmark
import com.elainalisten.data.BraveNovelSearch
import com.elainalisten.data.NovelQuery
import com.elainalisten.data.NovelRecommendation
import com.elainalisten.data.NovelRecommendations
import com.elainalisten.data.NovelSearchException
import com.elainalisten.data.PixivCatalog
import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException

@Composable
internal fun RecommendationsPage(
    bookmarks: Collection<Bookmark>,
    catalogs: Map<String, PixivCatalog>,
    searchKey: String,
    onSaveKey: (String) -> Unit,
    onOpen: (String) -> Unit,
    search: suspend (String, NovelQuery) -> List<NovelRecommendation> = remember { BraveNovelSearch() }::search,
) {
    val eligible = remember(bookmarks) {
        bookmarks.filter { !it.isWebsite && it.url?.let(WebAddress::isAllowed) == true }
    }
    var selection by rememberSaveable { mutableStateOf<List<String>?>(null) }
    val selected = eligible.let { entries ->
        selection?.let { ids -> entries.filter { it.id in ids } } ?: entries.take(NovelRecommendations.maxSeeds)
    }
    var keywords by rememberSaveable { mutableStateOf("") }
    val all = remember(bookmarks) { bookmarks.toList() }
    val queries = remember(selected, keywords) { NovelRecommendations.queries(selected, keywords) }
    val local by produceState(emptyList(), all, selected, catalogs) {
        value = withContext(Dispatchers.Default) { NovelRecommendations.local(selected, all, catalogs) }
    }
    var showSeeds by remember { mutableStateOf(false) }
    var showKey by remember { mutableStateOf(false) }
    var showQueries by remember { mutableStateOf(false) }
    var searchResults by rememberSaveable(stateSaver = searchResultsSaver) { mutableStateOf(SearchResults()) }
    var error by remember { mutableStateOf<Int?>(null) }
    var pending by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()

    PageColumn {
        if (eligible.isEmpty()) Text(stringResource(R.string.recommend_empty_library))
        else {
            Text(stringResource(R.string.recommend_seed_count, selected.size), style = MaterialTheme.typography.titleMedium)
            selected.forEach { Text(it.displayName ?: it.title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            TextButton(onClick = { showSeeds = true }, enabled = pending == null) {
                Text(stringResource(R.string.recommend_choose))
            }
            OutlinedTextField(keywords, { keywords = it.take(80); searchResults = SearchResults(); error = null },
                modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = pending == null,
                label = { Text(stringResource(R.string.recommend_keywords)) })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { showQueries = true }, enabled = queries.isNotEmpty() && pending == null) {
                    Text(stringResource(R.string.recommend_search))
                }
                TextButton(onClick = { showKey = true }, enabled = pending == null) {
                    Text(stringResource(if (searchKey.isEmpty()) R.string.recommend_add_key else R.string.recommend_edit_key))
                }
            }
        }
        if (pending != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = { pending?.cancel() }) {
                Text(stringResource(R.string.recommend_cancel))
            }
        }
        error?.let { status ->
            val message = when (status) {
                401, 403 -> stringResource(R.string.recommend_key_error, status)
                429 -> stringResource(R.string.recommend_quota_error)
                in 100..599 -> stringResource(R.string.recommend_http_error, status)
                else -> stringResource(R.string.recommend_unavailable)
            }
            Text(message, color = MaterialTheme.colorScheme.error)
        }
        if (local.isNotEmpty()) {
            Text(stringResource(R.string.recommend_local), style = MaterialTheme.typography.titleMedium)
            local.forEach { RecommendationCard(it, onOpen) }
        }
        searchResults.items?.let { hits ->
            Text(stringResource(R.string.recommend_web), style = MaterialTheme.typography.titleMedium)
            if (hits.isEmpty()) Text(stringResource(R.string.recommend_no_results))
            hits.forEach { RecommendationCard(it, onOpen) }
        }
    }
    if (showSeeds) {
        SeedPicker(eligible, selected.map { it.id }.toSet(), onDismiss = { showSeeds = false }) {
            selection = it.toList()
            searchResults = SearchResults()
            error = null
            showSeeds = false
        }
    }
    if (showKey) {
        var draft by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showKey = false },
            title = { Text(stringResource(R.string.recommend_add_key)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.recommend_key_note))
                    OutlinedTextField(draft, { draft = it.take(512) }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        label = { Text(stringResource(R.string.recommend_key_label)) })
                    if (searchKey.isNotEmpty()) TextButton(onClick = { onSaveKey(""); showKey = false }) {
                        Text(stringResource(R.string.recommend_remove_key))
                    }
                }
            },
            confirmButton = {
                Button(enabled = draft.trim().matches(Regex("[A-Za-z0-9._~+/=-]{1,512}")),
                    onClick = { onSaveKey(draft.trim()); showKey = false }) {
                    Text(stringResource(R.string.folder_save))
                }
            },
            dismissButton = { TextButton(onClick = { showKey = false }) { Text(stringResource(R.string.dismiss)) } },
        )
    }
    if (showQueries) {
        AlertDialog(
            onDismissRequest = { showQueries = false },
            title = { Text(stringResource(R.string.recommend_confirm)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(if (searchKey.isEmpty()) R.string.recommend_browser_note else R.string.recommend_send_note))
                    queries.forEach { query ->
                        if (searchKey.isEmpty()) TextButton(onClick = {
                            showQueries = false
                            onOpen(NovelRecommendations.browserSearch(query))
                        }) { Text(query.text) }
                        else Text(query.text, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                if (searchKey.isNotEmpty()) Button(onClick = {
                    showQueries = false
                    searchResults = SearchResults()
                    error = null
                    pending = scope.launch(start = CoroutineStart.LAZY) {
                        try {
                            val hits = queries.map { query -> query to search(searchKey, query) }
                            searchResults = SearchResults(NovelRecommendations.rank(hits, all, keywords)
                                .filterNot { candidate -> local.any { it.url == candidate.url } })
                        } catch (failure: NovelSearchException) {
                            error = failure.status
                        } catch (_: IOException) {
                            error = -1
                        } catch (_: JSONException) {
                            error = -1
                        } finally {
                            pending = null
                        }
                    }
                    pending?.start()
                }) { Text(stringResource(R.string.recommend_confirm_search)) }
            },
            dismissButton = { TextButton(onClick = { showQueries = false }) { Text(stringResource(R.string.dismiss)) } },
        )
    }
}

private data class SearchResults(val items: List<NovelRecommendation>? = null)

private val searchResultsSaver = listSaver<SearchResults, Any>(
    save = { results ->
        listOf(results.items != null) + results.items.orEmpty().flatMap { hit ->
            listOf(hit.title, hit.url, hit.description, ArrayList(hit.seeds))
        }
    },
    restore = { rows ->
        SearchResults(if (rows.first() == true) rows.drop(1).chunked(4).map { values ->
            NovelRecommendation(values[0] as String, values[1] as String, values[2] as String,
                (values[3] as ArrayList<*>).filterIsInstance<String>())
        } else null)
    },
)

@Composable
private fun SeedPicker(bookmarks: List<Bookmark>, selection: Set<String>, onDismiss: () -> Unit, onSave: (Set<String>) -> Unit) {
    var draft by remember { mutableStateOf(selection) }
    var filter by remember { mutableStateOf("") }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.recommend_choose)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(filter, { filter = it }, singleLine = true,
                    label = { Text(stringResource(R.string.recommend_filter)) })
                LazyColumn(Modifier.heightIn(max = 260.dp)) {
                    items(bookmarks.filter { it.title.contains(filter, ignoreCase = true) ||
                        it.displayName?.contains(filter, ignoreCase = true) == true }, key = Bookmark::id) { work ->
                        val checked = work.id in draft
                        FilterChip(selected = checked, enabled = checked || draft.size < NovelRecommendations.maxSeeds,
                            onClick = { draft = if (checked) draft - work.id else draft + work.id },
                            label = { Text(work.displayName ?: work.title, maxLines = 2, overflow = TextOverflow.Ellipsis) })
                    }
                }
            }
        },
        confirmButton = { Button(onClick = { onSave(draft) }) { Text(stringResource(R.string.folder_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) } },
    )
}

@Composable
private fun RecommendationCard(result: NovelRecommendation, onOpen: (String) -> Unit) {
    OutlinedCard(onClick = { onOpen(result.url) }, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(result.title, style = MaterialTheme.typography.titleMedium)
            Text(result.url.toUri().host.orEmpty(), style = MaterialTheme.typography.labelMedium)
            result.series?.let { Text(stringResource(R.string.recommend_series_reason, it)) }
                ?: Text(stringResource(R.string.recommend_query_reason, result.seeds.joinToString("、")))
            if (result.description.isNotBlank()) {
                Text(result.description, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
