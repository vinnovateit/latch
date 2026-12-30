package com.vinnovateit.latch.platform

import android.content.Context
import android.provider.Settings
import com.vinnovateit.latch.R
import com.vinnovateit.latch.core.wifi.ConnectionStatus

/**
 * Resolves display strings for the shared engine's typed [ConnectionStatus].
 */
fun ConnectionStatus.Step.message(context: Context): String = context.getString(
    when (this) {
        ConnectionStatus.Step.Initializing -> R.string.status_initializing
        ConnectionStatus.Step.CheckingInternet -> R.string.status_checking_internet
        ConnectionStatus.Step.Authenticating -> R.string.status_authenticating
        ConnectionStatus.Step.LoggingOut -> R.string.status_logging_out
    }
)

fun ConnectionStatus.Reason.message(context: Context): String = when (this) {
    ConnectionStatus.Reason.WifiOff -> context.getString(R.string.status_wifi_off)
    ConnectionStatus.Reason.NotOnWifi -> context.getString(R.string.status_not_on_wifi)
    ConnectionStatus.Reason.NoCredentials -> context.getString(R.string.status_login_failed)
    ConnectionStatus.Reason.LoginFailed -> context.getString(R.string.status_login_failed)
    ConnectionStatus.Reason.CredentialsRejected -> "Login refused (check your password)"
    ConnectionStatus.Reason.SessionLimitReached -> "Session limit reached (log out another device)"
    ConnectionStatus.Reason.LogoutFailed -> context.getString(R.string.status_logout_failed)
    ConnectionStatus.Reason.Disconnected -> context.getString(R.string.status_disconnected_message)
    ConnectionStatus.Reason.NetworkTimeoutAfterLogin -> "Network timeout after login"
    ConnectionStatus.Reason.NotTargetNetwork -> "Not a known Latch network"
    ConnectionStatus.Reason.NetworkNameHidden -> "Not a known Latch network"
    ConnectionStatus.Reason.DnsResolutionFailed -> if (isPrivateDnsActive(context)) {
        context.getString(R.string.status_private_dns_blocking)
    } else {
        context.getString(R.string.status_unsupported_network)
    }
}

private fun isPrivateDnsActive(context: Context): Boolean = try {
    val mode = Settings.Global.getString(context.contentResolver, "private_dns_mode")
    mode != null && mode != "off"
} catch (_: Exception) {
    false
}
