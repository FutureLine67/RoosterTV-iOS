package com.nuvio.app.features.home.components

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.nuvio.app.core.ui.NuvioPrimaryButton
import com.nuvio.app.core.ui.NuvioSurfaceCard
import com.nuvio.app.core.ui.RoosterArt
import com.nuvio.app.core.ui.RoosterReaction

internal fun homeCardReaction(
    emptyLibrary: Boolean,
    hasAction: Boolean,
    reactionOverride: RoosterReaction?,
): RoosterReaction = reactionOverride ?: when {
    emptyLibrary -> RoosterReaction.EmptyLibrary
    hasAction -> RoosterReaction.Unexpected
    else -> RoosterReaction.Missing
}

internal fun emptyCloudLibraryReaction(hasActiveFilter: Boolean): RoosterReaction =
    if (hasActiveFilter) RoosterReaction.Missing else RoosterReaction.EmptyLibrary

@Composable
internal fun HomeEmptyStateCard(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null,
    emptyLibrary: Boolean = false,
    reactionOverride: RoosterReaction? = null,
) {
    NuvioSurfaceCard(modifier = modifier) {
        RoosterArt(homeCardReaction(emptyLibrary, onActionClick != null, reactionOverride))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (actionLabel != null && onActionClick != null) {
            Spacer(modifier = Modifier.height(16.dp))
            NuvioPrimaryButton(
                text = actionLabel,
                onClick = onActionClick,
            )
        }
    }
}
