package com.vinnovateit.latch.core.portal

import com.vinnovateit.latch.core.mp.JHttpConnection
import com.vinnovateit.latch.core.mp.JUrl
import com.vinnovateit.latch.core.platform.HttpTransport
import com.vinnovateit.latch.core.platform.NetworkHandle
import com.vinnovateit.latch.core.platform.NoOpLogger
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val HOST = "136.233.9.110"
private const val PORTAL_FORM = """<form name="chooseAuthForm" action="/registration/chooseAuth.do;jsessionid=abc"></form>"""

class PortalHistoryClientBoundaryTest {

    private class Reply(
        val code: Int = 200,
        val body: String = "",
        val location: String? = null,
        val cookie: String? = "JSESSIONID=abc; path=/",
    )

    private class Sent(val url: URL, val conn: ScriptedConnection)

    private class ScriptedConnection(url: URL, private val reply: Reply) : HttpURLConnection(url) {
        val sentBody = ByteArrayOutputStream()
        val sentCookie: String? get() = getRequestProperty("Cookie")
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun getOutputStream(): OutputStream = sentBody
        override fun getInputStream(): InputStream = ByteArrayInputStream(reply.body.toByteArray())
        override fun getResponseCode() = reply.code
        override fun getHeaderField(name: String?): String? = when {
            name.equals("Set-Cookie", ignoreCase = true) -> reply.cookie
            name.equals("Location", ignoreCase = true) -> reply.location
            else -> null
        }
    }

    private class Portal(val route: (URL) -> Reply) : HttpTransport {
        val sent = mutableListOf<Sent>()
        override fun open(url: JUrl, handle: NetworkHandle?): JHttpConnection {
            val target = URL(url.toString())
            val connection = ScriptedConnection(target, route(target))
            sent += Sent(target, connection)
            return JHttpConnection(connection)
        }

        val passwordSentTo get() = sent.filter { "loginPassword" in it.conn.sentBody.toString() }.map { it.url }
    }

    private fun fetch(portal: Portal) = PortalHistoryClient(portal, NoOpLogger).fetchHistory("24BDS0155", "secret")

    @Test
    fun `the password goes only to the portal's own form`() {
        val portal = Portal { url -> if ("Main.jsp" in url.path) Reply(body = PORTAL_FORM) else Reply() }

        assertTrue(fetch(portal).isSuccess)

        assertEquals(listOf(HOST), portal.passwordSentTo.map { it.host })
    }

    @Test
    fun `a form that posts to another host gets nothing`() {
        val portal = Portal { Reply(body = """<form action="http://attacker.example/chooseAuth.do"></form>""") }

        assertTrue(fetch(portal).isFailure)

        assertEquals(emptyList(), portal.passwordSentTo)
    }

    @Test
    fun `a page with no login form gets nothing`() {
        val portal = Portal { Reply(body = "<html>Welcome to the hotel router</html>") }

        assertTrue(fetch(portal).isFailure)

        assertEquals(emptyList(), portal.passwordSentTo)
    }

    @Test
    fun `a login page that redirects off the portal gets nothing`() {
        val portal = Portal { url ->
            if (url.host == HOST) Reply(code = 302, location = "http://attacker.example/login") else Reply(body = PORTAL_FORM)
        }

        assertTrue(fetch(portal).isFailure)

        assertEquals(emptyList(), portal.passwordSentTo)
        assertFalse(portal.sent.any { it.url.host == "attacker.example" }, "the request must not leave the portal")
    }

    @Test
    fun `a login page that redirects within the portal is followed`() {
        val portal = Portal { url ->
            when {
                url.path == "/registration/Main.jsp" ->
                    Reply(code = 302, location = "/registration/Main.jsp;jsessionid=xyz?wispId=1", cookie = "JSESSIONID=xyz; path=/")
                "Main.jsp;jsessionid=xyz" in url.path -> Reply(body = PORTAL_FORM, cookie = null)
                else -> Reply(cookie = null)
            }
        }

        assertTrue(fetch(portal).isSuccess)

        val loginPage = portal.sent[1]
        assertEquals("/registration/Main.jsp;jsessionid=xyz", loginPage.url.path)
        assertEquals("JSESSIONID=xyz", loginPage.conn.sentCookie, "the cookie set by the redirect goes with it")
        val login = portal.sent.single { "loginPassword" in it.conn.sentBody.toString() }
        assertEquals(HOST, login.url.host)
        assertEquals("JSESSIONID=xyz", login.conn.sentCookie)
    }

    @Test
    fun `a login form on another path of the portal still gets the password`() {
        val form = """
            <form method="post" action="../portal/login.do;jsessionid=def?lang=en">
              <input name="loginUserId"><input type="password" name="loginPassword">
            </form>
        """
        val portal = Portal { url -> if ("Main.jsp" in url.path) Reply(body = form) else Reply() }

        assertTrue(fetch(portal).isSuccess)

        assertEquals(listOf("http://$HOST/portal/login.do;jsessionid=def?lang=en"), portal.passwordSentTo.map { it.toString() })
    }

    @Test
    fun `the login form is found among other forms`() {
        val page = """
            <form name="search" action="http://elsewhere.example/search"><input name="q"></form>
            <form name="chooseAuthForm" action="https://$HOST/registration/chooseAuth.do"></form>
            <form name="chooseAuthForm" action="/registration/chooseAuth.do"></form>
        """
        assertNull(loginFormAction(page, "/registration/Main.jsp", HOST), "the first login form decides, and it leaves the portal")

        val fine = """
            <form name="search" action="http://elsewhere.example/search"><input name="q"></form>
            <FORM NAME='chooseAuthForm' ACTION='chooseAuth.do?a=1&amp;b=2'></FORM>
        """
        assertEquals("/registration/chooseAuth.do?a=1&b=2", loginFormAction(fine, "/registration/Main.jsp", HOST))
    }

    @Test
    fun `a redirect off the portal is refused and never receives the session cookie`() {
        val portal = Portal { url ->
            when {
                "Main.jsp" in url.path -> Reply(body = PORTAL_FORM)
                "customerSessionHistory" in url.path -> Reply(code = 302, location = "http://attacker.example/steal")
                else -> Reply()
            }
        }

        assertTrue(fetch(portal).isFailure)

        assertFalse(portal.sent.any { it.url.host == "attacker.example" }, "the request must not leave the portal")
    }

    @Test
    fun `a redirect within the portal is followed with the cookie`() {
        val portal = Portal { url ->
            when {
                "Main.jsp" in url.path -> Reply(body = PORTAL_FORM)
                "customerSessionHistory" in url.path -> Reply(code = 302, location = "/registration/moved", cookie = "lang=en; path=/")
                else -> Reply()
            }
        }

        assertTrue(fetch(portal).isSuccess)

        val moved = portal.sent.single { url -> url.url.path == "/registration/moved" }
        assertEquals("JSESSIONID=abc", moved.conn.sentCookie, "another cookie must not replace the session")
        assertEquals("GET", moved.conn.requestMethod)
    }

    @Test
    fun `a 307 within the portal repeats the history query`() {
        val portal = Portal { url ->
            when {
                "Main.jsp" in url.path -> Reply(body = PORTAL_FORM)
                "customerSessionHistory" in url.path -> Reply(code = 307, location = "http://$HOST:80/registration/v2/history.do")
                else -> Reply()
            }
        }

        assertTrue(fetch(portal).isSuccess)

        val moved = portal.sent.single { it.url.path == "/registration/v2/history.do" }
        assertEquals("POST", moved.conn.requestMethod)
        assertTrue("customStartYear=" in moved.conn.sentBody.toString())
    }

    @Test
    fun `an endless redirect stops`() {
        val portal = Portal { url ->
            if ("Main.jsp" in url.path) Reply(body = PORTAL_FORM) else if ("chooseAuth" in url.path) Reply() else Reply(code = 302, location = "/again")
        }

        assertTrue(fetch(portal).isFailure)

        assertTrue(portal.sent.size < 10)
    }

    @Test
    fun `links and redirects resolve to paths on the portal only`() {
        val page = "/registration/Main.jsp;jsessionid=abc?wispId=1"

        assertEquals("/registration/chooseAuth.do", resolveOnPortal("chooseAuth.do", page, HOST))
        assertEquals("/registration/chooseAuth.do;jsessionid=abc", resolveOnPortal(" chooseAuth.do;jsessionid=abc ", page, HOST))
        assertEquals("/x/chooseAuth.do", resolveOnPortal("http://$HOST/x/chooseAuth.do", page, HOST))
        assertEquals("/x", resolveOnPortal("HTTP://$HOST:80/x#top", page, HOST))
        assertEquals("/?a=b", resolveOnPortal("http://$HOST?a=b", page, HOST))
        assertEquals("/x", resolveOnPortal("//$HOST/x", page, HOST))
        assertEquals("/other/page.do?x=1", resolveOnPortal("../other/page.do?x=1", page, HOST))
        assertEquals("/registration/Main.jsp;jsessionid=abc?lang=en", resolveOnPortal("?lang=en", page, HOST))
        assertEquals(page, resolveOnPortal("", page, HOST))

        assertNull(resolveOnPortal("https://$HOST/chooseAuth.do", page, HOST), "a different scheme is a different site")
        assertNull(resolveOnPortal("http://$HOST:8080/chooseAuth.do", page, HOST), "so is a different port")
        assertNull(resolveOnPortal("//attacker.example/chooseAuth.do", page, HOST))
        assertNull(resolveOnPortal("http://attacker.example/$HOST/chooseAuth.do", page, HOST))
        assertNull(resolveOnPortal("http://$HOST.attacker.example/chooseAuth.do", page, HOST))
        assertNull(resolveOnPortal("http://$HOST@attacker.example/chooseAuth.do", page, HOST))
        assertNull(resolveOnPortal("http://attacker.example\\@$HOST/chooseAuth.do", page, HOST))
        assertNull(resolveOnPortal("http:/x", page, HOST))
        assertNull(resolveOnPortal("javascript:alert(1)", page, HOST))
        assertNull(resolveOnPortal("/x\nHost: attacker.example", page, HOST))
    }
}
