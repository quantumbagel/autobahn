// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.dashboard

import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.json.toJson
import dev.quantumbagel.autobahn.core.screen.PaneContent
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// The screen in the words of the interface (window, set, layout, edge), for the context of a request and for `windows_describe`. The names
// of apps, layouts and displays are outside text, so whoever sends this puts it into a data envelope. What isn't so is left out.

/** A window on screen. */
fun PaneView.facts(): Map<String, JsonElement> = mapOf(
    "window" to JsonPrimitive(id.value),
    "shows" to JsonPrimitive(descriptor),
    "label" to JsonPrimitive(label),
    "x_dp" to JsonPrimitive(boundsDp.x.toInt()),
    "y_dp" to JsonPrimitive(boundsDp.y.toInt()),
    "width_dp" to JsonPrimitive(boundsDp.width.toInt()),
    "height_dp" to JsonPrimitive(boundsDp.height.toInt()),
    "visible" to JsonPrimitive(visible),
)

/** The sets, once there are several, and what is open in none. */
fun ScreenView.setFacts(): Map<String, JsonElement> = buildMap {
    if (sets.size > 1) put("sets", toJson(sets.map { set ->
        buildMap<String, Any> {
            put("set", set.number)
            put("apps", set.apps.map { it.label })
            if (set.current) put("on_screen", true)
            if (set.last) put("last", true)
        }
    }))
    if (putAway.isNotEmpty()) put("put_away", toJson(putAway.map { it.label }))
}

/** What a request says of the display it came from, and of the other one the apps that are on it now. */
fun DashboardHost.context(): JsonObject = view().let { v ->
    val other = elsewhere()
    JsonObject(buildMap {
        if (other != null) put("display", JsonPrimitive(kind().word))
        put("revision", JsonPrimitive(v.revision))
        put("size_class", JsonPrimitive(v.sizeClass.name.lowercase()))
        put("shape", JsonPrimitive(v.shape.name.lowercase()))
        put("focused", toJson(v.focused?.value))
        if (v.fullscreen != null) put("full_screen", JsonPrimitive(v.fullscreen.value))
        put("layout", toJson(v.activeScreen))
        put("saved_layouts", toJson(v.namedScreens))
        put("windows", toJson(v.shownPanes.filter { it.content != PaneContent.Empty }.map { it.facts() }))
        putAll(v.setFacts())
        if (other != null) put("other_display", obj("display" to other.kind().word, "apps" to other.view().sets.first { it.current }.apps.map { it.label }))
    })
}
