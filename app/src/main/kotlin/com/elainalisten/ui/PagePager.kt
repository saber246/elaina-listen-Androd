package com.elainalisten.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag

@Composable
internal fun PagePager(pageIndex: Int, pageCount: Int, onPage: (Int) -> Unit) {
    Row(Modifier.testTag("page-pager"), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        IconButton(onClick = { onPage(pageIndex - 1) }, enabled = pageIndex > 0,
            modifier = Modifier.testTag("page-prev")) { Text("<") }
        LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.Center) {
            items((0 until pageCount).toList()) { index ->
                androidx.compose.material3.TextButton(
                    onClick = { onPage(index) },
                    modifier = Modifier.testTag("page-${index + 1}"),
                ) {
                    Text((index + 1).toString(), color = if (index == pageIndex)
                        MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (index == pageIndex) androidx.compose.ui.text.font.FontWeight.Bold
                        else androidx.compose.ui.text.font.FontWeight.Normal)
                }
            }
        }
        IconButton(onClick = { onPage(pageIndex + 1) }, enabled = pageIndex < pageCount - 1,
            modifier = Modifier.testTag("page-next")) { Text(">") }
    }
}
