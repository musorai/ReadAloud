// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.readaloud.app.R
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.ui.screens.mybooks.starsLabel
import org.readaloud.app.util.catching

@HiltViewModel
class DiscoveryRatingViewModel @Inject constructor(private val store: DiscoveryProfileStore) : ViewModel() {
    val stars = store.ratings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())
    private val failure = MutableStateFlow(false)
    val writeFailed = failure.asStateFlow()

    fun setRating(key: String, value: Int?) {
        viewModelScope.launch { failure.value = catching { store.setRating(key, value) }.isFailure }
    }
}

@Composable
fun PersonalRatingControl(key: String, model: DiscoveryRatingViewModel = hiltViewModel()) {
    val stars by model.stars.collectAsStateWithLifecycle()
    val failed by model.writeFailed.collectAsStateWithLifecycle()
    val current = stars[key]
    var open by remember(key) { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 16.dp)) {
        TextButton(onClick = { open = true }, modifier = Modifier.testTag("detail.privateRating")) {
            Text(if (current == null) stringResource(R.string.personal_rate_book)
            else stringResource(R.string.personal_rating_value, starsLabel(current)))
        }
        if (failed) Text(stringResource(R.string.import_write_failed))
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(stringResource(R.string.personal_rate_book)) },
            text = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (value in 1..5) {
                        FilterChip(
                            selected = value == current,
                            onClick = { model.setRating(key, value); open = false },
                            label = { Text(starsLabel(value)) },
                        )
                    }
                }
            },
            confirmButton = {
                if (current != null) TextButton(onClick = { model.setRating(key, null); open = false }) {
                    Text(stringResource(R.string.personal_rating_clear))
                }
            },
            dismissButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.common_cancel)) } },
        )
    }
}
