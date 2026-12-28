package com.vinnovateit.latch.common.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private fun LazyListState.canScroll(): Boolean {
    val info = layoutInfo
    return info.totalItemsCount > 0 && info.visibleItemsInfo.isNotEmpty() &&
        info.visibleItemsInfo.size < info.totalItemsCount
}

private fun LazyListState.scrollProgress(): Float {
    val info = layoutInfo
    val total = info.totalItemsCount
    val visible = info.visibleItemsInfo
    if (total == 0 || visible.isEmpty() || visible.size >= total) return 0f
    val first = visible.first()
    val frac = (-first.offset.toFloat() / first.size.coerceAtLeast(1)).coerceIn(0f, 1f)
    return ((first.index + frac) / (total - visible.size).coerceAtLeast(1)).coerceIn(0f, 1f)
}

/** Minimal fading vertical scrollbar indicator on the trailing edge of a LazyColumn. */
fun Modifier.verticalScrollbar(
    state: LazyListState,
    topPadding: Dp = 0.dp,
    bottomPadding: Dp = 0.dp
): Modifier = composed {
    val thumbColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
    var isVisible by remember { mutableStateOf(false) }

    LaunchedEffect(state.isScrollInProgress) {
        if (state.isScrollInProgress) {
            isVisible = true
        } else {
            delay(1200)
            isVisible = false
        }
    }

    val alpha by animateFloatAsState(
        targetValue = if (isVisible) 1f else 0f,
        animationSpec = tween(durationMillis = if (isVisible) 120 else 300),
        label = "scrollbarAlpha"
    )

    drawWithContent {
        drawContent()
        if (alpha <= 0.01f || !state.canScroll()) return@drawWithContent

        val topPx = topPadding.toPx()
        val bottomPx = bottomPadding.toPx()
        val trackHeight = (size.height - topPx - bottomPx).coerceAtLeast(1f)
        val info = state.layoutInfo
        val visibleFraction = (info.visibleItemsInfo.size.toFloat() / info.totalItemsCount).coerceIn(0.05f, 1f)
        val thumbHeight = (trackHeight * visibleFraction).coerceIn(36.dp.toPx().coerceAtMost(trackHeight), trackHeight)
        val thumbTop = topPx + state.scrollProgress() * (trackHeight - thumbHeight)
        val barWidth = 4.dp.toPx()

        drawRoundRect(
            color = thumbColor,
            topLeft = Offset(size.width - barWidth - 3.dp.toPx(), thumbTop),
            size = Size(barWidth, thumbHeight),
            cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            alpha = alpha
        )
    }
}

/** Draggable trailing-edge scrollbar with a floating section pill (no border) shown while scrolling or dragging. */
@Composable
fun LazyListOutlineScrollbar(
    state: LazyListState,
    labelForIndex: (Int) -> String?,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp)
) {
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current

    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var isVisible by remember { mutableStateOf(false) }
    var lastHapticLabel by remember { mutableStateOf<String?>(null) }

    val canScroll by remember { derivedStateOf { state.canScroll() } }
    val scrollProgress by remember { derivedStateOf { state.scrollProgress() } }

    LaunchedEffect(state.isScrollInProgress, isDragging) {
        if (state.isScrollInProgress || isDragging) {
            isVisible = true
        } else {
            delay(1300)
            isVisible = false
        }
    }

    val currentLabel by remember(labelForIndex) {
        derivedStateOf {
            val total = state.layoutInfo.totalItemsCount
            when {
                total == 0 -> null
                isDragging -> labelForIndex((dragFraction * (total - 1)).roundToInt().coerceIn(0, total - 1))
                else -> labelForIndex(state.firstVisibleItemIndex)
            }
        }
    }

    val alpha by animateFloatAsState(
        targetValue = if (canScroll && (isVisible || isDragging)) 1f else 0f,
        animationSpec = tween(durationMillis = if (isVisible || isDragging) 120 else 300),
        label = "outlineScrollbarAlpha"
    )

    if (!canScroll) return

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .padding(contentPadding)
            .alpha(alpha)
    ) {
        val trackHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val thumbHeightDp = 48.dp
        val thumbHeightPx = with(density) { thumbHeightDp.toPx() }.coerceAtMost(trackHeightPx)
        val availableTrackPx = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
        val thumbOffsetPx = ((if (isDragging) dragFraction else scrollProgress) * availableTrackPx).roundToInt()

        fun jumpToY(y: Float, performHaptic: Boolean) {
            val f = ((y - thumbHeightPx / 2f) / availableTrackPx).coerceIn(0f, 1f)
            dragFraction = f
            val total = state.layoutInfo.totalItemsCount
            if (total > 0) {
                val target = (f * (total - 1)).roundToInt().coerceIn(0, total - 1)
                val label = labelForIndex(target)
                if (performHaptic && label != null && label != lastHapticLabel) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                lastHapticLabel = label
                scope.launch { state.scrollToItem(target) }
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(28.dp)
                .pointerInput(state, availableTrackPx) {
                    detectVerticalDragGestures(
                        onDragStart = { offset ->
                            isDragging = true
                            jumpToY(offset.y, performHaptic = false)
                        },
                        onDragEnd = {
                            isDragging = false
                            lastHapticLabel = null
                        },
                        onDragCancel = {
                            isDragging = false
                            lastHapticLabel = null
                        },
                        onVerticalDrag = { change, _ ->
                            change.consume()
                            jumpToY(change.position.y, performHaptic = true)
                        }
                    )
                }
        )

        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(0, thumbOffsetPx) }
                .padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AnimatedVisibility(
                visible = currentLabel != null && (isDragging || state.isScrollInProgress),
                enter = fadeIn(tween(100)),
                exit = fadeOut(tween(220))
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    shadowElevation = if (isDragging) 4.dp else 1.dp
                ) {
                    Text(
                        text = currentLabel.orEmpty(),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isDragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            }

            if (currentLabel != null && (isDragging || state.isScrollInProgress)) {
                Spacer(Modifier.width(8.dp))
            }

            Box(
                modifier = Modifier
                    .width(if (isDragging) 6.dp else 4.dp)
                    .height(thumbHeightDp)
                    .background(
                        color = if (isDragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                        shape = CircleShape
                    )
            )
        }
    }
}
