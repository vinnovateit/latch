package com.vinnovateit.latch.core.platform

import kotlinx.coroutines.flow.Flow
import com.vinnovateit.latch.core.mp.JHttpConnection
import com.vinnovateit.latch.core.mp.JUrl

// ---------------------------------------------------------------------------
// Logging
// ---------------------------------------------------------------------------

interface Logger {
    fun d(tag: String, message: String)
    fun w(tag: String, message: String)
    fun e(tag: String, message: String, throwable: Throwable? = null)
}

object NoOpLogger : Logger {
    override fun d(tag: String, message: String) = Unit
    override fun w(tag: String, message: String) = Unit
    override fun e(tag: String, message: String, throwable: Throwable?) = Unit
}

// ---------------------------------------------------------------------------
// Build info (replaces Android's generated BuildConfig)
// ---------------------------------------------------------------------------

interface BuildInfo {
    val versionName: String
    val isDebug: Boolean
    /** Whether this is an installed (jpackage) build, not a dev/Gradle run. */
    val isInstalled: Boolean
}

// ---------------------------------------------------------------------------
// HTTP
// ---------------------------------------------------------------------------

/**
 * Opaque handle to a specific network. On Android this wraps android.net.Network;
 * on desktop there is no such concept, so it mostly carries the interface name.
 */
interface NetworkHandle {
    val id: String
}

/**
 * The seam that lets AutoLoginManager stay otherwise untouched.
 *
 * Android binds a connection to a specific Network via Network.openConnection().
 * The JVM has no equivalent. macOS binds each connection's socket to the Wi-Fi
 * address instead (BoundHttpTransport). Windows and Linux use the default
 * route, which is correct on a single-homed laptop but wrong when docked with
 * both Ethernet and Wi-Fi -- see DesktopHttpTransport.
 */
interface HttpTransport {
    fun open(url: JUrl, handle: NetworkHandle?): JHttpConnection

    /**
     * Opens a connection to a PUBLIC endpoint (the account login/history host),
     * which is reachable from any network. Portal traffic must use [open] with
     * the Wi-Fi handle instead — this path is only for credential validation
     * against the publicly reachable account service.
     */
    fun openPublic(url: JUrl): JHttpConnection = open(url, null)

    /** OS-level connectivity check. Credential validation is skipped when false. */
    fun isOnline(): Boolean = true
}

// ---------------------------------------------------------------------------
// Wi-Fi
// ---------------------------------------------------------------------------

sealed interface WifiEvent {
    data class Available(val handle: NetworkHandle) : WifiEvent
    data class Lost(val handle: NetworkHandle?) : WifiEvent

    /**
     * The same network, but it changed underneath us: the OS saw a captive
     * portal appear, a route moved, a lease was renewed.
     *
     * A platform that can see such a change says so, and the engine re-checks
     * the network the way it does for [Available]. A platform that cannot
     * simply never says it, and the engine keeps to its own schedule.
     */
    data class Changed(val handle: NetworkHandle) : WifiEvent
}

interface WifiPlatform {
    fun isWifiEnabled(): Boolean
    fun isConnectedToWifi(): Boolean

    /**
     * Best-effort: switch the Wi-Fi radio back on if the user left it off.
     *
     * Android would need CHANGE_WIFI_STATE and, since Android 10, cannot do this
     * at all -- hence the default no-op that simply reports the current state.
     * @return whether Wi-Fi is enabled after the attempt.
     */
    fun enableWifi(): Boolean = isWifiEnabled()

    /**
     * The SSID of the connected network, or null if unknown.
     *
     * The Android app has no SSID detection at all -- it infers "this is the VIT
     * portal" purely from a failed generate_204 probe. That is tolerable on a
     * phone that lives on campus but not on a laptop that visits cafes and
     * airports, so the desktop build gates logins on this.
     */
    fun currentSsid(): String?

    /**
     * Whether a null [currentSsid] must be read as "not a campus network".
     *
     * False keeps the long-standing reading of null as "unknown, don't block",
     * which Android relies on: it never reads the SSID at all and gates on the
     * portal probe alone. A platform whose SSID can be hidden from Latch for
     * reasons that say nothing about the network -- macOS without Location
     * permission, a failed or timed-out read -- sets this, so that being
     * unable to tell is never taken as permission to send credentials.
     */
    val requiresKnownSsid: Boolean get() = false

    /**
     * Whether the OS is withholding the connected network's name from Latch,
     * as macOS does without Location access. Lets the UI say how to fix it
     * instead of calling the network unknown.
     */
    fun isNetworkNameHidden(): Boolean = false

    /** Best-effort; only used as a fallback when portal DNS fails. */
    fun gatewayIp(): String?

    fun activeHandle(): NetworkHandle?

    /**
     * Whether the Wi-Fi link itself is up. This is independent of the portal
     * endpoint: a dead carrier or a lost IP means the session is gone even if
     * generate_204 never answers. Default true so platforms without an OS-level
     * check keep the portal probe as their only health signal.
     */
    fun linkHealthy(handle: NetworkHandle): Boolean = true

    /** Signal readings, when the OS exposes them. Null means "no reading". */
    fun signalDbm(): Int? = null
    fun signalPercent(): Int? = null

    /**
     * Attempt an OS-level Wi-Fi repair. Defaults to a no-op so platforms without
     * a safe reconnect command (Android, JVM, macOS) keep current behaviour.
     */
    fun reconnect(handle: NetworkHandle?): Boolean = false

    fun wifiInterfaceName(): String? = activeHandle()?.id

    val events: Flow<WifiEvent>

    /**
     * Android: ConnectivityManager.bindProcessToNetwork. No-op on desktop --
     * pinning an entire desktop JVM's traffic to one NIC for hours would be
     * wrong behaviour.
     */
    fun bindProcess(handle: NetworkHandle?) {}

    /**
     * Android: reportNetworkConnectivity(handle, ok). ok=true (on login
     * success) silences the "Sign in to network" nag. ok=false (on logout)
     * tells Android to re-evaluate the network immediately instead of
     * waiting for its own periodic NetworkMonitor cycle -- without it,
     * the status bar can take an unpredictable amount of time to notice the
     * network no longer has internet and switch away from it. Windows NCSI
     * has no equivalent API, so expect "No Internet, secured" for ~30s
     * after login until Windows re-probes either way.
     */
    fun reportConnectivity(handle: NetworkHandle, ok: Boolean) {}
}

// ---------------------------------------------------------------------------
// Byte counters
// ---------------------------------------------------------------------------

/** Cumulative byte counts, as read from the OS. */
data class ByteCounts(val rxBytes: Long, val txBytes: Long)

interface ByteCounterSource {
    /** @return cumulative counters, or null if unavailable/unsupported. */
    fun sample(): ByteCounts?
}

// ---------------------------------------------------------------------------
// Credentials
// ---------------------------------------------------------------------------

interface CredentialStore {
    /** Failure must be observable -- implementations must not swallow it. */
    fun save(userId: String, password: String): Result<Unit>
    fun userId(): String?
    fun password(): String?
    fun exists(): Boolean

    /**
     * Fails if a copy of the credentials this store owns could still remain,
     * so a caller never reports credentials as removed when they are not.
     * Failure messages never include credential values.
     */
    fun clear(): Result<Unit>
}

// ---------------------------------------------------------------------------
// Notifications and OS actions
// ---------------------------------------------------------------------------

interface UserNotifier {
    /** Cheap, high-frequency status (the tray tooltip). Safe to call every 2s. */
    fun showOngoing(title: String, text: String) {}

    /**
     * A real notification. Reserve for state transitions only -- Windows
     * rate-limits toasts, so calling this on every speed tick produces a storm.
     */
    fun notifyTransient(title: String, text: String, isError: Boolean = false)

    fun hideOngoing() {}
}

interface SystemActions {
    fun openWifiSettings()

    /** Opens the OS settings that let Latch read the Wi-Fi name. Only macOS has any. */
    fun openLocationSettings() {}
    fun openUrl(url: String)
    fun setAutostart(enabled: Boolean)
    fun isAutostartEnabled(): Boolean
}

interface PlatformCapabilities {
    /** Whether an autostart-at-login toggle should be offered. */
    val supportsAutostart: Boolean
}

// ---------------------------------------------------------------------------
// Bundle
// ---------------------------------------------------------------------------

interface PlatformServices {
    val logger: Logger
    val buildInfo: BuildInfo
    val capabilities: PlatformCapabilities
    val settingsStore: KeyValueStore
    val credentials: CredentialStore
    val wifi: WifiPlatform
    val counters: ByteCounterSource
    val notifier: UserNotifier
    val systemActions: SystemActions
    val httpTransport: HttpTransport
}

/** Installed exactly once, from main(). */
object Platform {
    lateinit var services: PlatformServices
        private set

    val isInstalled: Boolean get() = ::services.isInitialized

    fun install(services: PlatformServices) {
        this.services = services
    }
}
