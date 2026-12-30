// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.screen

import dev.quantumbagel.autobahn.core.Parsed
import dev.quantumbagel.autobahn.core.tile.TileRegistry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * The one JSON form of a [ScreenDocument]. Fields this build does not know are ignored (a newer build may add
 * optional ones), but a newer [ScreenDocument.schemaVersion] is refused with a sentence. A tile that [TileRegistry] given
 * to a decode doesn't have is left out ([withoutTiles]), and every document read is checked against [ScreenRules] before
 * anyone sees it.
 */
object ScreenCodec {
    val json: Json = Json {
        ignoreUnknownKeys = true
        classDiscriminator = "kind"
        encodeDefaults = true
        explicitNulls = false
    }

    /** The full screen window when it is not among those an earlier build is given ([withinFirstLimits]). */
    private const val FULLSCREEN = "wholeFullscreen"

    fun encode(doc: ScreenDocument): String = json.encodeToString(JsonElement.serializer(), encodeToElement(doc))

    fun encodeToElement(doc: ScreenDocument): JsonElement {
        val full = doc.fullscreen?.takeIf { it !in doc.layout.withinFirstLimits().ids }
            ?: return json.encodeToJsonElement(ScreenDocument.serializer(), doc)
        val stored = json.encodeToJsonElement(ScreenDocument.serializer(), doc.copy(fullscreen = null)) as JsonObject
        return JsonObject(stored + (FULLSCREEN to JsonPrimitive(full.value)))
    }

    fun decode(text: String, tiles: TileRegistry = TileRegistry.EMPTY): Parsed<ScreenDocument> {
        val element = try {
            json.parseToJsonElement(text)
        } catch (e: IllegalArgumentException) {
            return Parsed.Invalid("This isn't a layout file.")
        }
        return decodeElement(element, tiles)
    }

    fun decodeElement(element: JsonElement, tiles: TileRegistry = TileRegistry.EMPTY): Parsed<ScreenDocument> {
        val obj = element as? JsonObject ?: return Parsed.Invalid("This isn't a layout file.")
        val version = (obj["schemaVersion"] as? JsonPrimitive)?.intOrNull
            ?: return Parsed.Invalid("This isn't a layout file.")
        if (version > ScreenDocument.CURRENT_SCHEMA_VERSION) {
            return Parsed.Invalid("This layout is from a newer version of the app. Update the app to open it.")
        }
        if (version < 1) return Parsed.Invalid("This isn't a layout file.")
        val doc = try {
            val stored = json.decodeFromJsonElement(ScreenDocument.serializer(), obj)
            ((obj[FULLSCREEN] as? JsonPrimitive)?.let { stored.copy(fullscreen = PaneId(it.content)) } ?: stored).withoutTiles(tiles)
        } catch (e: IllegalArgumentException) {
            return Parsed.Invalid("This layout file is damaged.")
        }
        val problems = ScreenRules.check(doc)
        if (problems.isNotEmpty()) return Parsed.Invalid("This layout can't be used. ${problems.first().detail}")
        return Parsed.Ok(doc)
    }
}

/** The screen a fresh install and Reset show. */
object DefaultScreens {
    /**
     * Nothing is open: one empty window, since a layout always has one. The rail is automatic ([RailConfig.autoDock]), at the
     * side, and at the bottom on portrait.
     */
    fun empty(): ScreenDocument = ScreenDocument(
        revision = 1, layout = ScreenLayout.single(Pane(PaneId("p1"), PaneContent.Empty)), rail = RailConfig(autoDock = true),
    )
}
