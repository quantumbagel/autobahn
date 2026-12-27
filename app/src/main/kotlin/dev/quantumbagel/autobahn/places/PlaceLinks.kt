// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import java.net.URI
import java.net.URLDecoder

/** What another app shared, as far as it can be read without asking anyone on the network. */
sealed interface SharedPlace {
    data class Found(val place: Place) : SharedPlace

    /** A short map link that does not say where it goes. Only the map app can open it. */
    data class LinkOnly(val link: String) : SharedPlace

    data object Nothing : SharedPlace
}

/**
 * Reads an address, a `geo:` link or a map website's link. It never opens or resolves a link: a shortened one
 * (`maps.app.goo.gl`) is used only for the name and address shared beside it. The link formats are from the map
 * services' public documentation and from links in common use; an unknown one gives [SharedPlace.Nothing] or the words.
 */
object PlaceLinks {
    private const val MAX_TEXT = 2_000
    private val LINK = Regex("""(?:https?://|geo:|google\.navigation:)\S+""", RegexOption.IGNORE_CASE)
    private const val NUMBER = """[+-]?\d{1,3}(?:\.\d+)?"""
    private val PAIR = Regex("""\s*($NUMBER)\s*,\s*($NUMBER)\s*""")
    private val PAIR_NAMED = Regex("""\s*($NUMBER)\s*,\s*($NUMBER)\s*(?:\((.*)\))?\s*""")
    private val PIN = Regex("""!3d($NUMBER)!4d($NUMBER)""")
    private val VIEW = Regex("""@($NUMBER),($NUMBER)""")
    private val OSM_VIEW = Regex("""map=[\d.]+/($NUMBER)/($NUMBER)""")

    /** [name] is what the sharing app called it, used only for a place that is a bare position. */
    fun read(text: String?, name: String? = null): SharedPlace {
        val source = text?.take(MAX_TEXT)?.trim().orEmpty()
        // Punctuation after a link is the sentence's, but a bracket can close the name in it.
        val link = LINK.find(source)?.value?.trimEnd('.', ',', '>', '"')?.let { if ('(' in it) it else it.trimEnd(')') }
        val lines = (if (link == null) source else source.replace(link, "\n")).lines()
            .mapNotNull { PlacesService.clean(it, PlacesService.MAX_ADDRESS) }
            .filter { line -> "://" !in line && line.any(Char::isLetterOrDigit) }
        val said = words(lines)
        val linked = link?.let(::fromLink)
        val place = when {
            // The words beside a link name it better than the link does; the link knows the position.
            linked != null && said != null ->
                said.copy(latitude = linked.latitude, longitude = linked.longitude, address = said.address ?: linked.address)

            else -> linked ?: said
        }?.let { p ->
            val called = name?.let { PlacesService.clean(it) }
            if (called != null && p.hasPosition && PAIR.matchEntire(p.label) != null) p.copy(label = called) else p
        }?.let(PlacesService::clean)
        return when {
            place != null -> SharedPlace.Found(place)
            link != null && link.startsWith("http", ignoreCase = true) && isMap(link) -> SharedPlace.LinkOnly(link)
            else -> SharedPlace.Nothing
        }
    }

    /** One line is a position or an address; of several, the first is the name. */
    private fun words(lines: List<String>): Place? = when {
        lines.isEmpty() -> null
        lines.size == 1 -> PAIR.matchEntire(lines[0])?.let { at(it.groupValues[1], it.groupValues[2], null) }
            ?: Place(lines[0].take(PlacesService.MAX_LABEL), address = lines[0].takeIf { it.length > PlacesService.MAX_LABEL })

        else -> Place(lines[0].take(PlacesService.MAX_LABEL), address = lines.drop(1).joinToString(", "))
    }

    private fun fromLink(link: String): Place? = when (link.substringBefore(':').lowercase()) {
        "geo" -> geo(link.substringAfter(':'))
        "google.navigation" -> query(link.substringAfter(':'))["q"]?.let(::found)
        else -> web(link)
    }

    /** RFC 5870 `geo:lat,lon`, with Android's `?q=`: a position with a name, or words. */
    private fun geo(rest: String): Place? {
        val asked = query(rest.substringAfter('?', ""))["q"]?.let(::found)
        if (asked != null) return asked
        val pair = PAIR.matchEntire(rest.substringBefore('?').substringBefore(';')) ?: return null
        val (lat, lon) = pair.destructured
        // "0,0" is Android's way to say that there is only a search.
        return at(lat, lon, null)?.takeUnless { it.latitude == 0.0 && it.longitude == 0.0 }
    }

    private fun web(link: String): Place? {
        val uri = parsed(link) ?: return null
        val host = uri.host.orEmpty().lowercase().removePrefix("www.").removePrefix("m.")
        val path = uri.rawPath.orEmpty()
        val asked = query(uri.rawQuery.orEmpty())
        fun of(vararg names: String) = names.firstNotNullOfOrNull { name -> asked[name]?.takeIf { it.isNotBlank() } }
        return when {
            host == "maps.google.com" || (isGoogle(host) && path.startsWith("/maps")) -> google(link, path, ::of)
            host == "openstreetmap.org" || host == "osm.org" -> {
                val pinned = of("mlat")?.let { lat -> of("mlon")?.let { lon -> at(lat, lon, null) } }
                pinned ?: OSM_VIEW.find(uri.rawFragment.orEmpty())?.let { at(it.groupValues[1], it.groupValues[2], null) }
            }

            host == "maps.apple.com" -> {
                val name = of("name", "q")
                val at = of("ll", "coordinate", "sll")?.let(PAIR::matchEntire)
                val address = of("address", "daddr")
                if (at != null) at(at.groupValues[1], at.groupValues[2], name)?.copy(address = address)
                else (address ?: name)?.let { found(it) }?.let { if (name != null && address != null) it.copy(label = name, address = address) else it }
            }

            host == "waze.com" || host == "ul.waze.com" -> (of("ll") ?: of("to")?.removePrefix("ll.") ?: of("q"))?.let(::found)
            host == "osmand.net" -> of("pin")?.let(::found) ?: of("lat")?.let { lat -> of("lon")?.let { at(lat, it, of("name")) } }
            else -> null
        }
    }

    private fun google(link: String, path: String, of: (Array<out String>) -> String?): Place? {
        of(arrayOf("destination", "daddr", "query", "q"))?.let { return found(it) }
        val parts = path.split('/')
        val name = parts.getOrNull(3)?.takeIf { parts[2] == "place" || parts[2] == "search" }?.let(::decoded)
        // The pin is the place itself; the @ is only where the map was looking.
        val at = PIN.find(link) ?: VIEW.find(link)
        val position = at?.let { at(it.groupValues[1], it.groupValues[2], name?.takeIf { n -> PAIR.matchEntire(n) == null }) }
        return position ?: name?.let(::found)
    }

    /** "39.96,-83.0", "39.96,-83.0(Garden)" or words. */
    private fun found(value: String): Place? {
        PAIR_NAMED.matchEntire(value)?.let { m -> return at(m.groupValues[1], m.groupValues[2], m.groupValues[3]) }
        return PlacesService.clean(value, PlacesService.MAX_ADDRESS)?.let { words(listOf(it)) }
    }

    /** Without a name a place is called by its position. */
    private fun at(lat: String, lon: String, name: String?): Place? {
        val latitude = lat.toDoubleOrNull()?.takeIf { it in -90.0..90.0 } ?: return null
        val longitude = lon.toDoubleOrNull()?.takeIf { it in -180.0..180.0 } ?: return null
        val label = name?.let { PlacesService.clean(it) } ?: "${lat.take(9)}, ${lon.take(9)}"
        return Place(label, latitude = latitude, longitude = longitude)
    }

    private fun isGoogle(host: String) = Regex("""google\.[a-z.]{2,6}""").matches(host)

    private fun isMap(link: String): Boolean {
        val host = parsed(link)?.host.orEmpty().lowercase().removePrefix("www.")
        return host in setOf("maps.app.goo.gl", "goo.gl", "omaps.app", "ge0.me", "osm.org", "maps.google.com", "maps.apple.com", "waze.com") ||
            (isGoogle(host) && "/maps" in link)
    }

    private fun parsed(link: String): URI? = try {
        // Links in the wild hold characters URI refuses.
        URI(link.replace("|", "%7C").replace(" ", "%20"))
    } catch (_: java.net.URISyntaxException) {
        null
    }

    private fun query(raw: String): Map<String, String> = raw.split('&').mapNotNull { part ->
        val name = part.substringBefore('=', "").ifEmpty { return@mapNotNull null }
        decoded(part.substringAfter('='))?.let { name to it }
    }.toMap()

    private fun decoded(s: String): String? = try {
        URLDecoder.decode(s, "UTF-8")
    } catch (_: IllegalArgumentException) {
        null
    }
}
