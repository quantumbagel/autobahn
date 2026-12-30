// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.port

/** What there is to read of a web page. All of it is a stranger's text. */
data class WebPage(
    val url: String,
    val title: String?,
    /** What the page says of itself in a sentence or two. */
    val about: String?,
    /** In the page's order. */
    val paragraphs: List<String>,
    val publishedAtMs: Long? = null,
    val updatedAtMs: Long? = null,
)

sealed interface PageResponse {
    /** [through]: the service that fetched it, if it wasn't this phone. */
    data class Read(val page: WebPage, val through: String? = null) : PageResponse

    /** [reason] is a clause, such as "the site didn't answer in time". */
    data class Unreadable(val reason: String) : PageResponse
}

/**
 * Fetches one web page as text. The caller answers for where an address came from; the implementation for what it may lead to:
 * `https` only, never this phone or its network, also not by a redirect.
 */
fun interface WebPagePort {
    suspend fun read(url: String): PageResponse
}

sealed interface PageOpening {
    /** Android took the start, for [browser] in its window. Whether the page then loads, nobody can see. */
    data class HandedOver(val browser: String) : PageOpening

    /** [reason] is a clause. */
    data class NotOpened(val reason: String) : PageOpening
}

/** Shows a web page in a browser window on the display the person asks from. */
interface PageOpener {
    /** Why that can't be done from this display, in a sentence of Autobahn's own; null when it can. Asked before every request. */
    fun off(): String?

    /** [app]: the browser the person named. */
    suspend fun open(url: String, app: String? = null): PageOpening
}
