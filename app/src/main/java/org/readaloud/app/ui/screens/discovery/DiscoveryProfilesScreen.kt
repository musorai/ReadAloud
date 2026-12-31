// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.discovery

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import org.readaloud.app.R
import org.readaloud.app.data.local.prefs.DiscoveryProfileStore
import org.readaloud.app.domain.model.DiscoveryProfile
import org.readaloud.app.domain.model.DiscoveryProfiles
import org.readaloud.app.domain.model.ProfileAccess
import org.readaloud.app.domain.model.ProfileKind
import org.readaloud.app.domain.model.ProfileWeights
import org.readaloud.app.domain.model.RecordingConstraints
import org.readaloud.app.util.catching

@HiltViewModel
class DiscoveryProfilesViewModel @Inject constructor(private val store: DiscoveryProfileStore) : ViewModel() {
    val profiles = store.profiles.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    private val failure = MutableStateFlow<Int?>(null)
    val error = failure.asStateFlow()
    private val deleted = MutableStateFlow<Pair<DiscoveryProfiles, DiscoveryProfiles>?>(null)
    val undoAvailable = deleted.asStateFlow()

    fun clearError() { failure.value = null }

    fun save(profile: DiscoveryProfile, originalId: String?, pin: Boolean, labels: Map<ProfileKind, String>, done: () -> Unit) {
        viewModelScope.launch {
            var accepted = false
            val result = catching {
                store.editProfiles { current ->
                    val name = profile.name.trim()
                    val shownName = name.ifBlank { labels.getValue(profile.kind) }
                    val duplicate = current.profiles.any {
                        it.id != originalId && displayName(it, labels).equals(shownName, ignoreCase = true)
                    }
                    val error = when {
                        originalId == null && current.profiles.size >= 50 -> R.string.profiles_limit
                        profile.name.length > 48 -> R.string.profile_name_long
                        name.isEmpty() && originalId == null -> R.string.profile_name_empty
                        duplicate -> R.string.profile_name_duplicate
                        else -> null
                    }
                    if (error != null) {
                        failure.value = error
                        current
                    } else {
                        accepted = true
                        current.edited(profile.copy(name = name), pin)
                    }
                }
            }
            if (result.isSuccess && accepted) {
                clearError()
                done()
            } else if (result.isFailure) failure.value = R.string.import_write_failed
        }
    }

    fun select(id: String) = mutate { current ->
        if (current.profiles.any { it.id == id }) current.copy(activeId = id) else current
    }

    fun togglePin(id: String) = mutate { current ->
        val profile = current.profiles.firstOrNull { it.id == id } ?: return@mutate current
        current.edited(profile, id !in current.pinnedIds)
    }

    fun reorder(id: String, offset: Int) = mutate { it.reordered(id, offset) }

    fun delete(id: String) = mutate { current ->
        val after = current.removed(id)
        if (current != after) deleted.value = current to after
        after
    }

    fun undoDelete() {
        val (before, after) = deleted.value ?: return
        mutate { current ->
            deleted.value = null
            if (current == after) before else current
        }
    }

    fun restoreDefaults(labels: Map<ProfileKind, String>) = mutate { current ->
        deleted.value = null
        val defaults = DiscoveryProfiles.defaults()
        val defaultIds = defaults.mapTo(hashSetOf(), DiscoveryProfile::id)
        val used = defaults.map { labels.getValue(it.kind).lowercase() }.toMutableSet()
        val custom = current.profiles.filterNot { it.id in defaultIds }.map { profile ->
            val base = displayName(profile, labels)
            var name = base
            var suffix = 2
            while (!used.add(name.lowercase())) name = "$base (${suffix++})"
            profile.copy(name = name)
        }
        current.copy(profiles = defaults + custom, topRatedRemoved = false)
    }

    private fun mutate(block: (DiscoveryProfiles) -> DiscoveryProfiles) {
        viewModelScope.launch {
            if (catching { store.editProfiles(block) }.isFailure) failure.value = R.string.import_write_failed
        }
    }
}

@Composable
fun DiscoveryProfilesScreen(
    onEdit: (String) -> Unit,
    onNew: (String?) -> Unit,
    onOpenPicks: () -> Unit = {},
    viewModel: DiscoveryProfilesViewModel = hiltViewModel(),
) {
    val stored by viewModel.profiles.collectAsStateWithLifecycle()
    val undo by viewModel.undoAvailable.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val labels = profileLabels()
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var restoring by rememberSaveable { mutableStateOf(false) }

    val profiles = stored ?: return
    val byId = profiles.profiles.associateBy(DiscoveryProfile::id)
    val display = profiles.pinnedIds.mapNotNull(byId::get) + profiles.profiles.filterNot { it.id in profiles.pinnedIds }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item(key = "profile_actions") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onNew(null) }, modifier = Modifier.testTag("profiles.new")) {
                    Text(stringResource(R.string.profiles_new))
                }
                TextButton(onClick = onOpenPicks, modifier = Modifier.testTag("profiles.openPicks")) {
                    Text(stringResource(R.string.discover_picks))
                }
                TextButton(onClick = { restoring = true }, modifier = Modifier.testTag("profiles.restore")) {
                    Text(stringResource(R.string.profiles_restore))
                }
                if (undo != null) TextButton(onClick = viewModel::undoDelete, modifier = Modifier.testTag("profiles.undo")) {
                    Text(stringResource(R.string.home_skip_undo))
                }
            }
            error?.let { Text(stringResource(it), color = MaterialTheme.colorScheme.error) }
        }
        items(display, key = DiscoveryProfile::id) { profile ->
            val name = displayName(profile, labels)
            val pinIndex = profiles.pinnedIds.indexOf(profile.id)
            var height by remember { mutableIntStateOf(0) }
            Column(Modifier.fillMaxWidth().onSizeChanged { height = it.height }.testTag("profiles.row.${profile.id}")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (pinIndex >= 0) {
                        Icon(Icons.Filled.DragHandle, contentDescription = null,
                            modifier = Modifier.size(44.dp).testTag("profiles.drag.${profile.id}")
                                .pointerInput(profile.id, pinIndex, height) {
                                    if (height <= 0) return@pointerInput
                                    var travel = 0f
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = { travel = 0f },
                                        onDragEnd = { viewModel.reorder(profile.id, (travel / height).roundToInt()) },
                                        onDrag = { change, amount -> change.consume(); travel += amount.y },
                                    )
                                },
                        )
                    }
                    Text(name, style = MaterialTheme.typography.titleMedium)
                }
                if (pinIndex >= 0) Text(stringResource(R.string.profile_pin_order, pinIndex + 1))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { onEdit(profile.id) }, modifier = Modifier.testTag("profiles.edit.${profile.id}")) {
                        Text(stringResource(R.string.profiles_edit))
                    }
                    TextButton(onClick = { onNew(profile.id) }) { Text(stringResource(R.string.profiles_duplicate)) }
                    TextButton(onClick = { viewModel.togglePin(profile.id) }, modifier = Modifier.testTag("profiles.pin.${profile.id}")) {
                        Text(stringResource(if (pinIndex >= 0) R.string.profile_unpin else R.string.profile_pin))
                    }
                    if (pinIndex >= 0) {
                        TextButton(onClick = { viewModel.reorder(profile.id, -1) }, enabled = pinIndex > 0) {
                            Text(stringResource(R.string.profile_move_up, name))
                        }
                        TextButton(onClick = { viewModel.reorder(profile.id, 1) }, enabled = pinIndex < profiles.pinnedIds.lastIndex) {
                            Text(stringResource(R.string.profile_move_down, name))
                        }
                    }
                    TextButton(onClick = { deleting = profile.id }, enabled = profiles.profiles.size > 1) {
                        Text(stringResource(R.string.profiles_delete))
                    }
                }
                if (profiles.profiles.size == 1) Text(stringResource(R.string.profiles_keep_one))
            }
        }
    }

    deleting?.let { id ->
        ProfileConfirmation(R.string.profiles_delete, stringResource(R.string.profiles_delete_prompt,
            byId[id]?.let { displayName(it, labels) }.orEmpty()),
            dismiss = { deleting = null }, confirm = { deleting = null; viewModel.delete(id) })
    }
    if (restoring) {
        ProfileConfirmation(R.string.profiles_restore, stringResource(R.string.profiles_restore_prompt),
            dismiss = { restoring = false }, confirm = { restoring = false; viewModel.restoreDefaults(labels) })
    }
}

@Composable
fun DiscoveryProfileEditor(
    profileId: String?,
    duplicateId: String?,
    seedFilters: RecordingConstraints,
    seedText: String,
    seedMaxMinutes: Int? = null,
    seedSortByTitle: Boolean? = null,
    onDone: () -> Unit,
    viewModel: DiscoveryProfilesViewModel = hiltViewModel(),
) {
    val stored by viewModel.profiles.collectAsStateWithLifecycle()
    val labels = profileLabels()
    val model = stored ?: return
    val source = model.profiles.firstOrNull { it.id == (profileId ?: duplicateId) }
    val newId = rememberSaveable { UUID.randomUUID().toString() }
    val initial = when {
        profileId != null -> source ?: return
        source != null -> source.copy(
            id = newId,
            name = stringResource(R.string.profile_copy_name, displayName(source, labels)),
            additionalTitleFilters = (source.additionalTitleFilters + listOf(seedText))
                .filter(String::isNotBlank).distinct(),
            maxMinutes = listOfNotNull(source.maxMinutes, seedMaxMinutes).minOrNull(),
            sortByTitle = seedSortByTitle ?: source.sortByTitle,
        )
        else -> DiscoveryProfile(
            id = newId, catalogueFilters = seedFilters.copy(languages = emptyList()), languages = seedFilters.languages,
            titleFilter = seedText,
        )
    }
    var draft by rememberSaveable(stateSaver = Saver(
        save = { value: DiscoveryProfile -> Json.encodeToString(value) },
        restore = { Json.decodeFromString<DiscoveryProfile>(it) },
    )) { mutableStateOf(initial) }
    // Legacy unrestricted profiles keep their explicit All languages selection.
    var allLanguages by rememberSaveable { mutableStateOf(initial.languages.isEmpty() && source != null) }
    val languageSelected = allLanguages || draft.languages.isNotEmpty()
    var name by rememberSaveable { mutableStateOf(if (profileId != null) displayName(initial, labels) else initial.name) }
    var pinned by rememberSaveable { mutableStateOf(profileId != null && profileId in model.pinnedIds) }
    val error by viewModel.error.collectAsStateWithLifecycle()
    var resetting by rememberSaveable { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = name, onValueChange = { name = it.take(60); viewModel.clearError() },
            label = { Text(stringResource(R.string.profile_name)) }, singleLine = true, isError = error != null,
            supportingText = { error?.let { Text(stringResource(it)) } },
            modifier = Modifier.fillMaxWidth().testTag("profiles.name"),
        )
        Row(Modifier.toggleable(pinned, role = Role.Checkbox, onValueChange = { pinned = it }).testTag("profiles.editor.pin"),
            verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = pinned, onCheckedChange = null)
            Text(stringResource(R.string.profile_pin))
        }
        Text(stringResource(R.string.profile_languages), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(allLanguages, { allLanguages = !allLanguages; draft = draft.copy(languages = emptyList()) },
                label = { Text(stringResource(R.string.profile_all_languages)) })
            listOf("en" to R.string.profile_english, "ru" to R.string.profile_russian).forEach { (tag, label) ->
                val active = tag in draft.languages
                FilterChip(active, { allLanguages = false; draft = draft.copy(languages = if (active) draft.languages - tag else draft.languages + tag) },
                    label = { Text(stringResource(label)) }, modifier = Modifier.testTag("profiles.language.$tag"))
            }
        }
        if (!languageSelected) Text(stringResource(R.string.choose_language), color = MaterialTheme.colorScheme.error)
        Text(stringResource(R.string.profile_access), style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ProfileAccess.entries.forEach { access ->
                FilterChip(draft.access == access, { draft = draft.copy(access = access) },
                    label = { Text(stringResource(access.label())) })
            }
        }
        FilterChip(draft.maxMinutes != null, { draft = draft.copy(maxMinutes = if (draft.maxMinutes == null) 600 else null) },
            label = { Text(stringResource(R.string.profile_under_ten)) })
        val titleFilters = (listOf(draft.titleFilter) + draft.additionalTitleFilters).filter(String::isNotBlank)
        if (draft.catalogueFilters != RecordingConstraints() || titleFilters.isNotEmpty()) {
            Text(stringResource(R.string.profile_catalogue_filters))
            titleFilters.forEach { Text(it) }
            TextButton(onClick = { draft = draft.copy(catalogueFilters = RecordingConstraints(),
                titleFilter = "", additionalTitleFilters = emptyList()) }) {
                Text(stringResource(R.string.my_books_clear_filters))
            }
        }
        if (draft.kind == ProfileKind.TOP_RATED) {
            Text(stringResource(R.string.profile_top_order, org.readaloud.app.domain.model.PopularRanking.MIN_VOTES))
        } else if (draft.kind == ProfileKind.BESTSELLERS) {
            Text(stringResource(R.string.chart_bestsellers_order))
        }
        if (draft.kind == ProfileKind.TOP_RATED) {
            Text(stringResource(R.string.profile_rating_sources), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(draft.includeCatalogueRatings, {
                    draft = draft.copy(includeCatalogueRatings = !draft.includeCatalogueRatings)
                }, label = { Text(stringResource(R.string.profile_rating_catalogues)) })
                org.readaloud.app.domain.model.ExternalProviderId.entries.forEach { provider ->
                    val selected = provider in draft.ratingProviders
                    FilterChip(selected, {
                        draft = draft.copy(ratingProviders = if (selected) draft.ratingProviders - provider
                            else draft.ratingProviders + provider)
                    }, label = { Text(provider.displayName) }, modifier = Modifier.testTag("profiles.rating.$provider"))
                }
            }
            Text(stringResource(R.string.profile_rating_scope), style = MaterialTheme.typography.bodySmall)
        } else if (draft.kind != ProfileKind.BESTSELLERS) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(!draft.sortByTitle, { draft = draft.copy(sortByTitle = false) },
                    label = { Text(stringResource(R.string.profile_sort_ranked)) })
                FilterChip(draft.sortByTitle, { draft = draft.copy(sortByTitle = true) },
                    label = { Text(stringResource(R.string.profile_sort_title)) })
            }
            Text(stringResource(R.string.profile_weights), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(
                    ProfileWeights.BALANCED to R.string.profile_balanced,
                    ProfileWeights.QUALITY_FIRST to R.string.profile_quality_first,
                    ProfileWeights.AVAILABILITY_FIRST to R.string.profile_availability_first,
                ).forEach { (weights, label) ->
                    FilterChip(draft.weights == weights, { draft = draft.copy(weights = weights) },
                        label = { Text(stringResource(label)) })
                }
                if (draft.weights !in listOf(ProfileWeights.BALANCED, ProfileWeights.QUALITY_FIRST, ProfileWeights.AVAILABILITY_FIRST)) {
                    Text(stringResource(R.string.profile_custom), Modifier.padding(8.dp))
                }
                TextButton(onClick = { resetting = true }) { Text(stringResource(R.string.profile_reset_weights)) }
            }
            val names = listOf(R.string.profile_weight_taste, R.string.profile_weight_similarity, R.string.profile_weight_authors,
                R.string.profile_weight_popularity, R.string.profile_weight_quality, R.string.profile_weight_access, R.string.profile_weight_recency)
            draft.weights.values().forEachIndexed { index, value ->
                ProfileSlider(stringResource(names[index]), value, "profiles.weight.$index") {
                    draft = draft.copy(weights = draft.weights.replace(index, it))
                }
            }
            ProfileSlider(stringResource(R.string.profile_exploration), draft.exploration, "profiles.exploration") {
                draft = draft.copy(exploration = it)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                if (name.isBlank()) return@Button
                val persistedName = if (profileId != null && initial.name.isEmpty() && name.trim() == labels[initial.kind]) "" else name
                viewModel.save(draft.copy(name = persistedName), profileId, pinned, labels, onDone)
            }, enabled = name.isNotBlank() && languageSelected, modifier = Modifier.testTag("profiles.save")) {
                Text(stringResource(R.string.profile_save))
            }
            TextButton(onClick = onDone) { Text(stringResource(R.string.common_cancel)) }
        }
    }
    if (resetting) {
        ProfileConfirmation(R.string.profile_reset_weights, stringResource(R.string.profile_reset_weights_prompt),
            dismiss = { resetting = false }, confirm = {
                resetting = false
                val default = DiscoveryProfiles.defaults().first { it.kind == draft.kind }
                draft = draft.copy(weights = default.weights, exploration = default.exploration)
            })
    }
}

@Composable
private fun ProfileSlider(label: String, value: Int, tag: String, change: (Int) -> Unit) {
    Text(stringResource(R.string.profile_weight_value, label, value))
    Slider(value.toFloat(), { change(it.roundToInt()) }, valueRange = 0f..100f,
        modifier = Modifier.fillMaxWidth().testTag(tag).semantics { contentDescription = label })
}

@Composable
private fun ProfileConfirmation(label: Int, description: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss, title = { Text(stringResource(label)) }, text = { Text(description) },
        confirmButton = { Button(onClick = confirm) { Text(stringResource(label)) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.common_cancel)) } },
    )
}

private fun ProfileAccess.label() = when (this) {
    ProfileAccess.INHERIT -> R.string.profile_inherit
    ProfileAccess.ACCESSIBLE_ONLY -> R.string.profile_accessible_only
    ProfileAccess.INCLUDE_EXTERNAL -> R.string.profile_include_external
}

internal fun displayName(profile: DiscoveryProfile, labels: Map<ProfileKind, String>): String =
    profile.name.ifBlank { labels.getValue(profile.kind) }

@Composable
internal fun profileLabels() = mapOf(
    ProfileKind.BALANCED to stringResource(R.string.profile_balanced),
    ProfileKind.TOP_RATED to stringResource(R.string.profile_top_rated),
    ProfileKind.BESTSELLERS to stringResource(R.string.profile_bestsellers),
    ProfileKind.HIDDEN_GEMS to stringResource(R.string.profile_hidden),
    ProfileKind.MY_LIBRARY to stringResource(R.string.profile_library),
    ProfileKind.FREE to stringResource(R.string.profile_free),
    ProfileKind.FAVOURITES to stringResource(R.string.profile_favourites),
    ProfileKind.NEW_RELEASES to stringResource(R.string.profile_new_releases),
    ProfileKind.SURPRISE to stringResource(R.string.profile_surprise),
)
