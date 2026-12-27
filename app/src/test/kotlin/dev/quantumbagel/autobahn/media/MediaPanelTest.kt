// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull

import org.junit.Test

class MediaPanelTest {

    @Test
    fun cropIsCenteredWithoutAllowingUnboundedInputs() {
        assertEquals(CoverCrop(100, 0, 500), coverCrop(700, 500))
        assertEquals(CoverCrop(0, 100, 500), coverCrop(500, 701))
        assertNull(coverCrop(0, 50))
        assertNull(coverCrop(Int.MAX_VALUE, 50))
        assertNull(coverCrop(50, 4097))
    }

    @Test
    fun metadataIsNotIncludedInDiagnosticStrings() {
        val track = MediaSession("private.package", "private app", "private title", "private artist", Playback.PLAYING)
        val snapshot = MediaSnapshot(MediaConsent.GRANTED, listOf(track))
        assertFalse(snapshot.toString().contains("private"))
        assertFalse(MediaTileState.Playing(track, null).toString().contains("private"))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun failedReadsAndLeavingTheDashboardDiscardThePreviousSnapshot() = runTest {
        val granted =
            MediaSnapshot(MediaConsent.GRANTED, listOf(MediaSession("app", "App", null, null, Playback.PAUSED)))
        var reads = 0
        val port = object : MediaSessionsPort {
            override fun read(): MediaSnapshot {
                reads++
                if (reads == 2) throw SecurityException()
                return granted
            }

            override fun send(packageName: String, transport: Transport) = false
        }
        val feed = MediaFeed(port, backgroundScope, StandardTestDispatcher(testScheduler))
        runCurrent()
        assertEquals(0, reads)
        val observer = backgroundScope.launch { feed.state.collect {} }
        runCurrent()
        assertEquals(granted, feed.state.value)
        feed.refresh()
        runCurrent()
        assertNull(feed.state.value)
        feed.refresh()
        runCurrent()
        assertEquals(granted, feed.state.value)
        observer.cancel()
        runCurrent()
        assertNull(feed.state.value)
        advanceTimeBy(10_000)
        assertEquals(3, reads)
    }
}
