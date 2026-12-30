package com.vinnovateit.latch.features.wifi.quicksettings

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import com.vinnovateit.latch.features.wifi.background.ForegroundService
import com.vinnovateit.latch.core.settings.SettingsManager
import com.vinnovateit.latch.core.stats.formatBytes
import com.vinnovateit.latch.platform.ConnectionController
import com.vinnovateit.latch.platform.LatchAppGraph
import kotlinx.coroutines.*

class LatchTileService : TileService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var isProcessing = false

    companion object {
        private const val TAG = "LatchTileService"
        private const val ACTION_TIMEOUT_MS = 10000L // 10 seconds timeout
    }

    override fun onStartListening() {
        super.onStartListening()
        Log.d(TAG, "=== onStartListening called ===")
        LatchAppGraph.initialize(applicationContext)
        updateTileState()

        serviceScope.launch {
            LatchAppGraph.sessions.liveStatus.collect {
                if (!isProcessing) {
                    updateTileState()
                }
            }
        }
    }

    override fun onStopListening() {
        super.onStopListening()
        Log.d(TAG, "=== onStopListening called ===")
        serviceScope.coroutineContext.cancelChildren()
    }


    override fun onClick() {
        Log.d(TAG, "=== TILE CLICKED ===")

        // SettingsManager may not have been initialized yet in this process (e.g. the
        // tile is tapped right after a reboot, before MainActivity/ForegroundService/
        // the widget ever ran) - setAutoLogin() below would crash on its lateinit
        // sharedPreferences without this.
        LatchAppGraph.initialize(applicationContext)

        if (isProcessing) {
            Log.d(TAG, "Already processing, ignoring click")
            return
        }

        val toggleResult = ConnectionController.toggle(
            this,
            LatchAppGraph.sessions.liveStatus.value != null
        )
        if (toggleResult == ConnectionController.Result.OpenWifiSettings) {
            Log.d(TAG, "WiFi is off or disconnected. Opening settings.")
            val intent = Intent(android.provider.Settings.ACTION_WIFI_SETTINGS).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pendingIntent = PendingIntent.getActivity(
                    this,
                    0,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE
                )
                startActivityAndCollapse(pendingIntent)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
            return
        }

        serviceScope.launch {
            try {
                isProcessing = true
                updateTileState()

                waitForStatusChange(timeoutMs = ACTION_TIMEOUT_MS)

            } catch (e: Exception) {
                Log.e(TAG, "Error handling tile click", e)
            } finally {
                isProcessing = false
                updateTileState()
            }
        }
    }
    private suspend fun waitForStatusChange(timeoutMs: Long) {
        val initialStatus = LatchAppGraph.sessions.liveStatus.value
        val startTime = System.currentTimeMillis()

        while (System.currentTimeMillis() - startTime < timeoutMs) {
            val currentStatus = LatchAppGraph.sessions.liveStatus.value
            if (currentStatus != initialStatus) break
            delay(200)
        }
    }

    private fun updateTileState() {
        serviceScope.launch {
            try {
                val qsTile = qsTile ?: return@launch
                val liveStatus = LatchAppGraph.sessions.liveStatus.value
                val isConnected = liveStatus != null

                val wifi = LatchAppGraph.platform.wifi
                val isWifiReady = wifi.isWifiEnabled() && wifi.isConnectedToWifi()

                if (!isWifiReady) {
                    qsTile.state = Tile.STATE_UNAVAILABLE
                    qsTile.label = "Latch"
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        qsTile.subtitle = if (!wifi.isWifiEnabled()) "Wi-Fi off" else "Wi-Fi disconnected"
                    }
                } else {
                    val ssid = wifi.currentSsid()
                    when {
                        isConnected && !isProcessing -> {
                            qsTile.state = Tile.STATE_ACTIVE
                            qsTile.label = "Latched"
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                val totalBytes = liveStatus.totalRxBytes + liveStatus.totalTxBytes
                                val (amount, unit) = formatBytes(totalBytes)
                                qsTile.subtitle = "$amount $unit used"
                            }
                        }
                        !isConnected && !isProcessing -> {
                            qsTile.state = Tile.STATE_INACTIVE
                            qsTile.label = "Latch"
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                qsTile.subtitle = ssid ?: "Disconnected"
                            }
                        }
                        isProcessing && isConnected -> {
                            qsTile.state = Tile.STATE_ACTIVE
                            qsTile.label = "Disconnecting..."
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                qsTile.subtitle = null
                            }
                        }
                        isProcessing && !isConnected -> {
                            qsTile.state = Tile.STATE_INACTIVE
                            qsTile.label = "Latching..."
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                qsTile.subtitle = ssid
                            }
                        }
                    }
                }

                qsTile.updateTile()
            } catch (e: Exception) {
                Log.e(TAG, "Error updating tile state", e)
            }
        }
    }
}