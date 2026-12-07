package com.elainalisten.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elainalisten.R
import com.elainalisten.ui.theme.AppearancePreferences
import com.elainalisten.ui.theme.ReaderBackground
import com.elainalisten.ui.theme.colorScheme

@Composable
internal fun ReaderAppearanceMenu(appearance: AppearancePreferences) {
    val current by appearance.readerBackground.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.reader_settings))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            ReaderBackground.entries.forEach { option ->
                DropdownMenuItem(text = { Text(stringResource(option.label)) }, onClick = {
                    appearance.setReaderBackground(option)
                    open = false
                }, modifier = Modifier.semantics { selected = option == current }, trailingIcon = {
                    if (option == current) Icon(painterResource(R.drawable.ic_check), null)
                })
            }
        }
    }
}

@Composable
internal fun readerColors(appearance: AppearancePreferences): ColorScheme {
    val background by appearance.readerBackground.collectAsStateWithLifecycle()
    val accent by appearance.color.collectAsStateWithLifecycle()
    return when (background) {
        ReaderBackground.FollowApp -> MaterialTheme.colorScheme
        ReaderBackground.Light -> colorScheme(false, accent)
        ReaderBackground.Dark -> colorScheme(true, accent)
        ReaderBackground.Sepia -> colorScheme(false, accent).copy(
            background = Color(0xFFF4E8D0), onBackground = Color(0xFF342819),
        )
    }
}
