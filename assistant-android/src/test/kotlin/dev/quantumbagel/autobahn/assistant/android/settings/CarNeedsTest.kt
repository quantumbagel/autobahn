// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import android.Manifest
import dev.quantumbagel.autobahn.assistant.android.control.ControlReasons
import dev.quantumbagel.autobahn.assistant.android.control.ServiceLink
import dev.quantumbagel.autobahn.assistant.android.control.ServiceState
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which cards Setup has for what Android has to allow, and what a press on one leads to, whatever Android answers. */
class CarNeedsTest {
    private class Phone : AndroidSwitch {
        var on = false
        override var restricted = true
        val went = ArrayList<String>()
        override val how: Int? = null
        override fun on() = on
        override fun offer() {
            went += "offer"
        }
        var failure: Int? = null
        override fun open(): Int? {
            went += "switch"
            return failure
        }
    }

    @Test
    fun aQuestionRefusedForGoodAndASwitchAndroidHoldsBackBothLeadToAppInfoAndThenOn() {
        val phone = Phone()
        val permitted = HashSet<String>()
        val needs = CarNeeds(
            listOf(CarNeed("calls", 1, 2, permissions = listOf("contacts", "phone")), CarNeed("music", 3, 4, switch = phone)), permitted = permitted::contains,
        )
        fun steps() = needs.rows().map { it.step }
        fun press(id: String) = needs.press(id) { phone.went += "app info" }

        assertEquals(listOf(NeedStep.ASK, NeedStep.SWITCH), steps())
        permitted += "contacts"
        needs.answered(emptySet())
        assertEquals("only what is missing is asked for", listOf("phone"), needs.rows().first().missing)
        needs.answered(setOf("phone"))
        press("calls")
        permitted += "phone"
        assertEquals(NeedStep.READY, steps().first())

        press("music")
        needs.returned()
        assertEquals("Android offers to allow it only after a try", NeedStep.RESTRICTED, steps().last())
        press("music")
        needs.returned()
        assertEquals(NeedStep.SWITCH, steps().last())
        press("music")
        phone.on = true
        needs.returned()
        assertEquals(listOf(NeedStep.READY, NeedStep.READY), steps())
        assertEquals(listOf("app info", "switch", "app info", "switch"), phone.went)
        phone.on = false
        assertEquals("revoking a working grant is a fresh choice", NeedStep.SWITCH, steps().last())
    }

    @Test
    fun anUpgradeStillAsksForBothLocationsAfterAnApproximateAnswerOrADowngrade() {
        val coarse = Manifest.permission.ACCESS_COARSE_LOCATION
        val fine = Manifest.permission.ACCESS_FINE_LOCATION
        val pair = listOf(coarse, fine)
        val allowed = mutableSetOf(coarse)
        val needs = CarNeeds(listOf(CarNeed("location", 1, 2, pair)), permitted = allowed::contains)
        fun row() = needs.rows().single()

        assertTrue(row().upgradingLocation)
        assertEquals(pair, row().request)
        needs.answered(setOf(fine))
        assertEquals(NeedStep.REFUSED, row().step)
        allowed += fine
        assertEquals(NeedStep.READY, row().step)
        allowed -= fine
        assertEquals(NeedStep.ASK, row().step)
        assertEquals(pair, row().request)
    }

    @Test
    fun aMissingSettingsActivityDoesNotCountAsAVisitOrHideRecoveryInstructions() {
        val phone = Phone().apply { failure = 42 }
        val needs = CarNeeds(listOf(CarNeed("notifications", 1, 2, switch = phone))) { false }
        needs.press("notifications") { error("no visit yet") }
        needs.returned()
        assertEquals(NeedStep.SWITCH to 42, needs.rows().single().let { it.step to it.openFailure })
        phone.failure = null
        needs.press("notifications") { error("retry the switch") }
        phone.on = true
        needs.returned()
        assertEquals(NeedStep.READY to null, needs.rows().single().let { it.step to it.openFailure })
    }

    @Test
    fun whatNothingUsesHasNoCard() {
        var assistant = false
        val phone = Phone()
        val needs = CarNeeds(
            listOf(CarNeed("calls", 1, 2, listOf("phone")) { it }, CarNeed("music", 3, 4, switch = Phone()), CarNeed("apps", 5, 6, switch = phone) { it }), { assistant },
        ) { false }
        fun cards() = needs.rows().map { it.need.id }
        needs.offer()
        assertEquals("the assistant is off, and nothing else calls", listOf("music") to emptyList<String>(), cards() to phone.went)
        assistant = true
        assertEquals(listOf("calls", "music", "apps"), cards())
        // Android takes a moment to list a switch, so it is there before anybody presses, and it isn't asked again and again.
        repeat(2) { needs.offer() }
        assertEquals(listOf("offer"), phone.went)
    }

    @Test
    fun aCopyFromAStoreIsSentToTheSwitchAgain() {
        val phone = Phone().apply { restricted = false }
        val needs = CarNeeds(listOf(CarNeed("music", 3, 4, switch = phone))) { false }
        needs.press("music") { error("nothing to allow there") }
        needs.returned()
        assertEquals(NeedStep.SWITCH, needs.rows().single().step)
    }

    /** What an update of Autobahn can leave behind: the switch in Android's settings is on, and nothing is connected. */
    @Test
    fun aServiceThatIsOnWithoutBeingConnectedIsNoServiceThatIsOff() = runTest {
        var listed = false
        var connected = false
        val link = ServiceLink({ listed }, { connected }) { testScheduler.currentTime }
        val phone = object : AndroidSwitch {
            override fun on() = link.state() != ServiceState.OFF
            override fun open(): Int? = null
            override val how: Int? = null
            override val restricted = true
            override val stuck get() = link.state() == ServiceState.STUCK
        }
        val needs = CarNeeds(listOf(CarNeed("apps", 3, 4, switch = phone))) { false }
        fun step() = needs.rows().single().step
        assertEquals(NeedStep.SWITCH, step())
        assertEquals(ControlReasons.SERVICE_NOT_ENABLED, link.missing())
        assertFalse("off is for the person to change", link.mend { error("not to be turned on") })

        listed = true
        assertEquals("Android has a moment for it", NeedStep.READY to ServiceState.CONNECTING, step() to link.state())
        var tries = 0
        assertFalse(link.mend { tries++; false })
        assertEquals(1, tries)
        assertEquals(NeedStep.STUCK, step())
        assertEquals(ServiceLink.NOT_CONNECTED, link.missing())
        assertTrue(link.mend { connected = true; true })
        assertEquals(NeedStep.READY, step())
    }
}
