package com.vinnovateit.latch.features.stats.components

import com.vinnovateit.latch.core.model.DataUsage
import com.vinnovateit.latch.core.model.HistoryChartItem
import com.vinnovateit.latch.core.stats.formatDate
import com.vinnovateit.latch.core.stats.formatDisplayDate
import com.vinnovateit.latch.core.stats.formatDurationDynamic
import kotlin.math.abs

/** Lightweight layout snapshot so chart centering math can be unit-tested without Compose. */
internal data class VisibleBarSlot(
    val index: Int,
    val offset: Int,
    val size: Int
)

internal fun findTodayBarIndex(
    chartItems: List<HistoryChartItem>,
    todayKey: String = formatDate(System.currentTimeMillis(), "yyyy-MM-dd")
): Int {
    val exact = chartItems.indexOfLast {
        it is HistoryChartItem.BarData && formatDate(it.timestamp, "yyyy-MM-dd") == todayKey
    }
    val idx = if (exact != -1) exact else chartItems.indexOfLast { it is HistoryChartItem.BarData }
    return idx.coerceAtLeast(0)
}

internal fun computeChartTotals(
    chartItems: List<HistoryChartItem>
): Pair<ChartDetailState, Long> {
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
    val detail = ChartDetailState(
        usage = DataUsage(rx, tx),
        label = "Total Data Usage",
        sessionCount = sessions,
        durationFormatted = formatDurationDynamic(durationMs)
    )
    return detail to maxVal
}

internal fun computeVisibleMaxUsage(
    chartItems: List<HistoryChartItem>,
    visibleIndices: List<Int>
): Long {
    var maxV = 1L
    for (index in visibleIndices) {
        val item = chartItems.getOrNull(index)
        if (item is HistoryChartItem.BarData) {
            val tot = item.usage.rxBytes + item.usage.txBytes
            if (tot > maxV) maxV = tot
        }
    }
    return maxV
}

private fun isPopulatedBar(item: HistoryChartItem?): Boolean =
    item is HistoryChartItem.BarData && (item.usage.rxBytes + item.usage.txBytes) > 0L

internal fun findCenteredBarIndex(
    chartItems: List<HistoryChartItem>,
    visibleSlots: List<VisibleBarSlot>,
    viewportCenter: Int
): Int {
    var closestBarIdx = -1
    var minBarDist = Int.MAX_VALUE
    for (slot in visibleSlots) {
        if (isPopulatedBar(chartItems.getOrNull(slot.index))) {
            val itemCenter = slot.offset + slot.size / 2
            val dist = abs(itemCenter - viewportCenter)
            if (dist < minBarDist) {
                minBarDist = dist
                closestBarIdx = slot.index
            }
        }
    }
    if (closestBarIdx == -1 && visibleSlots.isNotEmpty()) {
        var closestAny = -1
        var minAnyDist = Int.MAX_VALUE
        for (slot in visibleSlots) {
            val itemCenter = slot.offset + slot.size / 2
            val dist = abs(itemCenter - viewportCenter)
            if (dist < minAnyDist) {
                minAnyDist = dist
                closestAny = slot.index
            }
        }
        if (closestAny != -1) {
            val prevBar = (closestAny downTo 0).firstOrNull { isPopulatedBar(chartItems.getOrNull(it)) }
            val nextBar = (closestAny until chartItems.size).firstOrNull { isPopulatedBar(chartItems.getOrNull(it)) }
            closestBarIdx = prevBar ?: nextBar ?: -1
        }
    }
    return closestBarIdx
}

internal fun barToChartDetail(item: HistoryChartItem.BarData): ChartDetailState = ChartDetailState(
    usage = item.usage,
    label = item.formattedDate.ifBlank { formatDisplayDate(item.timestamp) },
    sessionCount = item.sessionCount,
    durationFormatted = item.durationFormatted
)

internal fun chartHeaderMonthTitle(
    chartItems: List<HistoryChartItem>,
    selectedIndex: Int,
    currentYear: Int
): String {
    val selectedItem = chartItems.getOrNull(selectedIndex) as? HistoryChartItem.BarData
    val ts = selectedItem?.timestamp
        ?: chartItems.filterIsInstance<HistoryChartItem.BarData>().lastOrNull()?.timestamp
        ?: System.currentTimeMillis()
    val year = formatDate(ts, "yyyy").toIntOrNull() ?: currentYear
    val pattern = if (year == currentYear) "MMMM" else "MMMM yyyy"
    return formatDate(ts, pattern)
}
