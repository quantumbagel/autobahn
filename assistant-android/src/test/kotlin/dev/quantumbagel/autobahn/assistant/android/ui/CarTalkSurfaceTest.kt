// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The car picture's Talk surface showed a text field at Park, though the car display has no keyboard
 * Autobahn handles. This module has no Compose test harness on the JVM, so the check reads the composable's source:
 * the car surface must never call the text field; the phone's surface still does.
 */
class CarTalkSurfaceTest {
    private val source =
        File("src/main/kotlin/dev/quantumbagel/autobahn/assistant/android/ui/TalkSurface.kt").readText()

    private fun body(function: String): String {
        val start = source.indexOf("fun $function(")
        assertTrue("$function not found", start >= 0)
        val next = source.indexOf("\n@Composable", start)
        return if (next < 0) source.substring(start) else source.substring(start, next)
    }

    /** Decided 2026-12-23: nothing is shortened for driving. Every result and the whole reply can be reached. */
    @Test
    fun theCarSurfaceCutsNeitherTheReplyNorTheResults() {
        val car = body("CompactTalkSurface")
        assertTrue("it scrolls", car.contains("verticalScroll("))
        assertFalse("the reply has no line limit", car.contains("maxLines"))
        val results = source.substring(source.indexOf("fun Results("), source.indexOf("fun ResultRowView("))
        assertFalse(results, results.contains(".take("))
        assertTrue(results.contains("g.rows.forEach"))
    }

    @Test
    fun theCarSurfaceNeverOffersATextFieldAndThePhoneSurfaceStillDoes() {
        val car = body("CompactTalkSurface")
        assertFalse("CompactTalkSurface calls TypedInput", car.contains("TypedInput("))
        assertFalse("CompactTalkSurface has a text field", car.contains("TextField("))
        assertTrue(body("TalkSurface").contains("TypedInput("))
    }
}
