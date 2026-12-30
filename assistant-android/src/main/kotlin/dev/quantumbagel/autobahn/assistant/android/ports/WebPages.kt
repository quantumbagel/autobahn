// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.android.provider.ConnectionTester
import dev.quantumbagel.autobahn.assistant.android.provider.FetchedPage
import dev.quantumbagel.autobahn.assistant.android.provider.HttpLimits
import dev.quantumbagel.autobahn.assistant.android.provider.UrlConnectionHttpPort
import dev.quantumbagel.autobahn.assistant.port.PageResponse
import dev.quantumbagel.autobahn.assistant.port.WebPage
import dev.quantumbagel.autobahn.assistant.port.WebPagePort
import dev.quantumbagel.autobahn.assistant.web.HtmlPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.net.URI
import java.nio.charset.Charset
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory
import kotlin.coroutines.CoroutineContext

/** The address is this phone, its network or nothing on the internet. Never a reason to try another way. */
internal class NotPublicException : IOException("not a public address")

/** What may be fetched for a page: `https` on its usual port, at an address on the internet. */
internal object PublicAddress {
    private val LOCAL = setOf("local", "localhost", "internal", "intranet", "lan", "home", "corp", "private", "arpa", "onion")

    /** [url] as an address to fetch, or null. A name says nothing yet about where it leads: see [isPublic]. */
    fun https(url: String): URI? {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return null
        val host = uri.host?.lowercase()?.trimEnd('.') ?: return null
        val named = '.' in host && host.any { it in 'a'..'z' } && ':' !in host && host.substringAfterLast('.') !in LOCAL
        return uri.takeIf { named && uri.scheme.equals("https", ignoreCase = true) && uri.rawUserInfo == null && (uri.port == -1 || uri.port == 443) }
    }

    fun isPublic(address: InetAddress): Boolean = when {
        address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress || address.isSiteLocalAddress || address.isMulticastAddress -> false
        address is Inet4Address -> publicV4(address.address)
        address is Inet6Address -> publicV6(address.address)
        else -> false
    }

    private fun publicV4(b: ByteArray): Boolean {
        val (x, y, z) = b.take(3).map { it.toInt() and 0xff }
        return !(x == 0 || x == 10 || x == 127 || x >= 224 || x == 100 && y in 64..127 || x == 169 && y == 254 || x == 172 && y in 16..31 ||
                x == 192 && (y == 168 || y == 0 && (z == 0 || z == 2) || y == 88 && z == 99) || x == 198 && (y in 18..19 || y == 51 && z == 100) ||
                x == 203 && y == 0 && z == 113)
    }

    /** An address that carries an IPv4 one leads to that. Mobile networks without IPv4 give out such ones for every old site. */
    private fun publicV6(b: ByteArray): Boolean {
        fun starts(vararg head: Int) = head.withIndex().all { (i, v) -> b[i].toInt() and 0xff == v }
        fun v4(at: Int) = publicV4(b.copyOfRange(at, at + 4))
        return when {
            starts(0x00, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0) -> v4(12)
            starts(0x20, 0x02) -> v4(2)
            starts(0x20, 0x01, 0x0d, 0xb8) || starts(0x20, 0x01, 0x00) -> false
            // Global addresses begin with the bits 001. Private, mapped and reserved ones don't.
            else -> b[0].toInt() and 0xe0 == 0x20
        }
    }
}

/** One GET of one address, without following anything. */
fun interface PageFetcher {
    suspend fun get(uri: URI): FetchedPage
}

/**
 * [PageFetcher] over the module's HTTP code. Every address a name leads to has to be public, and so has the one that was connected to,
 * which is looked at before the first byte is sent: a name can lead somewhere else a moment later. That is also why no proxy is used.
 * No cookies, nothing stored, and a user agent that says neither who asks nor from what phone.
 */
internal class HttpsPageFetcher(
    private val http: UrlConnectionHttpPort = UrlConnectionHttpPort(
        HttpLimits(connectTimeoutMs = 6_000, readTimeoutMs = 8_000), opener = { it.openConnection(Proxy.NO_PROXY) as HttpURLConnection },
    ),
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
) : PageFetcher {
    private val sockets by lazy { CheckedSockets(HttpsURLConnection.getDefaultSSLSocketFactory()) }

    override suspend fun get(uri: URI): FetchedPage {
        val all = withContext(Dispatchers.IO) { resolve(uri.host) }
        if (all.isEmpty() || !all.all(PublicAddress::isPublic)) throw NotPublicException()
        return http.get(uri.toASCIIString(), HEADERS, MOST_BYTES) { (it as? HttpsURLConnection)?.sslSocketFactory = sockets }
    }

    internal class CheckedSockets(private val real: SSLSocketFactory) : SSLSocketFactory() {
        private fun checked(socket: Socket): Socket {
            if (socket.inetAddress?.let(PublicAddress::isPublic) == true) return socket
            runCatching { socket.close() }
            throw NotPublicException()
        }

        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket = real.createSocket(checked(s), host, port, autoClose)
        override fun createSocket(host: String, port: Int): Socket = checked(real.createSocket(host, port))
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = checked(real.createSocket(host, port, local, localPort))
        override fun createSocket(host: InetAddress, port: Int): Socket = checked(real.createSocket(host, port))
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = checked(real.createSocket(host, port, local, localPort))
        override fun getDefaultCipherSuites(): Array<String> = real.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = real.supportedCipherSuites
    }

    private companion object {
        const val MOST_BYTES = 2 * 1024 * 1024
        val HEADERS = mapOf("User-Agent" to "Mozilla/5.0", "Accept" to "text/html, application/xhtml+xml, text/plain;q=0.8")
    }
}

/**
 * [WebPagePort]: fetches a page from the phone and keeps its text. If there is next to none, because the page is put together by scripts
 * or the site turns the phone away, [elsewhere] can have a try: a service that the person has chosen for searching anyway. It returns null when there
 * is none.
 */
internal class WebPages(
    private val fetcher: PageFetcher,
    /** Where a page is taken apart, which can take a moment. */
    private val work: CoroutineContext = Dispatchers.Default,
    private val elsewhere: suspend (String) -> PageResponse?,
) : WebPagePort {
    override suspend fun read(url: String): PageResponse {
        val address = PublicAddress.https(url.replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")) ?: return PageResponse.Unreadable(UNSAFE)
        val own = try {
            withTimeoutOrNull(OWN_MS) { fetch(address) } ?: PageResponse.Unreadable("the site took too long")
        } catch (e: CancellationException) {
            throw e
        } catch (e: NotPublicException) {
            return PageResponse.Unreadable(UNSAFE)
        } catch (e: Exception) {
            PageResponse.Unreadable("the site couldn't be reached: ${unreachableWords(ConnectionTester.classify(e))}")
        }
        if (own is PageResponse.Read && own.page.paragraphs.sumOf { it.length } >= ENOUGH) return own
        val other = elsewhere(address.toString())
        return if (other is PageResponse.Read || own is PageResponse.Unreadable && other != null) other else own
    }

    private suspend fun fetch(first: URI): PageResponse {
        var at = first
        repeat(MOST_REDIRECTS + 1) {
            val answer = fetcher.get(at)
            if (answer.status !in REDIRECTS) return page(at.toString(), answer)
            val next = answer.location?.let { to -> runCatching { at.resolve(to.trim()).toString() }.getOrNull() }
            at = next?.let(PublicAddress::https) ?: throw NotPublicException()
        }
        return PageResponse.Unreadable("the site only leads from one address to the next")
    }

    private suspend fun page(url: String, answer: FetchedPage): PageResponse {
        when (answer.status) {
            in 200..299 -> Unit
            401, 402, 403, 451 -> return PageResponse.Unreadable("the site doesn't let Autobahn read it")
            404, 410 -> return PageResponse.Unreadable("it isn't there any more")
            429 -> return PageResponse.Unreadable("the site takes no more visits for now")
            else -> return PageResponse.Unreadable("the site answered with an error")
        }
        val type = answer.type.orEmpty().lowercase()
        val html = "html" in type || type.isBlank()
        if (!html && !type.startsWith("text/plain")) return PageResponse.Unreadable("it isn't a page with text")
        return withContext(work) {
            val text = String(answer.body, charset(type, answer.body))
            PageResponse.Read(if (html) HtmlPage.read(url, text) else HtmlPage.plain(url, text))
        }
    }

    private fun charset(type: String, body: ByteArray): Charset {
        val head = String(body, 0, minOf(body.size, 2_048), Charsets.ISO_8859_1)
        val name = CHARSET.find(type)?.groupValues?.get(1) ?: CHARSET.find(head)?.groupValues?.get(1)
        return name?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
    }

    companion object {
        private const val OWN_MS = 10_000L
        private const val MOST_REDIRECTS = 5
        private const val ENOUGH = 250
        private const val UNSAFE = "only public pages with a secure address can be read"
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)
        private val CHARSET = Regex("charset\\s*=\\s*[\"']?([A-Za-z0-9_:.-]{2,40})", RegexOption.IGNORE_CASE)

        /** Text that somebody else took out of the page at [url]. */
        fun extracted(url: String, title: String?, text: String, publishedAtMs: Long?): WebPage =
            HtmlPage.plain(url, text).let { p ->
                WebPage(url, title, null, p.paragraphs.ifEmpty { listOfNotNull(HtmlPage.tidy(text).ifEmpty { null }) }, publishedAtMs)
            }
    }
}
