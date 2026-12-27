// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.guest

import dev.quantumbagel.autobahn.banners.BannerSlot
import dev.quantumbagel.autobahn.banners.BannerTarget
import dev.quantumbagel.autobahn.windows.pane.AppLeftReason
import dev.quantumbagel.autobahn.windows.pane.PaneState
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DesktopHandoffTest {
    private val pkg = "test.messages"
    private val interactive = PaneState.Interactive(19, "$pkg/.Thread")
    private var allowed = true
    private val router = GuestRouter({ 0 }, { allowed }, { Destination(true, false, null, false, true) }) {
        error("never reconstruct a notification")
    }
    private val guest get() = requireNotNull(router.state.value)

    @Test fun realClaimFlowNoReplayOrTextInheritanceAcrossCoverAndResume() = runTest {
        val slot = BannerSlot(this)
        slot.attach(false)
        val sends = mutableListOf<Int>()
        slot.post("id", pkg, true, open = sends::add) { "fixture" }
        val claim = requireNotNull(slot.consume(slot.history.value.single(), fromHistory = true))
        assertNull(claim.preview)
        router.launch(pkg, "Messages", BannerTarget.AUTO, claim.open)
        router.refresh(guest, PaneState.FrameSeen(19))
        assertEquals(0, sends.size)
        router.refresh(guest, interactive)
        val generation = guest.generation
        for (reason in listOf(AppLeftReason.COVERED, AppLeftReason.DENIED_SURFACE)) {
            router.left(guest, reason)
            router.refresh(guest, interactive.copy(component = "test.other/.Cover"))
            assertEquals(Stage.COVERED, guest.stage)
            router.refresh(guest, interactive)
            assertEquals(Stage.LIVE, guest.stage)
            assertEquals(generation, guest.generation)
        }
        router.close(guest.claim, true)
        router.launch(pkg, "Messages", BannerTarget.AUTO, null)
        router.refresh(guest, interactive)
        assertEquals(generation, guest.generation)
        assertEquals(listOf(19), sends)
        router.left(guest, AppLeftReason.CLOSED)
        assertNull(router.state.value)
    }

    @Test fun removalDuringColdLaunchDoesNotOpenAnUnrelatedScreen() = runTest {
        val slot = BannerSlot(this)
        slot.attach(false)
        val sends = mutableListOf<Int>()
        slot.post("id", pkg, false, open = sends::add) { null }
        val claim = requireNotNull(slot.consume(slot.history.value.single()))
        router.launch(pkg, "Messages", BannerTarget.FULLSCREEN, claim.open)
        slot.remove("id")
        router.refresh(guest, interactive)
        assertEquals(Stage.FAILED, guest.stage)
        router.openPhone(guest)
        assertEquals(0, sends.size)
    }

    @Test fun hiddenOrRevokedGuestNeverBecomesACoveredInteractiveWindow() {
        router.launch(pkg, "Messages", BannerTarget.AUTO, null)
        router.refresh(guest, interactive)
        router.close(guest.claim, true)
        router.left(guest, AppLeftReason.COVERED)
        assertNull(router.state.value)
        router.launch(pkg, "Messages", BannerTarget.AUTO, null)
        router.refresh(guest, interactive)
        router.left(guest, AppLeftReason.DENIED_SURFACE)
        allowed = false
        router.refresh(guest, interactive)
        assertNull(router.state.value)
    }

    @Test fun expiredNotificationConsentCannotBeStrippedByReopeningARetainedPane() {
        var granted = true
        var retain = true
        val guestRouter = GuestRouter({ 0 }, { !it || granted },
            { Destination(true, false, null, false, retain) }) { false }
        fun current() = requireNotNull(guestRouter.state.value)
        guestRouter.launch(pkg, "Messages", BannerTarget.AUTO) { true }
        guestRouter.refresh(current(), interactive)
        val first = current().generation
        guestRouter.close(current().claim, true)
        granted = false
        guestRouter.launch(pkg, "Messages", BannerTarget.AUTO, null)
        assertEquals(first + 1, current().generation)
        guestRouter.refresh(current(), interactive)
        guestRouter.close(current().claim, true)
        retain = false
        guestRouter.launch(pkg, "Messages", BannerTarget.AUTO, null)
        assertEquals(first + 2, current().generation)
    }
}
