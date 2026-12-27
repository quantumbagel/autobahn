// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.wireless

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.io.IOException

/** Simulated callbacks and network identities; no Android services or Wi-Fi credentials. */
class CarWifiTest {
    private var releases = 0
    private var losses = 0
    private val join = CarWifiJoin<Int> { losses++ }
    private val registration = Closeable { releases++ }

    @Test
    fun holdsTheRequestUntilTheSelectedNetworkIsLost() = runTest {
        val result = async(start = CoroutineStart.UNDISPATCHED) { join.await { registration } }
        assertFalse(join.isActive())
        join.available(1)
        assertEquals(1, result.await())
        join.available(1)
        join.lost(2)
        assertTrue(join.isActive())
        assertEquals(0, releases)
        assertTrue(runCatching { join.await { throw AssertionError("second request") } }.exceptionOrNull() is IllegalStateException)
        join.lost(1)
        join.lost(1)
        join.available(2)
        join.close()
        assertFalse(join.isActive())
        assertEquals(1, releases)
        assertEquals(1, losses)
    }

    @Test
    fun closeEndsPendingApprovalAndIgnoresLateCallbacks() = runTest {
        val result = async(start = CoroutineStart.UNDISPATCHED) { join.await { registration } }
        join.close()
        join.close()
        join.available(1)
        join.unavailable()
        result.join()
        assertTrue(result.isCancelled)
        assertFalse(join.isActive())
        assertEquals(1, releases)
        assertEquals(0, losses)
    }

    @Test
    fun cancellationReleasesEvenBeforeTheDispatcherRuns() = runTest {
        for (available in listOf(false, true)) {
            var released = 0
            val request = CarWifiJoin<Int> { error("not a loss") }
            val result = async(start = CoroutineStart.UNDISPATCHED) { request.await { Closeable { released++ } } }
            if (available) request.available(1)
            result.cancel()
            assertEquals(1, released)
            request.available(1)
            request.lost(1)
            assertFalse(request.isActive())
            result.join()
            assertEquals(1, released)
        }
    }

    @Test
    fun rejectionDuringRegistrationReleasesTheLateHandle() = runTest {
        val failure = runCatching {
            join.await {
                join.unavailable()
                registration
            }
        }.exceptionOrNull()
        assertTrue(failure is IOException)
        assertEquals(1, releases)
        assertEquals(0, losses)
    }

    @Test
    fun lossBeforeDeliveryDoesNotReturnAStaleNetwork() = runTest {
        val result = async(start = CoroutineStart.UNDISPATCHED) { runCatching { join.await { registration } } }
        join.available(1)
        join.lost(1)
        assertTrue(result.await().exceptionOrNull() is IOException)
        assertEquals(1, losses)
        assertEquals(1, releases)
    }

    @Test
    fun registrationFailureIsTerminal() = runTest {
        val failure = runCatching { join.await { throw SecurityException() } }.exceptionOrNull()
        assertTrue(failure is SecurityException)
        assertTrue(runCatching { join.await { registration } }.exceptionOrNull() is IllegalStateException)
        assertFalse(join.isActive())
        assertEquals(0, releases)
        assertEquals(0, losses)
    }

    @Test
    fun replacementDoesNotSwitchAnEstablishedConnection() = runTest {
        join.await {
            join.available(1)
            registration
        }
        join.available(2)
        join.lost(1)
        assertFalse(join.isActive())
        assertEquals(1, releases)
        assertEquals(1, losses)
    }

    @Test
    fun explicitCloseAfterJoiningIsNotALoss() = runTest {
        join.await {
            join.available(1)
            registration
        }
        join.close()
        join.lost(1)
        join.close()
        assertFalse(join.isActive())
        assertEquals(1, releases)
        assertEquals(0, losses)
    }
}
