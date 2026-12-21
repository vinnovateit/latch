package com.vinnovateit.latch.core.engine

import com.vinnovateit.latch.core.data.buildDatabase
import com.vinnovateit.latch.core.domain.SessionRepository
import com.vinnovateit.latch.core.mp.JHttpConnection
import com.vinnovateit.latch.core.mp.JUrl
import com.vinnovateit.latch.core.platform.BuildInfo
import com.vinnovateit.latch.core.platform.ByteCounterSource
import com.vinnovateit.latch.core.platform.ByteCounts
import com.vinnovateit.latch.core.platform.CredentialStore
import com.vinnovateit.latch.core.platform.HttpTransport
import com.vinnovateit.latch.core.platform.InMemoryKeyValueStore
import com.vinnovateit.latch.core.platform.KeyValueStore
import com.vinnovateit.latch.core.platform.Logger
import com.vinnovateit.latch.core.platform.NetworkHandle
import com.vinnovateit.latch.core.platform.NoOpLogger
import com.vinnovateit.latch.core.platform.PlatformCapabilities
import com.vinnovateit.latch.core.platform.PlatformServices
import com.vinnovateit.latch.core.platform.SystemActions
import com.vinnovateit.latch.core.platform.UserNotifier
import com.vinnovateit.latch.core.platform.WifiEvent
import com.vinnovateit.latch.core.platform.WifiPlatform
import com.vinnovateit.latch.core.settings.SettingsManager
import com.vinnovateit.latch.core.stats.ThroughputMonitor
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking

class LatchEngineChangedEventTest {

    @Test
    fun `WifiEvent Changed re-checks and logs in when a captive portal appears`() = runBlocking {
        withChangedTestEngine(autoLogin = true) { engine, events, transport ->
            transport.captivePortal.set(true)
            events.send(WifiEvent.Changed(ChangedTestHandle))

            assertTrue(
                waitUntil(5_000) { transport.logins.get() == 1 && engine.isLatched.value },
                "WifiEvent.Changed should trigger captive-portal login and latch",
            )
        }
    }

    @Test
    fun `WifiEvent Changed does not log in when autoLogin is disabled`() = runBlocking {
        withChangedTestEngine(autoLogin = false) { _, events, transport ->
            transport.captivePortal.set(true)
            events.send(WifiEvent.Changed(ChangedTestHandle))

            delay(500)
            assertEquals(0, transport.logins.get(), "silent check must not submit credentials")
        }
    }

    @Test
    fun `WifiEvent Changed respects manual disconnect suppression`() = runBlocking {
        withChangedTestEngine(autoLogin = true) { engine, events, transport ->
            engine.submitAndAwait(LatchCommand.CheckAndLogin, 5_000)
            assertTrue(engine.isLatched.value)

            engine.submitAndAwait(LatchCommand.Logout, 5_000)
            assertFalse(engine.isLatched.value)

            val loginsBefore = transport.logins.get()
            transport.captivePortal.set(true)
            events.send(WifiEvent.Changed(ChangedTestHandle))

            delay(500)
            assertEquals(loginsBefore, transport.logins.get(), "manual disconnect must suppress WifiEvent.Changed login")
        }
    }

    private suspend fun withChangedTestEngine(
        autoLogin: Boolean,
        block: suspend (LatchEngine, Channel<WifiEvent>, ChangedTestTransport) -> Unit,
    ) {
        val directory = createTempDirectory("latch-changed-event-").toFile()
        val previous = System.getProperty("latch.dataDir")
        System.setProperty("latch.dataDir", directory.absolutePath)
        val database = buildDatabase()
        SettingsManager.initialize(InMemoryKeyValueStore())
        SettingsManager.setAutoLogin(autoLogin)
        val events = Channel<WifiEvent>(Channel.UNLIMITED)
        val transport = ChangedTestTransport()
        val sessions = SessionRepository(database.statsDao(), ThroughputMonitor(ChangedTestNoCounters))
        val engine = LatchEngine(
            platform = ChangedTestPlatform(ChangedTestWifi(events), transport),
            sessions = sessions,
            healthCheckIntervalMs = 60_000L,
        )
        try {
            engine.start()
            block(engine, events, transport)
        } finally {
            engine.submitAndAwait(LatchCommand.Shutdown, 5_000)
            sessions.closeAndAwait()
            database.close()
            if (previous == null) System.clearProperty("latch.dataDir") else System.setProperty("latch.dataDir", previous)
            directory.deleteRecursively()
        }
    }

    private suspend fun waitUntil(timeoutMs: Long, predicate: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return true
            delay(25)
        }
        return predicate()
    }
}

private object ChangedTestHandle : NetworkHandle {
    override val id: String = "Wi-Fi"
}

private class ChangedTestWifi(private val eventChannel: Channel<WifiEvent>) : WifiPlatform {
    override fun isWifiEnabled() = true
    override fun isConnectedToWifi() = true
    override fun currentSsid() = "VIT-Hostel"
    override fun gatewayIp() = "172.16.0.1"
    override fun activeHandle(): NetworkHandle = ChangedTestHandle
    override val events: Flow<WifiEvent> get() = eventChannel.receiveAsFlow()
}

private class ChangedTestTransport : HttpTransport {
    val captivePortal = AtomicBoolean(false)
    val logins = AtomicInteger(0)

    override fun open(url: JUrl, handle: NetworkHandle?): JHttpConnection {
        val u = url.toString()
        val isLogin = u.contains("authlogin")
        val isLogout = u.contains("authlogout")
        if (isLogin) {
            logins.incrementAndGet()
            captivePortal.set(false)
        }
        val code = when {
            isLogin || isLogout -> 200
            captivePortal.get() -> 302
            else -> 204
        }
        val body = when {
            isLogin -> "Successful Pronto Authentication"
            isLogout -> "Logout Successful"
            else -> ""
        }
        val location = if (code == 302) "http://phc.prontonetworks.com/cgi-bin/authlogin" else null
        return JHttpConnection(ChangedTestHttpConnection(URL(u), code, body, location))
    }
}

private class ChangedTestHttpConnection(
    url: URL,
    private val code: Int,
    private val body: String,
    private val location: String?,
) : HttpURLConnection(url) {
    override fun connect() {}
    override fun disconnect() {}
    override fun usingProxy() = false
    override fun getResponseCode() = code
    override fun getHeaderField(name: String?): String? =
        if (name.equals("Location", ignoreCase = true)) location else null
    override fun getInputStream() = ByteArrayInputStream(body.toByteArray())
    override fun getOutputStream(): OutputStream = ByteArrayOutputStream()
}

private object ChangedTestNoCounters : ByteCounterSource {
    override fun sample() = ByteCounts(0, 0)
}

private class ChangedTestPlatform(
    override val wifi: WifiPlatform,
    override val httpTransport: HttpTransport,
) : PlatformServices {
    override val logger: Logger = NoOpLogger
    override val credentials: CredentialStore = object : CredentialStore {
        override fun exists() = true
        override fun userId() = "testuser"
        override fun password() = "testpass"
        override fun save(userId: String, password: String) = Result.success(Unit)
        override fun clear() = Result.success(Unit)
    }
    override val settingsStore: KeyValueStore = InMemoryKeyValueStore()
    override val counters: ByteCounterSource = ChangedTestNoCounters
    override val notifier: UserNotifier = object : UserNotifier {
        override fun showOngoing(title: String, text: String) {}
        override fun notifyTransient(title: String, text: String, isError: Boolean) {}
        override fun hideOngoing() {}
    }
    override val systemActions: SystemActions = object : SystemActions {
        override fun openUrl(url: String) {}
        override fun openWifiSettings() {}
        override fun isAutostartEnabled() = false
        override fun setAutostart(enabled: Boolean) {}
    }
    override val capabilities: PlatformCapabilities = object : PlatformCapabilities {
        override val supportsAutostart = false
    }
    override val buildInfo: BuildInfo = object : BuildInfo {
        override val versionName = "test"
        override val isDebug = true
        override val isInstalled = false
    }
}
