package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Small draggable scrollbar for long LazyColumn result lists. It does not replace
 * touch scrolling; it provides a direct way to jump through large result sets.
 */
@Composable
fun DaleelLazyListScrollbar(
    state: LazyListState,
    modifier: Modifier = Modifier,
    minThumbHeight: Dp = 34.dp
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val minThumbPx = with(density) { minThumbHeight.toPx() }
    val trackColor = MaterialTheme.colorScheme.outline
    val thumbColor = MaterialTheme.colorScheme.primary

    Canvas(
        modifier = modifier
            .pointerInput(state, minThumbPx) {
                suspend fun scrollTo(y: Float) {
                    val info = state.layoutInfo
                    val itemCount = info.totalItemsCount
                    val visibleCount = info.visibleItemsInfo.size
                    val maxFirstIndex = (itemCount - visibleCount).coerceAtLeast(0)
                    if (itemCount <= visibleCount || size.height <= minThumbPx) return
                    val travel = size.height - minThumbPx
                    val fraction = ((y - minThumbPx / 2f) / travel).coerceIn(0f, 1f)
                    state.scrollToItem((fraction * maxFirstIndex).roundToInt())
                }

                detectDragGestures(
                    onDragStart = { offset -> scope.launch { scrollTo(offset.y) } },
                    onDrag = { change, _ ->
                        change.consume()
                        scope.launch { scrollTo(change.position.y) }
                    }
                )
            }
    ) {
        val info = state.layoutInfo
        val itemCount = info.totalItemsCount
        val visibleCount = info.visibleItemsInfo.size
        if (itemCount <= visibleCount || size.height <= 0f) return@Canvas

        val minThumb = minThumbPx.coerceAtMost(size.height)
        val thumbHeight = (size.height * visibleCount.toFloat() / itemCount.toFloat())
            .coerceAtLeast(minThumb)
            .coerceAtMost(size.height)
        val maxFirstIndex = (itemCount - visibleCount).coerceAtLeast(1)
        val fraction = (state.firstVisibleItemIndex.toFloat() / maxFirstIndex.toFloat())
            .coerceIn(0f, 1f)
        val thumbTop = (size.height - thumbHeight) * fraction
        val trackWidth = 3.dp.toPx()
        val thumbWidth = 5.dp.toPx()
        val trackLeft = (size.width - trackWidth) / 2f
        val thumbLeft = (size.width - thumbWidth) / 2f

        drawRoundRect(
            color = trackColor.copy(alpha = 0.22f),
            topLeft = Offset(trackLeft, 0f),
            size = Size(trackWidth, size.height),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(trackWidth)
        )
        drawRoundRect(
            color = thumbColor.copy(alpha = 0.82f),
            topLeft = Offset(thumbLeft, thumbTop),
            size = Size(thumbWidth, thumbHeight),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(thumbWidth)
        )
    }
}
