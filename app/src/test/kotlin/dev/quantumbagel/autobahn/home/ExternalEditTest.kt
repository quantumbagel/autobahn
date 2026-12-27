// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.core.edit.EditOp
import dev.quantumbagel.autobahn.core.edit.EditRequest
import dev.quantumbagel.autobahn.core.edit.EditResult
import dev.quantumbagel.autobahn.core.edit.EditSource
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Edits that do not come through Home's intents (the assistant, an automation) reach Home through `:core`'s flows. */
class ExternalEditTest {
    @Test
    fun anEditSubmittedStraightToTheEditorAppearsInHomesState() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        val editor = f.controller.editor!!
        val pane = PaneId("p1")
        assertTrue(f.state.document!!.layout.content(pane) !is PaneContent.Empty)

        // As the assistant does it: on the editor's dispatcher, not through HomeController.onIntent.
        backgroundScope.launch(f.controller.editorDispatcher) {
            val r = editor.submit(
                EditRequest(
                    "voice-1",
                    EditSource.VOICE,
                    editor.live.revision,
                    EditOp.ReplaceContent(pane, PaneContent.Empty)
                ),
            )
            assertTrue(r is EditResult.Committed)
        }
        runCurrent()
        assertEquals(PaneContent.Empty, f.state.document!!.layout.content(pane))
        assertFalse(f.state.unsaved)
        assertTrue(f.state.undoAvailable)
    }

    @Test
    fun aTemporaryEditByAnotherSourceIsShownAsUnsaved() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        val editor = f.controller.editor!!
        backgroundScope.launch(f.controller.editorDispatcher) {
            editor.submit(
                EditRequest(
                    "auto-1", EditSource.AUTOMATION, editor.live.revision,
                    EditOp.ReplaceContent(PaneId("p2"), PaneContent.Empty), temporary = true,
                ),
            )
        }
        runCurrent()
        assertEquals(PaneContent.Empty, f.state.document!!.layout.content(PaneId("p2")))
        assertTrue(f.state.unsaved)
    }
}
