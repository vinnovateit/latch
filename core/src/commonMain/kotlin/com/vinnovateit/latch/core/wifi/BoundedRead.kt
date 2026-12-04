package com.vinnovateit.latch.core.wifi

import com.vinnovateit.latch.core.mp.JInputStream
import com.vinnovateit.latch.core.mp.MPIOException

/** Far more than a login or logout page; a portal has no reason to send more. */
internal const val MAX_PORTAL_PAGE_BYTES = 256 * 1024

/**
 * The account pages. The session-history table grows with the account and
 * was already about 2.4 MB for one account, so this leaves plenty of room.
 */
internal const val MAX_HISTORY_PAGE_BYTES = 16 * 1024 * 1024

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

/** The first [limit] bytes as text. Enough for pages that are only searched for a few words. */
internal fun JInputStream.readTextUpTo(limit: Int): String = readUpTo(limit).decodeToString()

/**
 * The whole body as text, or a failure if it is longer than [limit] bytes.
 * For pages that are parsed in full, where a cut-off table would silently
 * lose rows.
 */
internal fun JInputStream.readWholeTextUpTo(limit: Int): String {
    val bytes = readUpTo(limit + 1)
    if (bytes.size > limit) throw MPIOException("The response is larger than $limit bytes")
    return bytes.decodeToString()
}
