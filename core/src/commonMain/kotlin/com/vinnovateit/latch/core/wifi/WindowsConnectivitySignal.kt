package com.vinnovateit.latch.core.wifi

/**
 * Windows NCSI connectivity levels returned by NetworkInformation.
 */
enum class WindowsConnectivityLevel {
    None,
    LocalAccess,
    ConstrainedInternetAccess,
    InternetAccess,
    Unknown;

    companion object {
        fun fromString(value: String?): WindowsConnectivityLevel = when (value?.trim()) {
            "None" -> None
            "LocalAccess" -> LocalAccess
            "ConstrainedInternetAccess" -> ConstrainedInternetAccess
            "InternetAccess" -> InternetAccess
            else -> Unknown
        }
    }
}

/** Minimum interval between reported captive-portal connectivity changes. */
const val CHANGED_EVENT_COOLDOWN_MS = 30_000L

/**
 * Filters Windows' internet profile level to WLAN connections only.
 * On docked machines Ethernet owns the internet profile, so its level is ignored.
 */
fun connectivityLevelOf(
    level: WindowsConnectivityLevel,
    internetProfileIsWlan: Boolean,
): WindowsConnectivityLevel =
    if (internetProfileIsWlan) level else WindowsConnectivityLevel.Unknown

/**
 * Parses `NCSI|<level>|<wlan>` output produced by the Windows NCSI probe.
 */
fun parseWindowsConnectivitySignal(output: String): WindowsConnectivityLevel {
    val line = output.lineSequence()
        .map { it.trim() }
        .firstOrNull { it.startsWith("NCSI|") }
        ?: return WindowsConnectivityLevel.Unknown
    val parts = line.removePrefix("NCSI|").split('|')
    if (parts.size < 2) return WindowsConnectivityLevel.Unknown
    return connectivityLevelOf(
        level = WindowsConnectivityLevel.fromString(parts[0]),
        internetProfileIsWlan = parts[1].trim() == "1",
    )
}

/**
 * Reports only a transition into [WindowsConnectivityLevel.ConstrainedInternetAccess],
 * damped by [CHANGED_EVENT_COOLDOWN_MS] to prevent bursts from a flapping link.
 */
fun shouldReportConnectivityChange(
    previous: WindowsConnectivityLevel,
    current: WindowsConnectivityLevel,
    lastReportedAt: Long,
    now: Long,
): Boolean =
    current == WindowsConnectivityLevel.ConstrainedInternetAccess &&
        previous != WindowsConnectivityLevel.ConstrainedInternetAccess &&
        now - lastReportedAt >= CHANGED_EVENT_COOLDOWN_MS
