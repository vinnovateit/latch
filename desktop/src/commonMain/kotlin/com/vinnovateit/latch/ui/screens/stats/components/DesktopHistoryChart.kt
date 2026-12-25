package com.vinnovateit.latch.ui.screens.stats.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.HorizontalScrollbar
import androidx.compose.foundation.clickable
import androidx.compose.foundation.defaultScrollbarStyle
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import com.vinnovateit.latch.core.mp.formatUs
import com.vinnovateit.latch.ui.onHoverCompat
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vinnovateit.latch.core.model.DataUsage
import com.vinnovateit.latch.core.model.HistoryChartItem
import com.vinnovateit.latch.core.stats.formatBytes
import com.vinnovateit.latch.core.stats.formatDate
import com.vinnovateit.latch.core.stats.formatDisplayDate
import com.vinnovateit.latch.core.stats.formatDurationDynamic
import com.vinnovateit.latch.ui.components.LatchIcons
import com.vinnovateit.latch.ui.theme.satoshiFontFamily
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import com.vinnovateit.latch.core.mp.KCalendar as Calendar
import com.vinnovateit.latch.core.mp.KSimpleDateFormat as SimpleDateFormat
import com.vinnovateit.latch.core.mp.KLocale as Locale
import com.vinnovateit.latch.core.mp.KTimeZone as TimeZone
import com.vinnovateit.latch.core.mp.nowMillis

@Immutable
data class DesktopChartDetailState(
    val usage: DataUsage,
    val label: String,
    val sessionCount: Int = 0,
    val durationFormatted: String = "",
)

@OptIn(ExperimentalComposeUiApi::class, ExperimentalMaterial3Api::class)
@Composable
fun HistoryBarChart(
    chartItems: List<HistoryChartItem>,
    dlColor: Color,
    ulColor: Color,
    isAmoled: Boolean,
    onSelectedDayChange: ((Long?) -> Unit)? = null,
) {
    if (chartItems.isEmpty()) return

    var isHovered by remember { mutableStateOf(false) }
    val scrollbarAlpha by animateFloatAsState(
        targetValue = if (isHovered) 1f else 0f,
        animationSpec = tween(150),
        label = "DesktopChartScrollbarAlpha",
    )

    val todayIdx = remember(chartItems) {
        val todayKey = formatDate(nowMillis(), "yyyy-MM-dd")
        val exact = chartItems.indexOfLast {
            it is HistoryChartItem.BarData && formatDate(it.timestamp, "yyyy-MM-dd") == todayKey
        }
        val idx = if (exact != -1) exact else chartItems.indexOfLast { it is HistoryChartItem.BarData }
        idx.coerceAtLeast(0)
    }

    val lazyListState = rememberLazyListState(initialFirstVisibleItemIndex = todayIdx)
    val coroutineScope = rememberCoroutineScope()
    val density = LocalDensity.current

    // The chart lives inside a vertical LazyColumn that otherwise swallows wheel
    // and two-finger scroll. Take it in the ancestor's pre-scroll pass and map
    // whichever axis dominates onto the chart's horizontal scroll. Gate on a
    // recent Scroll pointer event so ordinary page drags (same UserInput source)
    // still belong to the LazyColumn.
    var lastWheelAt by remember { mutableLongStateOf(0L) }
    val horizontalScrollConnection = remember(lazyListState, coroutineScope) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source != NestedScrollSource.UserInput) return Offset.Zero
                if (nowMillis() - lastWheelAt > 100L) return Offset.Zero
                val delta = if (kotlin.math.abs(available.x) >= kotlin.math.abs(available.y)) {
                    available.x
                } else {
                    available.y
                }
                if (delta != 0f) {
                    coroutineScope.launch { lazyListState.scrollBy(delta) }
                }
                // Consume it so the enclosing LazyColumn doesn't scroll as well.
                return available
            }
        }
    }

    val (totalUsageDetail, _) = remember(chartItems) {
        var rx = 0L
        var tx = 0L
        var sessions = 0
        var durationMs = 0L
        var maxVal = 1L
        for (item in chartItems) {
            if (item is HistoryChartItem.BarData) {
                val tot = item.usage.rxBytes + item.usage.txBytes
                rx += item.usage.rxBytes
                tx += item.usage.txBytes
                sessions += item.sessionCount
                durationMs += item.durationMillis
                if (tot > maxVal) maxVal = tot
            }
        }
        val detail = DesktopChartDetailState(
            usage = DataUsage(rx, tx),
            label = "Total Data Usage",
            sessionCount = sessions,
            durationFormatted = formatDurationDynamic(durationMs),
        )
        Pair(detail, maxVal)
    }

    val initialBarItem = remember(chartItems, todayIdx) {
        chartItems.getOrNull(todayIdx) as? HistoryChartItem.BarData
    }
    var selectedTimestamp by remember { mutableStateOf<Long?>(null) }
    var selectedIndex by remember {
        mutableIntStateOf(if (initialBarItem != null) todayIdx else -1)
    }
    var displayedData by remember {
        mutableStateOf(
            if (initialBarItem != null) {
                DesktopChartDetailState(
                    usage = initialBarItem.usage,
                    label = initialBarItem.formattedDate.ifBlank {
                        formatDate(initialBarItem.timestamp, "EEEE, MMMM d, yyyy")
                    },
                    sessionCount = initialBarItem.sessionCount,
                    durationFormatted = initialBarItem.durationFormatted,
                )
            } else {
                totalUsageDetail
            }
        )
    }

    LaunchedEffect(initialBarItem?.timestamp) {
        if (selectedTimestamp == null && initialBarItem != null) {
            selectedTimestamp = initialBarItem.timestamp
            onSelectedDayChange?.invoke(initialBarItem.timestamp)
        }
    }

    // Keep selection & displayed detail in sync with chartItems updates without snapping back to today.
    LaunchedEffect(chartItems) {
        val targetTs = selectedTimestamp ?: return@LaunchedEffect
        val matchedIdx = chartItems.indexOfFirst {
            it is HistoryChartItem.BarData && it.timestamp == targetTs
        }
        if (matchedIdx != -1) {
            val matched = chartItems[matchedIdx] as HistoryChartItem.BarData
            selectedIndex = matchedIdx
            displayedData = DesktopChartDetailState(
                usage = matched.usage,
                label = matched.formattedDate.ifBlank {
                    formatDate(matched.timestamp, "EEEE, MMMM d, yyyy")
                },
                sessionCount = matched.sessionCount,
                durationFormatted = matched.durationFormatted,
            )
        }
    }

    LaunchedEffect(lazyListState, chartItems) {
        snapshotFlow { lazyListState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { inProgress ->
                if (!inProgress) {
                    val item = chartItems.getOrNull(selectedIndex) as? HistoryChartItem.BarData
                    if (item != null) {
                        onSelectedDayChange?.invoke(item.timestamp)
                    }
                }
            }
    }

    var lastCenteredIndex by remember { mutableIntStateOf(-1) }
    LaunchedEffect(chartItems, lazyListState) {
        snapshotFlow {
            val layoutInfo = lazyListState.layoutInfo
            val viewportCenter = (layoutInfo.viewportStartOffset + layoutInfo.viewportEndOffset) / 2
            val visibleBars = layoutInfo.visibleItemsInfo.filter {
                val item = chartItems.getOrNull(it.index)
                item is HistoryChartItem.BarData && (item.usage.rxBytes + item.usage.txBytes) > 0L
            }
            visibleBars.minByOrNull { item ->
                val itemCenter = item.offset + item.size / 2
                kotlin.math.abs(itemCenter - viewportCenter)
            }?.index ?: -1
        }.distinctUntilChanged().collect { centerIdx ->
            if (centerIdx != -1 && centerIdx != lastCenteredIndex && lazyListState.isScrollInProgress) {
                val item = chartItems.getOrNull(centerIdx) as? HistoryChartItem.BarData
                if (item != null) {
                    lastCenteredIndex = centerIdx
                    selectedIndex = centerIdx
                    selectedTimestamp = item.timestamp
                    displayedData = DesktopChartDetailState(
                        usage = item.usage,
                        label = item.formattedDate.ifBlank {
                            formatDate(item.timestamp, "EEEE, MMMM d, yyyy")
                        },
                        sessionCount = item.sessionCount,
                        durationFormatted = item.durationFormatted,
                    )
                    onSelectedDayChange?.invoke(item.timestamp)
                }
            }
        }
    }

    var visibleMaxUsage by remember { mutableLongStateOf(1L) }
    LaunchedEffect(chartItems, lazyListState) {
        snapshotFlow {
            val visible = lazyListState.layoutInfo.visibleItemsInfo
            var maxV = 1L
            for (v in visible) {
                val item = chartItems.getOrNull(v.index)
                if (item is HistoryChartItem.BarData) {
                    val tot = item.usage.rxBytes + item.usage.txBytes
                    if (tot > maxV) maxV = tot
                }
            }
            maxV
        }.distinctUntilChanged().collect {
            visibleMaxUsage = it
        }
    }

    val animatedMaxUsage by animateFloatAsState(
        targetValue = visibleMaxUsage.toFloat(),
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "DesktopBarMaxUsageSpring",
    )

    val currentYear = remember { Calendar.getInstance().get(Calendar.YEAR) }
    val headerTitle by remember(chartItems, lazyListState) {
        derivedStateOf {
            val visible = lazyListState.layoutInfo.visibleItemsInfo
            val centerItem = if (visible.isNotEmpty()) {
                val centerOffset = (lazyListState.layoutInfo.viewportStartOffset + lazyListState.layoutInfo.viewportEndOffset) / 2
                visible.minByOrNull { kotlin.math.abs((it.offset + it.size / 2) - centerOffset) }
            } else null

            val targetItem = (centerItem?.index?.let { chartItems.getOrNull(it) })
                ?: chartItems.getOrNull(todayIdx)

            val timestamp = when (targetItem) {
                is HistoryChartItem.BarData -> targetItem.timestamp
                is HistoryChartItem.CollapsedMonth -> targetItem.timestamp
                else -> nowMillis()
            }
            val cal = Calendar.getInstance().apply { timeInMillis = timestamp }
            val calYear = cal.get(Calendar.YEAR)
            val monthName = SimpleDateFormat("MMMM", Locale.US).format(cal.time)
            if (calYear == currentYear) monthName else "$monthName $calYear"
        }
    }

    var showDatePicker by remember { mutableStateOf(false) }

    if (showDatePicker) {
        val barDataList = remember(chartItems) { chartItems.filterIsInstance<HistoryChartItem.BarData>() }
        val dataBars = remember(barDataList) {
            val withData = barDataList.filter { it.usage.rxBytes + it.usage.txBytes > 0L }
            if (withData.isNotEmpty()) withData else barDataList
        }
        val daysWithData = remember(barDataList) {
            barDataList.filter { it.usage.rxBytes + it.usage.txBytes > 0L }
                .map { formatDate(it.timestamp, "yyyy-MM-dd") }
                .toSet()
        }
        val minTs = remember(dataBars) { dataBars.minOfOrNull { it.timestamp } ?: nowMillis() }
        val maxTs = remember(dataBars) { dataBars.maxOfOrNull { it.timestamp } ?: nowMillis() }

        val minYear = remember(minTs) {
            Calendar.getInstance().apply { timeInMillis = minTs }.get(Calendar.YEAR)
        }
        val maxYear = remember(maxTs) {
            Calendar.getInstance().apply { timeInMillis = maxTs }.get(Calendar.YEAR)
        }
        val minUtcMillis = remember(minTs) {
            val minCal = Calendar.getInstance().apply { timeInMillis = minTs }
            Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                clear()
                set(minCal.get(Calendar.YEAR), minCal.get(Calendar.MONTH), minCal.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
            }.timeInMillis
        }
        val maxUtcMillis = remember(maxTs) {
            val maxCal = Calendar.getInstance().apply { timeInMillis = maxTs }
            Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                clear()
                set(maxCal.get(Calendar.YEAR), maxCal.get(Calendar.MONTH), maxCal.get(Calendar.DAY_OF_MONTH), 23, 59, 59)
                set(Calendar.MILLISECOND, 999)
            }.timeInMillis
        }
        val effectiveYearRange = remember(minYear, maxYear) {
            minYear.coerceAtMost(maxYear)..maxYear.coerceAtLeast(minYear)
        }

        val selectedItem = chartItems.getOrNull(selectedIndex) as? HistoryChartItem.BarData
        val initialTs = selectedItem?.timestamp ?: maxTs
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = initialTs,
            yearRange = effectiveYearRange,
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                    if (utcTimeMillis !in minUtcMillis..maxUtcMillis) return false
                    if (daysWithData.isEmpty()) return true
                    val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                        timeInMillis = utcTimeMillis
                    }
                    val y = utcCal.get(Calendar.YEAR)
                    val m = utcCal.get(Calendar.MONTH) + 1
                    val d = utcCal.get(Calendar.DAY_OF_MONTH)
                    val dateKey = formatUs("%04d-%02d-%02d", y, m, d)
                    return daysWithData.contains(dateKey)
                }

                override fun isSelectableYear(year: Int): Boolean {
                    return year in effectiveYearRange
                }
            },
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDatePicker = false
                        val pickedUtcMillis = datePickerState.selectedDateMillis ?: return@TextButton
                        val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                            timeInMillis = pickedUtcMillis
                        }
                        val year = utcCal.get(Calendar.YEAR)
                        val month = utcCal.get(Calendar.MONTH)
                        val day = utcCal.get(Calendar.DAY_OF_MONTH)
                        val targetDayKey = formatUs("%04d-%02d-%02d", year, month + 1, day)

                        val localCal = Calendar.getInstance().apply {
                            set(year, month, day, 12, 0, 0)
                        }
                        val targetMillis = localCal.timeInMillis

                        var targetIdx = chartItems.indexOfFirst {
                            it is HistoryChartItem.BarData && formatDate(it.timestamp, "yyyy-MM-dd") == targetDayKey
                        }
                        if (targetIdx == -1) {
                            targetIdx = chartItems.indices
                                .filter { chartItems[it] is HistoryChartItem.BarData }
                                .minByOrNull { idx ->
                                    val itemTs = (chartItems[idx] as HistoryChartItem.BarData).timestamp
                                    kotlin.math.abs(itemTs - targetMillis)
                                } ?: -1
                        }

                        if (targetIdx != -1) {
                            val barItem = chartItems[targetIdx] as HistoryChartItem.BarData
                            selectedIndex = targetIdx
                            val formattedDate = barItem.formattedDate.ifBlank {
                                formatDisplayDate(barItem.timestamp)
                            }
                            displayedData = DesktopChartDetailState(
                                usage = barItem.usage,
                                label = formattedDate,
                                sessionCount = barItem.sessionCount,
                                durationFormatted = barItem.durationFormatted,
                            )
                            onSelectedDayChange?.invoke(barItem.timestamp)

                            coroutineScope.launch {
                                lazyListState.scrollToItem(targetIdx, 0)
                                val itemInfo = lazyListState.layoutInfo.visibleItemsInfo.find { it.index == targetIdx }
                                if (itemInfo != null) {
                                    val viewportCenter = (lazyListState.layoutInfo.viewportStartOffset + lazyListState.layoutInfo.viewportEndOffset) / 2
                                    val itemCenter = itemInfo.offset + itemInfo.size / 2
                                    val delta = itemCenter - viewportCenter
                                    if (delta != 0) {
                                        lazyListState.scrollBy(delta.toFloat())
                                    }
                                }
                            }
                        }
                    },
                ) {
                    Text("OK")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text("Cancel")
                }
            },
        ) {
            DatePicker(state = datePickerState)
        }
    }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { showDatePicker = true }
                    .padding(vertical = 4.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = headerTitle,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    fontFamily = satoshiFontFamily(FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Icon(
                    imageVector = LatchIcons.ArrowDropDown,
                    contentDescription = "Select Date",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .onHoverCompat({ isHovered = true }, { isHovered = false }),
        ) {
            val barWidth = if (maxWidth > 700.dp) 18.dp else 14.dp
            val barAreaHeight = if (maxWidth > 700.dp) 180.dp else 160.dp
            val rowHeight = barAreaHeight + 20.dp
            val centerPadding = ((maxWidth - barWidth) / 2).coerceIn(24.dp, 100.dp)

            val onBarTap: (Int, HistoryChartItem.BarData) -> Unit = remember(chartItems, barWidth) {
                { idx, item ->
                    if (item.usage.rxBytes + item.usage.txBytes <= 0L) return@remember
                    selectedIndex = idx
                    selectedTimestamp = item.timestamp
                    lastCenteredIndex = idx
                    onSelectedDayChange?.invoke(item.timestamp)
                    displayedData = DesktopChartDetailState(
                        usage = item.usage,
                        label = item.formattedDate.ifBlank {
                            formatDate(item.timestamp, "EEEE, MMMM d, yyyy")
                        },
                        sessionCount = item.sessionCount,
                        durationFormatted = item.durationFormatted,
                    )
                    coroutineScope.launch {
                        val layoutInfo = lazyListState.layoutInfo
                        val targetItem = layoutInfo.visibleItemsInfo.firstOrNull { it.index == idx }
                        if (targetItem != null) {
                            val viewportCenter = (layoutInfo.viewportStartOffset + layoutInfo.viewportEndOffset) / 2
                            val itemCenter = targetItem.offset + targetItem.size / 2
                            val delta = (itemCenter - viewportCenter).toFloat()
                            if (kotlin.math.abs(delta) > 1f) {
                                lazyListState.animateScrollBy(
                                    value = delta,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioNoBouncy,
                                        stiffness = Spring.StiffnessMediumLow,
                                    ),
                                )
                            }
                        } else {
                            val viewportWidth = layoutInfo.viewportSize.width
                            val barWidthPx = with(density) { barWidth.roundToPx() }
                            val centeredOffset = (viewportWidth / 2) - (barWidthPx / 2)
                            lazyListState.animateScrollToItem(
                                index = idx,
                                scrollOffset = -centeredOffset,
                            )
                        }
                    }
                }
            }

            Column(modifier = Modifier.fillMaxWidth()) {
                LazyRow(
                    state = lazyListState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(rowHeight)
                        .nestedScroll(horizontalScrollConnection)
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Scroll) {
                                        lastWheelAt = nowMillis()
                                    }
                                }
                            }
                        },
                    contentPadding = PaddingValues(horizontal = centerPadding),
                    flingBehavior = rememberSnapFlingBehavior(lazyListState = lazyListState),
                    horizontalArrangement = Arrangement.spacedBy(0.2.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    itemsIndexed(
                        items = chartItems,
                        key = { index, item ->
                            when (item) {
                                is HistoryChartItem.BarData -> item.timestamp
                                is HistoryChartItem.MonthSeparator -> "month_${item.monthName}_$index"
                                is HistoryChartItem.CollapsedMonth -> "collapsed_${item.monthName}_$index"
                            }
                        },
                        contentType = { _, item ->
                            when (item) {
                                is HistoryChartItem.BarData -> "bar"
                                is HistoryChartItem.MonthSeparator -> "month"
                                is HistoryChartItem.CollapsedMonth -> "collapsed"
                            }
                        },
                    ) { idx, item ->
                        when (item) {
                            is HistoryChartItem.BarData -> {
                                DesktopCanvasBar(
                                    modifier = Modifier.width(barWidth).fillMaxHeight(),
                                    usage = item.usage,
                                    maxUsage = { animatedMaxUsage },
                                    isSelected = { selectedIndex == idx },
                                    hasSelection = { selectedIndex != -1 },
                                    isAmoled = isAmoled,
                                    barWidth = barWidth,
                                    barAreaHeight = barAreaHeight,
                                    dlColor = dlColor,
                                    ulColor = ulColor,
                                    onTap = { onBarTap(idx, item) },
                                )
                            }
                            is HistoryChartItem.MonthSeparator -> {
                                Box(
                                    modifier = Modifier.fillMaxHeight().padding(horizontal = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = item.monthName,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = satoshiFontFamily(FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                        modifier = Modifier.rotate(-90f),
                                    )
                                }
                            }
                            is HistoryChartItem.CollapsedMonth -> {
                                Box(
                                    modifier = Modifier.fillMaxHeight().padding(horizontal = 8.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = item.monthName,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = satoshiFontFamily(FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                        modifier = Modifier.rotate(-90f),
                                    )
                                }
                            }
                        }
                    }
                }

                HorizontalScrollbar(
                    adapter = rememberScrollbarAdapter(lazyListState),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = centerPadding, vertical = 4.dp)
                        .graphicsLayer { alpha = scrollbarAlpha },
                    style = defaultScrollbarStyle().copy(
                        unhoverColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.2f),
                        hoverColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f),
                    ),
                )
            }
        }

        Spacer(Modifier.height(16.dp))

        DesktopStatDetailRow(data = displayedData, dlColor = dlColor, ulColor = ulColor)
    }
}

@Composable
private fun DesktopCanvasBar(
    modifier: Modifier = Modifier,
    usage: DataUsage,
    maxUsage: () -> Float,
    isSelected: () -> Boolean,
    hasSelection: () -> Boolean = { false },
    isAmoled: Boolean = false,
    barWidth: Dp,
    barAreaHeight: Dp,
    dlColor: Color,
    ulColor: Color,
    onTap: () -> Unit,
) {
    val total = usage.rxBytes + usage.txBytes
    if (total <= 0L) {
        // Leave empty spacing for days without data: no placeholder bar, no tap.
        Spacer(modifier = modifier.width(barWidth).height(barAreaHeight))
        return
    }
    val uploadFrac = usage.txBytes.toFloat() / total.toFloat()

    val density = LocalDensity.current
    val cornerRadius = remember(density) { with(density) { androidx.compose.ui.geometry.CornerRadius(4.dp.toPx(), 4.dp.toPx()) } }
    val strokeWidth = remember(density) { with(density) { 1.5.dp.toPx() } }
    val strokeStyle = remember(strokeWidth) { androidx.compose.ui.graphics.drawscope.Stroke(width = strokeWidth) }
    val minBarHeightPx = remember(density) { with(density) { 6.dp.toPx() } }
    val minUlHeightPx = remember(density) { with(density) { 2.dp.toPx() } }

    Canvas(
        modifier = modifier
            .width(barWidth)
            .height(barAreaHeight)
            .graphicsLayer {
                alpha = if (isSelected()) 1f else if (hasSelection()) 0.45f else 1f
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onTap,
            ),
    ) {
        val maxVal = maxUsage()
        val currentFrac = if (maxVal > 0f) {
            val linearRatio = (total.toDouble() / maxVal.toDouble()).coerceIn(0.0, 1.0)
            val scaledRatio = kotlin.math.sqrt(linearRatio).toFloat()
            (0.04f + 0.92f * scaledRatio).coerceIn(0.04f, 0.96f)
        } else {
            0.04f
        }
        val inset = if (isAmoled) strokeWidth / 2 else 0f
        val drawWidth = (size.width - inset * 2).coerceAtLeast(0f)

        val rawBarHeight = (size.height * currentFrac).coerceAtLeast(minBarHeightPx)
        val drawHeight = (rawBarHeight - inset * 2).coerceAtLeast(0f)
        val startY = size.height - rawBarHeight + inset
        val topLeftOffset = Offset(inset, startY)

        val ulH = if (uploadFrac > 0f) (drawHeight * uploadFrac).coerceAtLeast(minUlHeightPx) else 0f
        val dlH = (drawHeight - ulH).coerceAtLeast(0f)

        if (ulH > 0f) {
            if (isAmoled) {
                drawRoundRect(
                    color = ulColor,
                    topLeft = topLeftOffset,
                    size = Size(drawWidth, ulH),
                    cornerRadius = cornerRadius,
                    style = strokeStyle,
                )
            } else {
                drawRoundRect(
                    color = ulColor,
                    topLeft = topLeftOffset,
                    size = Size(drawWidth, ulH),
                    cornerRadius = cornerRadius,
                )
            }
        }

        if (dlH > 0f) {
            val dlTopY = topLeftOffset.y + ulH
            if (isAmoled) {
                drawRoundRect(
                    color = dlColor,
                    topLeft = Offset(topLeftOffset.x, dlTopY),
                    size = Size(drawWidth, dlH),
                    cornerRadius = cornerRadius,
                    style = strokeStyle,
                )
            } else {
                drawRoundRect(
                    color = dlColor,
                    topLeft = Offset(topLeftOffset.x, dlTopY),
                    size = Size(drawWidth, dlH),
                    cornerRadius = cornerRadius,
                )
            }
        }
    }
}

@Composable
private fun DesktopStatDetailRow(
    data: DesktopChartDetailState,
    dlColor: Color,
    ulColor: Color,
) {
    val (currentUsage, label, sessionCount, durationFormatted) = data
    val (totalFmt, dlFmt, ulFmt) = remember(currentUsage) {
        Triple(
            formatBytes(currentUsage.rxBytes + currentUsage.txBytes),
            formatBytes(currentUsage.rxBytes),
            formatBytes(currentUsage.txBytes),
        )
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            "${totalFmt.first} ${totalFmt.second}",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            fontFamily = satoshiFontFamily(FontWeight.Bold),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(LatchIcons.ArrowDownward, null, tint = dlColor, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    "${dlFmt.first} ${dlFmt.second}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(LatchIcons.ArrowUpward, null, tint = ulColor, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    "${ulFmt.first} ${ulFmt.second}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Box(
            modifier = Modifier.height(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (durationFormatted.isNotBlank() && durationFormatted != "0s") {
                Text(
                    text = durationFormatted,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
