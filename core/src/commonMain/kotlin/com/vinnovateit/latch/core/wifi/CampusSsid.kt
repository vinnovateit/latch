package com.vinnovateit.latch.core.wifi

import com.vinnovateit.latch.core.settings.SettingsManager

/**
 * True unless the SSID is readable and readably *not* a campus network.
 *
 * Shared by the engine's login gate and by the read-only probe a CLI one-shot
 * uses when it owns the runtime, so both decide "campus network" identically.
 *
 * [unknownIsCampus] is how an unreadable SSID is judged. It stays true where a
 * null SSID has always meant "don't block" (see WifiPlatform.requiresKnownSsid);
 * a platform that cannot vouch for the network passes false, and then only a
 * positively identified campus SSID qualifies.
 *
 * A blank allowed-network entry names no network and is skipped: every SSID
 * contains the empty string, so an empty entry would let any network through.
 */
fun isVitCampusSsid(ssid: String?, unknownIsCampus: Boolean = true): Boolean {
    val clean = ssid?.trim()?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() } ?: return unknownIsCampus
    return clean.contains("VIT", ignoreCase = true) ||
        SettingsManager.allowedSsids.value.any { it.isNotBlank() && clean.contains(it, ignoreCase = true) }
}
