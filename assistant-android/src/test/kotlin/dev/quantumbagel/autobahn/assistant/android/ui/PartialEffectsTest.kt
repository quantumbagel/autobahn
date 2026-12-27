// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.audio.AudioProblem
import dev.quantumbagel.autobahn.assistant.provider.FailureKind
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.session.TurnFailure
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** A 429 after something was already changed: Talk says that the changes remain and does not offer to try again. */
class PartialEffectsTest {
    private val changed = TurnFailure(FailureKind.RATE_LIMITED, 429, changedBeforeFailure = true)
    private val unchanged = TurnFailure(FailureKind.RATE_LIMITED, 429)
    private val summary = "Swapped the two windows."

    private fun finished(failure: TurnFailure, reply: String = ""): TalkUiState = TalkReducer.turnFinished(
        TalkReducer.youSaid(TalkUiState(availability = TalkAvailability.READY), "Run Workbench", InputMode.TYPED),
        TurnOutcome(
            1, 1, InputMode.TYPED, TurnStatus.PROVIDER_FAILED, reply, emptyList(), emptyList(), failure = failure,
        ),
        null,
    )

    private fun reply(s: TalkUiState) = s.entries.last() as ConversationEntry.Reply

    @Test
    fun `a rate limit after a change says the changes remain and offers nothing`() {
        assertEquals(R.string.assistant_failure_rate_limited_changed, failureText(changed))
        assertEquals(TalkAction.NONE, failureAction(changed))
    }

    @Test
    fun `a rate limit without a change keeps its words and Try again`() {
        assertEquals(R.string.assistant_failure_rate_limited, failureText(unchanged))
        assertEquals(TalkAction.TRY_AGAIN, failureAction(unchanged))
    }

    @Test
    fun `every other failure keeps its words and action, changed or not`() {
        for (kind in FailureKind.entries - FailureKind.RATE_LIMITED) for (before in listOf(false, true)) {
            val failure = TurnFailure(kind, changedBeforeFailure = before)
            assertEquals("$kind $before", failureText(kind), failureText(failure))
            assertEquals("$kind $before", failureAction(kind), failureAction(failure))
        }
    }

    @Test
    fun `the summary, the status and the typed failure reach the surface as they are`() {
        val s = finished(changed, summary)
        assertEquals(summary, reply(s).text)
        assertEquals(TurnStatus.PROVIDER_FAILED, reply(s).status)
        assertEquals(changed, reply(s).failure)
        assertEquals(changed, s.failure)
        assertFalse(s.busy)
        assertNull("the next turn clears it", TalkReducer.youSaid(s, "hello", InputMode.TYPED).failure)
    }

    @Test
    fun `the car says it once, also when the problem line cannot`() {
        val s = finished(changed, summary)
        assertFalse("the problem line says it", carSaysStatus(s, reply(s)))
        assertTrue("Live cleared the failure", carSaysStatus(s.copy(failure = null), reply(s)))
        assertTrue("a notice is shown instead", carSaysStatus(s.copy(notice = TalkNotice.LIVE_CONNECTION), reply(s)))
        assertTrue("a problem is shown instead", carSaysStatus(s.copy(micProblem = AudioProblem.FOCUS_LOST), reply(s)))
    }

    @Test
    fun `the car leaves any other failure to the problem line and says other ends of a turn`() {
        val s = finished(unchanged)
        for (state in listOf(s, s.copy(failure = null), s.copy(notice = TalkNotice.LIVE_CONNECTION))) {
            assertFalse(carSaysStatus(state, reply(state)))
        }
        assertTrue(carSaysStatus(s, reply(s).copy(status = TurnStatus.PARTIAL, failure = null)))
    }

    /** No Compose test harness on the JVM (see [CarTalkSurfaceTest]): the source shows that the whole failure is used. */
    @Test
    fun `the surfaces choose words and action from the whole failure`() {
        val source = File("src/main/kotlin/dev/quantumbagel/autobahn/assistant/android/ui/TalkSurface.kt").readText()
        assertTrue(source.contains("stringResource(failureText(failure)) to failureAction(failure)"))
        assertTrue(source.contains("failureText(it) } ?: R.string.assistant_status_provider_failed"))
        assertTrue(source.contains("if (carSaysStatus(state, r)) statusText(r.status, r.failure)"))
    }

    @Test
    fun `the sentence says what remains first and never asks to try again`() {
        val strings = File("src/main/res/values/strings_partial_effects.xml").readText()
        val sentence = strings.substringAfter("name=\"assistant_failure_rate_limited_changed\">").substringBefore("</string>")
        assertTrue(sentence, sentence.startsWith("Changes already made stay in place."))
        assertFalse(sentence, sentence.contains("again", ignoreCase = true))
        assertFalse(sentence, sentence.contains("retry", ignoreCase = true))
    }
}
