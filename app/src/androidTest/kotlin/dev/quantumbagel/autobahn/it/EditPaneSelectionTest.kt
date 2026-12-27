// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.home.ShellIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

/** Run on the parked, onboarded default layout. Selection and cancellation must not edit the document. */
@RunWith(AndroidJUnit4::class)
class EditPaneSelectionTest {
    @Test
    fun tapSelectsWithoutReplacingAndSwapUsesOnlyTheCurrentSelection() {
        Device.launch().use { scenario ->
            val activity = Device.activity(scenario)
            Device.await("Home ready") { Device.home.ready && Device.home.document != null }
            val before = Device.home.document
            val (first, second) = Device.solved().panes
            val swap = Device.string(R.string.pane_swap)
            Device.container.controller.onIntent(ShellIntent.EnterEdit)
            Device.awaitEditTools()
            assertNull(Device.node(swap))

            Device.tapPane(activity, first.id)
            val initial = Device.awaitNode(swap)
            assertNull(Device.home.sheet)
            Device.tapPane(activity, second.id)
            Device.await("one action row moved to the new selection") {
                Device.node(swap)?.let { it != initial } == true && Device.texts().count { it == "[$swap]" } == 1
            }
            Device.tapNode(swap)
            Device.await("second window is the swap source") { Device.home.swapSource == second.id }
            Device.await("no pane controls while swapping") { Device.node(swap) == null }
            Device.tapPane(activity, second.id)
            Device.await("swap cancelled") { Device.home.swapSource == null }
            Device.awaitNode(swap)
            Device.tapPane(activity, second.id)
            Device.await("selection cleared") { Device.node(swap) == null }
            Device.tapNode(Device.string(R.string.action_done))
            Device.await("edit closed") { !Device.home.editing }
            assertEquals(before, Device.home.document)
        }
    }
}
