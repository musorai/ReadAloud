package org.readaloud.app.ui.screens.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.readaloud.app.R

enum class SearchPillTrailing { FILTER, CLEAR }

/**
 * Wireframe search pill built on Material3 TextField (stable IME/focus semantics
 * under test). Leading magnifier icon carries SearchTags.OPEN, trailing is
 * Filter sliders (SearchTags.SEARCH_FILTER) on landing or Clear X on results.
 */
@Composable
fun DiscoverSearchPill(
    query: String,
    onQueryChanged: (String) -> Unit,
    onSubmit: () -> Unit,
    onClear: () -> Unit,
    trailing: SearchPillTrailing,
    modifier: Modifier = Modifier,
    onFilterClick: () -> Unit = {},
    filterCount: Int = 0,
    compact: Boolean = false,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // Only attach FocusRequester once OPEN was explicitly tapped: a FocusRequester
    // on TextField wins Compose's initial focus search and focuses field on entry.
    var openTapped by remember { mutableStateOf(false) }
    LaunchedEffect(openTapped) {
        if (openTapped) {
            focusRequester.requestFocus()
            keyboard?.show()
        }
    }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    // Clear any framework initial-focus auto-focus on mount unless user tapped OPEN/field.
    var initialFocusGuardDone by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!initialFocusGuardDone) {
            androidx.compose.runtime.withFrameNanos { }
            androidx.compose.runtime.withFrameNanos { }
            if (!openTapped) {
                focusManager.clearFocus(force = true)
                keyboard?.hide()
                androidx.compose.runtime.withFrameNanos { }
                androidx.compose.runtime.withFrameNanos { }
            }
            initialFocusGuardDone = true
        }
    }
    val borderColor = if (filterCount > 0) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    TextField(
        value = query,
        onValueChange = onQueryChanged,
        modifier = modifier
            .fillMaxWidth()
            .height(if (compact) 48.dp else 52.dp)
            .focusRequester(focusRequester)
            .border(1.dp, borderColor, RoundedCornerShape(26.dp))
            .testTag(SearchTags.FIELD),
        shape = RoundedCornerShape(26.dp),
        singleLine = true,
        leadingIcon = {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .clickable { openTapped = true }
                    .testTag(SearchTags.OPEN),
            ) {
                Icon(
                    Icons.Filled.Search,
                    contentDescription = stringResource(R.string.search_open),
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        trailingIcon = {
            when (trailing) {
                SearchPillTrailing.FILTER -> Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .size(32.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onFilterClick)
                        .testTag(SearchTags.SEARCH_FILTER),
                ) {
                    if (filterCount > 0) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .background(MaterialTheme.colorScheme.primaryContainer, CircleShape)
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        ) {
                            Text(
                                text = "$filterCount",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    } else {
                        Icon(
                            Icons.Outlined.Tune,
                            contentDescription = stringResource(R.string.discover_filter_button),
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                SearchPillTrailing.CLEAR -> Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .padding(end = 2.dp)
                        .size(30.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onClear)
                        .testTag(SearchTags.CLOSE),
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = stringResource(R.string.discover_clear_query),
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        placeholder = {
            Text(
                text = stringResource(R.string.search_hint_full),
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(
            onSearch = { onSubmit() },
            onGo = { onSubmit() },
            onDone = { onSubmit() },
        ),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f),
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f),
            disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.75f),
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            cursorColor = MaterialTheme.colorScheme.primary,
        ),
    )
}
