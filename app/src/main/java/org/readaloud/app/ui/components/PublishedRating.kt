package org.readaloud.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.readaloud.app.R
import org.readaloud.app.domain.model.AttributedRating
import org.readaloud.app.domain.model.RatingScope
import org.readaloud.app.domain.model.isPublished
import org.readaloud.app.domain.model.displayScore

/** Opens the published evidence independently of the enclosing book card. */
@Composable
internal fun PublishedRating(rating: AttributedRating, narrator: String? = null, modifier: Modifier = Modifier, detailed: Boolean = false) {
    if (!rating.isPublished()) return
    var expanded by rememberSaveable { mutableStateOf(false) }
    val label = stringResource(R.string.discover_rating_details)
    Column(
        modifier.clickable(onClickLabel = label) { expanded = true }.heightIn(min = 48.dp),
        verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
    ) {
        if (detailed) {
            Text(stringResource(R.string.chart_score, rating.displayScore(), rating.scale, rating.provider),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            rating.voteCount?.let { Text(stringResource(R.string.chart_votes, it), style = MaterialTheme.typography.bodySmall) }
        } else Text(
            text = buildString {
                append("★ ")
                append(java.text.NumberFormat.getNumberInstance().apply {
                    minimumFractionDigits = 1
                    maximumFractionDigits = 2
                }.format(rating.displayScore()))
                rating.voteCount?.let { append(" · %,d".format(it)) }
            },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        if (rating.scope == RatingScope.WORK) {
            Text(stringResource(R.string.rating_work_scope), style = MaterialTheme.typography.labelSmall)
        }
    }
    if (expanded) AlertDialog(
        onDismissRequest = { expanded = false },
        title = { Text(stringResource(R.string.discovery_book_ratings)) },
        text = {
            Column {
                Text(stringResource(R.string.chart_score, rating.displayScore(), rating.scale, rating.provider))
                rating.voteCount?.let { Text(stringResource(R.string.chart_votes, it)) }
                Text(stringResource(if (rating.scope == RatingScope.RECORDING) R.string.rating_recording_scope
                    else R.string.rating_work_scope))
                narrator?.takeIf { rating.scope == RatingScope.RECORDING && it.isNotBlank() }?.let {
                    Text(stringResource(R.string.discovery_book_narrated_by, it))
                }
            }
        },
        confirmButton = { TextButton(onClick = { expanded = false }) { Text(stringResource(R.string.common_ok)) } },
    )
}
