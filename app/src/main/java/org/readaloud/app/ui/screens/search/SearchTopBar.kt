package org.readaloud.app.ui.screens.search

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.readaloud.app.R

/**
 * Top bar of the Discover route. Compact by design: the query field lives in
 * the title slot only while open (top-bar morph); the idle title is the
 * destination label. The mandatory source dropdown is retired (unified
 * catalogue design 4.1): discovery composes the enabled sources, and the
 * optional source facet lives in the filter chip row below. Sort moves to the
 * filter sheet (design 5.3).
 */
@Composable
fun SearchTopBar(
    state: SearchUiState,
    onQueryChanged: (String) -> Unit,
    onSearchOpened: () -> Unit,
    onSearchClosed: () -> Unit,
    onConsumeSearchFocus: () -> Boolean,
    onOpenSettings: () -> Unit,
    onSaveSearch: (String) -> Unit = {},
    onSearchSubmitted: () -> Unit = {},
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
                    // The keyboard advertises the SEARCH action: submitting
                    // from the IME is the explicit user submission that
                    // triggers onSearchSubmitted (discovery design section 3).
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        imeAction = androidx.compose.ui.text.input.ImeAction.Search,
                    ),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(
                        onDone = { onSearchSubmitted() },
                        onSearch = { onSearchSubmitted() },
                        onGo = { onSearchSubmitted() },
                    ),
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
                // Brand mark like the other tabs' top bars (Home, Library);
                // the open field keeps the morph untouched.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(
                        painter = painterResource(R.drawable.readaloud_brand_mark),
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.nav_discover))
                }
            }
        },
        actions = {
            if (!state.searchVisible) {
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
                SaveSearchAction(nameSeed = state.query, onSaveSearch = onSaveSearch)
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
private fun SaveSearchAction(nameSeed: String, onSaveSearch: (String) -> Unit) {
    var showSaveDialog by remember { mutableStateOf(false) }
    var saveName by remember { mutableStateOf(nameSeed) }
    LaunchedEffect(nameSeed) { saveName = nameSeed }
    IconButton(
        onClick = {
            saveName = nameSeed
            showSaveDialog = true
        },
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

/**
 * Non-morphing public Discover app bar: brand + Discover + Settings on landing;
 * back-to-landing arrow + page title (+ optional Save search) on inner pages.
 * The search input itself lives in the body and never moves here.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun DiscoverPageTopBar(
    page: DiscoverPage,
    entityBrowseKind: EntityBrowseKind?,
    showSave: Boolean,
    nameSeed: String,
    onSaveSearch: (String) -> Unit,
    onBackToLanding: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    TopAppBar(
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (page == DiscoverPage.LANDING) {
                    Image(
                        painter = painterResource(R.drawable.readaloud_brand_mark),
                        contentDescription = null,
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    when (page) {
                        DiscoverPage.LANDING, DiscoverPage.RESULTS -> stringResource(R.string.nav_discover)
                        DiscoverPage.CATEGORIES -> stringResource(R.string.discover_browse_categories)
                        DiscoverPage.ENTITY_BROWSE -> stringResource(
                            when (entityBrowseKind) {
                                EntityBrowseKind.SERIES, null -> R.string.following_type_series
                                EntityBrowseKind.AUTHORS -> R.string.following_type_authors
                                EntityBrowseKind.NARRATORS -> R.string.following_type_narrators
                            },
                        )
                    },
                )
            }
        },
        navigationIcon = {
            if (page != DiscoverPage.LANDING) {
                IconButton(
                    onClick = onBackToLanding,
                    modifier = Modifier.testTag("nav.back"),
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.nav_back),
                    )
                }
            }
        },
        actions = {
            if (showSave) {
                SaveSearchAction(nameSeed = nameSeed, onSaveSearch = onSaveSearch)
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
