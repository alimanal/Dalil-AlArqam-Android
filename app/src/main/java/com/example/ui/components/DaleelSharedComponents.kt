package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import com.example.ui.theme.DaleelSpacing

/**
 * Shared section heading for consistent Arabic hierarchy across app screens.
 * This is presentation-only: callers own navigation and state.
 */
@Composable
fun DaleelSectionHeader(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.52f)),
        shadowElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = DaleelSpacing.md, vertical = DaleelSpacing.md),
            horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .heightIn(min = 30.dp)
                    .background(MaterialTheme.colorScheme.primary, MaterialTheme.shapes.small)
            )
            Column(
                modifier = Modifier.weight(1f).widthIn(min = 0.dp),
                verticalArrangement = Arrangement.spacedBy(DaleelSpacing.xxs)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    softWrap = true
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        modifier = Modifier.fillMaxWidth().widthIn(min = 0.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        softWrap = true
                    )
                }
            }
        }
    }
}

/**
 * Reusable vertical action tile used for primary dashboard shortcuts.
 * Its minimum touch height and spacing follow the central design tokens.
 */
@Composable
fun DaleelActionTile(
    title: String,
    description: String,
    icon: ImageVector,
    containerColor: Color,
    iconContainerColor: Color,
    iconTint: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = modifier.heightIn(min = 128.dp),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = containerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 142.dp)
                .padding(DaleelSpacing.md),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Surface(
                color = iconContainerColor,
                shape = MaterialTheme.shapes.medium
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier
                        .padding(DaleelSpacing.sm)
                        .size(22.dp)
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** Compact full-width shortcut with the same icon and text hierarchy as action tiles. */
@Composable
fun DaleelCompactActionCard(
    title: String,
    description: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = DaleelSpacing.md, vertical = DaleelSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DaleelSpacing.sm)
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.medium
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier
                        .padding(DaleelSpacing.sm)
                        .size(23.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}


private data class DaleelScrollbarMetrics(
    val totalItems: Int = 0,
    val visibleItems: Int = 0,
    val viewportHeight: Int = 1,
    val averageItemHeight: Float = 1f,
    val firstVisiblePosition: Float = 0f
)

/**
 * A compact, draggable scrollbar for long LazyColumn result lists.
 * It remains separate from list content so it is reachable without scrolling to an item.
 */
@Composable
fun DaleelLazyListScrollbar(
    listState: LazyListState,
    modifier: Modifier = Modifier
) {
    var metrics by remember(listState) { mutableStateOf(DaleelScrollbarMetrics()) }
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            val averageHeight = info.visibleItemsInfo.map { it.size }
                .average().toFloat().coerceAtLeast(1f)
            DaleelScrollbarMetrics(
                totalItems = info.totalItemsCount,
                visibleItems = info.visibleItemsInfo.size,
                viewportHeight = (info.viewportEndOffset - info.viewportStartOffset).coerceAtLeast(1),
                averageItemHeight = averageHeight,
                firstVisiblePosition = listState.firstVisibleItemIndex.toFloat() +
                    listState.firstVisibleItemScrollOffset.toFloat() / averageHeight
            )
        }.collect { metrics = it }
    }
    val totalItems = metrics.totalItems
    val visibleItems = metrics.visibleItems
    if (totalItems <= visibleItems || visibleItems == 0) return

    val viewportHeight = metrics.viewportHeight
    val averageItemHeight = metrics.averageItemHeight
    val scrollRangeItems = (totalItems - visibleItems).coerceAtLeast(1)
    val firstVisiblePosition = metrics.firstVisiblePosition
    val scrollFraction = (firstVisiblePosition / scrollRangeItems).coerceIn(0f, 1f)
    val currentScrollFraction by rememberUpdatedState(scrollFraction)
    val visibleFraction = (viewportHeight / (averageItemHeight * totalItems)).coerceIn(0.04f, 1f)
    val scope = rememberCoroutineScope()
    val trackColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.18f)
    val thumbColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.78f)

    Canvas(
        modifier = modifier
            .width(6.dp)
            .pointerInput(totalItems, visibleItems, scrollRangeItems) {
                var dragFraction = currentScrollFraction
                detectDragGestures(
                    onDragStart = { dragFraction = currentScrollFraction },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        dragFraction = (dragFraction + dragAmount.y / size.height.coerceAtLeast(1))
                            .coerceIn(0f, 1f)
                        val targetItem = (dragFraction * scrollRangeItems).roundToInt()
                        scope.launch { listState.scrollToItem(targetItem) }
                    }
                )
            }
    ) {
        val thumbHeight = (size.height * visibleFraction)
            .coerceAtLeast(28.dp.toPx())
            .coerceAtMost(size.height)
        val thumbTop = (size.height - thumbHeight) * scrollFraction
        drawRoundRect(
            color = trackColor,
            topLeft = Offset.Zero,
            size = androidx.compose.ui.geometry.Size(size.width, size.height),
            cornerRadius = CornerRadius(size.width / 2f)
        )
        drawRoundRect(
            color = thumbColor,
            topLeft = Offset(0f, thumbTop),
            size = androidx.compose.ui.geometry.Size(size.width, thumbHeight),
            cornerRadius = CornerRadius(size.width / 2f)
        )
    }
}


/** Draggable scrollbar for adaptive LazyVerticalGrid screens. */
@Composable
fun DaleelLazyGridScrollbar(
    gridState: LazyGridState,
    modifier: Modifier = Modifier
) {
    var metrics by remember(gridState) { mutableStateOf(DaleelScrollbarMetrics()) }
    LaunchedEffect(gridState) {
        snapshotFlow {
            val info = gridState.layoutInfo
            val averageHeight = info.visibleItemsInfo.map { it.size.height }
                .average().toFloat().coerceAtLeast(1f)
            DaleelScrollbarMetrics(
                totalItems = info.totalItemsCount,
                visibleItems = info.visibleItemsInfo.size,
                viewportHeight = (info.viewportEndOffset - info.viewportStartOffset).coerceAtLeast(1),
                averageItemHeight = averageHeight,
                firstVisiblePosition = gridState.firstVisibleItemIndex.toFloat() +
                    gridState.firstVisibleItemScrollOffset.toFloat() / averageHeight
            )
        }.collect { metrics = it }
    }
    val totalItems = metrics.totalItems
    val visibleItems = metrics.visibleItems
    if (totalItems <= visibleItems || visibleItems == 0) return
    val viewportHeight = metrics.viewportHeight
    val averageItemHeight = metrics.averageItemHeight
    val scrollRangeItems = (totalItems - visibleItems).coerceAtLeast(1)
    val firstVisiblePosition = metrics.firstVisiblePosition
    val scrollFraction = (firstVisiblePosition / scrollRangeItems).coerceIn(0f, 1f)
    val currentScrollFraction by rememberUpdatedState(scrollFraction)
    val visibleFraction = (viewportHeight / (averageItemHeight * totalItems)).coerceIn(0.04f, 1f)
    val scope = rememberCoroutineScope()
    val trackColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.18f)
    val thumbColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.78f)
    Canvas(
        modifier = modifier.width(6.dp).pointerInput(totalItems, visibleItems, scrollRangeItems) {
            var dragFraction = currentScrollFraction
            detectDragGestures(
                onDragStart = { dragFraction = currentScrollFraction },
                onDrag = { change, dragAmount ->
                    change.consume()
                    dragFraction = (dragFraction + dragAmount.y / size.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                    val targetItem = (dragFraction * scrollRangeItems).roundToInt()
                    scope.launch { gridState.scrollToItem(targetItem) }
                }
            )
        }
    ) {
        val thumbHeight = (size.height * visibleFraction).coerceAtLeast(28.dp.toPx()).coerceAtMost(size.height)
        val thumbTop = (size.height - thumbHeight) * scrollFraction
        drawRoundRect(trackColor, topLeft = Offset.Zero, size = androidx.compose.ui.geometry.Size(size.width, size.height), cornerRadius = CornerRadius(size.width / 2f))
        drawRoundRect(thumbColor, topLeft = Offset(0f, thumbTop), size = androidx.compose.ui.geometry.Size(size.width, thumbHeight), cornerRadius = CornerRadius(size.width / 2f))
    }
}
