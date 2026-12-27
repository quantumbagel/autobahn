// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import dev.quantumbagel.autobahn.windows.pane.PictureRules.Next
import org.junit.Assert.assertEquals
import org.junit.Test

/** A dark picture only raises the question. A dark app keeps working. */
class PictureRulesTest {
    private val rules = PictureRules()

    private fun look(at: Long, variance: Double = 0.0, luma: Double = 0.0, onTop: Boolean = true) =
        rules.next(variance, luma, waited = at, appOnTop = onTop, now = 1_000 + at)

    @Test
    fun anyPictureWithSomethingInItIsTheFirstFrameAtOnce() {
        assertEquals(Next.WAIT, look(100))
        assertEquals(Next.FIRST_FRAME, look(200, variance = 40.0, luma = 2.0))
        assertEquals(Next.SOMETHING, look(3_200, variance = 40.0))
    }

    @Test
    fun aPlainLightScreenIsAcceptedAfterAWhileWithoutAsking() {
        assertEquals(Next.WAIT, look(2_900, luma = 250.0))
        assertEquals("the app isn't there yet", Next.WAIT, look(3_100, luma = 250.0, onTop = false))
        assertEquals(Next.FIRST_FRAME, look(3_200, luma = 250.0))
        assertEquals("nothing is hidden from it later either", Next.SOMETHING, look(6_200, luma = 250.0))
    }

    @Test
    fun aDarkAppIsAskedAboutOnceAndCountsWhenNobodySaysOtherwise() {
        assertEquals(Next.WAIT, look(2_900))
        assertEquals(Next.ASK, look(3_100))
        assertEquals(Next.WAIT, look(3_200))
        assertEquals("no answer: the older companion rule", Next.FIRST_FRAME, look(3_100 + PictureRules.ANSWER_MS))
        assertEquals("not asked again right away", Next.WAIT, look(9_000))
    }

    @Test
    fun anAnswerIsAPictureOfItsOwn() {
        look(3_100)
        rules.answered()
        assertEquals(Next.WAIT, look(3_200))
        assertEquals("it can become secure later", Next.ASK, look(3_100 + PictureRules.ASK_AGAIN_MS))
    }

    @Test
    fun goingDarkLaterIsAskedAboutEachTimeItHappens() {
        look(200, variance = 40.0)
        assertEquals(Next.ASK, look(3_200))
        assertEquals(Next.WAIT, look(6_200))
        assertEquals(Next.SOMETHING, look(9_200, variance = 40.0))
        assertEquals(Next.ASK, look(12_200))
    }

    @Test
    fun aNewStartForgetsTheLastOne() {
        look(200, variance = 40.0)
        rules.restart()
        assertEquals(Next.WAIT, look(100))
        assertEquals(Next.ASK, look(3_100))
    }

    @Test
    fun meanLumaTellsBlackFromADarkGround() {
        assertEquals(0.0, PixelStats.meanLuma(IntArray(4) { 0xff000000.toInt() }), 0.0)
        assertEquals(0.0, PixelStats.meanLuma(IntArray(0)), 0.0)
        assertEquals(18.0, PixelStats.meanLuma(IntArray(4) { 0xff121212.toInt() }), 0.01)
    }
}
