package com.vinnovateit.latch.features.stats

import com.vinnovateit.latch.core.model.AggregatedDayRecord
import com.vinnovateit.latch.core.model.DataUsage
import com.vinnovateit.latch.core.model.HistoryChartItem
import com.vinnovateit.latch.features.stats.components.VisibleBarSlot
import com.vinnovateit.latch.features.stats.components.computeChartTotals
import com.vinnovateit.latch.features.stats.components.computeVisibleMaxUsage
import com.vinnovateit.latch.features.stats.components.findCenteredBarIndex
import com.vinnovateit.latch.features.stats.components.findTodayBarIndex
import com.vinnovateit.latch.features.wifi.widget.formatWidgetDuration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class HistoryChartMathTest {

    private fun bar(day: Int, rx: Long, tx: Long, sessions: Int = 1, durationMs: Long = 60_000L): HistoryChartItem.BarData {
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.MARCH, day, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return HistoryChartItem.BarData(
            usage = DataUsage(rxBytes = rx, txBytes = tx),
            label = "$day",
            timestamp = cal.timeInMillis,
            formattedDate = "Mar $day",
            sessionCount = sessions,
            durationMillis = durationMs,
            durationFormatted = "1 min"
        )
    }

    @Test
    fun findTodayBarIndexMatchesExactDayOrFallsBackToLastBar() {
        val items = listOf(
            HistoryChartItem.MonthSeparator("March"),
            bar(10, 100, 50),
            bar(11, 200, 100)
        )
        assertEquals(1, findTodayBarIndex(items, todayKey = "2026-03-10"))
        assertEquals(2, findTodayBarIndex(items, todayKey = "2026-03-99"))
        assertEquals(0, findTodayBarIndex(emptyList(), todayKey = "2026-03-10"))
    }

    @Test
    fun computeChartTotalsSumsBarsAndIgnoresHeaders() {
        val items = listOf(
            HistoryChartItem.MonthSeparator("March"),
            bar(10, 100, 50, sessions = 2, durationMs = 120_000L),
            bar(11, 200, 300, sessions = 3, durationMs = 180_000L)
        )
        val (detail, maxVal) = computeChartTotals(items)
        assertEquals(300L, detail.usage.rxBytes)
        assertEquals(350L, detail.usage.txBytes)
        assertEquals(5, detail.sessionCount)
        assertEquals(500L, maxVal)
    }

    @Test
    fun computeVisibleMaxUsageDefaultsToOneWhenNoBarsVisible() {
        val items = listOf(HistoryChartItem.MonthSeparator("March"), bar(10, 400, 100))
        assertEquals(1L, computeVisibleMaxUsage(items, listOf(0)))
        assertEquals(500L, computeVisibleMaxUsage(items, listOf(0, 1)))
    }

    @Test
    fun findCenteredBarIndexPrefersNearestBarAndFallsBackAcrossHeaders() {
        val items = listOf(
            bar(9, 10, 10),
            HistoryChartItem.MonthSeparator("March"),
            bar(10, 20, 20)
        )
        val slots = listOf(
            VisibleBarSlot(index = 0, offset = 0, size = 40),
            VisibleBarSlot(index = 1, offset = 40, size = 40),
            VisibleBarSlot(index = 2, offset = 80, size = 40)
        )
        assertEquals(0, findCenteredBarIndex(items, slots, viewportCenter = 60))
        assertEquals(2, findCenteredBarIndex(items, slots, viewportCenter = 95))

        // Only separator visible -> falls back to nearest bar in chartItems
        val headerOnly = listOf(VisibleBarSlot(index = 1, offset = 40, size = 40))
        assertEquals(0, findCenteredBarIndex(items, headerOnly, viewportCenter = 60))

        // Zero-byte bar is skipped in favor of nearest populated bar
        val withEmpty = listOf(bar(8, 10, 10), bar(9, 0, 0), bar(10, 20, 20))
        val emptySlots = listOf(
            VisibleBarSlot(index = 0, offset = 0, size = 40),
            VisibleBarSlot(index = 1, offset = 40, size = 40),
            VisibleBarSlot(index = 2, offset = 80, size = 40)
        )
        assertEquals(0, findCenteredBarIndex(withEmpty, emptySlots, viewportCenter = 60))
    }

    @Test
    fun groupRecordsByMonthGroupsPreservingOrderAndYearLabel() {
        val currentYear = 2026
        fun record(year: Int, month: Int, day: Int): AggregatedDayRecord {
            val cal = Calendar.getInstance().apply {
                set(year, month, day, 10, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }
            return AggregatedDayRecord(
                dayTimestamp = cal.timeInMillis,
                dateFormatted = "$day",
                downloadBytes = 512L,
                uploadBytes = 512L,
                totalBytes = 1024L,
                downloadFormatted = "512" to "B",
                uploadFormatted = "512" to "B",
                totalFormatted = "1.0" to "KB",
                sessionCount = 1,
                totalDurationMillis = 60_000L,
                durationFormatted = "1 min"
            )
        }

        val grouped = groupRecordsByMonth(
            records = listOf(
                record(2026, Calendar.MARCH, 5),
                record(2026, Calendar.MARCH, 4),
                record(2025, Calendar.DECEMBER, 31)
            ),
            currentYear = currentYear
        )
        assertEquals(listOf("March", "December 2025"), grouped.keys.toList())
        assertEquals(2, grouped["March"]?.size)
        assertTrue(grouped["December 2025"]?.size == 1)
    }

    @Test
    fun formatWidgetDurationFormatsBuckets() {
        assertEquals("Just now", formatWidgetDuration(0L))
        assertEquals("Just now", formatWidgetDuration(59_999L))
        assertEquals("12m", formatWidgetDuration(12 * 60_000L))
        assertEquals("3h", formatWidgetDuration(3 * 3_600_000L))
    }
}
