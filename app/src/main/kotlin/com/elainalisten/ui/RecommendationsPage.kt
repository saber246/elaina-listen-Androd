package com.elainalisten.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import com.elainalisten.data.Bookmark
import com.elainalisten.data.BraveNovelSearch
import com.elainalisten.data.CollectionTaste
import com.elainalisten.data.NovelQuery
import com.elainalisten.data.NovelRecommendation
import com.elainalisten.data.NovelRecommendations
import com.elainalisten.data.NovelSearchException
import com.elainalisten.data.NovelTags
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
    val all = remember(bookmarks) { bookmarks.filterNot(Bookmark::isWebsite) }
    val profile by produceState<CollectionTaste?>(null, all) {
        value = withContext(Dispatchers.Default) { NovelTags.profile(all) }
    }
    val taste = profile
    val queries = remember(taste) { taste?.let(NovelRecommendations::queries).orEmpty() }
    val local by produceState(emptyList(), all, catalogs) {
        value = withContext(Dispatchers.Default) { NovelRecommendations.local(all, catalogs) }
    }
    var showTags by remember { mutableStateOf(false) }
    var showKey by remember { mutableStateOf(false) }
    var searchResults by rememberSaveable(stateSaver = searchResultsSaver) { mutableStateOf(SearchResults()) }
    var error by remember { mutableStateOf<Int?>(null) }
    var pending by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()

    PageColumn {
        if (all.isEmpty()) Text(stringResource(R.string.recommend_empty_library))
        else if (taste == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        else {
            Text(stringResource(R.string.recommend_profile_count, taste.works.size), style = MaterialTheme.typography.titleMedium)
            if (queries.isEmpty()) Text(stringResource(R.string.recommend_no_tags))
            else {
                Text(stringResource(R.string.recommend_active_tags, queries.joinToString("、") { it.tag }),
                    style = MaterialTheme.typography.titleSmall)
                Text(stringResource(if (searchKey.isEmpty()) R.string.recommend_browser_note else R.string.recommend_send_note),
                    style = MaterialTheme.typography.bodySmall)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (searchKey.isEmpty()) {
                        onOpen(NovelRecommendations.browserSearch(queries))
                    } else {
                        searchResults = SearchResults()
                        error = null
                        pending = scope.launch(start = CoroutineStart.LAZY) {
                            try {
                                val hits = queries.map { query -> query to search(searchKey, query) }
                                searchResults = SearchResults(NovelRecommendations.rank(hits, all, taste)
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
                    }
                }, enabled = queries.isNotEmpty() && pending == null) {
                    Text(stringResource(R.string.recommend_search))
                }
                TextButton(onClick = { showTags = true }) { Text(stringResource(R.string.recommend_show_tags)) }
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
    if (showTags && taste != null) {
        CollectionTagsDialog(taste, onDismiss = { showTags = false })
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
}

private data class SearchResults(val items: List<NovelRecommendation>? = null)

private val searchResultsSaver = listSaver<SearchResults, Any>(
    save = { results ->
        listOf(results.items != null) + results.items.orEmpty().flatMap { hit ->
            listOf(hit.title, hit.url, hit.description, ArrayList(hit.tags))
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
private fun CollectionTagsDialog(profile: CollectionTaste, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.recommend_collection_tags)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(profile.works, key = { it.bookmark.id }) { work ->
                    Column {
                        Text(work.bookmark.displayName ?: work.bookmark.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(work.tags.joinToString(" · ").ifEmpty { stringResource(R.string.recommend_untagged) },
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) } },
    )
}

@Composable
private fun RecommendationCard(result: NovelRecommendation, onOpen: (String) -> Unit) {
    OutlinedCard(onClick = { onOpen(result.url) }, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(result.title, style = MaterialTheme.typography.titleMedium)
            Text(result.url.toUri().host.orEmpty(), style = MaterialTheme.typography.labelMedium)
            result.series?.let { Text(stringResource(R.string.recommend_series_reason, it)) }
                ?: Text(stringResource(R.string.recommend_query_reason, result.tags.joinToString("、")))
            if (result.description.isNotBlank()) {
                Text(result.description, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
