// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.fake

import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.arrOrEmpty
import dev.quantumbagel.autobahn.assistant.json.bool
import dev.quantumbagel.autobahn.assistant.json.double
import dev.quantumbagel.autobahn.assistant.json.long
import dev.quantumbagel.autobahn.assistant.json.objOrNull
import dev.quantumbagel.autobahn.assistant.json.str
import dev.quantumbagel.autobahn.assistant.port.AppKind
import dev.quantumbagel.autobahn.assistant.port.DayHours
import dev.quantumbagel.autobahn.assistant.port.InstalledApp
import dev.quantumbagel.autobahn.assistant.port.MediaItem
import dev.quantumbagel.autobahn.assistant.port.MediaKind
import dev.quantumbagel.autobahn.assistant.port.OpenInterval
import dev.quantumbagel.autobahn.assistant.port.PlaceRecord
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.port.SensitiveKind
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.port.UiNode
import dev.quantumbagel.autobahn.assistant.port.WebHit
import dev.quantumbagel.autobahn.assistant.port.WeeklyHours
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tools.PlaceHours
import dev.quantumbagel.autobahn.core.screen.HostingMode
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.DayOfWeek

/**
 * Parses the synthetic fixture corpora (JSON). Formats, all documented by example in `src/test/resources/corpus/`:
 *
 * - web: `{"pages": [{"title", "url", "snippet", "published_ms"?}]}`
 * - places: `{"places": [{"id", "name", "address", "lat"?, "lon"?, "category"?, "source", "hours"?}]}` where `hours`
 *   maps a weekday to `"closed"` or a list of `["HH:MM", "HH:MM"]` intervals; a missing weekday is unknown.
 * - apps: `{"apps": [{"package", "label", "modes": [...], "media_browsable", "control"?, "kind"?}]}`
 * - media: `{"catalogs": [{"package", "searchable", "reason"?, "playback"?, "items": [{"id", "title", "artist"?, "kind"}]}]}`
 * - app UIs: `{"apps": [{"package", "available", "reason"?, "start", "screens": {"name": [node...]}}]}` where a node
 *   is `{"id", "role", "label"?, "actions": [...], "sensitive"?, "consequence"?, "web"?, "to"?: {"click": "screen"}, "refuse"?: [...]}`.
 */
object FixtureCorpus {
    private fun root(text: String): JsonObject = AssistantJson.parseToJsonElement(text) as JsonObject

    fun web(text: String): List<WebHit> = root(text).arrOrEmpty("pages").map { p ->
        val o = p as JsonObject
        WebHit(o.str("title")!!, o.str("url")!!, o.str("snippet")!!, o.long("published_ms"))
    }

    fun places(text: String): List<PlaceRecord> = root(text).arrOrEmpty("places").map { p ->
        val o = p as JsonObject
        PlaceRecord(
            id = o.str("id")!!, name = o.str("name")!!, address = o.str("address")!!,
            latitude = o.double("lat"), longitude = o.double("lon"),
            hours = o.objOrNull("hours")?.let(::hours), sourceUrl = o.str("source")!!, category = o.str("category"),
        )
    }

    private fun hours(o: JsonObject): WeeklyHours {
        val days = HashMap<DayOfWeek, DayHours>()
        for (day in DayOfWeek.entries) {
            when (val v = o[day.name.lowercase()]) {
                null -> Unit
                is JsonPrimitive -> if (v.content == "closed") days[day] = DayHours.Closed
                is JsonArray -> days[day] = DayHours.Open(v.map { pair ->
                    val a = pair as JsonArray
                    OpenInterval(
                        PlaceHours.parseClock((a[0] as JsonPrimitive).content)!!,
                        PlaceHours.parseClock((a[1] as JsonPrimitive).content)!!
                    )
                })

                else -> Unit
            }
        }
        return WeeklyHours(days)
    }

    fun apps(text: String): List<InstalledApp> = root(text).arrOrEmpty("apps").map { a ->
        val o = a as JsonObject
        InstalledApp(
            packageName = o.str("package")!!, label = o.str("label")!!,
            hostingModes = o.arrOrEmpty("modes")
                .map { m -> HostingMode.valueOf((m as JsonPrimitive).content.uppercase()) }.toSet(),
            mediaBrowsable = o.bool("media_browsable") ?: false,
            controlMechanism = o.str("control"),
            kind = o.str("kind")?.let { AppKind.valueOf(it.uppercase()) },
        )
    }

    fun media(text: String): List<FakeMediaApp> = root(text).arrOrEmpty("catalogs").map { c ->
        val o = c as JsonObject
        FakeMediaApp(
            packageName = o.str("package")!!,
            searchable = o.bool("searchable") ?: false,
            unsupportedReason = o.str("reason") ?: "its media library does not accept Autobahn as a browsing client",
            items = o.arrOrEmpty("items").map { i ->
                val io = i as JsonObject
                MediaItem(
                    io.str("id")!!,
                    io.str("title")!!,
                    io.str("artist"),
                    MediaKind.valueOf((io.str("kind") ?: "other").uppercase())
                )
            },
            playback = PlaybackState(
                PlaybackStatus.valueOf((o.str("playback") ?: "paused").uppercase()),
                o.str("playing_item")
            ),
        )
    }

    fun appUis(text: String): List<FakeAppUi> = root(text).arrOrEmpty("apps").map { a ->
        val o = a as JsonObject
        val screens = LinkedHashMap<String, List<UiNode>>()
        val transitions = HashMap<String, String>()
        val refuse = HashSet<String>()
        val plays = HashMap<String, String>()
        o.objOrNull("screens")?.forEach { (screen, nodes) ->
            screens[screen] = (nodes as JsonArray).map { n ->
                val no = n as JsonObject
                val id = no.str("id")!!
                no.objOrNull("to")?.forEach { (action, target) ->
                    transitions["$screen/$id/$action"] = (target as JsonPrimitive).content
                }
                no.str("plays")?.let { plays["$screen/$id"] = it }
                no.arrOrEmpty("refuse").forEach { r -> refuse += "$screen/$id/${(r as JsonPrimitive).content}" }
                UiNode(
                    id = id, role = no.str("role") ?: "button", label = no.str("label"),
                    actions = no.arrOrEmpty("actions")
                        .map { UiActionKind.valueOf((it as JsonPrimitive).content.uppercase()) }.toSet(),
                    sensitive = no.str("sensitive")?.let { SensitiveKind.valueOf(it.uppercase()) },
                    consequence = no.str("consequence")?.let { ConsequenceKind.valueOf(it.uppercase()) }, web = no.bool("web") ?: false,
                )
            }
            for (key in listOf("back", "address_bar")) o.objOrNull(key)?.get(screen)?.let {
                transitions["$screen/-/$key"] = (it as JsonPrimitive).content
            }
        }
        FakeAppUi(
            packageName = o.str("package")!!,
            available = o.bool("available") ?: false,
            unavailableReason = o.str("reason")
                ?: "operating this app needs an accessibility service, which is not enabled",
            screens = screens,
            transitions = transitions,
            start = o.str("start") ?: screens.keys.first(),
            refuse = refuse,
            plays = plays,
        )
    }
}
