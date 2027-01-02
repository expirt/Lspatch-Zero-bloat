package org.lsposed.lspatch.ui.theme.modlab

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** Semantic tonal roles for circular leading icon badges across sections (Apache-2.0). */
enum class ModLabIconTone {
    PRIMARY,
    SECONDARY,
    TERTIARY,
    NEUTRAL,
    ERROR,
}

@Composable
fun ModLabIconBadge(
    icon: ImageVector,
    tone: ModLabIconTone = ModLabIconTone.PRIMARY,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val (bg, fg) = when (tone) {
        ModLabIconTone.PRIMARY -> cs.primaryContainer to cs.onPrimaryContainer
        ModLabIconTone.SECONDARY -> cs.secondaryContainer to cs.onSecondaryContainer
        ModLabIconTone.TERTIARY -> cs.tertiaryContainer to cs.onTertiaryContainer
        ModLabIconTone.NEUTRAL -> cs.surfaceContainerHigh to cs.onSurfaceVariant
        ModLabIconTone.ERROR -> cs.errorContainer to cs.onErrorContainer
    }
    Box(
        modifier = modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(bg),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = fg,
            modifier = Modifier.size(20.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ModLabSegmentedListItem(
    index: Int,
    count: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerLowest,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    overlineContent: (@Composable () -> Unit)? = null,
    supportingContent: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    SegmentedListItem(
        onClick = onClick,
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        modifier = modifier,
        enabled = enabled,
        leadingContent = leadingContent,
        trailingContent = trailingContent,
        overlineContent = overlineContent,
        supportingContent = supportingContent,
        colors = ListItemDefaults.segmentedColors(containerColor = containerColor),
        content = content,
    )
}

@Composable
fun ModLabSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(
            horizontal = ModLabSpacing.Medium,
            vertical = ModLabSpacing.Small,
        ),
    )
}
