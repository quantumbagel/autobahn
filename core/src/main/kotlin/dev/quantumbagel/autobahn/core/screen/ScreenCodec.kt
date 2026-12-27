// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.screen

import dev.quantumbagel.autobahn.core.Parsed
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.tile.BuiltInTiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * The one JSON form of a [ScreenDocument]. Fields this build does not know are ignored (a newer build may add
 * optional ones), but a newer [ScreenDocument.schemaVersion] is refused with a sentence, and every document read is
 * checked against [ScreenRules] before anyone sees it.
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

    fun decode(text: String): Parsed<ScreenDocument> {
        val element = try {
            json.parseToJsonElement(text)
        } catch (e: IllegalArgumentException) {
            return Parsed.Invalid("This isn't a layout file.")
        }
        return decodeElement(element)
    }

    fun decodeElement(element: JsonElement): Parsed<ScreenDocument> {
        val obj = element as? JsonObject ?: return Parsed.Invalid("This isn't a layout file.")
        val version = (obj["schemaVersion"] as? JsonPrimitive)?.intOrNull
            ?: return Parsed.Invalid("This isn't a layout file.")
        if (version > ScreenDocument.CURRENT_SCHEMA_VERSION) {
            return Parsed.Invalid("This layout is from a newer version of the app. Update the app to open it.")
        }
        if (version < 1) return Parsed.Invalid("This isn't a layout file.")
        val doc = try {
            val stored = json.decodeFromJsonElement(ScreenDocument.serializer(), obj)
            (obj[FULLSCREEN] as? JsonPrimitive)?.let { stored.copy(fullscreen = PaneId(it.content)) } ?: stored
        } catch (e: IllegalArgumentException) {
            return Parsed.Invalid("This layout file is damaged.")
        }
        val problems = ScreenRules.check(doc)
        if (problems.isNotEmpty()) return Parsed.Invalid("This layout can't be used. ${problems.first().detail}")
        return Parsed.Ok(doc)
    }
}

/** The screens a fresh install and Reset can show. */
object DefaultScreens {
    /**
     * A default made only of tiles that exist and work today ([BuiltInTiles.BUILT]: clock, counter, vehicle), and only of
     * those in [available], so it never contains a tile the host cannot show. Pass the ids of the tiles your build
     * really renders; the default is the clock, the counter and the vehicle tile in that order, as many as are
     * available (and none at all gives one empty pane to tap and fill, since a screen always has a pane).
     *
     * It has an arrangement for every display shape that fits all four reference displays ([DisplayProfiles]), and a
     * rail that is automatic ([RailConfig.autoDock]): at the side, and at the bottom on portrait. Use it as the editor's
     * `defaults` (`ScreenEditor(defaults = { DefaultScreens.builtIn(ids) })`) so Reset agrees with a fresh install.
     */
    fun builtIn(available: Set<String> = BuiltInTiles.BUILT): ScreenDocument {
        val tiles = listOf(
            BuiltInTiles.CLOCK to mapOf("format" to "system"),
            BuiltInTiles.COUNTER to emptyMap(),
            BuiltInTiles.VEHICLE to mapOf("reading" to "speed"),
        ).filter { it.first in available && it.first in BuiltInTiles.BUILT }
        val panes = if (tiles.isEmpty()) {
            listOf(Pane(PaneId("p1"), PaneContent.Empty))
        } else {
            tiles.mapIndexed { i, (tile, config) -> Pane(PaneId("p${i + 1}"), PaneContent.Tile(tile, config)) }
        }
        val leaf = panes.map { LayoutNode.Leaf(it.id) }
        val layout = when (panes.size) {
            1 -> ScreenLayout(panes, leaf[0])
            2 -> ScreenLayout(
                panes,
                wide = LayoutNode.Split(Axis.ROW, leaf),
                portrait = LayoutNode.Split(Axis.COLUMN, leaf),
            )

            else -> ScreenLayout(
                panes,
                wide = LayoutNode.Split(Axis.ROW, listOf(leaf[0], LayoutNode.Split(Axis.COLUMN, leaf.drop(1)))),
                compact = LayoutNode.Split(
                    Axis.COLUMN,
                    listOf(LayoutNode.Split(Axis.ROW, leaf.take(2)), leaf[2]),
                ),
                portrait = LayoutNode.Split(Axis.COLUMN, leaf),
            )
        }
        return ScreenDocument(revision = 1, layout = layout, rail = RailConfig(autoDock = true))
    }

    /**
     * The original default: Clock beside Media, nothing pinned. **Media is not built yet**, so a host that cannot show
     * it should use [builtIn]. Unchanged, for callers that already use it (it is still `ScreenEditor`'s default).
     */
    fun standard(): ScreenDocument {
        val clock = Pane(PaneId("p1"), PaneContent.Tile("clock"))
        val media = Pane(PaneId("p2"), PaneContent.Tile("media"))
        return ScreenDocument(
            revision = 1,
            layout = ScreenLayout(
                panes = listOf(clock, media),
                wide = LayoutNode.Split(Axis.ROW, listOf(LayoutNode.Leaf(clock.id), LayoutNode.Leaf(media.id, 2.0))),
            ),
        )
    }
}
