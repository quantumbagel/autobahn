// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.onboarding

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.mounted.OpenWay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupPlanTest {
    private val on = AccessFact(wanted = true, granted = true)
    private val off = AccessFact(wanted = false, granted = false)
    private val waiting = AccessFact(wanted = true, granted = false)
    private val done = SetupFacts(
        usesCar = true, certificate = true, carConnected = false, music = on, alerts = on,
        messages = true, calls = true, turns = true, microphone = true,
        control = on, assistantReady = true, assistantOn = true, batteryFree = true, backgroundRestricted = false,
        notifications = true, restricted = false,
    )

    private fun SetupFacts.row(item: SetupItem) = SetupPlan.rows(this).firstOrNull { it.item == item }

    @Test
    fun whenEverythingIsReadyNothingAsksForAnything() {
        val rows = SetupPlan.rows(done)
        assertEquals(SetupItem.entries, rows.map { it.item })
        assertTrue(rows.all { it.mark == SetupMark.READY })
        assertEquals(0, SetupPlan.waiting(rows))
        assertEquals("only a way to the car", listOf(SetupAction.OPEN_CAR), rows.mapNotNull { it.action })
    }

    @Test
    fun theOneBatteryProblemComesBeforeOffFeaturesAndCompletedItems() {
        val rows = SetupPlan.rows(done.copy(batteryFree = false, music = off, messages = false, calls = false))
        val sections = SetupPlan.sections(rows)
        assertEquals(listOf(SetupMark.NEEDS_YOU, SetupMark.OPTIONAL, SetupMark.READY), sections.map { it.mark })
        val visible = sections.flatMap { it.visibleCards(showCompleted = false) }
        assertEquals(listOf(SetupItem.BATTERY, SetupItem.MUSIC, SetupItem.ALERTS), visible.map { it.rows.first().item })
        assertEquals(SetupAction.ALLOW_BATTERY, visible.first().rows.single().action)
        assertEquals(R.string.setup_battery_detail, visible.first().rows.single().detail)
        assertEquals(R.string.setup_messages_detail, visible.last().rows.first { it.item == SetupItem.MESSAGES }.detail)
        assertEquals(SetupPlan.waiting(rows), sections.first().cards.size)

        val expanded = sections.flatMap { it.visibleCards(showCompleted = true) }
        assertEquals(visible, expanded.take(visible.size))
        assertEquals("nothing is lost on the cards", rows.toSet(), expanded.flatMap { it.rows }.toSet())
        assertEquals(SetupAction.OPEN_CAR, expanded.first { it.rows.first().item == SetupItem.CAR }.rows.single().action)
    }

    @Test
    fun onlyCompletedItemsCanBeHiddenEvenWhenSeveralFeaturesShareOneSwitch() {
        val rows = SetupPlan.rows(done.copy(alerts = waiting, batteryFree = false, notifications = false))
        val sections = SetupPlan.sections(rows)
        val needsYou = sections.first().visibleCards(showCompleted = false)
        assertEquals(
            listOf(SetupItem.ALERTS, SetupItem.BATTERY, SetupItem.NOTIFICATIONS), needsYou.map { it.rows.first().item },
        )
        assertEquals(SetupPlan.waiting(rows), needsYou.size)
        val card = needsYou.first()
        assertEquals("asked for once, for the whole card", SetupAction.ALERTS_SWITCH, card.access!!.action)
        assertTrue(card.rows.all { it.state == R.string.setup_on && it.action == null })
    }

    @Test
    fun emptySectionsAreOmittedAndCompletedItemsCanBeReopened() {
        val rows = SetupPlan.rows(done)
        val completed = SetupPlan.sections(rows).single()
        assertEquals(SetupMark.READY, completed.mark)
        assertTrue(completed.visibleCards(showCompleted = false).isEmpty())
        assertEquals(rows, completed.visibleCards(showCompleted = true).flatMap { it.rows })
        assertTrue(SetupPlan.sections(emptyList()).isEmpty())
    }

    @Test
    fun nothingIsRequiredOnAFreshLocalInstallAndEverythingCanBeTurnedOn() {
        val fresh = done.copy(
            usesCar = false, certificate = false, music = off, alerts = off, control = off,
            messages = false, calls = false, turns = false, microphone = false,
            assistantReady = false, assistantOn = false, batteryFree = false, notifications = false,
        )
        val rows = SetupPlan.rows(fresh)
        assertEquals(0, SetupPlan.waiting(rows))
        assertEquals(
            listOf(
                SetupItem.CAR, SetupItem.MUSIC, SetupItem.ALERTS, SetupItem.ASSISTANT, SetupItem.BATTERY,
                SetupItem.NOTIFICATIONS,
            ),
            SetupPlan.sections(rows).single().cards.map { it.rows.first().item },
        )
        assertNull("no drive to talk about", fresh.row(SetupItem.BATTERY)!!.detail)
        assertEquals(R.string.setup_battery_limited_device, fresh.row(SetupItem.BATTERY)!!.state)
        assertEquals(R.string.setup_notifications_device_detail, fresh.row(SetupItem.NOTIFICATIONS)!!.detail)
        assertNull("nobody asked for it", fresh.row(SetupItem.CONTROL))
        for (row in rows) assertNotNull("${row.item} can be turned on here", row.action)
        assertEquals(SetupAction.USE_CAR, fresh.row(SetupItem.CAR)!!.action)
    }

    @Test
    fun aCarNeedsItsCertificateAndThatAndroidLeavesItRunning() {
        val f = done.copy(certificate = false, batteryFree = false, notifications = false)
        assertEquals(SetupAction.OPEN_CAR, f.row(SetupItem.CAR)!!.action)
        assertEquals(3, SetupPlan.waiting(SetupPlan.rows(f)))
        assertEquals("not said to be missing before it was read", SetupMark.OPTIONAL, f.copy(certificate = null).row(SetupItem.CAR)!!.mark)
        assertEquals("a car that is there needs nothing", SetupMark.READY, f.copy(carConnected = true).row(SetupItem.CAR)!!.mark)
        assertEquals(SetupAction.ALLOW_BATTERY, f.row(SetupItem.BATTERY)!!.action)
        val restricted = f.copy(batteryFree = true, backgroundRestricted = true).row(SetupItem.BATTERY)!!
        assertEquals(SetupAction.ALLOW_BACKGROUND, restricted.action)
    }

    /** A tablet that stays in the car, without a car display: what it was asked to do with the power needs its share. */
    @Test
    fun openingWithThePowerNeedsNotificationsUnlessAutobahnIsTheHomeApp() {
        val f = done.copy(usesCar = false, notifications = false)
        assertEquals(SetupMark.OPTIONAL, f.row(SetupItem.NOTIFICATIONS)!!.mark)
        assertEquals(SetupMark.OPTIONAL, f.copy(openOnPower = OpenWay.BY_ITSELF).row(SetupItem.NOTIFICATIONS)!!.mark)
        val nothing = f.copy(openOnPower = OpenWay.NONE)
        assertEquals(1, SetupPlan.waiting(SetupPlan.rows(nothing)))
        assertEquals(R.string.setup_notifications_power_detail, nothing.row(SetupItem.NOTIFICATIONS)!!.detail)
        assertEquals(SetupAction.ALLOW_NOTIFICATIONS, nothing.row(SetupItem.NOTIFICATIONS)!!.action)

        val restricted = done.copy(usesCar = false, backgroundRestricted = true)
        assertEquals(SetupMark.OPTIONAL, restricted.row(SetupItem.BATTERY)!!.mark)
        assertEquals(SetupMark.NEEDS_YOU, restricted.copy(openOnPower = OpenWay.BY_ITSELF).row(SetupItem.BATTERY)!!.mark)
    }

    @Test
    fun androidsSwitchComesAfterAutobahnsOwn() {
        val f = done.copy(music = off)
        assertEquals(SetupAction.TURN_ON_MUSIC, f.row(SetupItem.MUSIC)!!.action)
        val row = f.copy(music = waiting, triedSwitch = setOf(SetupItem.MUSIC)).row(SetupItem.MUSIC)!!
        assertEquals("a store's install has no other step", SetupAction.MUSIC_SWITCH, row.action)
        assertEquals(SetupMark.NEEDS_YOU, row.mark)
    }

    /** Alerts, messages, calls and the next turn: four consents here, one access in Android, asked for once. */
    @Test
    fun androidsAccessToNotificationsIsAskedForOnceForEverythingThatReadsThem() {
        val f = done.copy(alerts = waiting)
        assertEquals(1, SetupPlan.waiting(SetupPlan.rows(f)))
        assertEquals(SetupAction.ALERTS_SWITCH, f.row(SetupItem.ALERTS)!!.action)
        for (item in listOf(SetupItem.MESSAGES, SetupItem.CALLS, SetupItem.TURNS)) {
            assertEquals("$item", R.string.setup_on, f.row(item)!!.state)
            assertEquals("$item is not done yet", SetupMark.OPTIONAL, f.row(item)!!.mark)
            assertNull("$item", f.row(item)!!.action)
        }
        // Without banners the first that is on asks, and messages have nothing to show.
        val calls = f.copy(alerts = off)
        assertEquals(SetupAction.ALERTS_SWITCH, calls.row(SetupItem.CALLS)!!.action)
        assertNull(calls.row(SetupItem.TURNS)!!.action)
        assertEquals(SetupAction.TURN_ON_MESSAGES, calls.row(SetupItem.MESSAGES)!!.action)
        assertEquals(1, SetupPlan.waiting(SetupPlan.rows(calls)))
        // The person tried it from one row; what Android blocks is said where it is asked for now.
        val blocked = f.copy(restricted = true, triedSwitch = setOf(SetupItem.TURNS))
        assertEquals(SetupAction.ALLOW_RESTRICTED, blocked.row(SetupItem.ALERTS)!!.action)
        assertEquals(1, SetupPlan.waiting(SetupPlan.rows(blocked)))

        val allowed = done.copy(calls = false)
        assertEquals("only Autobahn's own switch is left", SetupAction.TURN_ON_CALLS, allowed.row(SetupItem.CALLS)!!.action)
        assertEquals(SetupMark.OPTIONAL, allowed.row(SetupItem.CALLS)!!.mark)
    }

    @Test
    fun messagesWorkWithoutTheMicrophoneAndSayWhatIsMissing() {
        val row = done.copy(microphone = false).row(SetupItem.MESSAGES)!!
        assertEquals(SetupMark.OPTIONAL, row.mark)
        assertEquals(SetupAction.ALLOW_MICROPHONE, row.action)
        assertEquals("one thing at a time", SetupAction.TURN_ON_MESSAGES, done.copy(messages = false, microphone = false).row(SetupItem.MESSAGES)!!.action)
    }

    /** An install from a file, for each access Android restricts: the switch, App info, then the switch again. */
    @Test
    fun restrictedSettingsAreAStepOfTheirOwnWhereverTheyApply() {
        val f = done.copy(music = waiting, alerts = waiting, control = waiting, restricted = true)
        val switches = mapOf(
            SetupItem.MUSIC to SetupAction.MUSIC_SWITCH, SetupItem.ALERTS to SetupAction.ALERTS_SWITCH,
            SetupItem.CONTROL to SetupAction.CONTROL_SWITCH,
        )
        for ((item, switch) in switches) {
            assertEquals(switch, f.row(item)!!.action)
            assertEquals("Android offers it only after a try", R.string.setup_switch_restricted_detail, f.row(item)!!.detail)
            val back = f.copy(triedSwitch = setOf(item))
            assertEquals(SetupAction.ALLOW_RESTRICTED, back.row(item)!!.action)
            for (other in switches.keys - item) assertEquals("one at a time", switches[other], back.row(other)!!.action)
        }
        val granted = f.copy(music = on, triedSwitch = setOf(SetupItem.MUSIC)).row(SetupItem.MUSIC)!!
        assertEquals(SetupMark.READY, granted.mark)
        assertNull(granted.action)
    }

    /** One card, but four consents: turning one on, or Android's access, never says another is on. */
    @Test
    fun usesOfNotificationsShareACardAndKeepTheirOwnConsent() {
        fun card(f: SetupFacts) = SetupPlan.cards(SetupPlan.rows(f)).single { it.grouped }
        val none = done.copy(alerts = off, messages = false, calls = false, turns = false)
        assertEquals(SetupItem.READ_NOTIFICATIONS.toList(), card(none).rows.map { it.item })
        assertEquals(
            listOf(
                SetupAction.TURN_ON_ALERTS, SetupAction.TURN_ON_MESSAGES, SetupAction.TURN_ON_CALLS,
                SetupAction.TURN_ON_TURNS,
            ),
            card(none).rows.map { it.action },
        )
        assertTrue("each says what it shows", card(none).rows.all { it.detail != null })
        assertEquals(SetupMark.OPTIONAL, card(none).mark)
        assertNull("nothing to ask Android for yet", card(none).access)

        val calls = card(none.copy(calls = true))
        assertEquals(SetupItem.CALLS, calls.access!!.item)
        assertEquals(SetupMark.NEEDS_YOU, calls.mark)
        assertEquals(3, calls.rows.count { it.state == R.string.setup_off })

        val allowed = card(none.copy(calls = true, alerts = AccessFact(wanted = false, granted = true)))
        assertNull(allowed.access)
        assertEquals("the rest can still be turned on", SetupMark.OPTIONAL, allowed.mark)
        assertEquals(3, allowed.rows.count { it.state == R.string.setup_off })
        assertEquals(SetupMark.READY, card(done).mark)
        assertEquals(SetupAction.ALLOW_MICROPHONE, card(done.copy(microphone = false)).rows.single { it.action != null }.action)
    }
}
