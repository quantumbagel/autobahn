// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.session

import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.provider.ToolCallRequest
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.tools.MediaControlTool
import dev.quantumbagel.autobahn.assistant.tools.UndoTool
import dev.quantumbagel.autobahn.assistant.tools.WindowChangeTool
import dev.quantumbagel.autobahn.assistant.tools.WindowPlaceTool
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** A host may wrap the built-in placement tool to enforce its own app-window policy. */
interface LivePlacementWrapper : Tool {
    val placement: WindowPlaceTool?
}

/** A closed subset of the built-ins, not a projection of provider or extension metadata. */
internal class LiveControl private constructor(
    val name: String,
    val tool: Tool,
    private val description: String,
    private val properties: JsonObject,
    private val required: List<String>,
    private val translate: (JsonObject) -> JsonObject?,
) {
    fun declaration(): JsonObject = obj(
        "name" to name,
        "description" to description,
        "parameters" to obj("type" to "OBJECT", "properties" to properties, "required" to required),
    )

    fun request(args: JsonObject): ToolCallRequest? {
        if (args.keys.any { it !in properties } || !args.keys.containsAll(required)) return null
        val translated = translate(args) ?: return null
        return ToolCallRequest("live", tool.name, translated.toString())
    }

    companion object {
        private val actions = listOf("play", "pause", "next", "previous")
        private val packageId = Regex("[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z][a-zA-Z0-9_]*)+")

        private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)
            ?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() && it.length <= 255 }

        fun supported(registry: ToolRegistry, hasApps: Boolean, hasDashboard: Boolean): List<LiveControl> = buildList {
            val media = registry["media_control"]
            if (media is MediaControlTool && hasApps) add(
                LiveControl(
                    "media_control", media, "Control playback: whatever plays now, or one app when the user names it. Play requires confirmation.",
                    obj(
                        "app" to obj("type" to "STRING", "description" to "Media app name or pane reference. Omit unless the user named an app."),
                        "action" to obj("type" to "STRING", "enum" to actions),
                    ),
                    listOf("action"),
                ) { args ->
                    args.takeIf { ("app" !in it || it.text("app") != null) && it.text("action") in actions }
                })

            val change = registry["window_change"]
            if (change is WindowChangeTool && hasDashboard) add(
                LiveControl(
                    "full_screen", change, "Show one window full screen, or bring the others back.",
                    obj(
                        "window" to obj(
                            "type" to "STRING",
                            "description" to "Window reference; defaults to the one in use."
                        ),
                        "restore" to obj(
                            "type" to "BOOLEAN",
                            "description" to "True to exit full screen. Omit window then."
                        ),
                    ),
                    emptyList(),
                ) { args ->
                    val restore = (args["restore"] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
                    when {
                        "restore" in args && restore == null -> null
                        "window" in args && (restore == true || args.text("window") == null) -> null
                        restore == true -> obj("action" to "exit_full_screen")
                        else -> JsonObject(args.filterKeys { it == "window" } + obj("action" to "full_screen"))
                    }
                })

            val undo = registry["undo"]
            if (undo is UndoTool && hasDashboard) add(
                LiveControl(
                    "undo", undo, "Undo everything the user's last request changed. Call it once for \"undo that\".",
                    obj(), emptyList(),
                ) { it })

            val place = registry["window_place"]
            if ((place is WindowPlaceTool || (place is LivePlacementWrapper && place.placement != null)) &&
                hasApps && hasDashboard
            ) add(
                LiveControl(
                    "open_app", place, "Open an installed app in a window, or go to the set it is open in, without interacting with it.",
                    obj(
                        "app" to obj(
                            "type" to "STRING",
                            "description" to "Exact installed application ID, not a label."
                        )
                    ),
                    listOf("app"),
                ) { args ->
                    args.text("app")?.takeIf(packageId::matches)?.let { obj("app" to "app:$it") }
                })
        }
    }
}
