package com.elainalisten.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Card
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
            Card(colors = filledCardColors()) {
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
                    val invalid = name != original.tag && InterestProfile.manualInput(name) == null
                    OutlinedTextField(name, { name = it }, singleLine = true, isError = invalid,
                        supportingText = { Text(stringResource(R.string.interest_length)) },
                        label = { Text(stringResource(R.string.interest_tag)) })
                    Text(stringResource(R.string.interest_weight, weight))
                    Slider(weight.toFloat(), { weight = it.toDouble() }, steps = 19)
                }
            },
            confirmButton = {
                TextButton(enabled = (original.tag.isNotBlank() && name == original.tag) || InterestProfile.manualInput(name) != null, onClick = {
                    onEdit(original.tag.ifBlank { null }, name, weight)
                    editing = null
                }) { Text(stringResource(R.string.folder_save)) }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text(stringResource(R.string.dismiss)) } })
    }
}

@Composable
internal fun WorkTagDialog(
    title: String, initial: List<String>, onSave: (List<String>, List<String>) -> Unit, onDismiss: () -> Unit,
) {
    var labels by remember(initial) { mutableStateOf(initial) }
    var text by remember(initial) { mutableStateOf("") }
    val newTag = InterestProfile.manualInput(text)
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.work_tag_edit)) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title)
                FlowRow {
                    labels.forEach { label ->
                        TextButton(onClick = { labels = labels - label }) {
                            Text(stringResource(R.string.work_tag_remove, label))
                        }
                    }
                }
                OutlinedTextField(text, { text = it }, singleLine = true, isError = text.isNotBlank() && newTag == null,
                    label = { Text(stringResource(R.string.interest_tag)) },
                    supportingText = { Text(stringResource(R.string.interest_length)) })
                TextButton(enabled = newTag != null && newTag !in labels, onClick = {
                    newTag?.let { labels = labels + it }
                    text = ""
                }) { Text(stringResource(R.string.interest_add)) }
            }
        },
        confirmButton = {
            TextButton(enabled = text.isBlank() || newTag != null, onClick = {
                val selected = (labels + listOfNotNull(newTag)).distinct()
                onSave(selected.filterNot(initial::contains), initial.filterNot(selected::contains))
            }) { Text(stringResource(R.string.folder_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.dismiss)) } })
}
