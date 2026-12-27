// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Banners neither miss nor repeat. */
@OptIn(ExperimentalCoroutinesApi::class)
class BannerArrivalTest {
    private class Rig(private val test: TestScope, home: Boolean = true) {
        val slot = BannerSlot(test) { test.currentTime }
        val asked = mutableListOf<Long?>()

        init {
            if (home) slot.attach(false)
        }

        fun post(
            text: String, key: String = "sam", at: Long? = null, chat: String? = "Sam", own: Boolean = false,
            replied: Boolean = false, once: Boolean = false, silent: Boolean = false,
        ) = slot.post(
            key, "app", true, readConversation = { chat }, readReply = { { true } },
            readSpoken = { since -> text.also { asked += since } },
            stamp = BannerStamp(at, own, replied, once, silent),
        ) { text }

        /** The banner that is up, and what the list holds, newest first. */
        val up get() = slot.visible.value?.preview
        val listed get() = slot.history.value.map { it.preview }
        val unread get() = slot.unread.value

        fun pass(ms: Long) = test.advanceTimeBy(ms)
    }

    @Test
    fun theSamePostAgainIsNeitherABannerNorUnreadNorMovedUp() = runTest {
        val rig = Rig(this)
        rig.post("hello", at = 1)
        rig.pass(60_000)
        rig.post("other", key = "alex", chat = "Alex")
        rig.pass(60_000)
        rig.slot.markRead(rig.slot.history.value.last())
        val arrived = rig.slot.history.value.last().receivedAt
        rig.post("hello", at = 1)
        assertNull(rig.up)
        assertEquals(listOf("other", "hello"), rig.listed)
        assertEquals(1, rig.unread)
        assertEquals(arrived, rig.slot.history.value.last().receivedAt)
    }

    @Test
    fun whatWasDismissedOrOpenedStaysGoneUntilItSaysSomethingNew() = runTest {
        val rig = Rig(this)
        rig.post("hello")
        rig.slot.dismiss(rig.slot.history.value.single())
        rig.post("hello")
        assertTrue(rig.listed.isEmpty())
        rig.pass(60_000)
        rig.post("are you there?")
        assertEquals("are you there?", rig.up)
        // Cancelled by the app and posted again: that is a new one.
        rig.slot.remove("sam")
        rig.pass(60_000)
        rig.post("are you there?")
        assertEquals("are you there?", rig.up)
    }

    @Test
    fun updatesThatAskToBeQuietAreListedOnly() = runTest {
        val rig = Rig(this)
        rig.post("one", once = true)
        assertEquals("its first post is an alert", "one", rig.up)
        rig.pass(60_000)
        rig.post("two", once = true)
        assertNull(rig.up)
        assertEquals(listOf("two"), rig.listed)
        rig.post("no sound", key = "quiet", chat = "Quiet", silent = true)
        assertNull(rig.up)
        assertEquals(2, rig.unread)
    }

    @Test
    fun aQuietUpdateStillCorrectsTheBannerThatIsUp() = runTest {
        val rig = Rig(this)
        rig.post("one", once = true)
        rig.pass(1_000)
        rig.post("two", once = true)
        assertEquals("two", rig.up)
        rig.pass(4_001)
        assertNull(rig.up)
    }

    @Test
    fun theirOwnReplyIsNeverShownAndSettlesTheMessage() = runTest {
        val rig = Rig(this)
        rig.post("hello", at = 1)
        rig.post("my answer", at = 2, own = true)
        assertNull(rig.up)
        assertTrue(rig.listed.isEmpty())
        assertEquals(0, rig.unread)
        rig.pass(60_000)
        rig.post("great", at = 3)
        assertEquals("great", rig.up)
    }

    @Test
    fun anAppThatOnlyRecordsTheReplyIsUnderstoodToo() = runTest {
        val rig = Rig(this)
        rig.post("hello")
        rig.pass(60_000)
        repeat(3) { rig.post("hello", replied = true) }
        assertNull(rig.up)
        assertTrue(rig.listed.isEmpty())
        rig.post("great", replied = true)
        assertEquals("great", rig.up)
    }

    @Test
    fun aBurstIsOneBannerAndEveryMessageIsCounted() = runTest {
        val rig = Rig(this)
        rig.post("1")
        rig.pass(3_000)
        rig.post("2")
        assertEquals("while it is up the newest takes its place", "2", rig.up)
        rig.pass(2_001)
        assertNull("and it leaves on time", rig.up)
        for (n in 3..6) {
            rig.pass(6_000)
            rig.post("$n")
            assertNull(rig.up)
        }
        assertEquals(listOf("6"), rig.listed)
        assertEquals(1, rig.unread)
        rig.pass(10_000)
        rig.post("7")
        assertEquals("the burst was over", "7", rig.up)
    }

    @Test
    fun aConversationThatNeverPausesIsShownAgainEveryMinute() = runTest {
        val rig = Rig(this)
        var banners = 0
        repeat(16) { n ->
            rig.post("$n")
            if (rig.up == "$n") banners++
            rig.pass(8_000)
        }
        assertEquals(2, banners)
    }

    @Test
    fun aBurstOverSeveralNotificationsOfOneConversationIsOneToo() = runTest {
        val rig = Rig(this)
        rig.post("1", key = "a")
        rig.pass(1_000)
        rig.post("2", key = "b")
        assertEquals("2", rig.up)
        rig.pass(4_001)
        assertNull(rig.up)
        assertEquals(listOf("2", "1"), rig.listed)
    }

    @Test
    fun differentPeopleAndUnnamedNotificationsAreNotSwallowedByABurst() = runTest {
        val rig = Rig(this)
        rig.post("hello")
        rig.pass(6_000)
        rig.post("hi", key = "alex", chat = "Alex")
        assertEquals("hi", rig.up)
        rig.pass(6_000)
        rig.post("mail 1", key = "m1", chat = null)
        rig.pass(6_000)
        rig.post("mail 2", key = "m2", chat = null)
        assertEquals("mail 2", rig.up)
    }

    @Test
    fun withNoHomeInSightAlertsWaitInTheList() = runTest {
        val rig = Rig(this, home = false)
        rig.post("hello")
        rig.post("hi", key = "alex", chat = "Alex")
        assertNull(rig.up)
        assertEquals(2, rig.unread)
        rig.slot.attach(false)
        assertNull(rig.up)
        assertEquals(listOf("hi", "hello"), rig.listed)
        rig.pass(1_000)
        rig.post("still there?")
        assertEquals("still there?", rig.up)
    }

    @Test
    fun hearingReadsEverythingSinceTheLastTimeItWasSeen() = runTest {
        val rig = Rig(this)
        rig.post("1", at = 10)
        rig.asked.clear()
        rig.post("2", at = 20)
        assertTrue(10L in rig.asked)
        rig.slot.markRead(rig.slot.history.value.single())
        rig.asked.clear()
        rig.post("3", at = 30)
        assertEquals(setOf<Long?>(30L), rig.asked.toSet())
    }

    @Test
    fun appsLeftOutForWantOfACategoryAreRememberedByNameOnly() = runTest {
        val slot = BannerSlot(this)
        slot.leaveOut("one")
        slot.leaveOut("one")
        repeat(100) { slot.leaveOut("app$it") }
        assertEquals(BannerSlot.LIMIT, slot.unsorted.value.size)
        slot.clear()
        assertTrue(slot.unsorted.value.isEmpty())
    }
}
