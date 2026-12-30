// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/** What a press on a row of "Ready for the car" leads to, whatever Android answers. */
class CarNeedsTest {
    private class Phone : AndroidSwitch {
        var on = false
        override var restricted = true
        val went = ArrayList<String>()
        override fun on() = on
        override fun open() {
            went += "switch"
        }
    }

    @Test
    fun aQuestionRefusedForGoodAndASwitchAndroidHoldsBackBothLeadToAppInfoAndThenOn() {
        val phone = Phone()
        val permitted = HashSet<String>()
        val needs = CarNeeds(
            listOf(CarNeed("calls", 1, 2, permissions = listOf("contacts", "phone")), CarNeed("music", 3, 4, switch = phone)), permitted::contains,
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
    }

    @Test
    fun aCopyFromAStoreIsSentToTheSwitchAgain() {
        val phone = Phone().apply { restricted = false }
        val needs = CarNeeds(listOf(CarNeed("music", 3, 4, switch = phone))) { false }
        needs.press("music") { error("nothing to allow there") }
        needs.returned()
        assertEquals(NeedStep.SWITCH, needs.rows().single().step)
    }
}
