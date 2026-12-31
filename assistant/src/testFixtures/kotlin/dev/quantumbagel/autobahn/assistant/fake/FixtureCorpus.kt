// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.fake

import dev.quantumbagel.autobahn.assistant.json.AssistantJson
import dev.quantumbagel.autobahn.assistant.json.arrOrEmpty
import dev.quantumbagel.autobahn.assistant.json.bool
import dev.quantumbagel.autobahn.assistant.json.long
import dev.quantumbagel.autobahn.assistant.json.objOrNull
import dev.quantumbagel.autobahn.assistant.json.str
import dev.quantumbagel.autobahn.assistant.port.AppKind
import dev.quantumbagel.autobahn.assistant.port.InstalledApp
import dev.quantumbagel.autobahn.assistant.port.MediaItem
import dev.quantumbagel.autobahn.assistant.port.MediaKind
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.port.UiActionKind
import dev.quantumbagel.autobahn.assistant.port.UiNode
import dev.quantumbagel.autobahn.assistant.port.WebHit
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Parses the synthetic fixture corpora (JSON). Formats, all documented by example in `src/test/resources/corpus/`:
 *
 * - web: `{"pages": [{"title", "url", "snippet", "published_ms"?}]}`
 * - apps: `{"apps": [{"package", "label", "media_browsable", "control"?, "kind"?}]}`
 * - media: `{"catalogs": [{"package", "searchable", "reason"?, "playback"?, "items": [{"id", "title", "artist"?, "kind"}]}]}`
 * - app UIs: `{"apps": [{"package", "available", "reason"?, "start", "screens": {"name": [node...]}}]}` where a node
 *   is `{"id", "role", "label"?, "actions": [...], "consequence"?, "web"?, "to"?: {"click": "screen"}, "refuse"?: [...]}`.
 */
object FixtureCorpus {
    private fun root(text: String): JsonObject = AssistantJson.parseToJsonElement(text) as JsonObject

    fun web(text: String): List<WebHit> = root(text).arrOrEmpty("pages").map { p ->
        val o = p as JsonObject
        WebHit(o.str("title")!!, o.str("url")!!, o.str("snippet")!!, o.long("published_ms"))
    }

    fun apps(text: String): List<InstalledApp> = root(text).arrOrEmpty("apps").map { a ->
        val o = a as JsonObject
        InstalledApp(
            packageName = o.str("package")!!, label = o.str("label")!!,
            runsInWindow = true,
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
