// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.live

import dev.quantumbagel.autobahn.assistant.prompt.HereAndNow
import dev.quantumbagel.autobahn.assistant.prompt.PromptBuilder
import dev.quantumbagel.autobahn.assistant.provider.Verbosity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime
import java.util.Locale

class LiveInstructionTest {
    @Test
    fun `Live knows the date, the time zone, the language and the reply length the person chose`() {
        val now = HereAndNow(ZonedDateTime.parse("2026-12-24T08:05:00+01:00[Europe/Berlin]"), Locale.GERMANY)
        for (v in Verbosity.entries) {
            val text = liveInstruction(now, v)
            assertTrue(text, text.contains(PromptBuilder.length(v)))
            assertTrue(text, text.contains("Thursday, 2026-12-24, 08:05 in the time zone Europe/Berlin"))
            assertTrue(text, text.contains("German (de-DE)"))
            assertTrue(text, text.contains("Speak the language the person speaks"))
            assertFalse("length is a setting", text.contains("briefly"))
        }
    }

    @Test
    fun `workflow requests are delegated once and cancelling a recording is not cancelling a task`() {
        val now = HereAndNow(ZonedDateTime.parse("2026-12-24T08:05:00+01:00[Europe/Berlin]"), Locale.GERMANY)
        for (duplex in listOf(false, true)) {
            val text = liveInstruction(now, Verbosity.NORMAL, duplex).replace('\n', ' ')
            val rule = text.substringAfter("Call $DELEGATE exactly once, and no direct control, when", "")
                .substringBefore("Use $CANCEL if")
            for (request in listOf(
                "remember the last workflow", "record a workflow", "start, finish or cancel recording",
                "list, run or forget workflows", "\"run NAME with ...\"", "saved layout or shortcut",
                "handles approvals", "\"Cancel recording\" goes to $DELEGATE, not $CANCEL.",
            )) assertTrue("$request: $rule", rule.contains(request))
        }
    }
}
