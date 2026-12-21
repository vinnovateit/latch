package com.vinnovateit.latch.core.wifi

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WindowsConnectivitySignalTest {

    @Test
    fun `parses NCSI output only when the internet profile is WLAN`() {
        assertEquals(
            WindowsConnectivityLevel.ConstrainedInternetAccess,
            parseWindowsConnectivitySignal("NCSI|ConstrainedInternetAccess|1\n"),
        )
        assertEquals(
            WindowsConnectivityLevel.InternetAccess,
            parseWindowsConnectivitySignal("NCSI|InternetAccess|1"),
        )
        assertEquals(
            WindowsConnectivityLevel.Unknown,
            parseWindowsConnectivitySignal("NCSI|ConstrainedInternetAccess|0"),
            "Ethernet internet profile must be ignored on a docked laptop",
        )
        assertEquals(
            WindowsConnectivityLevel.Unknown,
            parseWindowsConnectivitySignal(""),
        )
    }

    @Test
    fun `reports only a transition into ConstrainedInternetAccess and respects cooldown`() {
        val t0 = 100_000L
        assertTrue(
            shouldReportConnectivityChange(
                previous = WindowsConnectivityLevel.InternetAccess,
                current = WindowsConnectivityLevel.ConstrainedInternetAccess,
                lastReportedAt = 0L,
                now = t0,
            ),
        )
        assertFalse(
            shouldReportConnectivityChange(
                previous = WindowsConnectivityLevel.ConstrainedInternetAccess,
                current = WindowsConnectivityLevel.ConstrainedInternetAccess,
                lastReportedAt = 0L,
                now = t0,
            ),
        )
        assertFalse(
            shouldReportConnectivityChange(
                previous = WindowsConnectivityLevel.ConstrainedInternetAccess,
                current = WindowsConnectivityLevel.InternetAccess,
                lastReportedAt = 0L,
                now = t0,
            ),
        )
        assertFalse(
            shouldReportConnectivityChange(
                previous = WindowsConnectivityLevel.InternetAccess,
                current = WindowsConnectivityLevel.ConstrainedInternetAccess,
                lastReportedAt = t0,
                now = t0 + CHANGED_EVENT_COOLDOWN_MS - 1L,
            ),
        )
        assertTrue(
            shouldReportConnectivityChange(
                previous = WindowsConnectivityLevel.InternetAccess,
                current = WindowsConnectivityLevel.ConstrainedInternetAccess,
                lastReportedAt = t0,
                now = t0 + CHANGED_EVENT_COOLDOWN_MS,
            ),
        )
    }
}
