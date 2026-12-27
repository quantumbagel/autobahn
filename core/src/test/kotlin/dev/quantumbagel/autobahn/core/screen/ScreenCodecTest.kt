// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.screen

import dev.quantumbagel.autobahn.core.Parsed
import dev.quantumbagel.autobahn.core.app
import dev.quantumbagel.autobahn.core.column
import dev.quantumbagel.autobahn.core.doc
import dev.quantumbagel.autobahn.core.id
import dev.quantumbagel.autobahn.core.leaf
import dev.quantumbagel.autobahn.core.pane
import dev.quantumbagel.autobahn.core.row
import dev.quantumbagel.autobahn.core.tile
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenCodecTest {
    private val sample = doc(
        panes = listOf(
            pane("clock", tile("clock", mapOf("format" to "24h"))),
            pane("music", app("com.amazon.mp3", HostingMode.SYSTEM_SPLIT, "Amazon Music")),
            pane("w", PaneContent.Widget(ComponentRef("org.example.weather", "org.example.weather.Provider"))),
            pane("e", PaneContent.Empty),
        ),
        wide = row(leaf("clock"), column(leaf("music", 2.0), leaf("w")), leaf("e")),
        compact = column(row(leaf("clock"), leaf("music")), row(leaf("w"), leaf("e"))),
        revision = 7,
        rail = RailConfig(DockPosition.END, listOf(Shortcut("org.example.maps", "Maps"))),
        theme = ThemeRef(ThemeMode.HIGH_CONTRAST, "#FF8800", 1.25, 1.1, "dunes"),
    ).copy(activeScreen = "Weekend", fullscreen = id("music"))

    private fun ok(text: String): ScreenDocument = when (val r = ScreenCodec.decode(text)) {
        is Parsed.Ok -> r.value
        is Parsed.Invalid -> throw AssertionError(r.reason)
    }

    private fun invalid(text: String): String = (ScreenCodec.decode(text) as Parsed.Invalid).reason

    @Test
    fun aDocumentSurvivesARoundTripUnchanged() {
        assertEquals(sample, ok(ScreenCodec.encode(sample)))
    }

    @Test
    fun aMinimizedWindowIsStoredInAWayOlderBuildsCanStillOpen() {
        val minimized = sample.copy(layout = sample.layout.copy(minimized = id("w")))
        val text = ScreenCodec.encode(minimized)
        assertEquals(minimized, ok(text))
        // An older build ignores the field and shows the window in its place: every arrangement still has it.
        val older = ScreenCodec.encodeToElement(minimized).jsonObject
        val layout = JsonObject(older.getValue("layout").jsonObject - "minimized")
        assertEquals(sample, ok(JsonObject(older + ("layout" to layout)).toString()))
        assertFalse("nothing is written when no window is", ScreenCodec.encode(sample).contains("minimized"))
    }

    @Test
    fun theSchemaVersionIsAlwaysWritten() {
        val element = ScreenCodec.encodeToElement(doc(listOf(pane("a", tile("clock"))), leaf("a")))
        assertEquals(JsonPrimitive(1), element.jsonObject["schemaVersion"])
    }

    @Test
    fun unknownFieldsAreIgnored() {
        val element = ScreenCodec.encodeToElement(sample).jsonObject
        val withExtras = JsonObject(
            element + ("futureOption" to JsonPrimitive(true)) + ("layout" to JsonObject(
                element.getValue("layout").jsonObject + ("hint" to JsonPrimitive("x"))
            ))
        )
        assertEquals(sample, ok(withExtras.toString()))
    }

    @Test
    fun aNewerSchemaIsRefusedWithASentenceSayingToUpdate() {
        val newer = JsonObject(ScreenCodec.encodeToElement(sample).jsonObject + ("schemaVersion" to JsonPrimitive(2)))
        assertEquals("This layout is from a newer version of the app. Update the app to open it.", invalid(newer.toString()))
    }

    @Test
    fun aDocumentWithoutSchemaVersionOrNotJsonIsRefused() {
        assertEquals("This isn't a layout file.", invalid("""{"revision":1}"""))
        assertEquals("This isn't a layout file.", invalid("{not json"))
        assertEquals("This isn't a layout file.", invalid("[1,2]"))
    }

    @Test
    fun anUnknownPaneKindIsRefusedNotGuessed() {
        val text = ScreenCodec.encode(sample).replace("\"kind\":\"widget\"", "\"kind\":\"hologram\"")
        assertTrue(ScreenCodec.decode(text) is Parsed.Invalid)
    }

    @Test
    fun decodedDocumentsMustKeepTheRules() {
        val twoOfOneApp = doc(
            listOf(pane("a", app("org.example.music")), pane("b", app("org.example.music"))),
            row(leaf("a"), leaf("b"))
        )
        assertEquals("This layout can't be used. org.example.music can be in only one window.", invalid(ScreenCodec.encode(twoOfOneApp)))
    }

    @Test
    fun paneIdsAreStableAcrossMovesAndSerialization() {
        val moved = sample.copy(layout = sample.layout.copy(wide = sample.layout.wide.swapped(id("clock"), id("e"))))
        val back = ok(ScreenCodec.encode(moved))
        assertEquals(sample.layout.panes, back.layout.panes)
        assertEquals(listOf(id("e"), id("music"), id("w"), id("clock")), back.layout.wide.leaves())
    }

    @Test
    fun onlyEmbeddedAndSystemSplitAreIndependentApps() {
        val independent = HostingMode.entries.filter { it.presentation.isIndependentApp }
        assertEquals(listOf(HostingMode.EMBEDDED, HostingMode.SYSTEM_SPLIT), independent)
        assertFalse(PaneContent.Tile("clock").presentation.isIndependentApp)
        assertFalse(PaneContent.Widget(ComponentRef("a.b", "a.b.C")).presentation.isIndependentApp)
    }

    @Test
    fun homeBackAndTalkAreAlwaysOnTheRailWhateverIsStored() {
        val text = ScreenCodec.encode(sample)
        val items = ok(text).rail.items.map { it.id }
        assertEquals(listOf("home", "app:org.example.maps", "back", "talk"), items)
        assertFalse(text.contains("\"home\""))
    }
}
