package com.elainalisten.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elainalisten.R
import com.elainalisten.data.Bookmark
import kotlinx.coroutines.launch

private const val NICKNAME_LIMIT = 12

@Composable
internal fun MyPage(
    books: List<Bookmark>,
    series: Int,
    queue: Int,
    downloads: Int,
    likes: Int,
    updateProgress: Pair<Int, Int>?,
    onUpdate: (() -> Unit)?,
    onNavigate: (Destination) -> Unit,
    onBook: (Bookmark) -> Unit,
) {
    val context = LocalContext.current
    val version = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
    val profile = remember(context) { NicknamePreferences(context) }
    var nickname by remember(profile) { mutableStateOf(profile.nickname) }
    var editingNickname by rememberSaveable { mutableStateOf(false) }
    var confirmingUpdate by rememberSaveable { mutableStateOf(false) }
    val editNicknameLabel = stringResource(R.string.nickname_edit_title)
    PageColumn(scrollState = remember { ScrollState(0) }) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            CharacterArtwork(R.drawable.home_listening_art, Modifier.size(72.dp).clip(CircleShape))
            Column {
                Text(
                    nickname.ifEmpty { stringResource(R.string.app_name) },
                    modifier = Modifier.clickable(onClickLabel = editNicknameLabel, role = Role.Button) {
                        editingNickname = true
                    },
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(stringResource(R.string.about_version, version), style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(Modifier.fillMaxWidth()) {
            listOf(
                Triple(Destination.Bookmarks, R.string.my_stat_bookmarks, "$series/${books.size}"),
                Triple(Destination.Queue, R.string.nav_queue, queue.toString()),
                Triple(Destination.Downloads, R.string.home_downloads, downloads.toString()),
                Triple(Destination.Favorites, R.string.my_stat_like, likes.toString()),
            ).forEach { (destination, label, count) ->
                Column(
                    modifier = Modifier.weight(1f).clickable(role = Role.Button) { onNavigate(destination) }
                        .heightIn(min = 56.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(count, fontSize = 22.sp, style = MaterialTheme.typography.titleLarge)
                    Text(stringResource(label), fontSize = 13.sp, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween) {
            Text(stringResource(R.string.my_shelf), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            TextButton(
                onClick = { confirmingUpdate = true },
                enabled = onUpdate != null && updateProgress == null,
            ) { Text(stringResource(R.string.my_update_all)) }
            TextButton(onClick = { onNavigate(Destination.Bookmarks) }) { Text(stringResource(R.string.my_all)) }
        }
        updateProgress?.let { (current, total) ->
            Text(stringResource(R.string.my_update_running, current, total))
        }
        books.take(4).chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { book -> ShelfCard(book, Modifier.weight(1f)) { onBook(book) } }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), colors = filledCardColors()) {
            listOf(
                Destination.Queue to R.string.my_queue,
                Destination.Downloads to R.string.my_downloads, Destination.Favorites to R.string.my_favorites,
                Destination.Recommendations to R.string.recommend_shortcut, Destination.Interests to R.string.interest_title,
                Destination.Settings to R.string.nav_settings,
            ).forEachIndexed { index, (destination, label) ->
                if (index > 0) PreferenceDivider()
                PreferenceRow(destination.icon, label, onClick = { onNavigate(destination) })
            }
        }
    }
    if (confirmingUpdate) {
        AlertDialog(
            onDismissRequest = { confirmingUpdate = false },
            title = { Text(stringResource(R.string.my_update_confirm_title)) },
            text = { Text(stringResource(R.string.my_update_confirm)) },
            confirmButton = {
                TextButton(
                    enabled = onUpdate != null && updateProgress == null,
                    onClick = {
                        confirmingUpdate = false
                        onUpdate?.invoke()
                    },
                ) { Text(stringResource(R.string.my_update_all)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmingUpdate = false }) { Text(stringResource(R.string.outline_cancel)) }
            },
        )
    }
    if (editingNickname) {
        NicknameDialog(nickname, profile, onDismiss = { editingNickname = false }, onSaved = {
            nickname = it
            editingNickname = false
        })
    }
}

@Composable
private fun NicknameDialog(
    nickname: String,
    profile: NicknamePreferences,
    onDismiss: () -> Unit,
    onSaved: (String) -> Unit,
) {
    var input by rememberSaveable { mutableStateOf(nickname) }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val trimmed = input.trim()
    val valid = trimmed.codePointCount(0, trimmed.length) in 1..NICKNAME_LIMIT

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(R.string.nickname_edit_title)) },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = {
                    input = it
                    saveFailed = false
                },
                enabled = !saving,
                label = { Text(stringResource(R.string.nickname_label)) },
                singleLine = true,
                isError = !valid || saveFailed,
                supportingText = {
                    if (!valid) Text(stringResource(R.string.nickname_limit, NICKNAME_LIMIT))
                    else if (saveFailed) Text(stringResource(R.string.nickname_save_failed))
                },
            )
        },
        confirmButton = {
            TextButton(
                enabled = valid && !saving,
                onClick = {
                    saving = true
                    saveFailed = false
                    scope.launch {
                        val saved = profile.save(trimmed)
                        saving = false
                        if (saved) onSaved(trimmed) else saveFailed = true
                    }
                },
            ) { Text(stringResource(R.string.folder_save)) }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text(stringResource(R.string.dismiss)) }
        },
    )
}

@Composable
internal fun ShelfCard(
    book: Bookmark,
    modifier: Modifier = Modifier,
    coverHeight: Dp = 128.dp,
    onClick: () -> Unit,
) {
    Card(onClick = onClick, modifier = modifier, colors = filledCardColors()) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CoverImage(book.coverUrl, book.coverAttemptedAt, Modifier.fillMaxWidth().height(coverHeight),
                savedSource = book.url)
            Text(book.displayName ?: book.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall)
            BookmarkProgress(book)
        }
    }
}
