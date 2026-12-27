// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.state

import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.timeline.Mark
import dev.quantumbagel.autobahn.link.transport.LinkTransport
import dev.quantumbagel.autobahn.link.transport.MemoryLink
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AcquisitionTest {
    private class Port : AccessoryPort {
        val answers = ArrayDeque<CompletableDeferred<Boolean>>()
        val opens = ArrayDeque<CompletableDeferred<LinkTransport?>>()
        // Model a platform operation which cannot be interrupted once dispatched.
        override suspend fun requestPermission() = withContext(NonCancellable) { answers.removeFirst().await() }
        override suspend fun open() = withContext(NonCancellable) { opens.removeFirst().await() }
    }

    @Test fun stoppedGrantCannotAuthorizeANewRequest() = runTest {
        val port = Port()
        val old = CompletableDeferred<Boolean>()
        val fresh = CompletableDeferred<Boolean>()
        port.answers.addAll(listOf(old, fresh))
        val link = LinkController(backgroundScope, port, { null })
        link.accessoryAttached(false); runCurrent()
        link.stop(); link.accessoryAttached(false); runCurrent()
        old.complete(true); runCurrent()
        assertEquals(LinkState.WaitingForPermission, link.state.value)
        fresh.complete(false); runCurrent()
        assertEquals(DiagnosisCode.PERMISSION_DENIED, (link.state.value as LinkState.Ended).diagnosis.code)
        assertEquals(0, link.generation)
        link.close()
    }

    @Test fun lateOpenIsClosedAndCannotStampOrStartTheNextSession() = runTest {
        val port = Port()
        val old = CompletableDeferred<LinkTransport?>()
        val fresh = CompletableDeferred<LinkTransport?>()
        port.opens.addAll(listOf(old, fresh))
        val link = LinkController(backgroundScope, port, { null }, clock = MonotonicClock { testScheduler.currentTime })
        link.accessoryAttached(true); runCurrent()
        link.detached(); link.carExpected(); runCurrent()
        advanceTimeBy(450)
        link.accessoryAttached(true); runCurrent()
        val stale = MemoryLink.pair().phone
        old.complete(stale); runCurrent()
        assertTrue(stale.isClosed)
        assertEquals(LinkState.Opening(), link.state.value)
        assertNull(link.timeline.at(Mark.USB_HANDOFF))
        advanceTimeBy(150)
        val active = MemoryLink.pair().phone
        fresh.complete(active); runCurrent()
        assertEquals(600L, link.timeline.interval(Mark.ATTACH, Mark.USB_HANDOFF))
        assertEquals(1, link.generation)
        link.close(); runCurrent()
        assertTrue(active.isClosed)
    }

    @Test fun openDeadlineExcludesConsentAndRetiresEvenANonCancellableOpen() = runTest {
        val port = Port()
        val consent = CompletableDeferred<Boolean>()
        val pending = CompletableDeferred<LinkTransport?>()
        port.answers.add(consent)
        port.opens.add(pending)
        val link = LinkController(backgroundScope, port, { null }, openWaitMillis = 500)
        link.accessoryAttached(false)
        advanceTimeBy(10_000)
        assertEquals(LinkState.WaitingForPermission, link.state.value)
        consent.complete(true)
        advanceTimeBy(499)
        assertEquals(LinkState.Opening(), link.state.value)
        advanceTimeBy(1); runCurrent()
        assertEquals(DiagnosisCode.ACCESSORY_NOT_OFFERED, (link.state.value as LinkState.Ended).diagnosis.code)
        val late = MemoryLink.pair().phone
        pending.complete(late); runCurrent()
        assertTrue(late.isClosed)
        assertNull(link.timeline.at(Mark.USB_HANDOFF))
        assertEquals(0, link.generation)
        link.close()
    }

    @Test fun closeWhileOpeningStillDisposesLateDescriptor() = runTest {
        val port = Port()
        val pending = CompletableDeferred<LinkTransport?>()
        port.opens.add(pending)
        val link = LinkController(backgroundScope, port, { null })
        link.accessoryAttached(true); runCurrent()
        link.close(); runCurrent()
        val late = MemoryLink.pair().phone
        pending.complete(late); runCurrent()
        assertTrue(late.isClosed)
        assertNull(link.timeline.at(Mark.USB_HANDOFF))
        assertEquals(0, link.generation)
    }
}
