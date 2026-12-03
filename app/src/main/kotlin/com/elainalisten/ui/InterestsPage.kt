package com.elainalisten.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.elainalisten.R
import com.elainalisten.data.InterestProfile
import com.elainalisten.data.InterestTag

@Composable
internal fun InterestsPage(
    interests: List<InterestTag>,
    onEdit: (String?, String, Double) -> Unit,
    onBlock: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit,
) {
    var editing by remember { mutableStateOf<InterestTag?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { TextButton(onClick = { editing = InterestTag("", .5) }) { Text(stringResource(R.string.interest_add)) } }
        items(interests.filterNot { it.deleted }, key = InterestTag::tag) { interest ->
            OutlinedCard {
                Column {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(interest.tag, style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.interest_weight, interest.weight))
                        if (interest.blocked) Text(stringResource(R.string.interest_blocked))
                    }
                    FlowRow {
                        TextButton(onClick = { editing = interest }) { Text(stringResource(R.string.interest_edit)) }
                        TextButton(onClick = { onBlock(interest.tag, !interest.blocked) }) {
                            Text(stringResource(if (interest.blocked) R.string.interest_unblock else R.string.interest_block))
                        }
                        TextButton(onClick = { onDelete(interest.tag) }) { Text(stringResource(R.string.interest_delete)) }
                    }
                }
            }
        }
    }
    editing?.let { original ->
        var name by remember(original) { mutableStateOf(original.tag) }
        var weight by remember(original) { mutableDoubleStateOf(original.weight) }
        AlertDialog(onDismissRequest = { editing = null },
            title = { Text(stringResource(if (original.tag.isBlank()) R.string.interest_add else R.string.interest_edit)) },
            text = {
                Column {
                    OutlinedTextField(name, { name = it.take(60) }, singleLine = true,
                        label = { Text(stringResource(R.string.interest_tag)) })
                    Text(stringResource(R.string.interest_weight, weight))
                    Slider(weight.toFloat(), { weight = it.toDouble() }, steps = 19)
                }
            },
            confirmButton = {
                TextButton(enabled = InterestProfile.normalize(name).isNotBlank(), onClick = {
                    onEdit(original.tag.ifBlank { null }, name, weight)
                    editing = null
                }) { Text(stringResource(R.string.folder_save)) }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text(stringResource(R.string.dismiss)) } })
    }
}

@Composable
internal fun WorkTagDialog(title: String, initial: List<String>, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial.joinToString("、")) }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.work_tag_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title)
                OutlinedTextField(text, { text = it.take(600) },
                    label = { Text(stringResource(R.string.work_tag_help)) })
            }
        },
        confirmButton = { TextButton(onClick = { onSave(text) }) { Text(stringResource(R.string.folder_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) } })
}
