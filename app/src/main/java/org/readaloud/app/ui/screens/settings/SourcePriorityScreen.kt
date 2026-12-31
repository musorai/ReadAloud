// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt
import org.readaloud.app.R
import org.readaloud.app.domain.model.ListeningCategory
import org.readaloud.app.ui.screens.search.sourceLabelRes

object SourcePriorityTags {
    const val HANDLE = "sourcePriority.handle"
    const val ROW = "sourcePriority.row"
    const val UP = "sourcePriority.up"
    const val DOWN = "sourcePriority.down"
}

internal fun ListeningCategory.titleRes(): Int = when (this) {
    ListeningCategory.DOWNLOADS -> R.string.source_priority_downloads
    ListeningCategory.LIBRARY -> R.string.source_priority_library
    ListeningCategory.FREE -> R.string.source_priority_free
    ListeningCategory.SUBSCRIPTIONS -> R.string.source_priority_subscriptions
    ListeningCategory.PURCHASES -> R.string.source_priority_purchases
}

@Composable
fun SourcePriorityScreen(
    category: ListeningCategory?,
    onOpenCategory: (ListeningCategory) -> Unit,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val priority = settings.sourcePriority

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (category == null) {
            priority.categories.forEachIndexed { index, item ->
                PriorityRow(
                    id = item.name,
                    title = stringResource(item.titleRes()),
                    index = index,
                    count = priority.categories.size,
                    onOpen = if (priority.providersIn(item).size > 1) {
                        { onOpenCategory(item) }
                    } else {
                        null
                    },
                    onMove = { by -> viewModel.moveSourcePriority(item, null, by) },
                )
            }
        } else {
            Text(stringResource(category.titleRes()), style = MaterialTheme.typography.titleMedium)
            val providers = priority.providersIn(category)
            providers.forEachIndexed { index, provider ->
                PriorityRow(
                    id = provider.name,
                    title = stringResource(sourceLabelRes(provider)),
                    index = index,
                    count = providers.size,
                    onMove = { by -> viewModel.moveSourcePriority(category, provider, by) },
                )
            }
        }
    }
}

@Composable
private fun PriorityRow(
    id: String,
    title: String,
    index: Int,
    count: Int,
    onOpen: (() -> Unit)? = null,
    onMove: (Int) -> Unit,
) {
    val resources = LocalResources.current
    val view = LocalView.current
    var heightPx by remember { mutableIntStateOf(0) }
    val move by rememberUpdatedState<(Int) -> Unit> { requested ->
        val destination = (index + requested).coerceIn(0, count - 1)
        if (index != destination) {
            onMove(destination - index)
            view.announceForAccessibility(
                resources.getString(R.string.source_priority_moved, title, destination + 1, count),
            )
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .onSizeChanged { heightPx = it.height }.testTag("${SourcePriorityTags.ROW}.$id"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.DragHandle,
            contentDescription = null,
            modifier = Modifier.size(44.dp)
                .pointerInput(id, index, count, heightPx) {
                    if (heightPx == 0) return@pointerInput
                    var distance = 0f
                    detectVerticalDragGestures(
                        onDragStart = { distance = 0f },
                        onDragEnd = { move((distance / heightPx).roundToInt()) },
                    ) { change, delta ->
                        change.consume()
                        distance += delta
                    }
                }
                .testTag("${SourcePriorityTags.HANDLE}.$id")
                .padding(10.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f)
                .then(if (onOpen == null) Modifier else Modifier.clickable(onClick = onOpen))
                .padding(vertical = 12.dp),
        )
        IconButton(
            onClick = { move(-1) },
            enabled = index > 0,
            modifier = Modifier.testTag("${SourcePriorityTags.UP}.$id"),
        ) {
            Icon(Icons.Filled.KeyboardArrowUp, stringResource(R.string.source_priority_up, title))
        }
        IconButton(
            onClick = { move(1) },
            enabled = index < count - 1,
            modifier = Modifier.testTag("${SourcePriorityTags.DOWN}.$id"),
        ) {
            Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.source_priority_down, title))
        }
    }
    HorizontalDivider()
}
