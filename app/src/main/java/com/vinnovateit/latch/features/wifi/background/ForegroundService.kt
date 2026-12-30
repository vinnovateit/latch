package com.vinnovateit.latch.features.wifi.background

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import com.vinnovateit.latch.R
import com.vinnovateit.latch.core.engine.LatchCommand
import com.vinnovateit.latch.core.settings.SettingsManager
import com.vinnovateit.latch.features.home.MainActivity
import com.vinnovateit.latch.features.wifi.widget.LatchWidgetUpdater
import com.vinnovateit.latch.core.platform.android.AndroidNetworkHandle
import com.vinnovateit.latch.platform.AndroidUserNotifier
import com.vinnovateit.latch.platform.ForegroundController
import com.vinnovateit.latch.platform.LatchAppGraph
import kotlinx.coroutines.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Thin now: every real decision (Wi-Fi state, portal probing, login retries,
 * health checks) lives in the shared LatchEngine (core/engine/LatchEngine.kt),
 * which this just starts and forwards Intent actions to as LatchCommands.
 *
 * bridgeEngineStateToLegacyObservers() keeps Android's own SessionRepository
 * (session/stats tracking) and the widget refreshed from the engine's real
 * state. Status itself (WiFiStatusViewModel, LatchWidgetUpdater) is read
 * directly from LatchAppGraph.engine.status.
 */
class ForegroundService : Service(), ForegroundController {

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val notificationId = AndroidUserNotifier.ONGOING_NOTIFICATION_ID
    private val channelId = AndroidUserNotifier.ONGOING_CHANNEL_ID

    private var isNotificationHidden = false
    private var notificationUpdateJob: Job? = null

    companion object {
        const val ACTION_TRIGGER_LOGIN_CHECK = "com.vinnovateit.latch.ACTION_TRIGGER_LOGIN_CHECK"
        const val ACTION_TRIGGER_LOGOUT = "com.vinnovateit.latch.ACTION_TRIGGER_LOGOUT"
        const val ACTION_HIDE_NOTIFICATION = "com.vinnovateit.latch.ACTION_HIDE_NOTIFICATION"
        const val ACTION_SILENT_CHECK = "com.vinnovateit.latch.ACTION_SILENT_CHECK"

        /** How long ACTION_TRIGGER_LOGOUT waits for a terminal status before stopping anyway. */
        private const val LOGOUT_TIMEOUT_MS = 15_000L

        private const val AUTO_LOGIN_STOPPED_CHANNEL_ID = "AUTO_LOGIN_STOPPED_CHANNEL"
        private const val AUTO_LOGIN_STOPPED_NOTIFICATION_ID = 3
    }

    override fun onCreate() {
        super.onCreate()
        Log.d("ForegroundService", "Service created")

        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        // Only this service's own notification: cancelAll() also cleared alerts
        // such as a refused login whenever the service was recreated.
        manager.cancel(notificationId)

        val chan = NotificationChannel(
            channelId,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
        }
        manager.createNotificationChannel(chan)

        try {
            val notification = createNotificationBuilder("Latch is Running", getString(R.string.notification_text)).build()

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startForeground(
                    notificationId,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(notificationId, notification)
            }
        } catch (e: Exception) {
            Log.e("ForegroundService", "Foreground service start not allowed. System time limit exhausted.", e)
            stopSelf()
            return
        }
        // Running again, so the notice that auto-login stopped no longer applies.
        manager.cancel(AUTO_LOGIN_STOPPED_NOTIFICATION_ID)

        serviceScope.launch {
            delay(5L * 60L * 60L * 1000L + 45L * 60L * 1000L) // 5 hours 45 mins
            Log.w("ForegroundService", "Proactively stopping service to avoid OS FGS time limit.")
            notifyAutoLoginStopped()
            stopSelf()
        }

        LatchAppGraph.foregroundController.delegate = this
        LatchAppGraph.engine.start()
        bridgeEngineStateToLegacyObservers()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) return START_STICKY

        when (intent.action) {
            ACTION_TRIGGER_LOGIN_CHECK -> {
                Log.d("ForegroundService", "Manual login check triggered via intent.")
                LatchAppGraph.engine.submit(LatchCommand.CheckAndLogin)
            }
            ACTION_SILENT_CHECK -> {
                Log.d("ForegroundService", "Silent check triggered via intent.")
                LatchAppGraph.engine.submit(LatchCommand.SilentCheck)
            }
            ACTION_TRIGGER_LOGOUT -> {
                Log.d("ForegroundService", "Manual logout triggered via intent.")
                serviceScope.launch {
                    // submitAndAwait suspends until logoutNow() has actually
                    // finished (not until some StateFlow happens to already
                    // satisfy a predicate, which raced the command itself --
                    // see LatchEngine.submitAndAwait's doc).
                    LatchAppGraph.engine.submitAndAwait(LatchCommand.Logout, LOGOUT_TIMEOUT_MS)
                    stopSelf()
                }
            }
            ACTION_HIDE_NOTIFICATION -> {
                Log.d("ForegroundService", "Hiding notification on tap.")
                isNotificationHidden = true
                stopForeground(STOP_FOREGROUND_DETACH)
                val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
                manager.cancel(notificationId)
                notificationUpdateJob?.cancel()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        Log.d("ForegroundService", "Service destroyed")
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (LatchAppGraph.foregroundController.delegate === this) {
            LatchAppGraph.foregroundController.delegate = null
        }
        serviceScope.cancel()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        super.onTimeout(startId, fgsType)
        Log.e("ForegroundService", "Foreground service timeout reached for type $fgsType. Stopping service.")
        notifyAutoLoginStopped()
        stopSelf()
    }

    /**
     * Android caps how long this service type may run, and it cannot restart
     * itself from the background afterwards. Opening the app starts it again,
     * and onCreate clears this notice once the service is back in the foreground.
     */
    private fun notifyAutoLoginStopped() {
        if (!SettingsManager.autoLogin.value) return
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                AUTO_LOGIN_STOPPED_CHANNEL_ID,
                getString(R.string.auto_login_stopped_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            )
        )
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        manager.notify(
            AUTO_LOGIN_STOPPED_NOTIFICATION_ID,
            NotificationCompat.Builder(this, AUTO_LOGIN_STOPPED_CHANNEL_ID)
                .setContentTitle(getString(R.string.auto_login_stopped_title))
                .setContentText(getString(R.string.auto_login_stopped_text))
                .setSmallIcon(R.drawable.ic_latch)
                .setContentIntent(openApp)
                .setAutoCancel(true)
                .build(),
        )
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // --- ForegroundController: the one seam AndroidUserNotifier needs a live Service for. ---

    override fun ongoingNotificationTapIntent(): PendingIntent {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        return PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    override fun detachForeground() {
        stopForeground(STOP_FOREGROUND_DETACH)
    }

    // --- Keeps Android's own SessionRepository (session/stats tracking, a
    // different concern from login status, kept as-is) and the widget in
    // sync with the real engine. Status itself is now read directly from
    // LatchAppGraph.engine.status wherever it's needed (WiFiStatusViewModel,
    // LatchWidgetUpdater), so this only needs to keep the widget refreshing on
    // every status change. ---

    private fun bridgeEngineStateToLegacyObservers() {
        serviceScope.launch {
            LatchAppGraph.engine.status.collect {
                LatchWidgetUpdater.enqueueOneTimeUpdate(this@ForegroundService)
            }
        }
        serviceScope.launch {
            var wasLatched = false
            LatchAppGraph.engine.isLatched.collect { latched ->
                if (latched && !wasLatched) {
                    // A service recreated mid-session still shows when it began.
                    val since = LatchAppGraph.sessions.liveStatus.value?.startTimeMillis ?: System.currentTimeMillis()
                    val timeString = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date(since))
                    updateNotification("Latched", "Connected at $timeString")
                    startNotificationUpdates()
                } else if (!latched && wasLatched) {
                    notificationUpdateJob?.cancel()
                    updateNotification("Latch is Running", getString(R.string.notification_text))
                }
                wasLatched = latched
            }
        }
    }

    private fun createNotificationBuilder(title: String, text: String): NotificationCompat.Builder {
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_latch)
            .setContentIntent(ongoingNotificationTapIntent())
            .setOnlyAlertOnce(true)
            .setSilent(true)
    }

    private fun updateNotification(title: String, text: String) {
        if (isNotificationHidden) return
        val notification = createNotificationBuilder(title, text).build()
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(notificationId, notification)
    }

    private fun startNotificationUpdates() {
        notificationUpdateJob?.cancel()
        notificationUpdateJob = serviceScope.launch {
            LatchAppGraph.sessions.liveStatus.collect { status ->
                if (status != null && status.liveData.isNotEmpty()) {
                    val latestUsage = status.liveData.last().usage
                    val downloadBps = latestUsage.rxBps
                    val uploadBps = latestUsage.txBps
                    val isDownloadDominant = downloadBps >= uploadBps
                    val dominatingBps = if (isDownloadDominant) downloadBps else uploadBps

                    val speedUnit = SettingsManager.speedUnits.value
                    val (value, unit) = com.vinnovateit.latch.core.stats.formatBitsPerSecond(dominatingBps, speedUnit)
                    val direction = if (isDownloadDominant) "↓" else "↑"

                    val timeFormat = SimpleDateFormat("hh:mm a", Locale.getDefault())
                    val timeString = timeFormat.format(Date(status.startTimeMillis))

                    updateNotification("Latched", "Speed: $direction $value $unit • Since $timeString")
                }
            }
        }
    }
}
