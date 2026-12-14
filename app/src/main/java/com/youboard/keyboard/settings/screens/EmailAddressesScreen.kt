// SPDX-License-Identifier: GPL-3.0-only
package com.youboard.keyboard.settings.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.youboard.keyboard.compat.isUserLocked
import com.youboard.keyboard.latin.EmailInserts
import com.youboard.keyboard.latin.QuickInsert
import com.youboard.keyboard.latin.R
import com.youboard.keyboard.settings.SearchScreen
import com.youboard.keyboard.settings.dialogs.ThreeButtonAlertDialog
import com.youboard.keyboard.settings.preferences.Preference

@Composable
fun EmailAddressesScreen(onClickBack: () -> Unit) {
    val context = LocalContext.current
    if (isUserLocked(context)) {
        Text(stringResource(R.string.email_read_error), Modifier.padding(16.dp))
        return
    }
    val store = remember(context) { EmailInserts.store(context) }
    var state by remember(store) { mutableStateOf(store.load()) }
    val addresses = state.orEmpty()
    var suggest by remember { mutableStateOf(store.suggest) }
    var editing by rememberSaveable { mutableStateOf<Int?>(null) }

    fun save(updated: List<QuickInsert>) {
        store.save(updated)
        state = updated
        editing = null
    }

    fun move(from: Int, to: Int) {
        save(addresses.toMutableList().apply { add(to, removeAt(from)) })
    }

    val row: @Composable (Int) -> Unit = { index ->
        val entry = addresses[index]
        Preference(name = entry.title, description = entry.value.takeIf { entry.label.isNotEmpty() },
            onClick = { editing = index }) {
            IconButton(enabled = index > 0, onClick = { move(index, index - 1) }) {
                Icon(painterResource(R.drawable.ic_dpad_up), stringResource(R.string.email_move_up, entry.title))
            }
            IconButton(enabled = index < addresses.lastIndex, onClick = { move(index, index + 1) }) {
                Icon(painterResource(R.drawable.ic_dpad_up), stringResource(R.string.email_move_down, entry.title),
                    Modifier.rotate(180f))
            }
        }
    }
    SearchScreen(
        onClickBack = onClickBack,
        title = { Text(stringResource(R.string.email_addresses)) },
        filteredItems = { query -> addresses.indices.filter {
            addresses[it].title.contains(query, true) || addresses[it].value.contains(query, true)
        } },
        itemContent = row,
        content = {
            LazyColumn(Modifier.navigationBarsPadding()) {
                item {
                    Preference(name = stringResource(R.string.email_auto),
                        description = stringResource(R.string.email_auto_info),
                        onClick = { suggest = !suggest; store.suggest = suggest }) {
                        Switch(checked = suggest, onCheckedChange = null)
                    }
                    Text(stringResource(R.string.email_info), Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium)
                    if (state == null) {
                        Text(stringResource(R.string.email_read_error), Modifier.padding(16.dp),
                            color = MaterialTheme.colorScheme.error)
                    } else {
                        TextButton(onClick = { editing = addresses.size }, Modifier.padding(horizontal = 8.dp)) {
                            Text(stringResource(R.string.email_add))
                        }
                    }
                }
                items(addresses.size) { row(it) }
            }
        }
    )
    editing?.let { index ->
        val current = addresses.getOrNull(index)
        var address by rememberSaveable(index) { mutableStateOf(current?.value.orEmpty()) }
        var label by rememberSaveable(index) { mutableStateOf(current?.label.orEmpty()) }
        val draft = QuickInsert(address.trim(), label.trim())
        val error = when {
            !EmailInserts.valid(draft.value) -> R.string.email_invalid
            addresses.indices.any { it != index && addresses[it].value == draft.value } -> R.string.email_duplicate
            else -> null
        }
        ThreeButtonAlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(stringResource(if (current == null) R.string.email_add else R.string.email_address)) },
            checkOk = { error == null },
            confirmButtonText = stringResource(R.string.save),
            onConfirmed = {
                save(addresses.toMutableList().apply {
                    if (current == null) add(draft) else set(index, draft)
                })
            },
            neutralButtonText = if (current != null) stringResource(R.string.delete) else null,
            onNeutral = { save(addresses.toMutableList().apply { removeAt(index) }) },
            scrollContent = true,
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextField(address, { address = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text(stringResource(R.string.email_address)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false))
                    if (address.isNotEmpty() && error != null)
                        Text(stringResource(error), color = MaterialTheme.colorScheme.error)
                    TextField(label, { label = it }, Modifier.fillMaxWidth(), singleLine = true,
                        label = { Text(stringResource(R.string.email_label)) })
                }
            }
        )
    }
}
