package com.vinnovateit.latch.core.wifi

import com.vinnovateit.latch.core.mp.JInputStream

/** Far more than a login or logout page; a portal has no reason to send more. */
internal const val MAX_PORTAL_PAGE_BYTES = 256 * 1024

/** A session-history page grows with the account, so it gets more room. */
internal const val MAX_HISTORY_PAGE_BYTES = 4 * 1024 * 1024

/**
 * Reads at most [limit] bytes and leaves the rest unread, so a response of any
 * size costs a bounded amount of memory.
 *
 * InputStream.readNBytes is Java 11 API, which Android only has from API 33.
 */
internal fun JInputStream.readUpTo(limit: Int): ByteArray {
    var buffer = ByteArray(minOf(limit, 8 * 1024))
    var total = 0
    while (total < limit) {
        if (total == buffer.size) buffer = buffer.copyOf(minOf(limit, buffer.size * 2))
        val read = read(buffer, total, buffer.size - total)
        if (read < 0) break
        total += read
    }
    return buffer.copyOf(total)
}

internal fun JInputStream.readTextUpTo(limit: Int): String = readUpTo(limit).decodeToString()
