// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.android.provider.FetchedPage
import dev.quantumbagel.autobahn.assistant.android.provider.HttpLimits
import dev.quantumbagel.autobahn.assistant.android.provider.UrlConnectionHttpPort
import dev.quantumbagel.autobahn.assistant.port.PageResponse
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.URL
import kotlin.concurrent.thread
import kotlin.coroutines.EmptyCoroutineContext

/** What may be fetched because somebody, or a page, says so. */
class WebPagesTest {
    private val asked = ArrayList<String>()
    private val article = "<html><body><article><p>" + "The tram has 14 stops. ".repeat(20) + "</p></article></body></html>"
    private fun html(body: String, status: Int = 200, type: String? = "text/html; charset=utf-8", to: String? = null) = FetchedPage(status, type, to, body.toByteArray())

    private fun pages(answers: Map<String, FetchedPage>, elsewhere: suspend (String) -> PageResponse? = { null }) =
        WebPages({ uri -> asked += "$uri"; answers[uri.toString()] ?: html("", 404) }, EmptyCoroutineContext, elsewhere)

    private suspend fun WebPages.why(url: String) = (read(url) as PageResponse.Unreadable).reason

    @Test
    fun aRedirectIsFollowedOnlyToWhereAPersonCouldHaveBeenSent() = runTest {
        val unsafe = "only public pages with a secure address can be read"
        val good = pages(
            mapOf(
                "https://a.example.test/1" to html("", 301, to = "/2?x=1"), "https://a.example.test/2?x=1" to html("", 302, to = "https://b.example.test/end"),
                "https://b.example.test/end" to html(article),
            ),
        ).read("http://a.example.test/1") as PageResponse.Read
        assertEquals("https://b.example.test/end", good.page.url)
        assertTrue(good.page.paragraphs.single().startsWith("The tram has 14 stops."))
        for (to in listOf(
            "http://a.example.test/", "https://192.168.1.1/", "https://127.0.0.1/", "https://[::1]/", "https://router.lan/", "https://localhost/", "file:///etc/hosts",
            "https://user:secret@b.example.test/", "https://b.example.test:8443/", "content://settings", "javascript:alert(1)", null,
        )) {
            asked.clear()
            var others = 0
            assertEquals("$to", unsafe, pages(mapOf("https://a.example.test/1" to html("", 302, to = to)), { others++; null }).why("https://a.example.test/1"))
            assertEquals("$to", listOf("https://a.example.test/1"), asked)
            assertEquals("nobody else is asked for it either", 0, others)
        }
        asked.clear()
        assertEquals("the site only leads from one address to the next", pages(mapOf("https://a.example.test/" to html("", 302, to = "/"))).why("https://a.example.test/"))
        assertEquals(6, asked.size)
    }

    @Test
    fun onlyAddressesOnTheInternetCount() {
        fun public(address: String) = PublicAddress.isPublic(InetAddress.getByName(address))
        for (a in listOf("93.184.216.34", "2606:2800:220:1::1", "64:ff9b::5db8:d822")) assertTrue(a, public(a))
        for (a in listOf(
            "0.0.0.0", "10.0.0.1", "100.64.0.1", "127.0.0.1", "169.254.169.254", "172.16.0.1", "172.31.255.255", "192.168.0.1", "192.0.2.1", "198.18.0.1", "224.0.0.1",
            "255.255.255.255", "::", "::1", "fe80::1", "fc00::1", "fd12:3456::1", "ff02::1", "::ffff:192.168.0.1", "64:ff9b::c0a8:1", "2002:c0a8:1::", "2001:db8::1", "2001::1",
        )) assertFalse(a, public(a))
    }

    @Test
    fun aNameThatLeadsHomeIsNotConnectedToAndOneThatDoesSoLaterIsSentNothing() = runBlocking {
        var opened = 0
        fun fetcher(vararg to: String, open: () -> HttpURLConnection) = HttpsPageFetcher(
            UrlConnectionHttpPort(HttpLimits(2_000, 2_000), opener = { opened++; open() }), { to.map(InetAddress::getByName) },
        )
        val page = PublicAddress.https("https://a.example.test/")!!
        val refused = runCatching { fetcher("93.184.216.34", "10.0.0.1") { throw AssertionError() }.get(page) }.exceptionOrNull()
        assertTrue("$refused", refused is NotPublicException)
        assertEquals(0, opened)

        // The name was fine a moment ago. The connection goes to this machine all the same.
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            var received = -2
            val listening = thread { runCatching { server.accept().use { received = it.getInputStream().read() } } }
            val changed = runCatching {
                fetcher("93.184.216.34") { URL("https", "127.0.0.1", server.localPort, "/").openConnection(Proxy.NO_PROXY) as HttpURLConnection }.get(page)
            }.exceptionOrNull()
            assertTrue("$changed", generateSequence(changed) { it.cause }.any { it is NotPublicException })
            listening.join(5_000)
            assertEquals("the connection ends before a single byte", -1, received)
        }
    }

    @Test
    fun whatIsNoTextOrDoesNotAnswerIsSaidPlainlyAndTheChosenServiceCanHaveATry() = runTest {
        assertEquals("it isn't a page with text", pages(mapOf("https://a.example.test/" to html("%PDF", type = "application/pdf"))).why("https://a.example.test/"))
        assertEquals("the site doesn't let Autobahn read it", pages(mapOf("https://a.example.test/" to html("", 403))).why("https://a.example.test/"))
        val slow = WebPages({ delay(60_000); html(article) }, EmptyCoroutineContext) { null }
        assertEquals("the site took too long", slow.why("https://a.example.test/"))

        val empty = html("<html><body><div id=root></div><script src=/app.js></script></body></html>")
        var given: String? = null
        val other = pages(mapOf("https://a.example.test/" to empty)) { given = it; PageResponse.Read(WebPages.extracted(it, "Tram", "It has 14 stops.\n\nIt runs all day.", null), "Tavily") }
            .read("https://a.example.test/") as PageResponse.Read
        assertEquals("https://a.example.test/" to "Tavily", given to other.through)
        assertEquals(listOf("It has 14 stops.", "It runs all day."), other.page.paragraphs)
        assertNull(PublicAddress.https("https://a.example.test:22/"))
        assertNotNull(PublicAddress.https("https://a.example.test:443/"))
    }
}
