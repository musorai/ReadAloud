// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.portability

import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.readaloud.app.R
import org.readaloud.app.data.portability.DiscoveryPortability
import org.readaloud.app.data.portability.PortabilityReview
import org.readaloud.app.data.portability.PortableConflict
import org.readaloud.app.data.portability.StaleRestoreException
import org.readaloud.app.data.portability.WebDavConflictException
import org.readaloud.app.util.catching

data class BackupUiState(
    val busy: Boolean = false,
    val message: Int? = null,
    val review: PortabilityReview? = null,
)

@HiltViewModel
class BackupViewModel @Inject constructor(
    private val portability: DiscoveryPortability,
    private val server: org.readaloud.app.data.portability.PrivateWebDav,
    private val preferences: androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>,
) : ViewModel() {
    private val addressKey = androidx.datastore.preferences.core.stringPreferencesKey("manual_webdav_target")
    private val userKey = androidx.datastore.preferences.core.stringPreferencesKey("manual_webdav_user")
    data class Destination(val endpoint: String, val username: String)
    val destination = preferences.data.map { prefs ->
        prefs[addressKey]?.let { Destination(it, prefs[userKey].orEmpty()) }
    }.distinctUntilChanged()

    fun test(endpoint: String, username: String, password: String, enable: Boolean) {
        launch {
            val target = server.target(endpoint)
            server.read(target, username, password)
            if (enable) preferences.edit {
                it[addressKey] = target.toString()
                it[userKey] = username
            }
            BackupUiState(message = if (enable) R.string.sync_enabled else R.string.sync_read_ok)
        }
    }

    fun disconnect() {
        dismissReview()
        launch {
            preferences.edit {
                it.remove(addressKey)
                it.remove(userKey)
            }
            BackupUiState(message = R.string.sync_disconnected)
        }
    }

    private val current = MutableStateFlow(BackupUiState())
    val state = current.asStateFlow()
    private var confirmedPassword: CharArray? = null
    private var davPassword: String = ""

    fun export(uri: Uri, password: String) {
        runWithPassword(password) { secret ->
            portability.export(uri, secret)
            BackupUiState(message = R.string.backup_saved)
        }
    }

    fun reviewFile(uri: Uri, password: String) {
        runWithPassword(password, keepForReview = true) { secret ->
            BackupUiState(review = portability.reviewFile(uri, secret))
        }
    }

    fun reviewServer(endpoint: String, username: String, networkPassword: String, password: String) {
        runWithPassword(password, keepForReview = true) { secret ->
            val review = portability.reviewServer(endpoint, username, networkPassword, secret)
            davPassword = networkPassword
            BackupUiState(review = review)
        }
    }

    fun apply(choices: Map<String, Boolean>) {
        val review = current.value.review ?: return
        val password = confirmedPassword ?: return
        val serverPassword = davPassword
        confirmedPassword = null
        davPassword = ""
        launch {
            try {
                portability.apply(review, choices, serverPassword, password)
                BackupUiState(message = if (review.remote == null) R.string.backup_restored else R.string.backup_synced)
            } finally {
                password.fill('\u0000')
            }
        }
    }

    fun dismissReview() {
        confirmedPassword?.fill('\u0000')
        confirmedPassword = null
        davPassword = ""
        current.value = BackupUiState()
    }

    private fun runWithPassword(password: String, keepForReview: Boolean = false, run: suspend (CharArray) -> BackupUiState) {
        if (current.value.busy || password.length < 12) return
        dismissReview()
        launch {
            val secret = password.toCharArray()
            try {
                val next = run(secret)
                if (keepForReview) confirmedPassword = secret.copyOf()
                next
            } finally {
                secret.fill('\u0000')
            }
        }
    }

    private fun launch(run: suspend () -> BackupUiState) {
        current.value = BackupUiState(busy = true)
        viewModelScope.launch {
            current.value = catching { run() }.getOrElse { failure ->
                dismissReview()
                BackupUiState(message = when (failure) {
                    is WebDavConflictException -> R.string.backup_remote_changed
                    is StaleRestoreException -> R.string.backup_local_changed
                    else -> R.string.backup_failed
                })
            }
        }
    }

    override fun onCleared() {
        confirmedPassword?.fill('\u0000')
        confirmedPassword = null
        davPassword = ""
    }
}

@Composable
fun BackupScreen(model: BackupViewModel = hiltViewModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    val saved by model.destination.collectAsStateWithLifecycle(initialValue = null)
    var passphrase by remember { mutableStateOf("") }
    var webDav by remember { mutableStateOf(false) }
    var endpoint by remember(saved) { mutableStateOf(saved?.endpoint.orEmpty()) }
    var username by remember(saved) { mutableStateOf(saved?.username.orEmpty()) }
    var networkPassword by remember { mutableStateOf("") }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { model.reviewFile(uri, passphrase); passphrase = "" }
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) { model.export(uri, passphrase); passphrase = "" }
    }
    val enabled = passphrase.length >= 12 && !state.busy && state.review == null

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(R.string.backup_description))
        PasswordField(passphrase, { passphrase = it.take(512) }, R.string.backup_passphrase, "backup.passphrase")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { create.launch("ReadAloud.backup") }, enabled = enabled, modifier = Modifier.testTag("backup.export")) {
                Text(stringResource(R.string.backup_export))
            }
            OutlinedButton(onClick = { open.launch(arrayOf("*/*")) }, enabled = enabled, modifier = Modifier.testTag("backup.open")) {
                Text(stringResource(R.string.backup_open))
            }
        }
        TextButton(onClick = { webDav = !webDav }, modifier = Modifier.testTag("backup.webdav")) {
            Text(stringResource(R.string.backup_webdav))
        }
        if (webDav) {
            val editable = !state.busy && state.review == null
            val ready = editable && endpoint.isNotBlank() && (username.isBlank() || networkPassword.isNotBlank())
            Text(stringResource(R.string.backup_webdav_description))
            OutlinedTextField(endpoint, { endpoint = it.take(2_048) },
                enabled = editable && saved == null, label = { Text(stringResource(R.string.backup_webdav_url)) }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth().testTag("backup.endpoint"))
            OutlinedTextField(username, { username = it.take(256) },
                enabled = editable && saved == null, label = { Text(stringResource(R.string.backup_webdav_user)) }, singleLine = true,
                modifier = Modifier.fillMaxWidth())
            if (username.isNotBlank()) PasswordField(networkPassword, { networkPassword = it.take(512) },
                R.string.backup_webdav_password, "backup.webdavPassword")
            Text(stringResource(R.string.sync_manual), style = MaterialTheme.typography.bodySmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { model.test(endpoint, username, networkPassword.takeIf { username.isNotBlank() }.orEmpty(), false) },
                    enabled = ready, modifier = Modifier.testTag("backup.test")) {
                    Text(stringResource(R.string.sync_test))
                }
                if (saved == null) {
                    Button(onClick = { model.test(endpoint, username, networkPassword.takeIf { username.isNotBlank() }.orEmpty(), true) },
                        enabled = ready, modifier = Modifier.testTag("backup.enable")) {
                        Text(stringResource(R.string.sync_enable))
                    }
                } else {
                    TextButton(onClick = {
                        networkPassword = ""
                        passphrase = ""
                        model.disconnect()
                    }, enabled = editable, modifier = Modifier.testTag("backup.disconnect")) {
                        Text(stringResource(R.string.sync_disconnect))
                    }
                }
            }
            if (saved != null) Button(onClick = {
                model.reviewServer(endpoint, username, networkPassword, passphrase)
                passphrase = ""
                networkPassword = ""
            }, enabled = enabled && ready,
                modifier = Modifier.testTag("backup.sync")) {
                Text(stringResource(R.string.backup_prepare_sync))
            }
        }
        if (state.busy) CircularProgressIndicator()
        state.message?.let { Text(stringResource(it), modifier = Modifier.testTag("backup.status")) }
    }

    state.review?.let { review -> BackupReview(review, model::dismissReview, model::apply) }
}

@Composable
private fun PasswordField(value: String, change: (String) -> Unit, label: Int, tag: String) {
    OutlinedTextField(value, change, label = { Text(stringResource(label)) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth().testTag(tag))
}

@Composable
private fun BackupReview(review: PortabilityReview, dismiss: () -> Unit, apply: (Map<String, Boolean>) -> Unit) {
    var choices by remember(review) { mutableStateOf(emptyMap<String, Boolean>()) }
    val confirm = if (review.remote == null) R.string.backup_restore else R.string.backup_sync_apply
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.backup_review)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.backup_record_count, review.records))
                review.conflicts.forEach { conflict ->
                    Text(conflict.title(), style = MaterialTheme.typography.titleSmall)
                    for (remote in listOf(false, true)) {
                        val selected = choices[conflict.key] == remote
                        Row(Modifier.selectable(selected, role = Role.RadioButton, onClick = {
                            choices = choices + (conflict.key to remote)
                        }), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected, null)
                            val action = if (remote) {
                                if (conflict.remote?.value == null) R.string.backup_take_removal else R.string.backup_use_incoming
                            } else {
                                if (conflict.local?.value == null) R.string.backup_keep_removal else R.string.backup_keep_local
                            }
                            Text(stringResource(action))
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { apply(choices) }, enabled = choices.size == review.conflicts.size,
                modifier = Modifier.testTag("backup.confirm")) { Text(stringResource(confirm)) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

@Composable
private fun PortableConflict.title(): String {
    val record = (local?.value ?: remote?.value) as? kotlinx.serialization.json.JsonObject
    val name = listOf("title", "name", "displayName").firstNotNullOfOrNull { field ->
        (record?.get(field) as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf(String::isNotBlank)
    }
    if (name != null) return name
    return stringResource(R.string.backup_conflicting_record, key.substringBefore('|'))
}
