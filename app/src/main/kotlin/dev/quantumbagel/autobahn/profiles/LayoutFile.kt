// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.profiles

import dev.quantumbagel.autobahn.core.Parsed
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.screen.ScreenNames
import dev.quantumbagel.autobahn.core.screen.ScreenRules
import dev.quantumbagel.autobahn.core.screen.withoutTiles
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** What a well-known kind of app is for, so a shared layout finds a similar app where the exact one is not installed. */
@Serializable
enum class AppKind {
    @SerialName("maps")
    MAPS,

    @SerialName("music")
    MUSIC,
}

/**
 * One layout to give to someone: its [name], its windows and how they are arranged on each display shape, and the [kinds]
 * of the apps in them by package name. **Never in it**: anything about a car, a person or this phone (the rail and its
 * pins, the theme and its picture, other layouts, places, settings of the app).
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class LayoutFile(
    @EncodeDefault val format: String = FORMAT,
    @EncodeDefault val schema: Int = SCHEMA,
    val name: String,
    val layout: ScreenLayout,
    val kinds: Map<String, AppKind> = emptyMap(),
) {
    companion object {
        const val FORMAT: String = "autobahn-layout"
        const val SCHEMA: Int = 1
    }
}

/** [LayoutFile] to and from JSON, read as defensively as a backup ([ProfileCodec]): a stranger may have made the file. */
object LayoutFileCodec {
    const val MAX_BYTES: Int = 64 * 1024

    private const val NOT_A_LAYOUT = "This isn't a shared layout."
    private const val DAMAGED = "This layout is damaged, so it can't be added."
    private const val ONLY_WIDGETS = "This layout has only widgets from an earlier version, and Autobahn has none anymore."

    private val json = Json {
        ignoreUnknownKeys = true
        // An app kind this build does not know is no kind.
        coerceInputValues = true
        prettyPrint = true
        classDiscriminator = "type"
    }

    fun encode(file: LayoutFile): ByteArray =
        json.encodeToString(LayoutFile.serializer(), file).toByteArray(Charsets.UTF_8)

    fun decode(bytes: ByteArray): Parsed<LayoutFile> {
        if (bytes.size > MAX_BYTES) return Parsed.Invalid("This file is too large to be a layout.")
        val text = String(bytes, Charsets.UTF_8)
        if (ProfileCodec.depthOf(text) > ProfileCodec.MAX_DEPTH) return Parsed.Invalid(NOT_A_LAYOUT)
        val root = try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (e: IllegalArgumentException) {
            null
        } ?: return Parsed.Invalid(NOT_A_LAYOUT)
        when ((root["format"] as? JsonPrimitive)?.content) {
            LayoutFile.FORMAT -> Unit
            ProfileFile.FORMAT ->
                return Parsed.Invalid("This is a full backup. Import it on the Backup page.")
            else -> return Parsed.Invalid(NOT_A_LAYOUT)
        }
        val schema = (root["schema"] as? JsonPrimitive)?.intOrNull ?: return Parsed.Invalid(DAMAGED)
        if (schema > LayoutFile.SCHEMA) {
            return Parsed.Invalid("This layout is from a newer version of the app. Update the app to add it.")
        }
        val file = try {
            json.decodeFromJsonElement(LayoutFile.serializer(), withKnownKinds(root))
        } catch (e: IllegalArgumentException) {
            return Parsed.Invalid(DAMAGED)
        }
        val name = ScreenNames.normalize(file.name) ?: return Parsed.Invalid(DAMAGED)
        val layout = plain(file.layout)
        if (ScreenRules.check(ScreenDocument(layout = layout)).isNotEmpty()) return Parsed.Invalid(DAMAGED)
        val apps = layout.withoutTiles() ?: return Parsed.Invalid(ONLY_WIDGETS)
        return Parsed.Ok(LayoutFile(name = name, layout = apps, kinds = file.kinds))
    }

    /** A kind a newer build added would refuse the whole file; its app is then simply one without a kind. */
    private fun withKnownKinds(root: JsonObject): JsonObject {
        val kinds = root["kinds"] as? JsonObject ?: return JsonObject(root - "kinds")
        val known = setOf("maps", "music")
        return JsonObject(root + ("kinds" to JsonObject(kinds.filterValues { (it as? JsonPrimitive)?.content in known })))
    }

    /** What a layout is without the moment it was in: nothing minimized, and no widget, which is of one phone only. */
    fun plain(layout: ScreenLayout): ScreenLayout = layout.restored().let { l ->
        l.copy(panes = l.panes.map { if (it.content is PaneContent.Widget) it.copy(content = PaneContent.Empty) else it })
    }
}
