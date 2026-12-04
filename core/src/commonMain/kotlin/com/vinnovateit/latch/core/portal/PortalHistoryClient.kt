package com.vinnovateit.latch.core.portal

import com.vinnovateit.latch.core.model.PortalSessionRecord
import com.vinnovateit.latch.core.platform.HttpTransport
import com.vinnovateit.latch.core.platform.Logger
import com.vinnovateit.latch.core.platform.NetworkHandle
import com.vinnovateit.latch.core.platform.Platform
import com.vinnovateit.latch.core.platform.logger
import com.vinnovateit.latch.core.mp.JUrl
import com.vinnovateit.latch.core.mp.JHttpConnection
import com.vinnovateit.latch.core.mp.MPIOException
import com.vinnovateit.latch.core.mp.KCalendar as Calendar
import com.vinnovateit.latch.core.mp.KLocale as Locale
import com.vinnovateit.latch.core.mp.formatUs
import com.vinnovateit.latch.core.mp.urlEncode
import com.vinnovateit.latch.core.mp.useReader
import com.vinnovateit.latch.core.mp.useStream
import com.vinnovateit.latch.core.mp.useWriter
import com.vinnovateit.latch.core.wifi.MAX_HISTORY_PAGE_BYTES
import com.vinnovateit.latch.core.wifi.MAX_PORTAL_PAGE_BYTES
import com.vinnovateit.latch.core.wifi.readUpTo
import com.vinnovateit.latch.core.wifi.readWholeTextUpTo

class PortalHistoryClient(
    private val transport: HttpTransport,
    private val logger: Logger = Platform.logger,
) {
    companion object {
        private const val TAG = "PortalHistoryClient"
        const val DEFAULT_PORTAL_HOST = "136.233.9.110"
        // The account history page is a ~2.4 MB server-rendered table and the
        // portal can take 30+ seconds to stream it. The old 6s/8s values made
        // every fetch time out and parse an empty body.
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 60_000
        private const val MAX_REDIRECTS = 5
    }

    internal data class DateFilter(
        val startYear: String,
        val startMonth: String,
        val startDay: String,
        val endYear: String,
        val endMonth: String,
        val endDay: String,
    )

    /**
     * Validates a registration number / password against the account service.
     *
     * This host is reachable from the public internet, so unlike portal sync it
     * uses [HttpTransport.openPublic] (default route) — no Wi-Fi required. A
     * successful login returns HTTP 200 with the signed-in account page; bad
     * credentials redirect to GenericError.jsp (302).
     */
    fun validateCredentials(userId: String, password: String): Result<Boolean> {
        return try {
            // Step 1: obtain a JSESSIONID. The portal rejects a direct POST to
            // chooseAuth.do with a 302 to GenericError.jsp when no session exists.
            val main = transport.openPublic(JUrl("http://$DEFAULT_PORTAL_HOST/registration/Main.jsp?wispId=1"))
            main.instanceFollowRedirects = false
            main.connectTimeout = CONNECT_TIMEOUT_MS
            main.readTimeout = READ_TIMEOUT_MS
            main.setRequestProperty("User-Agent", "Mozilla/5.0 (Android)")
            main.inputStream?.bufferedReader()?.useReader { it.readText() }
            val cookie = main.getHeaderField("Set-Cookie")?.substringBefore(";").orEmpty()
            main.disconnect()

            // Step 2: POST the credentials with that session cookie.
            val conn = transport.openPublic(JUrl("http://$DEFAULT_PORTAL_HOST/registration/chooseAuth.do"))
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.instanceFollowRedirects = false
            conn.connectTimeout = CONNECT_TIMEOUT_MS
            conn.readTimeout = READ_TIMEOUT_MS
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Android)")
            if (cookie.isNotEmpty()) conn.setRequestProperty("Cookie", cookie)
            val body = buildString {
                append("loginUserId=").append(urlEncode(userId))
                append("&authType=").append(urlEncode("Pronto"))
                append("&loginPassword=").append(urlEncode(password))
                append("&submit=").append(urlEncode("Login"))
            }
            conn.outputStream.bufferedWriter().useWriter { it.write(body) }
            val code = conn.responseCode
            val html = (if (code in 200..399) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.useReader { it.readText() }.orEmpty()
            conn.disconnect()
            val lower = html.lowercase()
            val valid = code == 200 && ("logout" in lower || "welcome" in lower)
            logger.d(TAG, "Credential validation result: valid=$valid (HTTP $code)")
            Result.success(valid)
        } catch (e: Exception) {
            logger.e(TAG, "Credential validation failed: ${e::class.simpleName}: ${e.message}", e)
            Result.failure(e)
        }
    }

    internal fun computeDateFilter(userId: String): DateFilter {
        val regYearMatch = Regex("^(\\d{2})").find(userId.trim())
        val startYear = if (regYearMatch != null) {
            val yr = regYearMatch.groupValues[1].toIntOrNull() ?: 24
            val yearNum = 2000 + yr
            if (yearNum < 2024) "2024" else yearNum.toString()
        } else {
            "2024" // Oldest year in filter dropdown
        }
        val startMonth = "00" // Jan (0-indexed)
        val startDay = "01"

        val cal = Calendar.getInstance()
        val endYear = cal.get(Calendar.YEAR).toString()
        val endMonth = formatUs("%02d", cal.get(Calendar.MONTH))
        val endDay = formatUs("%02d", cal.get(Calendar.DAY_OF_MONTH))

        return DateFilter(
            startYear = startYear,
            startMonth = startMonth,
            startDay = startDay,
            endYear = endYear,
            endMonth = endMonth,
            endDay = endDay,
        )
    }

    /**
     * The account service (136.233.9.110) is a PUBLIC endpoint, reachable over
     * any internet connection — NOT through the captive Wi-Fi interface (which
     * cannot route to it at all: verified connection-refused when bound to the
     * Wi-Fi NIC). Always use the default/public route for account requests.
     * Only the captive-portal LOGIN binds to Wi-Fi, never account history.
     */
    private fun openFor(url: JUrl, handle: NetworkHandle?): JHttpConnection =
        transport.openPublic(url)

    fun fetchHistory(
        userId: String,
        password: String,
        handle: NetworkHandle? = null,
        host: String = DEFAULT_PORTAL_HOST
    ): Result<List<PortalSessionRecord>> {
        return try {
            // Step 1: the login page, for a session cookie and the form's action.
            // It may redirect within the portal, for example to add a jsessionid.
            val mainPath = "/registration/Main.jsp?wispId=1"
            logger.d(TAG, "Requesting portal history URL: http://$host$mainPath")
            val main = readPortalPage(host, handle, mainPath, cookie = "", postBody = null)
            var cookie = main.cookie

            // Only the portal's own login form gets the credentials. Any other
            // page reachable at this address -- another network's router, say --
            // has no such form, or one that posts somewhere else.
            val loginPath = loginFormAction(main.html, main.path, host)
                ?: return Result.failure(MPIOException("The page at the portal address is not the portal's login form"))
            val loginUrl = JUrl("http://$host$loginPath")

            // Step 2: POST credentials
            val postData = buildString {
                append("loginUserId=").append(urlEncode(userId, ))
                append("&authType=").append(urlEncode("Pronto", ))
                append("&loginPassword=").append(urlEncode(password, ))
                append("&submit=").append(urlEncode("Login", ))
            }

            val conn2 = openFor(loginUrl, handle)
            conn2.requestMethod = "POST"
            conn2.doOutput = true
            conn2.instanceFollowRedirects = false
            conn2.connectTimeout = CONNECT_TIMEOUT_MS
            conn2.readTimeout = READ_TIMEOUT_MS
            conn2.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            conn2.setRequestProperty("User-Agent", "Mozilla/5.0 (Android)")
            if (cookie.isNotEmpty()) {
                conn2.setRequestProperty("Cookie", cookie)
            }

            conn2.outputStream.bufferedWriter().useWriter { it.write(postData) }
            val conn2Cookie = conn2.getHeaderField("Set-Cookie")
            if (!conn2Cookie.isNullOrEmpty()) {
                cookie = conn2Cookie.substringBefore(";")
            }
            val responseCode2 = conn2.responseCode
            val stream2 = if (responseCode2 in 200..399) conn2.inputStream else conn2.errorStream
            stream2?.useStream { it.readUpTo(MAX_PORTAL_PAGE_BYTES) }

            // Step 3: Query history with registration number date range
            val dateFilter = computeDateFilter(userId)
            val filterPostData = buildString {
                append("location=").append(urlEncode("allLocations", ))
                append("&parameter=").append(urlEncode("custom", ))
                append("&customStartMonth=").append(urlEncode(dateFilter.startMonth, ))
                append("&customStartDay=").append(urlEncode(dateFilter.startDay, ))
                append("&customStartYear=").append(urlEncode(dateFilter.startYear, ))
                append("&customEndMonth=").append(urlEncode(dateFilter.endMonth, ))
                append("&customEndDay=").append(urlEncode(dateFilter.endDay, ))
                append("&customEndYear=").append(urlEncode(dateFilter.endYear, ))
                append("&button=").append(urlEncode("View", ))
            }

            val filterPath = "/registration/customerSessionHistory.do"
            logger.d(TAG, "Requesting portal history URL: http://$host$filterPath")
            val history = readPortalPage(host, handle, filterPath, cookie, filterPostData)
            cookie = history.cookie
            var historyHtml = history.html
            logger.d(TAG, "historyHtmlLen=${historyHtml.length} dateFilter=${dateFilter}")
            var records = PortalHistoryParser.parse(historyHtml)
            logger.d(TAG, "Parsed ${records.size} records from ${historyHtml.length} chars")

            // Fallback to default GET if filtered request returns no records
            if (records.isEmpty()) {
                val fallbackPath = "/registration/main.do?content_key=%2FCustomerSessionHistory.jsp"
                logger.d(TAG, "Requesting portal history URL: http://$host$fallbackPath")
                historyHtml = readPortalPage(host, handle, fallbackPath, cookie, postBody = null).html
                records = PortalHistoryParser.parse(historyHtml)
                logger.d(TAG, "Parsed ${records.size} records")
            }

            Result.success(records)
        } catch (e: Exception) {
            logger.e(TAG, "Error fetching portal history: ${e.message}", e)
            Result.failure(e)
        }
    }

    /** A page read by [readPortalPage]: where it ended up, its text, and the session cookie after it. */
    private class PortalPage(val path: String, val html: String, val cookie: String)

    /**
     * GETs [path] on the portal, or POSTs [postBody] to it, following redirects
     * by hand. A redirect may go anywhere on http://[host]: the portal is free
     * to move its pages or add a jsessionid to a path. One that leaves the
     * portal is refused before anything, the session cookie included, is sent
     * there. Credentials never go through here.
     */
    private fun readPortalPage(
        host: String,
        handle: NetworkHandle?,
        path: String,
        cookie: String,
        postBody: String?,
    ): PortalPage {
        var current = path
        var body = postBody
        var session = cookie
        repeat(MAX_REDIRECTS + 1) {
            val connection = openFor(JUrl("http://$host$current"), handle)
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Android)")
            if (session.isNotEmpty()) connection.setRequestProperty("Cookie", session)
            val sending = body
            if (sending != null) {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                connection.outputStream.bufferedWriter().useWriter { it.write(sending) }
            } else {
                connection.requestMethod = "GET"
            }

            val code = connection.responseCode
            logger.d(TAG, "Response code: $code")
            // A redirect can be what starts the session, or renews it. Some other
            // cookie set on the way must not take the session cookie's place.
            val setCookie = connection.getHeaderField("Set-Cookie")?.substringBefore(";").orEmpty()
            if (setCookie.isNotEmpty() && (session.isEmpty() || setCookie.substringBefore('=') == session.substringBefore('='))) {
                session = setCookie
            }
            when (code) {
                in 200..299 -> {
                    val html = connection.inputStream?.useStream { it.readWholeTextUpTo(MAX_HISTORY_PAGE_BYTES) }.orEmpty()
                    return PortalPage(current, html, session)
                }
                301, 302, 303, 307, 308 -> {
                    val location = connection.getHeaderField("Location")
                        ?: throw MPIOException("The portal redirected without a Location")
                    current = resolveOnPortal(location, current, host)
                        ?: throw MPIOException("The portal redirected away from its own address")
                    // Session ids in the path stay out of the log.
                    logger.d(TAG, "Following a redirect within the portal to ${current.substringBefore(';').substringBefore('?')}")
                    // As browsers do: 307 and 308 repeat the request, the rest become a GET.
                    if (code != 307 && code != 308) body = null
                }
                else -> throw MPIOException("The portal answered HTTP $code")
            }
        }
        throw MPIOException("Too many redirects from the portal")
    }
}

private val FORM_TAG = Regex("<form\\b([^>]*)>", RegexOption.IGNORE_CASE)
private val FORM_END = Regex("</form\\s*>", RegexOption.IGNORE_CASE)
private val ACTION_ATTRIBUTE = Regex("(?:^|\\s)action\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))", RegexOption.IGNORE_CASE)
private val LOGIN_FORM_NAME = Regex("(?:^|\\s)name\\s*=\\s*[\"']?chooseAuthForm\\b", RegexOption.IGNORE_CASE)
private val PASSWORD_FIELD = Regex("\\bname\\s*=\\s*[\"']?loginPassword\\b", RegexOption.IGNORE_CASE)
private val URL_SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*):")

/**
 * Where the portal's login form on the page at [page] posts, as a path on
 * [host]. Null if the page has no such form or the form posts off the portal.
 *
 * The form is known by what it is rather than where it posts: it is named
 * chooseAuthForm, posts to chooseAuth.do, or has the loginPassword field the
 * password goes in. Where it posts may then be any path on the portal.
 */
internal fun loginFormAction(html: String, page: String, host: String): String? {
    for (form in FORM_TAG.findAll(html)) {
        val attributes = form.groupValues[1]
        val start = form.range.last + 1
        val end = listOfNotNull(FORM_END.find(html, start), FORM_TAG.find(html, start)).minOfOrNull { it.range.first } ?: html.length
        val content = html.substring(start, end)
        // A form with no action posts back to its own page.
        val action = ACTION_ATTRIBUTE.find(attributes)?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
            ?.replace("&amp;", "&")
            .orEmpty()
        val isLoginForm = LOGIN_FORM_NAME.containsMatchIn(attributes) ||
            action.contains("chooseAuth.do", ignoreCase = true) ||
            PASSWORD_FIELD.containsMatchIn(content)
        if (isLoginForm) return resolveOnPortal(action, page, host)
    }
    return null
}

/**
 * Where [reference], a link or redirect from the page at [base], points, as a
 * path on [host]. Null if it points anywhere else: another host, another port,
 * another scheme, or a URL with a user name in front of the host.
 *
 * The path, not the URL, is what comes back, and every request is built as
 * http://[host] followed by it. So the host that was checked is the host that
 * gets the request, however the reference was written.
 */
internal fun resolveOnPortal(reference: String, base: String, host: String): String? {
    val ref = reference.trim().substringBefore('#')
    if (ref.any { it <= ' ' || it == '\\' || it == '\u007F' }) return null
    val scheme = URL_SCHEME.find(ref)
    val pathAndQuery = when {
        scheme != null -> {
            if (!scheme.groupValues[1].equals("http", ignoreCase = true)) return null
            val rest = ref.substring(scheme.value.length)
            if (!rest.startsWith("//")) return null
            pathOnHost(rest.substring(2), host) ?: return null
        }
        ref.startsWith("//") -> pathOnHost(ref.substring(2), host) ?: return null
        ref.startsWith("/") -> ref
        ref.isEmpty() -> base
        ref.startsWith("?") -> base.substringBefore('?') + ref
        else -> base.substringBefore('?').substringBeforeLast('/') + "/" + ref
    }
    return removeDotSegments(pathAndQuery)
}

/** The path and query of [rest], "authority/path?query", if its authority is [host] on port 80. */
private fun pathOnHost(rest: String, host: String): String? {
    val end = rest.indexOfFirst { it == '/' || it == '?' }.let { if (it < 0) rest.length else it }
    val authority = rest.substring(0, end)
    if ('@' in authority) return null
    if (!authority.substringBefore(':').equals(host, ignoreCase = true)) return null
    if (':' in authority && authority.substringAfter(':') != "80") return null
    val after = rest.substring(end)
    return if (after.startsWith("/")) after else "/$after"
}

/** Resolves "." and ".." in the path part, as a browser does. */
private fun removeDotSegments(pathAndQuery: String): String {
    val path = pathAndQuery.substringBefore('?')
    val query = pathAndQuery.substring(path.length)
    val segments = path.split('/').drop(1)
    val out = ArrayDeque<String>()
    for ((index, segment) in segments.withIndex()) {
        val last = index == segments.lastIndex
        when (segment) {
            "." -> if (last) out.addLast("")
            ".." -> {
                out.removeLastOrNull()
                if (last) out.addLast("")
            }
            else -> out.addLast(segment)
        }
    }
    return "/" + out.joinToString("/") + query
}
