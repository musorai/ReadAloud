// SPDX-FileCopyrightText: Copyright (c) 2026 Yury Yudin
// SPDX-License-Identifier: AGPL-3.0-only

package org.readaloud.app.ui.screens.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.readaloud.app.domain.model.EntityPageKind
import org.readaloud.app.domain.model.EntityRef
import org.readaloud.app.domain.model.EntitySearchResults
import org.readaloud.app.R

/**
 * Phase 12: entity groups from a text query (product doc section 4.1). Chips
 * carry the provider-scoped identity; tapping one opens the entity page. A
 * failing source shows a notice instead of vanishing silently.
 */
@Composable
internal fun EntitySections(
    results: EntitySearchResults,
    kinds: Set<EntityPageKind>,
    onEntityClick: (EntityRef) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        if (EntityPageKind.AUTHOR in kinds) EntityChipRow(
            labelRes = R.string.following_type_authors,
            kind = EntityPageKind.AUTHOR,
            refs = results.authors,
            onEntityClick = onEntityClick,
        )
        if (EntityPageKind.SERIES in kinds) EntityChipRow(
            labelRes = R.string.following_type_series,
            kind = EntityPageKind.SERIES,
            refs = results.series,
            onEntityClick = onEntityClick,
        )
        if (EntityPageKind.NARRATOR in kinds) EntityChipRow(
            labelRes = R.string.following_type_narrators,
            kind = EntityPageKind.NARRATOR,
            refs = results.narrators,
            onEntityClick = onEntityClick,
        )
        if (EntityPageKind.GENRE in kinds) EntityChipRow(
            labelRes = R.string.following_type_genres,
            kind = EntityPageKind.GENRE,
            refs = results.genres,
            onEntityClick = onEntityClick,
        )
        if (results.failures.isNotEmpty()) {
            Text(
                text = stringResource(R.string.search_entity_partial),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .testTag(SearchTags.ENTITY_FAILURE),
            )
        }
    }
}

@Composable
private fun EntityChipRow(
    labelRes: Int,
    kind: EntityPageKind,
    refs: List<EntityRef>,
    onEntityClick: (EntityRef) -> Unit,
) {
    if (refs.isEmpty()) return
    Column {
        Text(
            text = stringResource(labelRes),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .padding(start = 16.dp, top = 8.dp)
                .testTag("${SearchTags.ENTITY_SECTION}.${kind.name}"),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(refs) { ref ->
                FilterChip(
                    selected = false,
                    onClick = { onEntityClick(ref) },
                    label = {
                        Text(
                            text = if (ref.count > 0) "${ref.name} (${ref.count})" else ref.name,
                            maxLines = 1,
                        )
                    },
                    modifier = Modifier.testTag(
                        "${SearchTags.ENTITY_CHIP}.${kind.name}.${ref.source.name}.${ref.id}",
                    ),
                )
            }
        }
    }
}
