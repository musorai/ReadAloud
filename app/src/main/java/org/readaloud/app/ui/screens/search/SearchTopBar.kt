package org.readaloud.app.ui.screens.search

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.readaloud.app.R
import org.readaloud.app.domain.model.BookSource
import org.readaloud.app.domain.model.BrowseSort

/**
 * Top bar of the Search route. Compact by design: the query field lives in the
 * title slot only while open (top-bar morph), the source switcher is a dropdown
 * next to the title, and sort / search-open / settings are trailing actions.
 * No standalone rows above the list.
 */
@Composable
fun SearchTopBar(
    state: SearchUiState,
    onQueryChanged: (String) -> Unit,
    onSearchOpened: () -> Unit,
    onSearchClosed: () -> Unit,
    onSourceSelected: (BookSource) -> Unit,
    onBrowseSortSelected: (BrowseSort) -> Unit,
    onConsumeSearchFocus: () -> Boolean,
    onOpenSettings: () -> Unit,
    onSaveSearch: (String) -> Unit = {},
) {
    TopAppBar(
        title = {
            if (state.searchVisible) {
                val focusRequester = remember { FocusRequester() }
                LaunchedEffect(Unit) {
                    if (onConsumeSearchFocus()) focusRequester.requestFocus()
                }
                TextField(
                    value = state.query,
                    onValueChange = onQueryChanged,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .testTag(SearchTags.FIELD),
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.search_hint)) },
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        disabledContainerColor = Color.Transparent,
                        focusedIndicatorColor = MaterialTheme.colorScheme.primary,
                        unfocusedIndicatorColor = Color.Transparent,
                    ),
                    trailingIcon = {
                        IconButton(
                            onClick = onSearchClosed,
                            modifier = Modifier.testTag(SearchTags.CLOSE),
                        ) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = stringResource(R.string.search_close),
                            )
                        }
                    },
                )
            } else {
                var sourceMenu by remember { mutableStateOf(false) }
                TextButton(
                    onClick = { sourceMenu = true },
                    modifier = Modifier.testTag(SearchTags.SOURCE_MENU),
                ) {
                    Text(stringResource(sourceLabelRes(state.source)))
                    Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                }
                DropdownMenu(
                    expanded = sourceMenu,
                    onDismissRequest = { sourceMenu = false },
                ) {
                    // The server source is offered only when a server is configured.
                    BookSource.entries
                        .filter { it != BookSource.ABS_SERVER || state.serverConfigured }
                        .forEach { source ->
                        DropdownMenuItem(
                            text = { Text(stringResource(sourceLabelRes(source))) },
                            modifier = Modifier.testTag("${SearchTags.SOURCE_MENU_ITEM}.${source.name}"),
                            leadingIcon = {
                                MenuMark(selected = source == state.source)
                            },
                            onClick = {
                                sourceMenu = false
                                onSourceSelected(source)
                            },
                        )
                    }
                }
            }
        },
        actions = {
            if (!state.searchVisible) {
                // Sort only shapes browse lists; text queries keep relevance order
                if (state.query.isBlank()) {
                    var sortMenu by remember { mutableStateOf(false) }
                    IconButton(
                        onClick = { sortMenu = true },
                        modifier = Modifier.testTag(SearchTags.SORT),
                    ) {
                        Icon(
                            Icons.Filled.Sort,
                            contentDescription = stringResource(R.string.search_sort),
                        )
                    }
                    DropdownMenu(
                        expanded = sortMenu,
                        onDismissRequest = { sortMenu = false },
                    ) {
                        BrowseSort.entries.forEach { sort ->
                            DropdownMenuItem(
                                text = { Text(stringResource(sort.labelRes())) },
                                modifier = Modifier.testTag("${SearchTags.SORT_ITEM}.${sort.name}"),
                                leadingIcon = { MenuMark(selected = sort == state.browseSort) },
                                onClick = {
                                    sortMenu = false
                                    onBrowseSortSelected(sort)
                                },
                            )
                        }
                    }
                }
                IconButton(
                    onClick = onSearchOpened,
                    modifier = Modifier.testTag(SearchTags.OPEN),
                ) {
                    Icon(
                        Icons.Filled.Search,
                        contentDescription = stringResource(R.string.search_open),
                    )
                }
            }
            // Phase 12: save the active query while the search field is open.
            if (state.searchVisible && state.query.isNotBlank()) {
                var showSaveDialog by remember { mutableStateOf(false) }
                var saveName by remember { mutableStateOf("") }
                LaunchedEffect(state.query) { saveName = state.query }
                IconButton(
                    onClick = { showSaveDialog = true },
                    modifier = Modifier.testTag(SearchTags.SAVE),
                ) {
                    Icon(
                        Icons.Filled.BookmarkAdd,
                        contentDescription = stringResource(R.string.search_save),
                    )
                }
                if (showSaveDialog) {
                    AlertDialog(
                        onDismissRequest = { showSaveDialog = false },
                        title = { Text(stringResource(R.string.search_save_title)) },
                        text = {
                            TextField(
                                value = saveName,
                                onValueChange = { saveName = it },
                                singleLine = true,
                                modifier = Modifier.testTag(SearchTags.SAVE_NAME_FIELD),
                            )
                        },
                        confirmButton = {
                            TextButton(
                                onClick = {
                                    showSaveDialog = false
                                    if (saveName.isNotBlank()) onSaveSearch(saveName.trim())
                                },
                                modifier = Modifier.testTag(SearchTags.SAVE_CONFIRM),
                            ) {
                                Text(stringResource(R.string.search_save_confirm))
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showSaveDialog = false }) {
                                Text(stringResource(R.string.common_cancel))
                            }
                        },
                    )
                }
            }
            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.testTag("nav.settings"),
            ) {
                Icon(
                    Icons.Filled.Settings,
                    contentDescription = stringResource(R.string.nav_settings),
                )
            }
        },
    )
}

@Composable
private fun MenuMark(selected: Boolean) {
    if (selected) {
        Icon(Icons.Filled.Check, contentDescription = null)
    } else {
        Spacer(Modifier.size(24.dp))
    }
}

private fun sourceLabelRes(source: BookSource): Int = when (source) {
    BookSource.AKNINGA -> R.string.search_source_akniga
    BookSource.ABS_SERVER -> R.string.search_source_abs
    BookSource.INTERNET_ARCHIVE -> R.string.search_source_internet_archive
    else -> R.string.search_source_librivox
}

private fun BrowseSort.labelRes(): Int = when (this) {
    BrowseSort.NEWEST -> R.string.search_sort_newest
    BrowseSort.TITLE -> R.string.search_sort_title
    BrowseSort.AUTHOR -> R.string.search_sort_author
}