package com.vinnovateit.latch.core.engine

import com.vinnovateit.latch.core.domain.SessionRepository
import com.vinnovateit.latch.core.platform.NetworkHandle
import com.vinnovateit.latch.core.platform.PlatformServices
import com.vinnovateit.latch.core.platform.WifiEvent
import com.vinnovateit.latch.core.settings.SettingsManager
import com.vinnovateit.latch.core.wifi.AutoLoginManager
import com.vinnovateit.latch.core.wifi.CaptivePortalDetector
import com.vinnovateit.latch.core.wifi.ConnectionStatus
import com.vinnovateit.latch.core.wifi.LoginResult
import com.vinnovateit.latch.core.wifi.PRONTO_PORTAL_HOST
import com.vinnovateit.latch.core.wifi.PortalProbeResult
import com.vinnovateit.latch.core.wifi.isVitCampusSsid
import com.vinnovateit.latch.core.wifi.probeCampusNetwork
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import com.vinnovateit.latch.core.mp.nowMillis
import com.vinnovateit.latch.core.mp.ioDispatcher
import com.vinnovateit.latch.core.mp.withLock
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class LatchCommand { CheckAndLogin, SilentCheck, Logout, Shutdown }

class LatchEngine(
    private val platform: PlatformServices,
    private val sessions: SessionRepository,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher),
    /** Overridable so tests can drive the health check without waiting a minute. */
    private val healthCheckIntervalMs: Long = HEALTH_CHECK_INTERVAL_MS,
    /** Wall-clock time, which keeps running while the machine sleeps. Overridable so tests can fake a wake. */
    private val wallClock: () -> Long = ::nowMillis,
) {

    private companion object {
        const val TAG = "LatchEngine"
        const val HEALTH_CHECK_INTERVAL_MS = 60_000L
        const val FAILURE_RETRY_INTERVAL_MS = 5_000L
        const val USER_CHECK_DEBOUNCE_MS = 1_000L
        const val MAX_HEALTH_CHECK_FAILURES = 3
        const val REVALIDATE_DELAY_MS = 2000L
        const val MAX_REVALIDATE_RETRIES = 3
        const val MAX_RECONNECT_ATTEMPTS = 2
        const val RECONNECT_BACKOFF_MS = 10_000L
        const val WEAK_SIGNAL_DBM = -70
        const val WEAK_SIGNAL_PERCENT = 30
        const val WEAK_SIGNAL_SAMPLES = 2
    }

    private val logger = platform.logger
    private val login = AutoLoginManager(platform.httpTransport, logger, platform.buildInfo)
    private val portal = CaptivePortalDetector(platform.httpTransport, logger)

    private sealed class QueuedWork {
        data class Command(
            val command: LatchCommand,
            val seq: Long,
            val done: CompletableDeferred<Unit>? = null,
        ) : QueuedWork()

        data class WifiAvailable(
            val handle: NetworkHandle,
            val seq: Long,
        ) : QueuedWork()
    }

    private val commands = Channel<QueuedWork>(Channel.UNLIMITED)
    private val seqLock = Any()
    private val actionLock = Any()
    private var commandSeq: Long = 0L
    @kotlin.concurrent.Volatile private var latestLogoutSeq: Long = 0L
    @kotlin.concurrent.Volatile private var latestActionSeq: Long = 0L
    @kotlin.concurrent.Volatile private var latestLostSeq: Long = 0L
    @kotlin.concurrent.Volatile private var healthCheckJob: Job? = null
    @kotlin.concurrent.Volatile private var activeActionJob: Job? = null
    @kotlin.concurrent.Volatile private var activeActionIsUserCheck: Boolean = false
    @kotlin.concurrent.Volatile private var activeActionStartedAtMs: Long = 0L
    @kotlin.concurrent.Volatile private var currentHandle: NetworkHandle? = null
    private var started = false

    /** Set by an explicit disconnect; cleared when the engine starts or the user connects again. */
    @kotlin.concurrent.Volatile private var autoConnectSuppressed = false

    /**
     * Serialises checkAndAct entry points so two flows -- e.g. the startup
     * CheckAndLogin command and the first polled Wi-Fi Available event -- cannot
     * race the portal with simultaneous credential POSTs. Pronto responds to
     * concurrent logins for one user with a read timeout or an unrecognised 200
     * page, which made the first connection after app start fail silently.
     */
    private val loginGate = Mutex()

    /**
     * Hash of the login the portal last refused. Sending it again gets the same
     * answer and counts towards the portal's lockout, so automatic logins skip
     * it until the saved login changes or the user asks to connect. A hash, so
     * the engine does not have to hold on to a password.
     */
    @kotlin.concurrent.Volatile private var refusedLogin: Int? = null

    private val _isLatched = MutableStateFlow(false)
    val isLatched: StateFlow<Boolean> = _isLatched.asStateFlow()

    private val _status = MutableStateFlow<ConnectionStatus>(ConnectionStatus.Idle)
    val status: StateFlow<ConnectionStatus> = _status.asStateFlow()
    private var statusResetJob: Job? = null

    private fun postStatus(newStatus: ConnectionStatus) {
        _status.value = newStatus
        statusResetJob?.cancel()
        if (newStatus is ConnectionStatus.Success || newStatus is ConnectionStatus.Failed) {
            statusResetJob = scope.launch {
                delay(2000)
                if (_status.value == newStatus) {
                    _status.value = ConnectionStatus.Idle
                }
            }
        }
    }

    private fun unlatch() {
        _isLatched.value = false
        sessions.stopSession()
    }

    private fun isSuperseded(actionSeq: Long): Boolean = latestLogoutSeq > actionSeq

    private fun isBackgroundCheckSuperseded(seq: Long): Boolean =
        latestLogoutSeq > seq || latestActionSeq > seq || latestLostSeq > seq

    private fun cancelActiveAction(skipIfFreshUserCheck: Boolean = false) {
        val toCancel = withLock(actionLock) {
            val current = activeActionJob ?: return@withLock null
            if (
                skipIfFreshUserCheck &&
                activeActionIsUserCheck &&
                current.isActive &&
                (nowMillis() - activeActionStartedAtMs) < USER_CHECK_DEBOUNCE_MS
            ) {
                return@withLock null
            }
            activeActionJob = null
            activeActionIsUserCheck = false
            current
        }
        toCancel?.cancel()
    }

    private fun cancelHealthAndAction() {
        val health = withLock(actionLock) {
            val current = healthCheckJob
            healthCheckJob = null
            current
        }
        health?.cancel()
        cancelActiveAction(skipIfFreshUserCheck = false)
    }

    private fun enqueue(command: LatchCommand, done: CompletableDeferred<Unit>? = null): Boolean {
        val seq = withLock(seqLock) {
            val next = ++commandSeq
            when (command) {
                LatchCommand.Logout,
                LatchCommand.Shutdown,
                -> {
                    latestLogoutSeq = next
                    latestActionSeq = next
                    autoConnectSuppressed = true
                }
                LatchCommand.CheckAndLogin -> {
                    latestActionSeq = next
                    autoConnectSuppressed = false
                }
                LatchCommand.SilentCheck -> Unit
            }
            next
        }
        when (command) {
            LatchCommand.Logout,
            LatchCommand.Shutdown,
            -> cancelHealthAndAction()
            LatchCommand.CheckAndLogin -> {
                val health = withLock(actionLock) {
                    val current = healthCheckJob
                    healthCheckJob = null
                    current
                }
                health?.cancel()
                cancelActiveAction(skipIfFreshUserCheck = true)
                if (!_isLatched.value && _status.value !is ConnectionStatus.Connecting) {
                    postStatus(ConnectionStatus.Connecting(ConnectionStatus.Step.Initializing))
                }
            }
            LatchCommand.SilentCheck -> Unit
        }
        return commands.trySend(QueuedWork.Command(command, seq, done)).isSuccess
    }

    fun submit(command: LatchCommand) {
        enqueue(command)
    }

    suspend fun submitAndAwait(command: LatchCommand, timeoutMs: Long = 10_000L): Boolean {
        val done = CompletableDeferred<Unit>()
        if (!enqueue(command, done)) return false
        return withTimeoutOrNull(timeoutMs) { done.await() } != null
    }

    /** Idempotent -- the desktop engine is created once but may be re-started. */
    fun start() {
        if (started) return
        started = true
        autoConnectSuppressed = false

        scope.launch {
            platform.wifi.events.collect { event -> onWifiEvent(event) }
        }
        scope.launch {
            for (work in commands) {
                when (work) {
                    is QueuedWork.Command -> {
                        try {
                            handle(work.command, work.seq)
                        } finally {
                            work.done?.complete(Unit)
                        }
                    }
                    is QueuedWork.WifiAvailable -> handleWifiAvailable(work.handle, work.seq)
                }
            }
        }
    }

    /**
     * Resolves the handle for the network we are acting on and remembers it.
     *
     * The engine otherwise only learns a handle from [WifiEvent.Available], which
     * the desktop pollers never emit when the app starts while already connected
     * -- they seed their last-seen key from the current snapshot. Caching here
     * keeps [WifiEvent.Lost] matchable in that case.
     */
    private fun resolveHandle(): NetworkHandle? =
        currentHandle ?: platform.wifi.activeHandle()?.also { currentHandle = it }

    private fun onWifiEvent(event: WifiEvent) {
        when (event) {
            is WifiEvent.Available -> {
                currentHandle = event.handle
                val seq = withLock(seqLock) {
                    if (autoConnectSuppressed) return@withLock -1L
                    ++commandSeq
                }
                if (seq < 0L) return
                commands.trySend(QueuedWork.WifiAvailable(event.handle, seq))
            }

            is WifiEvent.Changed -> {
                currentHandle = event.handle
                val seq = withLock(seqLock) {
                    if (autoConnectSuppressed) return@withLock -1L
                    ++commandSeq
                }
                if (seq < 0L) return
                logger.d(TAG, "Wi-Fi changed under us: ${event.handle.id}")
                commands.trySend(QueuedWork.WifiAvailable(event.handle, seq))
            }

            is WifiEvent.Lost -> {
                val lostHandle = event.handle
                logger.d(TAG, "Wi-Fi lost: ${lostHandle?.id} (current=${currentHandle?.id})")
                val known = currentHandle
                if (lostHandle != null && known != null && lostHandle != known) {
                    logger.d(TAG, "Ignoring onLost for non-current network handle.")
                    return
                }
                // A toggle or a brief association loss is not a user logout.
                // Keep the latched state and live session; the health check will
                // repair the link, and the next Available re-validates the portal.
                currentHandle = null
                withLock(seqLock) {
                    latestLostSeq = ++commandSeq
                }
                cancelActiveAction()
            }
        }
    }

    private suspend fun handleWifiAvailable(handle: NetworkHandle, seq: Long) {
        if (autoConnectSuppressed || isBackgroundCheckSuperseded(seq)) return
        if (!platform.wifi.isWifiEnabled()) return
        logger.d(TAG, "Wi-Fi available: ${handle.id}")
        checkAndActExclusive(
            handle = handle,
            revalidating = false,
            silent = !SettingsManager.autoLogin.value,
            actionSeq = seq,
            isUserCheck = false,
        )
    }

    private suspend fun handle(command: LatchCommand, seq: Long) {
        when (command) {
            LatchCommand.CheckAndLogin -> {
                if (isSuperseded(seq)) return
                autoConnectSuppressed = false
                refusedLogin = null
                postStatus(
                    ConnectionStatus.Connecting(ConnectionStatus.Step.Initializing)
                )
                if (!platform.wifi.isWifiEnabled()) {
                    unlatch()
                    postStatus(
                        ConnectionStatus.Failed(ConnectionStatus.Reason.WifiOff)
                    )
                    return
                }
                val handle = resolveHandle()
                if (handle == null) {
                    unlatch()
                    postStatus(
                        ConnectionStatus.Failed(ConnectionStatus.Reason.NotOnWifi)
                    )
                    return
                }
                checkAndActExclusive(
                    handle = handle,
                    revalidating = false,
                    silent = false,
                    actionSeq = seq,
                    isUserCheck = true,
                )
            }

            LatchCommand.SilentCheck -> {
                if (isBackgroundCheckSuperseded(seq)) return
                val handle = resolveHandle() ?: return
                checkAndActExclusive(
                    handle = handle,
                    revalidating = false,
                    silent = true,
                    actionSeq = seq,
                    isUserCheck = false,
                )
            }

            // Serialized against checkAndActExclusive so a logout can't run
            // concurrently with a fresh login on another coroutine and
            // clobber it.
            LatchCommand.Logout -> {
                autoConnectSuppressed = true
                cancelHealthAndAction()
                loginGate.withLock { logoutNow() }
            }

            LatchCommand.Shutdown -> {
                cancelHealthAndAction()
                _isLatched.value = false
                sessions.stopSessionAndAwait()
                commands.close()
                scope.coroutineContext.cancelChildren()
            }
        }
    }

    /**
     * checkAndAct under [loginGate].
     *
     * Only external entry points use this. The recursive revalidation call inside
     * [handleCaptivePortal] must keep using the raw checkAndAct -- it runs while
     * the lock is already held, and Mutex is not reentrant.
     */
    private suspend fun checkAndActExclusive(
        handle: NetworkHandle,
        revalidating: Boolean,
        retry: Int = 0,
        silent: Boolean = false,
        actionSeq: Long = withLock(seqLock) { commandSeq },
        isUserCheck: Boolean = false,
        preserveSessionOnFailure: Boolean = false,
    ): Boolean {
        var succeeded = false
        val job = scope.launch(start = CoroutineStart.LAZY) {
            loginGate.withLock {
                if (!isActive || isSuperseded(actionSeq)) return@withLock
                succeeded = checkAndAct(
                    handle = handle,
                    revalidating = revalidating,
                    retry = retry,
                    silent = silent,
                    actionSeq = actionSeq,
                    preserveSessionOnFailure = preserveSessionOnFailure,
                )
            }
        }
        val previous = withLock(actionLock) {
            val prev = activeActionJob
            activeActionJob = job
            activeActionIsUserCheck = isUserCheck
            activeActionStartedAtMs = nowMillis()
            prev
        }
        previous?.cancel()
        job.start()
        try {
            job.join()
        } finally {
            withLock(actionLock) {
                if (activeActionJob === job) {
                    activeActionJob = null
                    activeActionIsUserCheck = false
                }
            }
        }
        return succeeded
    }

    private fun failCheck(reason: ConnectionStatus.Reason, preserveSession: Boolean) {
        if (!preserveSession) {
            unlatch()
            postStatus(ConnectionStatus.Failed(reason))
        }
    }

    private suspend fun checkAndAct(
        handle: NetworkHandle,
        revalidating: Boolean,
        retry: Int = 0,
        silent: Boolean = false,
        actionSeq: Long = withLock(seqLock) { commandSeq },
        preserveSessionOnFailure: Boolean = false,
    ): Boolean {
        if (!coroutineContext.isActive || isSuperseded(actionSeq)) return false
        val currentSsid = platform.wifi.currentSsid()
        val currentGateway = platform.wifi.gatewayIp()
        logger.d(TAG, "[ConnectAnalysis] === Connection Probe Started (revalidating=$revalidating, retry=$retry) ===")
        logger.d(TAG, "[ConnectAnalysis] Step 1/4: Network Info: SSID='$currentSsid', Gateway='$currentGateway'")

        if (!preserveSessionOnFailure) {
            postStatus(
                ConnectionStatus.Connecting(ConnectionStatus.Step.CheckingInternet)
            )
        }

        val probeResult = withTimeoutOrNull(5000L) {
            portal.probe(handle)
        } ?: PortalProbeResult.Error("Timeout")
        logger.d(TAG, "[ConnectAnalysis] Step 2/4: Portal Probe Result: $probeResult")
        if (!coroutineContext.isActive || isSuperseded(actionSeq)) {
            logger.d(TAG, "[ConnectAnalysis] Connection check superseded by Logout/Shutdown; aborting.")
            return false
        }

        if (probeResult is PortalProbeResult.Online) {
            val ssid = platform.wifi.currentSsid()
            val refusal = ssidRefusal(ssid)
            if (refusal != null) {
                logger.d(TAG, "[ConnectAnalysis] Network has 204 internet but SSID '$ssid' is not a VIT campus network; not latching.")
                failCheck(refusal, preserveSessionOnFailure)
                return false
            }
            logger.d(TAG, "[ConnectAnalysis] Network has real internet (HTTP 204). Starting session.")
            platform.wifi.reportConnectivity(handle, ok = true)
            postStatus(ConnectionStatus.Success)
            _isLatched.value = true
            sessions.startSession()
            startHealthCheck(handle)
            return true
        }

        // Just logged in: give the portal a moment to open the gates rather than
        // looping forever.
        if (revalidating) {
            if (retry < MAX_REVALIDATE_RETRIES) {
                logger.d(TAG, "[ConnectAnalysis] Waiting for network gates to open (attempt ${retry + 1}/$MAX_REVALIDATE_RETRIES)")
                delay(REVALIDATE_DELAY_MS)
                if (!coroutineContext.isActive || isSuperseded(actionSeq)) return false
                return checkAndAct(
                    handle = handle,
                    revalidating = true,
                    retry = retry + 1,
                    silent = silent,
                    actionSeq = actionSeq,
                    preserveSessionOnFailure = preserveSessionOnFailure,
                )
            } else {
                logger.w(TAG, "[ConnectAnalysis] Network never granted internet after successful login.")
                failCheck(ConnectionStatus.Reason.NetworkTimeoutAfterLogin, preserveSessionOnFailure)
            }
            return false
        }

        val portalSeen = portalEvidence(probeResult, handle)
        if (!coroutineContext.isActive || isSuperseded(actionSeq)) return false

        // DNS resolution failing outright (as opposed to resolving but the
        // portal not answering) usually means Private DNS is blocking
        // captive-portal detection entirely -- retrying the same probe would
        // just fail the same way, so this is reported distinctly rather than
        // falling into the generic login-failure path below. A gateway that
        // fronts Pronto still lets the login go ahead through it.
        if (probeResult is PortalProbeResult.DnsBlocked && portalSeen?.isPronto != true) {
            logger.w(TAG, "[ConnectAnalysis] Portal host DNS resolution failed.")
            failCheck(ConnectionStatus.Reason.DnsResolutionFailed, preserveSessionOnFailure)
            return false
        }

        if (silent || !SettingsManager.autoLogin.value) {
            logger.d(TAG, "[ConnectAnalysis] Silent check or auto-login disabled; skipping login attempt.")
            failCheck(ConnectionStatus.Reason.LoginFailed, preserveSessionOnFailure)
            return false
        }

        if (probeResult is PortalProbeResult.Error && portalSeen == null) {
            val reason = when {
                !platform.wifi.isWifiEnabled() -> ConnectionStatus.Reason.WifiOff
                !platform.wifi.isConnectedToWifi() -> ConnectionStatus.Reason.NotOnWifi
                else -> ssidRefusal(platform.wifi.currentSsid()) ?: ConnectionStatus.Reason.LoginFailed
            }
            logger.w(
                TAG,
                "[ConnectAnalysis] Portal probe and gateway check failed without a captive portal response (${probeResult.message}); reporting $reason.",
            )
            failCheck(reason, preserveSessionOnFailure)
            return false
        }

        val refusal = targetNetworkRefusal(portalSeen)
        if (refusal != null) {
            logger.w(TAG, "[ConnectAnalysis] Captive portal present but network target verification failed.")
            failCheck(refusal, preserveSessionOnFailure)
            return false
        }

        logger.d(TAG, "[ConnectAnalysis] Captive portal detected on a verified network. Proceeding to login.")
        return handleCaptivePortal(handle, actionSeq, preserveSessionOnFailure)
    }

    /** The campus-SSID test, judging an unreadable SSID the way this platform requires. */
    private fun isCampusSsid(ssid: String?): Boolean =
        isVitCampusSsid(ssid, unknownIsCampus = !platform.wifi.requiresKnownSsid)

    /** Null when [ssid] passes the campus test, otherwise why it does not. */
    private fun ssidRefusal(ssid: String?): ConnectionStatus.Reason? = when {
        isCampusSsid(ssid) -> null
        ssid.isNullOrEmpty() && platform.wifi.isNetworkNameHidden() -> ConnectionStatus.Reason.NetworkNameHidden
        else -> ConnectionStatus.Reason.NotTargetNetwork
    }

    /**
     * The portal that intercepted this network's traffic, or null when none
     * was seen. A probe that got no answer at all asks the gateway instead.
     */
    private suspend fun portalEvidence(
        probeResult: PortalProbeResult,
        handle: NetworkHandle,
    ): PortalProbeResult.Portal? = when (probeResult) {
        is PortalProbeResult.Portal -> probeResult
        PortalProbeResult.DnsBlocked, is PortalProbeResult.Error -> platform.wifi.gatewayIp()?.let { gateway ->
            withTimeoutOrNull(5000L) { portal.probeGateway(gateway, handle) }
                ?.also { logger.d(TAG, "[ConnectAnalysis] Probe got no answer; gateway answered: $it") }
        }
        PortalProbeResult.Online -> null
    }

    /**
     * Gate before any credential-bearing request: null when the network is
     * VIT's, otherwise why it is not.
     *
     * Both checks must pass. The SSID must name a campus network, judged the
     * way this platform requires. The portal must point at Pronto. Without the
     * second check an SSID that merely contains "VIT" behind some other
     * captive portal would get the credentials in plain HTTP. On Android,
     * which cannot read the SSID, any captive portal would.
     */
    private fun targetNetworkRefusal(portalSeen: PortalProbeResult.Portal?): ConnectionStatus.Reason? {
        val ssid = platform.wifi.currentSsid()
        logger.d(TAG, "[ConnectAnalysis] Step 3/4: Target Network Verification: SSID='$ssid', portal=$portalSeen")
        ssidRefusal(ssid)?.let { reason ->
            logger.w(TAG, "[ConnectAnalysis] SSID '$ssid' failed VIT campus match; refusing login.")
            return reason
        }
        if (portalSeen?.isPronto != true) {
            logger.w(TAG, "[ConnectAnalysis] Target Verification FAILED: the captive portal does not point at $PRONTO_PORTAL_HOST.")
            return ConnectionStatus.Reason.NotTargetNetwork
        }
        logger.d(TAG, "[ConnectAnalysis] Target Verification PASSED: Network verified successfully.")
        return null
    }

    private suspend fun handleCaptivePortal(
        handle: NetworkHandle,
        actionSeq: Long,
        preserveSessionOnFailure: Boolean = false,
    ): Boolean {
        if (!coroutineContext.isActive || isSuperseded(actionSeq)) return false
        logger.d(TAG, "[ConnectAnalysis] Step 4/4: Authenticating with Captive Portal...")
        if (!preserveSessionOnFailure) {
            postStatus(
                ConnectionStatus.Connecting(ConnectionStatus.Step.Authenticating)
            )
        }
        platform.wifi.bindProcess(handle)
        try {
            val user = platform.credentials.userId()
            val pass = platform.credentials.password()
            if (user == null || pass == null) {
                logger.w(TAG, "[ConnectAnalysis] Auth Failed: Missing saved credentials.")
                failCheck(ConnectionStatus.Reason.NoCredentials, preserveSessionOnFailure)
                return false
            }
            val attemptedLogin = (user to pass).hashCode()
            if (attemptedLogin == refusedLogin) {
                logger.w(TAG, "[ConnectAnalysis] The portal already refused this login; not sending it again.")
                failCheck(ConnectionStatus.Reason.CredentialsRejected, preserveSessionOnFailure)
                return false
            }
            logger.d(TAG, "[ConnectAnalysis] Attempting Portal Login (HTTP)...")
            // A failed request is retried through the gateway inside
            // attemptLogin. A refusal is not, so a wrong password is sent once.
            val result = login.attemptLogin(
                userId = user,
                password = pass,
                handle = handle,
                useAlternate = false,
                fallbackIp = { confirmedProntoGateway(handle) },
            )
            if (!coroutineContext.isActive || isSuperseded(actionSeq)) {
                logger.d(TAG, "[ConnectAnalysis] Portal login superseded by Logout/Shutdown; skipping revalidation.")
                return false
            }

            if (result == LoginResult.Rejected) {
                logger.w(TAG, "[ConnectAnalysis] Portal refused the credentials; not retrying.")
                refusedLogin = attemptedLogin
                failCheck(ConnectionStatus.Reason.CredentialsRejected, preserveSessionOnFailure)
                platform.notifier.notifyTransient(
                    "Login refused",
                    "The portal refused your saved login. Check your ID and password, then connect again.",
                    isError = true,
                )
                return false
            }

            // Not a wrong login: the account already has as many sessions as
            // the portal allows. That clears once another device logs out,
            // so unlike a refusal it does not stop automatic logins: the next
            // automatic check sends the login again.
            if (result == LoginResult.SessionLimit) {
                logger.w(TAG, "[ConnectAnalysis] Portal session limit reached; will try again on the next check.")
                failCheck(ConnectionStatus.Reason.SessionLimitReached, preserveSessionOnFailure)
                return false
            }

            if (result != LoginResult.Success) {
                logger.w(TAG, "[ConnectAnalysis] Login failed; not entering revalidation.")
                failCheck(ConnectionStatus.Reason.LoginFailed, preserveSessionOnFailure)
                return false
            }

            logger.d(TAG, "[ConnectAnalysis] Login successful. Revalidating network access...")
            return checkAndAct(
                handle = handle,
                revalidating = true,
                actionSeq = actionSeq,
                preserveSessionOnFailure = preserveSessionOnFailure,
            )
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            logger.e(TAG, "[ConnectAnalysis] Exception during handleCaptivePortal: ${e.message}", e)
            failCheck(ConnectionStatus.Reason.LoginFailed, preserveSessionOnFailure)
            return false
        } finally {
            platform.wifi.bindProcess(null)
        }
    }

    /**
     * The gateway's address, if the gateway itself says it fronts Pronto right
     * now. A login is only ever re-sent to an address that did.
     */
    private suspend fun confirmedProntoGateway(handle: NetworkHandle): String? {
        val gateway = platform.wifi.gatewayIp() ?: return null
        val answer = withTimeoutOrNull(5000L) { portal.probeGateway(gateway, handle) }
        return gateway.takeIf { answer?.isPronto == true }
    }

    private suspend fun logoutNow() {
        val handle = resolveHandle()
        val wasLatched = _isLatched.value

        unlatch()
        postStatus(
            ConnectionStatus.Failed(ConnectionStatus.Reason.Disconnected)
        )

        // This process's memory is not the only way to be logged in: a CLI
        // one-shot creates the engine for the length of a single command, so
        // _isLatched is false even when the portal is authenticated, and
        // `latch-cli --logout` with no daemon running went through the motions
        // without ever telling the portal. Asking the network settles it.
        // Deliberately after the status post -- the probe must not delay the
        // "Disconnected" the user is waiting to see -- and only when this
        // process does not already know, so the common path is unchanged.
        val authenticated = wasLatched ||
            probeCampusNetwork(platform.wifi, platform.httpTransport, logger).latched

        if (handle != null && authenticated) {
            platform.wifi.bindProcess(handle)
            try {
                val logoutResult = withTimeoutOrNull(4500L) {
                    login.attemptLogoutWithResponse(handle, false, platform.wifi.gatewayIp())
                } ?: com.vinnovateit.latch.core.wifi.AutoLoginManager.LogoutResult(false)

                val ok = logoutResult.success
                platform.wifi.reportConnectivity(handle, ok = false)
                if (ok) {
                    logger.d(TAG, "Remote portal logout succeeded.")
                    val html = logoutResult.responseHtml
                    if (!html.isNullOrBlank()) {
                        val record = com.vinnovateit.latch.core.portal.PortalLogoutParser.parse(html)
                        if (record != null) {
                            logger.d(TAG, "Parsed manual session from logout response: $record")
                            sessions.recordManualSession(record)
                        } else {
                            logger.d(TAG, "Logout response did not contain parseable session metrics")
                        }
                    }
                } else {
                    logger.w(TAG, "Remote portal logout timed out or failed (locally disconnected).")
                }
            } finally {
                platform.wifi.bindProcess(null)
            }
        }
    }

    /**
     * Repairs an unhealthy Wi-Fi link without ending the session. Only platforms
     * with a safe OS-level reconnect do anything here; others simply re-probe.
     */
    private suspend fun repairConnection(handle: NetworkHandle) {
        if (autoConnectSuppressed) return
        var current = handle
        for (attempt in 1..MAX_RECONNECT_ATTEMPTS) {
            if (autoConnectSuppressed) return
            if (attempt > 1) delay(RECONNECT_BACKOFF_MS * (attempt - 1))
            if (autoConnectSuppressed) return
            currentHandle = null
            val reconnected = platform.wifi.reconnect(current)
            val active = platform.wifi.activeHandle() ?: current
            current = active
            currentHandle = active
            logger.w(TAG, "Wi-Fi repair attempt $attempt/$MAX_RECONNECT_ATTEMPTS (reconnected=$reconnected).")
            val repaired = checkAndActExclusive(
                handle = active,
                revalidating = false,
                silent = false,
                preserveSessionOnFailure = attempt < MAX_RECONNECT_ATTEMPTS,
            )
            if (repaired) return
        }
    }

    private fun startHealthCheck(handle: NetworkHandle) {
        val newJob = scope.launch(start = CoroutineStart.LAZY) {
            var lastTick = wallClock()
            var failCount = 0
            var linkFailCount = 0
            var weakSignalCount = 0
            while (isActive) {
                val waitMs = if (failCount > 0 || linkFailCount > 0 || weakSignalCount > 0) {
                    minOf(healthCheckIntervalMs, FAILURE_RETRY_INTERVAL_MS)
                } else {
                    healthCheckIntervalMs
                }
                delay(waitMs)

                // delay() does not track wall-clock across OS suspend, so after a
                // lid-close the tick can be arbitrarily late. Detect that and
                // re-check immediately rather than trusting stale state.
                val now = wallClock()
                val drift = now - lastTick - waitMs
                lastTick = now
                val resumed = drift > healthCheckIntervalMs
                if (resumed) {
                    logger.d(TAG, "Detected resume from sleep (drift ${drift}ms); re-checking.")
                }

                val weakSignal =
                    platform.wifi.signalDbm()?.let { it <= WEAK_SIGNAL_DBM } == true ||
                        platform.wifi.signalPercent()?.let { it <= WEAK_SIGNAL_PERCENT } == true
                weakSignalCount = if (weakSignal) weakSignalCount + 1 else 0
                if (weakSignalCount >= WEAK_SIGNAL_SAMPLES) {
                    weakSignalCount = 0
                    logger.w(TAG, "Weak Wi-Fi signal confirmed; repairing the link.")
                    repairConnection(handle)
                    continue
                }

                // The portal endpoint is not reliable enough to be the only
                // health signal. A dead carrier or lost IP is another health
                // signal, but it gets the same 3-strike debounce as the portal
                // probe: a flaky link read must not drop a valid session.
                if (!platform.wifi.linkHealthy(handle)) {
                    linkFailCount++
                    logger.w(TAG, "Wi-Fi link check failed ($linkFailCount/$MAX_HEALTH_CHECK_FAILURES).")
                    if (linkFailCount >= MAX_HEALTH_CHECK_FAILURES) {
                        logger.w(TAG, "Wi-Fi link down $MAX_HEALTH_CHECK_FAILURES times; repairing the link.")
                        linkFailCount = 0
                        failCount = 0
                        repairConnection(handle)
                    }
                    continue
                }
                linkFailCount = 0

                val probeResult = withTimeoutOrNull(5000L) {
                    portal.probe(handle)
                } ?: PortalProbeResult.Error("Timeout")
                if (probeResult is PortalProbeResult.Online) {
                    failCount = 0
                    // A repair whose last attempt found the network still down
                    // dropped the session, and nothing else re-checks a network
                    // the app is still on. Bring it back the way any check
                    // would; on an online network that sends no login.
                    if (!_isLatched.value && !autoConnectSuppressed &&
                        ssidRefusal(platform.wifi.currentSsid()) == null
                    ) {
                        logger.d(TAG, "Network answers again after a failed recovery; restoring the session.")
                        checkAndActExclusive(handle, revalidating = false, silent = true)
                    }
                } else {
                    // One timed-out probe on congested campus Wi-Fi is normal.
                    // Re-logging in on it would re-POST the credentials and flap
                    // the UI, so only a sustained failure counts as expiry.
                    // Pronto itself answering right after a sleep is not that
                    // ambiguous case: the portal ended the session while the
                    // machine slept, so the re-login goes ahead at once.
                    val portalAfterResume = resumed &&
                        portalEvidence(probeResult, handle)?.isPronto == true
                    failCount = if (portalAfterResume) MAX_HEALTH_CHECK_FAILURES else failCount + 1
                    logger.w(TAG, "Health check probe failed ($failCount/$MAX_HEALTH_CHECK_FAILURES, status $probeResult).")
                    if (failCount >= MAX_HEALTH_CHECK_FAILURES) {
                        logger.w(TAG, "Health check failed $MAX_HEALTH_CHECK_FAILURES consecutive times; session may have expired.")
                        failCount = 0
                        // Keep the latched state and the live session while the
                        // link is repaired and the portal session is renewed.
                        repairConnection(handle)
                    }
                }
            }
        }
        val (shouldStart, previous) = withLock(actionLock) {
            if (autoConnectSuppressed || !scope.isActive) return@withLock false to null
            val prev = healthCheckJob
            healthCheckJob = newJob
            true to prev
        }
        previous?.cancel()
        if (shouldStart) {
            newJob.start()
        } else {
            newJob.cancel()
        }
    }
}
