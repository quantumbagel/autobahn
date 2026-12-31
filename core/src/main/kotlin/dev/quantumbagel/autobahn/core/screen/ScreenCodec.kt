// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.screen

import dev.quantumbagel.autobahn.core.Parsed
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * The one JSON form of a [ScreenDocument]. Fields this build does not know are ignored (a newer build may add
 * optional ones), but a newer [ScreenDocument.schemaVersion] is refused with a sentence. Every document read is checked
 * against [ScreenRules] before anyone sees it.
 */
object ScreenCodec {
    val json: Json = Json {
        ignoreUnknownKeys = true
        classDiscriminator = "kind"
        encodeDefaults = true
        explicitNulls = false
    }

    fun encode(doc: ScreenDocument): String = json.encodeToString(ScreenDocument.serializer(), doc)

    fun encodeToElement(doc: ScreenDocument): JsonElement = json.encodeToJsonElement(ScreenDocument.serializer(), doc)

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
            json.decodeFromJsonElement(ScreenDocument.serializer(), obj)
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
