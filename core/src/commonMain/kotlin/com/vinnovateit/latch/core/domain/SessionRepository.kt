package com.vinnovateit.latch.core.domain

import com.vinnovateit.latch.core.data.PortalSessionEntity
import com.vinnovateit.latch.core.data.StatsDao
import com.vinnovateit.latch.core.model.DataUsage
import com.vinnovateit.latch.core.model.LiveConnectionStatus
import com.vinnovateit.latch.core.model.LiveDataPoint
import com.vinnovateit.latch.core.model.PortalSessionRecord
import com.vinnovateit.latch.core.model.SessionSummary
import com.vinnovateit.latch.core.platform.Logger
import com.vinnovateit.latch.core.platform.NetworkHandle
import com.vinnovateit.latch.core.platform.Platform
import com.vinnovateit.latch.core.platform.logger
import com.vinnovateit.latch.core.portal.PortalHistoryClient
import com.vinnovateit.latch.core.model.AggregatedDayRecord
import com.vinnovateit.latch.core.model.HistoryChartItem
import com.vinnovateit.latch.core.model.StatsOverviewMetrics
import com.vinnovateit.latch.core.model.computeMetrics
import com.vinnovateit.latch.core.stats.StatsInsights
import com.vinnovateit.latch.core.stats.ThroughputMonitor
import com.vinnovateit.latch.core.stats.aggregateDays
import com.vinnovateit.latch.core.stats.computeChartItems
import com.vinnovateit.latch.core.stats.computeStatsInsights
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import com.vinnovateit.latch.core.mp.nowMillis
import com.vinnovateit.latch.core.mp.ioDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val TAG = "SessionRepository"

// Chart renders 150 points max; keep 200 so stopSession() aggregations are
// accurate while memory stays bounded regardless of session length.
// ponytail: flat cap, upgrade to a ring buffer if alloc pressure shows up.
private const val LIVE_HISTORY_CAP = 200

/**
 * Tracks the live session and persists portal history.
 *
 * Ported from the Android singleton, with the Application context, the
 * WorkManager widget enqueue and the TileService nudge all removed. The
 * bindProcessToNetwork calls are gone too -- pinning an entire desktop JVM's
 * traffic to one NIC for the length of a session would be wrong. Notifying the
 * tray happens through [onSessionChanged] instead.
 */
class SessionRepository(
    private val statsDao: StatsDao,
    private val throughput: ThroughputMonitor,
    private val portalClient: PortalHistoryClient? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher),
    private val logger: Logger = Platform.logger,
    /**
     * Resolves the Wi-Fi network the portal lives on. Injected so tests can
     * supply one without installing a [Platform].
     */
    private val activeHandle: () -> NetworkHandle? = {
        if (Platform.isInstalled) Platform.services.wifi.activeHandle() else null
    },
) {
    private var sessionUpdateJob: Job? = null

    /** Fired when a session starts or ends, so the tray can refresh. */
    var onSessionChanged: (() -> Unit)? = null

    private val _liveStatus = MutableStateFlow<LiveConnectionStatus?>(null)
    val liveStatus = _liveStatus.asStateFlow()

    private val _sessionSummaries = MutableStateFlow<List<SessionSummary>>(emptyList())
    val sessionSummaries = _sessionSummaries.asStateFlow()

    private val _lastSession = MutableStateFlow<SessionSummary?>(null)
    val lastSession = _lastSession.asStateFlow()

    private val _portalHistory = MutableStateFlow<List<PortalSessionRecord>>(emptyList())
    val portalHistory: StateFlow<List<PortalSessionRecord>> = _portalHistory.asStateFlow()

    private val _isHistoryLoaded = MutableStateFlow(false)
    val isHistoryLoaded: StateFlow<Boolean> = _isHistoryLoaded.asStateFlow()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _aggregatedDayRecords = MutableStateFlow<List<AggregatedDayRecord>>(emptyList())
    val aggregatedDayRecords: StateFlow<List<AggregatedDayRecord>> = _aggregatedDayRecords.asStateFlow()

    private val _overviewMetrics = MutableStateFlow(computeMetrics(emptyList()))
    val overviewMetrics: StateFlow<StatsOverviewMetrics> = _overviewMetrics.asStateFlow()

    private val _statsInsights = MutableStateFlow(computeStatsInsights(emptyList()))
    val statsInsights: StateFlow<StatsInsights> = _statsInsights.asStateFlow()

    private val _chartItems = MutableStateFlow<List<HistoryChartItem>>(emptyList())
    val chartItems: StateFlow<List<HistoryChartItem>> = _chartItems.asStateFlow()

    fun initialize() {
        // Local session rows stopped being written when portal history became the
        // source of truth, so the summaries are derived from that instead. Reading
        // the local table here would leave every consumer permanently empty.
        scope.launch {
            portalHistory.collect { records ->
                val summaries = records.map { it.toSessionSummary() }
                _sessionSummaries.value = summaries
                _lastSession.value = summaries.firstOrNull()
            }
        }

        // Asynchronously precompute stats on Dispatchers.Default so UI screens
        // render immediately with 0ms UI-thread computation lag.
        scope.launch(Dispatchers.Default) {
            portalHistory.collect { records ->
                val nonZero = records.filter { it.uploadBytes > 0L || it.downloadBytes > 0L }
                _aggregatedDayRecords.value = aggregateDays(nonZero)
                _overviewMetrics.value = computeMetrics(nonZero)
                _statsInsights.value = computeStatsInsights(nonZero)
                _chartItems.value = computeChartItems(nonZero)
                logger.d(TAG, "RECOMPUTE stats: portalHistory=${records.size} nonZero=${nonZero.size} days=${_aggregatedDayRecords.value.size} charts=${_chartItems.value.size}")
            }
        }

        scope.launch {
            statsDao.getAllPortalSessions()
                .map { entities ->
                    entities.map { entity ->
                        PortalSessionRecord(
                            location = entity.location,
                            macAddress = entity.macAddress,
                            loginTime = entity.loginTime,
                            logoutTime = entity.logoutTime,
                            durationFormatted = entity.durationFormatted,
                            durationMillis = entity.durationMillis,
                            uploadBytes = entity.uploadBytes,
                            downloadBytes = entity.downloadBytes,
                            totalBytes = entity.totalBytes,
                            isManual = entity.isManual,
                        )
                    }
                }
                .collect { records ->
                    // Room emits its initial snapshot asynchronously. If a manual
                    // record is added before that empty snapshot arrives, do not
                    // let the stale empty emission erase the in-memory record.
                    // The insert flow will emit the authoritative non-empty row
                    // shortly afterwards.
                    if (records.isNotEmpty() || _portalHistory.value.isEmpty()) {
                        _portalHistory.value = records
                    }
                    _isHistoryLoaded.value = true
                }
        }
    }

    /**
     * Portal records carry no per-second sampling, so the live-only fields are
     * zero. [PortalSessionRecord.downloadBytes] is rx and upload is tx.
     */
    private fun PortalSessionRecord.toSessionSummary() = SessionSummary(
        startTimestamp = loginTime,
        endTimestamp = logoutTime,
        totalData = DataUsage(rxBytes = downloadBytes, txBytes = uploadBytes),
        history = emptyList(),
        maxRxBps = 0L,
        maxTxBps = 0L,
    )

    fun startSession() {
        if (sessionUpdateJob?.isActive == true || _liveStatus.value != null) return

        val startTime = nowMillis()
        _liveStatus.value = LiveConnectionStatus(
            startTimeMillis = startTime,
            liveData = listOf(LiveDataPoint(startTime, DataUsage(0, 0))),
        )
        throughput.start()

        sessionUpdateJob = scope.launch {
            throughput.dataUsageFlow.collect { usage ->
                val current = _liveStatus.value ?: return@collect
                val next = current.liveData + LiveDataPoint(nowMillis(), usage)
                _liveStatus.value = current.copy(
                    liveData = if (next.size > LIVE_HISTORY_CAP) next.drop(1) else next,
                    totalRxBytes = current.totalRxBytes + usage.rxBytes,
                    totalTxBytes = current.totalTxBytes + usage.txBytes,
                    maxRxBps = maxOf(current.maxRxBps, usage.rxBps),
                    maxTxBps = maxOf(current.maxTxBps, usage.txBps),
                )
            }
        }
        onSessionChanged?.invoke()
    }

    fun stopSession() {
        finishActiveSession()
    }

    /** Completes persistence before returning, for orderly process shutdown. */
    suspend fun stopSessionAndAwait() {
        finishActiveSession()
    }

    private fun finishActiveSession() {
        if (_liveStatus.value == null) return

        sessionUpdateJob?.cancel()
        sessionUpdateJob = null
        throughput.stop()
        _liveStatus.value = null
        onSessionChanged?.invoke()
    }

    private var lastSyncTimeMillis: Long = 0L

    suspend fun syncPortalHistory(
        userId: String,
        password: String,
        host: String = PortalHistoryClient.DEFAULT_PORTAL_HOST,
        force: Boolean = false,
    ): Result<Unit> {
        val client = portalClient ?: return Result.failure(IllegalStateException("Portal client not configured"))

        // Claim the slot atomically. A check-then-set here lets the app graph's
        // startup sync and the stats screen's own sync both get through, and two
        // concurrent Pronto logins make the portal answer with a read timeout or
        // an unrecognised 200.
        if (!_isSyncing.compareAndSet(expect = false, update = true)) {
            logger.d(TAG, "A portal sync is already running; skipping this one.")
            return Result.success(Unit)
        }

        // fetchHistory() (curl_easy_perform) and the Room write are blocking.
        // Callers launch this from rememberCoroutineScope()/Dispatchers.Main, so
        // offload at the boundary instead of trusting every caller to remember.
        return withContext(ioDispatcher) {
            syncPortalHistoryBlocking(client, userId, password, host, force)
        }
    }

    private suspend fun syncPortalHistoryBlocking(
        client: PortalHistoryClient,
        userId: String,
        password: String,
        host: String,
        force: Boolean,
    ): Result<Unit> {
        return try {
            // The account endpoint (136.233.9.110) is a PUBLIC IP — history
            // sync works over any internet connection, not just the captive
            // Wi-Fi. Bind to the Wi-Fi NIC when one is available (PR #146), but
            // fall back to the default route when there is no Wi-Fi handle
            // (Ethernet, cellular). This is the account service, not the
            // captive-portal login, so the no-cellular-leaks invariant for
            // portal credentials does not apply here.
            val handle = activeHandle()
            if (handle == null) {
                logger.d(TAG, "No Wi-Fi handle; using the public route for account history sync.")
            }

            val now = nowMillis()
            if (!force && (now - lastSyncTimeMillis < 15 * 60 * 1000L) && _portalHistory.value.isNotEmpty()) {
                logger.d(TAG, "Skipping portal sync: within 15-minute cooldown and cached data present.")
                return Result.success(Unit)
            }
            lastSyncTimeMillis = now
            logger.d(TAG, "HISTORY_SYNC start force=$force handle=${handle?.id ?: "public"} userIdLen=${userId.length} pwdLen=${password.length} cached=${_portalHistory.value.size}")
            val result = client.fetchHistory(userId, password, handle = handle, host = host)
            logger.d(TAG, "HISTORY_SYNC fetch done success=${result.isSuccess} error=${result.exceptionOrNull()?.message}")
            if (result.isSuccess) {
                val incoming = result.getOrThrow().filter {
                    it.loginTime > 0 && (it.uploadBytes > 0L || it.downloadBytes > 0L)
                }
                logger.d(TAG, "incoming records: ${incoming.size}")
                val todayKey = com.vinnovateit.latch.core.stats.formatDate(now, "yyyy-MM-dd")
                val existing = _portalHistory.value

                if (incoming.isEmpty() && existing.isNotEmpty()) {
                    logger.d(TAG, "incoming empty but existing data present; preserving existing records")
                    return Result.success(Unit)
                }

                // Lock already-validated past dates: do not overwrite them
                val validatedPastDates = existing
                    .filter { !it.isManual && it.loginTime > 0 && com.vinnovateit.latch.core.stats.formatDate(it.loginTime, "yyyy-MM-dd") != todayKey && (it.uploadBytes > 0L || it.downloadBytes > 0L) }
                    .map { com.vinnovateit.latch.core.stats.formatDate(it.loginTime, "yyyy-MM-dd") }
                    .toSet()
                logger.d(TAG, "locked past dates: ${validatedPastDates.size}")

                val existingLockedRecords = existing.filter {
                    val date = com.vinnovateit.latch.core.stats.formatDate(it.loginTime, "yyyy-MM-dd")
                    !it.isManual && date != todayKey && date in validatedPastDates
                }
                // A locked day keeps the sessions it already has, but a session
                // that started after the last sync on that day is new, not a
                // rewrite of a stored one. Dropping the whole day lost them.
                val lockedLoginTimes = existingLockedRecords.map { it.loginTime }.toSet()
                val newAcceptedRecords = incoming.filter {
                    val date = com.vinnovateit.latch.core.stats.formatDate(it.loginTime, "yyyy-MM-dd")
                    date == todayKey || date !in validatedPastDates || it.loginTime !in lockedLoginTimes
                }

                // Reconcile manual records: match against incoming server records
                val existingManualRecords = existing.filter { it.isManual }
                val pendingManualRecords = existingManualRecords.filter { man ->
                    incoming.none { inc -> matchesSession(man, inc) }
                }
                logger.d(TAG, "manual sessions before sync: ${existingManualRecords.size}, remaining pending after reconciliation: ${pendingManualRecords.size}")

                val merged = (existingLockedRecords + newAcceptedRecords + pendingManualRecords)
                    .distinctBy { Triple(it.loginTime, it.durationMillis, it.totalBytes) }
                    .sortedByDescending { it.loginTime }
                logger.d(TAG, "merged records: ${merged.size}")

                val entities = merged.map {
                    PortalSessionEntity(
                        location = it.location,
                        macAddress = it.macAddress,
                        loginTime = it.loginTime,
                        logoutTime = it.logoutTime,
                        durationFormatted = it.durationFormatted,
                        durationMillis = it.durationMillis,
                        uploadBytes = it.uploadBytes,
                        downloadBytes = it.downloadBytes,
                        totalBytes = it.totalBytes,
                        isManual = it.isManual,
                    )
                }
                statsDao.replacePortalSessions(entities)
                logger.d(TAG, "Persisted ${entities.size} portal session records to database")
                logger.d(TAG, "HISTORY_SYNC setting portalHistory: ${_portalHistory.value.size} -> ${merged.size}")
                _portalHistory.value = merged
                logger.d(TAG, "HISTORY_SYNC complete: portalHistory=${_portalHistory.value.size} days=${_aggregatedDayRecords.value.size} charts=${_chartItems.value.size}")
                Result.success(Unit)
            } else {
                val ex = result.exceptionOrNull() ?: Exception("Unknown portal sync error")
                logger.e(TAG, "syncPortalHistory failed: ${ex.message}", ex)
                Result.failure(ex)
            }
        } catch (e: Throwable) {
            logger.e(TAG, "syncPortalHistory error: ${e.message}", e)
            Result.failure(e)
        } finally {
            _isSyncing.value = false
        }
    }

    suspend fun recordManualSession(record: PortalSessionRecord) {
        val manualRecord = record.copy(isManual = true)
        val entity = PortalSessionEntity(
            location = manualRecord.location,
            macAddress = manualRecord.macAddress,
            loginTime = manualRecord.loginTime,
            logoutTime = manualRecord.logoutTime,
            durationFormatted = manualRecord.durationFormatted,
            durationMillis = manualRecord.durationMillis,
            uploadBytes = manualRecord.uploadBytes,
            downloadBytes = manualRecord.downloadBytes,
            totalBytes = manualRecord.totalBytes,
            isManual = true,
        )
        val current = _portalHistory.value
        val updated = (listOf(manualRecord) + current)
            .distinctBy { Triple(it.loginTime, it.durationMillis, it.totalBytes) }
            .sortedByDescending { it.loginTime }
        _portalHistory.value = updated
        _isHistoryLoaded.value = true

        statsDao.insertAllPortalSessions(listOf(entity))
        logger.d(TAG, "Persisted manual portal session: ${manualRecord.durationFormatted}, ${manualRecord.totalBytes} bytes")
    }

    private fun matchesSession(manual: PortalSessionRecord, incoming: PortalSessionRecord): Boolean {
        val durationDiff = kotlin.math.abs(manual.durationMillis - incoming.durationMillis)
        val durationMatches = durationDiff <= 10_000L || manual.durationFormatted == incoming.durationFormatted
        if (!durationMatches) return false

        val logoutDiff = kotlin.math.abs(manual.logoutTime - incoming.logoutTime)
        val loginDiff = kotlin.math.abs(manual.loginTime - incoming.loginTime)
        val timeMatches = logoutDiff <= 180_000L || loginDiff <= 180_000L

        val bytesDiff = kotlin.math.abs(manual.totalBytes - incoming.totalBytes)
        val bytesMatches = bytesDiff <= 10_240L

        return timeMatches || (bytesMatches && durationMatches)
    }

    fun clearHistory() {
        scope.launch {
            statsDao.clearAllSessions()
            statsDao.clearAllPortalSessions()
            _portalHistory.value = emptyList()
        }
    }

    fun close() {
        scope.cancel()
    }

    /**
     * Waits for the work [close] cancelled to stop. Cancelling does not stop a
     * query that is already running inside SQLite, and closing the database
     * under one crashes the process, so the database may only close after this.
     */
    suspend fun awaitClosed() {
        scope.coroutineContext[Job]?.join()
    }

    /** [close], then [awaitClosed]. */
    suspend fun closeAndAwait() {
        close()
        awaitClosed()
    }
}
