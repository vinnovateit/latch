package com.vinnovateit.latch.platform

import android.content.Context
import android.content.Intent
import com.vinnovateit.latch.core.settings.SettingsManager
import com.vinnovateit.latch.features.wifi.background.ForegroundService

/**
 * The single connect/disconnect decision used by every entry point (home
 * power button, QS tile, widget). Entry points keep only their launch
 * mechanics (wifi-panel intent style, tile collapse); the decision and
 * its side effects live here. Before this existed, each entry point had
 * its own copy of the branches and they had drifted: the tile never
 * re-enabled auto-login (so the engine could refuse its login check),
 * and the widget sent the logout intent directly while leaving
 * auto-login on.
 *
 * Logout goes through setAutoLogin(false) only: LatchAppGraph's
 * autoLogin collector dispatches ACTION_TRIGGER_LOGOUT when a live
 * session exists. Sending the intent directly as well would fire the
 * portal logout twice.
 *
 * Login sets autoLogin(true) BEFORE submitting the check, because the
 * engine refuses CheckAndLogin while auto-login is off.
 */
object ConnectionController {

    sealed interface Result {
        /** Caller should open its platform-specific Wi-Fi settings UI. */
        data object OpenWifiSettings : Result

        data object LoginTriggered : Result

        data object LogoutTriggered : Result
    }

    fun toggle(context: Context, isConnected: Boolean): Result {
        val wifi = LatchAppGraph.platform.wifi
        return when {
            !isConnected && (!wifi.isWifiEnabled() || !wifi.isConnectedToWifi()) ->
                Result.OpenWifiSettings

            isConnected -> {
                SettingsManager.setAutoLogin(false)
                Result.LogoutTriggered
            }

            else -> {
                SettingsManager.setAutoLogin(true)
                context.startService(
                    Intent(context, ForegroundService::class.java)
                        .setAction(ForegroundService.ACTION_TRIGGER_LOGIN_CHECK)
                )
                Result.LoginTriggered
            }
        }
    }
}
