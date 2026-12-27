// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.banners.BannerDetail
import dev.quantumbagel.autobahn.banners.BannerTarget
import dev.quantumbagel.autobahn.banners.HearingProblem
import dev.quantumbagel.autobahn.banners.HomeBanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertChoicesTest {
    private fun message(
        phone: BannerDetail, car: BannerDetail, sender: String? = "Sam", canReply: Boolean = true,
    ) = HomeBanner(
        "com.example.chat", "Sam: hello", category = null, open = null, canReply = canReply, sender = sender,
        onPhone = phone, onCar = car,
    )

    @Test
    fun aReplyIsOfferedOnlyWhereTheDisplaySaysWhoOrWhat() {
        val onThePhone = message(phone = BannerDetail.TEXT, car = BannerDetail.APP)
        assertTrue(onThePhone.answerable(car = false))
        assertFalse("the car shows only the app", onThePhone.answerable(car = true))

        val onTheCar = message(phone = BannerDetail.APP, car = BannerDetail.TEXT)
        assertFalse("the phone shows only the app", onTheCar.answerable(car = false))
        assertTrue(onTheCar.answerable(car = true))

        assertTrue("the sender is enough", message(BannerDetail.TEXT, BannerDetail.SENDER).answerable(car = true))
        assertFalse("nobody is named", message(BannerDetail.TEXT, BannerDetail.SENDER, sender = null).answerable(car = true))
        assertFalse(message(BannerDetail.TEXT, BannerDetail.TEXT, canReply = false).answerable(car = true))
    }

    @Test
    fun aTapOpensOnTheDisplayThatWasTapped() {
        assertEquals(BannerTarget.PHONE, tapTarget(car = false, appsOnCar = true))
        assertEquals(BannerTarget.AUTO, tapTarget(car = false, appsOnCar = false))
        assertEquals(BannerTarget.AUTO, tapTarget(car = true, appsOnCar = true))
    }

    @Test
    fun onlyChoicesThatDifferAreOffered() {
        fun choices(car: Boolean, appsOnCar: Boolean = car, windowsOn: Boolean = true, hasWindow: Boolean = false) =
            openChoices(car, appsOnCar, windowsOn, hasWindow)

        val sides = listOf(OpenChoice.LEFT, OpenChoice.RIGHT, OpenChoice.FULLSCREEN, OpenChoice.PHONE)
        assertEquals(sides, choices(car = true))
        assertEquals(sides, choices(car = false))
        assertEquals(listOf(OpenChoice.ITS_WINDOW, OpenChoice.ON_PHONE), choices(car = true, hasWindow = true))
        assertEquals(listOf(OpenChoice.ITS_WINDOW, OpenChoice.OUTSIDE), choices(car = false, hasWindow = true))
        assertEquals(listOf(OpenChoice.OUTSIDE), choices(car = false, windowsOn = false))
        for (hasWindow in listOf(true, false)) {
            assertEquals(
                "from the phone the car display is a choice of its own", listOf(OpenChoice.ON_PHONE, OpenChoice.ON_CAR),
                choices(car = false, appsOnCar = true, hasWindow = hasWindow),
            )
        }
    }

    @Test
    fun oneRoadItemAtATimeAndTheTurnNeverCoversAPanel() {
        assertEquals(RoadItem.CALL, roadItem(call = true, question = true, turn = true, panel = true))
        assertEquals(RoadItem.ROUTE, roadItem(call = false, question = true, turn = true, panel = true))
        assertEquals(RoadItem.TURN, roadItem(call = false, question = false, turn = true, panel = false))
        assertNull(roadItem(call = false, question = false, turn = true, panel = true))
        assertNull(roadItem(call = false, question = false, turn = false, panel = false))
    }

    @Test
    fun theMicrophoneIsNotOfferedAgainWhereItCannotWork() {
        val lasting = HearingProblem.entries.filter { it.lasting }
        assertEquals(listOf(HearingProblem.NO_RECOGNIZER, HearingProblem.NEEDS_ANDROID_13), lasting)
    }

    @Test
    fun anEmptyListSaysWhereToTurnBannersOnFromEachDisplay() {
        assertEquals(R.string.control_center_banners_setup, BannerAvailability.OFF.hint(car = false))
        assertEquals(R.string.control_center_banners_setup_car, BannerAvailability.OFF.hint(car = true))
        assertEquals(R.string.control_center_banners_permission_car, BannerAvailability.NEEDS_ACCESS.hint(car = true))
        assertEquals(R.string.home_banner_empty, BannerAvailability.READY.hint(car = true))
    }
}
