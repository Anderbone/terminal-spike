package com.yanjiyu.terminalspike.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yanjiyu.terminalspike.R
import com.yanjiyu.terminalspike.core.model.KeyboardDeckAction
import com.yanjiyu.terminalspike.ui.theme.AppDialog

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun KeyboardChordDialog(
    current: KeyboardDeckAction.Chord? = null,
    onDismiss: () -> Unit,
    canSave: (KeyboardDeckAction.Chord) -> Boolean = { true },
    onSave: (KeyboardDeckAction.Chord) -> Unit,
) {
    val initial = current?.combination?.split('+').orEmpty()
    var modifiers by remember(current) { mutableStateOf(initial.dropLast(1).toSet()) }
    var key by remember(current) { mutableStateOf(initial.lastOrNull()) }
    var search by remember { mutableStateOf("") }
    val chord = key?.let {
        KeyboardDeckAction.chordOrNull((modifiers.toList() + it).joinToString("+"))
    }

    AppDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(if (current == null) R.string.settings_keyboard_new_chord else R.string.settings_keyboard_edit_chord))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    KeyboardDeckAction.chordModifiers.forEach { modifier ->
                        FilterChip(
                            selected = modifier in modifiers,
                            onClick = {
                                modifiers = if (modifier in modifiers) modifiers - modifier else modifiers + modifier
                            },
                            label = { Text(KeyboardDeckAction.keyLabel(modifier)) },
                        )
                    }
                }
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it.take(20) },
                    label = { Text(stringResource(R.string.settings_keyboard_chord_key)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(74.dp),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 190.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val query = search.trim()
                    items(KeyboardDeckAction.chordKeys.filter { key ->
                        key.contains(query, ignoreCase = true) ||
                            KeyboardDeckAction.keyLabel(key).contains(query, ignoreCase = true)
                    }) { candidate ->
                        FilterChip(
                            selected = key == candidate,
                            onClick = { key = candidate },
                            label = { Text(KeyboardDeckAction.keyLabel(candidate), maxLines = 1) },
                        )
                    }
                }
                chord?.let {
                    Text(if (canSave(it)) it.displayLabel else stringResource(R.string.settings_keyboard_chord_exists, it.displayLabel))
                }
            }
        },
        confirmButton = {
            Button(enabled = chord?.let(canSave) == true, onClick = { chord?.let(onSave) }) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
