// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.guest

import dev.quantumbagel.autobahn.banners.BannerTarget
import dev.quantumbagel.autobahn.windows.pane.PaneState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GuestRouterTest {
    private val pkg = "example.mail"
    private val interactive = PaneState.Interactive(9, "$pkg/.Inbox")
    private var dest = Destination(windowsOn = true, onCar = true, display = null, reserved = false, keepAlive = false)
    private var time = 0L
    private var allowed = true
    private var granted = true
    private val sends = mutableListOf<Int>()
    private val launches = mutableListOf<String>()
    private val router = GuestRouter(
        now = { time }, allowed = { allowed && (!it || granted) }, destination = { dest }, phone = launches::add,
    )
    private val current get() = checkNotNull(router.state.value)

    private fun notification(target: BannerTarget = BannerTarget.AUTO) {
        router.launch(pkg, "Mail", target, sends::add)
    }

    @Test
    fun newerClaimForSameAppReusesAttemptButNotCallback() {
        router.launch(pkg, "Mail", BannerTarget.LEFT) { error("superseded") }
        val old = current
        notification(BannerTarget.RIGHT)
        assertEquals(old.generation, current.generation)
        router.refresh(old, interactive)
        router.close(old.claim, retain = false)
        assertTrue(sends.isEmpty())
        router.refresh(current, interactive)
        assertEquals(listOf(9), sends)
        assertEquals(Stage.LIVE, current.stage)
    }

    @Test
    fun tryAgainStartsAFailedWindowAnewButNeverRepeatsANotification() {
        router.launch(pkg, "Mail", BannerTarget.LEFT, null)
        val first = current
        router.refresh(first, PaneState.Failed("no picture"))
        assertEquals(Stage.OFFER_PHONE, current.stage)
        router.retry(first)
        assertEquals("an old window's button does nothing", Stage.OFFER_PHONE, current.stage)
        router.retry(current)
        assertEquals(Stage.STARTING, current.stage)
        assertNotEquals("a new attempt", first.generation, current.generation)
        assertEquals(BannerTarget.LEFT, current.target)
        router.retry(current)
        assertEquals(Stage.STARTING, current.stage)

        notification()
        router.refresh(current, PaneState.Failed("no picture"))
        val failed = current
        router.retry(failed)
        assertEquals(failed, current)
    }

    @Test
    fun aWindowPutAwayToBeKeptWaitsForTheDashboardAndAnyOtherGoes() {
        dest = dest.copy(keepAlive = true)
        router.launch(pkg, "Mail", BannerTarget.AUTO, null)
        router.refresh(current, interactive)
        assertFalse("it was in front, not put away", router.leave())
        assertNull(router.state.value)

        router.launch(pkg, "Mail", BannerTarget.AUTO, null)
        router.refresh(current, interactive)
        router.close(current.claim, retain = true)
        val put = current
        assertEquals(mapOf(GUEST_PANE to put.generation), put.pane())
        assertTrue(router.leave())
        assertEquals(put, current)
        dest = dest.copy(keepAlive = false)
        assertFalse(router.leave())
        assertNull(router.state.value)
        assertFalse("nothing to wait for", router.leave())
    }

    @Test
    fun anAppThatMayNotBeShownGoesOnThePhoneWithoutRepeatingItsNotification() {
        notification()
        router.refresh(current, interactive)
        assertEquals(listOf(9), sends)
        val live = current
        router.leaveToPhone(live)
        assertEquals(listOf(pkg), launches)
        assertEquals("the notification's action is spent", listOf(9), sends)
        assertNull(router.state.value)
        router.leaveToPhone(live)
        assertEquals(1, launches.size)
    }

    @Test
    fun modeLossDuringStartupOffersPhoneAndIgnoresLateDisplay() {
        notification()
        val starting = current
        dest = dest.copy(windowsOn = false)
        router.refresh(starting, interactive)
        assertEquals(Stage.OFFER_PHONE, current.stage)
        dest = dest.copy(windowsOn = true)
        router.refresh(starting, interactive)
        assertTrue(sends.isEmpty())
        router.openPhone(current)
        assertEquals(listOf(0), sends)
    }

    @Test
    fun dashboardWinsOverEveryWindowPreferenceButNotPhone() {
        dest = dest.copy(reserved = true, display = 7)
        for (target in BannerTarget.entries) {
            notification(target)
            assertFalse(router.active.value)
            assertNull(router.state.value)
        }
        assertEquals(listOf(7, 7, 7, 7, 0), sends)
        router.launch(pkg, "Mail", BannerTarget.RIGHT, null)
        assertNull(router.state.value)
        assertTrue(launches.isEmpty())
    }

    @Test
    fun unconfirmedDashboardNeverStartsAnotherPaneOrTrustsGuestEvents() {
        dest = dest.copy(reserved = true)
        notification()
        assertEquals(Stage.WAITING, current.stage)
        assertFalse(current.hosted)
        router.refresh(current, interactive)
        assertTrue(sends.isEmpty())
        dest = dest.copy(display = 6)
        router.refresh(current, null)
        assertEquals(listOf(6), sends)
        assertNull(router.state.value)
    }

    @Test
    fun dashboardAppearingDuringStartupTakesPrecedence() {
        notification()
        val starting = current
        dest = dest.copy(reserved = true, display = 8)
        router.refresh(starting, interactive)
        router.refresh(starting, interactive)
        assertEquals(listOf(8), sends)
        assertNull(router.state.value)
    }

    @Test
    fun onlyConfirmedInteractivePackageOnPositiveDisplayCanConsume() {
        notification(BannerTarget.LEFT)
        val start = current
        assertTrue(router.active.value)
        assertEquals(BannerTarget.LEFT, start.target)
        for (state in listOf(
            PaneState.Attached(9), PaneState.FrameSeen(9), PaneState.AppConfirmed(9, "$pkg/.Inbox"),
            PaneState.Settling(9, "$pkg/.Inbox"), interactive.copy(component = "example.mailbox/.Inbox"),
            interactive.copy(displayId = 0), interactive.copy(displayId = -1),
        )) router.refresh(start, state)
        assertTrue(sends.isEmpty())
        router.refresh(start, interactive)
        router.refresh(start, interactive)
        router.refresh(current, interactive)
        assertEquals(Stage.LIVE, current.stage)
        assertEquals(listOf(9), sends)
        router.refresh(current, PaneState.Failed("lost"))
        router.openPhone(current)
        assertEquals(Stage.FAILED, current.stage)
        assertEquals(listOf(9), sends)
    }

    @Test
    fun failureBeforeConfirmationOffersOneExplicitPhoneAttempt() {
        notification()
        val start = current
        router.refresh(start, PaneState.Failed("refused"))
        val fallback = current
        assertEquals(Stage.OFFER_PHONE, fallback.stage)
        assertTrue(sends.isEmpty())
        router.refresh(start, interactive)
        router.openPhone(fallback)
        router.openPhone(fallback)
        assertEquals(listOf(0), sends)
        assertTrue(launches.isEmpty())
    }

    @Test
    fun timeoutLeavesTimeToChoosePhoneButExpiryCannotTurnIntoQuickLaunch() {
        notification()
        time = 12_000L
        router.refresh(current, interactive)
        assertEquals(Stage.OFFER_PHONE, current.stage)
        time = 30_000L
        router.openPhone(current)
        assertEquals(Stage.FAILED, current.stage)
        assertTrue(sends.isEmpty())
        assertTrue(launches.isEmpty())
    }

    @Test
    fun windowsOffRequiresConsentOnCarAndUsesDefaultDisplayOnPhone() {
        dest = dest.copy(windowsOn = false)
        notification()
        assertEquals(Stage.OFFER_PHONE, current.stage)
        assertTrue(sends.isEmpty())
        router.openPhone(current)
        dest = dest.copy(onCar = false)
        notification()
        assertEquals(listOf(0, 0), sends)
        router.launch(pkg, "Mail", BannerTarget.AUTO, null)
        assertEquals(listOf(pkg), launches)
    }

    @Test
    fun revokedGrantOrPolicyDropsPendingAndHiddenWindows() {
        notification()
        granted = false
        router.refresh(current, interactive)
        assertNull(router.state.value)
        dest = dest.copy(keepAlive = true)
        router.launch(pkg, "Mail", BannerTarget.RIGHT, null)
        router.refresh(current, interactive)
        router.close(current.claim, retain = true)
        assertEquals(Stage.HIDDEN, current.stage)
        allowed = false
        router.refresh(current, interactive)
        assertNull(router.state.value)
        router.launch(pkg, "Mail", BannerTarget.PHONE, null)
        assertTrue(sends.isEmpty())
        assertTrue(launches.isEmpty())
    }

    @Test
    fun gateIsReadAgainAfterDestinationResolutionAndBeforeFallback() {
        var checks = 0
        val changing = GuestRouter({ time }, { ++checks < 3 }, { dest.copy(display = 5) }, launches::add)
        changing.launch(pkg, "Mail", BannerTarget.AUTO, sends::add)
        assertNull(changing.state.value)
        notification()
        router.unavailable(current)
        allowed = false
        router.openPhone(current)
        assertNull(router.state.value)
        assertTrue(sends.isEmpty())
    }

    @Test
    fun cancelledOrReplacedClaimsCannotSendOrDismissTheNextWindow() {
        notification()
        val old = current
        old.claim.cancelled = true
        router.refresh(old, interactive)
        router.launch("example.music", "Music", BannerTarget.FULLSCREEN, sends::add)
        val next = current
        assertNotEquals(old.generation, next.generation)
        router.close(old.claim, retain = true)
        router.refresh(old, interactive)
        assertTrue(current.expanded)
        router.toggle(next)
        assertFalse(current.expanded)
        assertEquals(next.generation, current.generation)
        router.reset()
        router.refresh(next, PaneState.Interactive(7, "example.music/.Player"))
        assertTrue(sends.isEmpty())
        assertFalse(router.active.value)
    }

    @Test
    fun keepAliveReusesOnlyThatGenerationAndResetForgetsIt() {
        dest = dest.copy(keepAlive = true)
        notification()
        router.refresh(current, interactive)
        val live = current
        router.close(live.claim, retain = true)
        assertFalse(router.active.value)
        notification(BannerTarget.RIGHT)
        assertEquals(live.generation, current.generation)
        router.refresh(current, interactive)
        assertEquals(listOf(9, 9), sends)
        router.close(current.claim, retain = true)
        router.reset()
        notification()
        assertNotEquals(live.generation, current.generation)
        router.close(current.claim, retain = true)
        assertNull(router.state.value)
    }

    @Test
    fun falseOrThrowingCallbackIsFinalEvenWhenReentrant() {
        for (throws in listOf(false, true)) {
            router.launch(pkg, "Mail", BannerTarget.RIGHT) { display ->
                sends.add(display)
                router.refresh(current, interactive)
                if (throws) throw SecurityException()
                false
            }
            router.refresh(current, interactive)
            assertEquals(Stage.FAILED, current.stage)
            router.openPhone(current)
        }
        assertEquals(listOf(9, 9), sends)
        assertTrue(launches.isEmpty())
    }
}
