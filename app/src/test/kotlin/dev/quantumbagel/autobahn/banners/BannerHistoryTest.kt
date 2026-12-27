// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import dev.quantumbagel.autobahn.display.AppAlerts
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BannerHistoryTest {
    @Test
    fun transientExpiryAndOverlayDoNotEraseTheSessionAndPostsMeanwhileAreOnlyListed() = runTest {
        val slot = BannerSlot(this)
        val detach = slot.attach(false)
        slot.post("a", "one", true, open = { true }) { "a" }
        val item = requireNotNull(slot.visible.value)
        advanceTimeBy(5_001)
        detach()
        slot.post("b", "two", true) { "b" }
        assertNull(slot.consume(item, fromHistory = true))
        assertEquals(listOf("b", "a"), slot.history.value.map { it.preview })
        assertEquals(2, slot.unread.value)
        slot.attach(false)
        assertNull("it does not pop up late", slot.visible.value)
        slot.markRead(item)
        slot.markRead(item)
        assertEquals(1, slot.unread.value)
        assertTrue(requireNotNull(slot.consume(item, fromHistory = true)).open!!.invoke(3))
        assertEquals(listOf("b"), slot.history.value.map { it.preview })
    }

    @Test
    fun returningHostRejectsRetainedContentAfterGrantLoss() = runTest {
        val slot = BannerSlot(this)
        val detach = slot.attach(false)
        var valid = true
        slot.post("key", "app", true, valid = { valid }) { "summary" }
        detach()
        valid = false
        slot.attach(false)
        assertFalse(slot.hasData)
        assertEquals(0, slot.unread.value)
    }

    @Test
    fun removalDuringTheFinalPermissionCheckWins() = runTest {
        val slot = BannerSlot(this)
        slot.attach(false)
        var removed = false
        slot.post("key", "app", true, open = { error("removed") }, valid = {
            if (removed) slot.remove("key")
            true
        }) { "summary" }
        val open = requireNotNull(slot.consume(slot.history.value.single())?.open)
        removed = true
        assertFalse(open(1))
    }

    @Test
    fun newestFirstBoundedAndUpdatesReplaceWithoutStaleDismissOrRead() = runTest {
        val slot = BannerSlot(this)
        slot.attach(false)
        repeat(BannerSlot.LIMIT + 1) { index -> slot.post("$index", "app", true) { "$index" } }
        assertEquals(BannerSlot.LIMIT, slot.history.value.size)
        assertEquals("1", slot.history.value.last().preview)
        val old = slot.history.value.last()
        slot.post("1", "app", true) { "replacement" }
        slot.markRead(old)
        slot.dismiss(old)
        assertEquals(BannerSlot.LIMIT, slot.unread.value)
        assertEquals("replacement", slot.history.value.first().preview)
        slot.dismiss(slot.history.value.first())
        assertEquals(BannerSlot.LIMIT - 1, slot.unread.value)
        slot.clearHistory()
        assertEquals(0, slot.unread.value)
        assertFalse(slot.hasData)
    }

    @Test
    fun silentOnlyGoesToCenterAndMutePurgesBothWithoutReading() = runTest {
        val slot = BannerSlot(this)
        slot.attach(false)
        slot.post("a", "one", true) { "banner" }
        val banner = slot.visible.value
        slot.post("b", "two", true, alerts = AppAlerts.SILENT) { "silent" }
        slot.post("c", "three", true, alerts = AppAlerts.MUTED) { error("muted") }
        assertSame(banner, slot.visible.value)
        assertEquals(2, slot.unread.value)
        slot.applyAlerts { if (it == "one") AppAlerts.SILENT else AppAlerts.MUTED }
        assertNull(slot.visible.value)
        assertSame(banner, slot.history.value.single())
        slot.applyAlerts { AppAlerts.MUTED }
        assertFalse(slot.hasData)
        assertEquals(0, slot.unread.value)
    }

    @Test
    fun conversationGroupingIsScopedToAppAndRequiresPermittedContent() = runTest {
        val slot = BannerSlot(this)
        slot.attach(false)
        slot.post("1", "one", true, readConversation = { "chat" }) { "first" }
        slot.post("2", "two", true, readConversation = { "chat" }) { "other" }
        slot.post("3", "one", true, readConversation = { "chat" }) { "latest" }
        repeat(2) { i ->
            slot.post(
                "hidden$i",
                "one",
                false,
                readConversation = { error("title") },
                readReply = { error("actions") }) {
                error("body")
            }
        }
        val groups = slot.history.value.conversations()
        assertEquals(listOf(1, 1, 2, 1), groups.map { it.size })
        assertEquals(listOf("latest", "first"), groups[2].map { it.preview })
        val detach = slot.attach(true)
        slot.post("drive", "one", true, readConversation = { error("title") }, readReply = { error("actions") }) {
            error("body")
        }
        detach()
        assertTrue(slot.history.value.all { it.preview == null && it.conversation == null && !it.canReply })
    }

    @Test
    fun hostCanWaitForDisplayAndDetachButCannotReplayOrLaunchBeforeClaim() = runTest {
        val slot = BannerSlot(this)
        val detach = slot.attach(false)
        val displays = mutableListOf<Int>()
        slot.post("key", "pkg", true, open = { displays.add(it) }) { "private" }
        val banner = slot.history.value.single()
        assertFalse(banner.open!!.invoke(0))
        val claim = requireNotNull(slot.consume(banner))
        assertNull(claim.preview)
        assertEquals("pkg", claim.packageName)
        assertNull(slot.visible.value)
        assertNull(slot.consume(banner, fromHistory = true))
        detach()
        advanceTimeBy(8_000)
        assertTrue(displays.isEmpty())
        val open = requireNotNull(claim.open)
        assertTrue(open(9))
        assertFalse(open(0))
        assertEquals(listOf(9), displays)
    }

    @Test
    fun lateInvalidationsAlsoReachConsumedItems() = runTest {
        val slot = BannerSlot(this) { currentTime }
        slot.attach(false)
        var grant = true
        var allowed = true
        var posts = 0
        fun claim(): (Int) -> Boolean {
            advanceTimeBy(10_000) // Not one burst, which would be one banner.
            slot.post("key", "app", true, open = { error("invalidated") }, valid = { grant }) { "message ${posts++}" }
            return requireNotNull(slot.consume(slot.history.value.single(), allowed = { allowed })?.open)
        }

        val removed = claim()
        slot.remove("key")
        assertFalse(removed(0))
        val replaced = claim()
        val newest = claim()
        assertFalse(replaced(0))
        slot.retain { false }
        assertFalse(newest(0))
        val muted = claim()
        slot.applyAlerts { AppAlerts.MUTED }
        assertFalse(muted(0))
        val trip = claim()
        slot.clearHistory()
        assertFalse(trip(0))
        val locked = claim()
        grant = false
        assertFalse(locked(0))
        grant = true
        assertFalse(locked(0))
        val restricted = claim()
        allowed = false
        assertFalse(restricted(0))
        allowed = true
        val otherDisplay = claim()
        slot.attach(true).invoke()
        assertFalse(otherDisplay(0))
        val abandoned = claim()
        advanceTimeBy(30_001)
        assertFalse(abandoned(0))
    }

    @Test
    fun replyRequiresCurrentPreviewAndValidGrantAndConsumesBeforeSending() = runTest {
        val slot = BannerSlot(this)
        slot.attach(false)
        var grant = true
        val sent = mutableListOf<String>()
        var posts = 0
        fun post(): HomeBanner {
            slot.post("key", "app", true, valid = { grant }, readReply = {
                { text -> sent.add(text) }
            }) { "summary ${posts++}" }
            return slot.history.value.single()
        }

        val stale = post()
        val current = post()
        assertTrue(current.canReply)
        assertFalse(slot.reply(stale, "wrong"))
        assertFalse(slot.reply(current, "  "))
        assertFalse(slot.reply(current, "x".repeat(BannerSlot.MAX_REPLY + 1)))
        grant = false
        assertFalse(slot.reply(current, "locked"))
        grant = true
        assertTrue(sent.isEmpty())
        assertTrue(slot.reply(current, "hello"))
        assertFalse(slot.reply(current, "again"))
        assertEquals(listOf("hello"), sent)
        assertFalse(slot.hasData)
        val another = post()
        slot.attach(true)
        assertFalse(slot.reply(another, "restricted"))
        assertFalse(slot.history.value.single().canReply)
    }
}
