package com.vinnovateit.latch.features.stats.components

import com.vinnovateit.latch.ui.theme.LocalChartColors
import com.vinnovateit.latch.ui.theme.LocalPureBlack
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import com.vinnovateit.latch.common.ui.verticalScrollbar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vinnovateit.latch.core.model.LiveConnectionStatus
import com.vinnovateit.latch.core.model.PortalSessionRecord
import com.vinnovateit.latch.core.model.SessionSummary
import com.vinnovateit.latch.core.settings.SettingsManager
import com.vinnovateit.latch.core.stats.dayKey
import com.vinnovateit.latch.core.stats.sessionsForDay
import com.vinnovateit.latch.features.stats.StatsViewModel
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun StatsList(
  modifier: Modifier = Modifier,
  isLive: Boolean,
  showSessionCard: Boolean = true,
  sessionToShow: SessionSummary?,
  portalHistory: List<PortalSessionRecord> = emptyList(),
  liveStatus: LiveConnectionStatus? = null,
  speedUnits: String,
  showAllSessions: Boolean,
  onToggleShowAll: () -> Unit,
  addSpacer: Boolean = false,
  contentPadding: PaddingValues = PaddingValues(0.dp),
  onNavigateToHistory: () -> Unit = {},
  statsViewModel: StatsViewModel,
  lazyListState: LazyListState = rememberLazyListState()
) {
  val overviewMetrics by statsViewModel.overviewMetrics.collectAsStateWithLifecycle()
  val statsInsights by statsViewModel.statsInsights.collectAsStateWithLifecycle()
  val chartItems by statsViewModel.chartItems.collectAsStateWithLifecycle()
  val isHistoryLoaded by statsViewModel.isHistoryLoaded.collectAsStateWithLifecycle()
  var selectedDayTimestamp by remember { mutableStateOf<Long?>(null) }
  var sessionsDayTimestamp by remember { mutableStateOf<Long?>(null) }
  LaunchedEffect(selectedDayTimestamp) {
    delay(300)
    sessionsDayTimestamp = selectedDayTimestamp
  }
  val todayKey = remember { dayKey(System.currentTimeMillis()) }
  val selectedDateKey = sessionsDayTimestamp?.let { dayKey(it) } ?: todayKey

  val displayedSessions = remember(portalHistory, selectedDateKey) {
    sessionsForDay(portalHistory, selectedDateKey)
  }

  val usePureBlack = LocalPureBlack.current
  val isAmoled = usePureBlack && com.vinnovateit.latch.ui.theme.LocalIsDarkTheme.current
  val (dlColor, ulColor) = LocalChartColors.current
  val layoutDirection = LocalLayoutDirection.current
  val density = LocalDensity.current
  var sessionsBlockReservedPx by remember { mutableIntStateOf(0) }

  LazyColumn(
    state = lazyListState,
    modifier = modifier.verticalScrollbar(
      state = lazyListState,
      topPadding = contentPadding.calculateTopPadding(),
      bottomPadding = contentPadding.calculateBottomPadding()
    ),
    contentPadding = PaddingValues(
      top = contentPadding.calculateTopPadding(),
      bottom = contentPadding.calculateBottomPadding() + 100.dp,
      start = contentPadding.calculateStartPadding(layoutDirection),
      end = contentPadding.calculateEndPadding(layoutDirection)
    ),
    verticalArrangement = Arrangement.spacedBy(2.dp),
    horizontalAlignment = Alignment.CenterHorizontally
  ) {
    if (addSpacer) {
      item {
        Spacer(modifier = Modifier.height(20.dp))
      }
    }

    if (isLive && sessionToShow != null && showSessionCard) {
      item {
        Box(Modifier.height(250.dp)) {
          SessionCard(
            session = sessionToShow,
            speedUnit = speedUnits
          )
        }
        Spacer(modifier = Modifier.height(15.dp))
      }
    }

    item {
      StatsMetricsSummary(metrics = overviewMetrics)
      Spacer(modifier = Modifier.height(12.dp))
    }

    item {
      UsageInsightsCards(insights = statsInsights)
      Spacer(modifier = Modifier.height(16.dp))
    }

    if (chartItems.isNotEmpty() || !isHistoryLoaded) {
      item {
        HistoryBarChart(
          history = chartItems,
          isLoaded = isHistoryLoaded,
          onSelectedDayChange = { selectedDayTimestamp = it }
        )
        Spacer(modifier = Modifier.height(15.dp))
      }
    }

    item(key = "sessions_block") {
      DisposableEffect(Unit) {
        onDispose { sessionsBlockReservedPx = 0 }
      }
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = with(density) { sessionsBlockReservedPx.toDp() })
          .onGloballyPositioned { coords ->
            if (coords.size.height > sessionsBlockReservedPx) {
              sessionsBlockReservedPx = coords.size.height
            }
          }
      ) {
        if (displayedSessions.isNotEmpty()) {
          Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.dp)
          ) {
            displayedSessions.forEachIndexed { index, session ->
              TodaySessionListItem(
                session = session,
                shape = groupedItemShape(index, displayedSessions.size),
                isAmoled = isAmoled,
                dlColor = dlColor,
                ulColor = ulColor
              )
            }
          }
        }
      }
    }
  }
}