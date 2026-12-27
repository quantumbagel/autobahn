// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.wireless

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.io.IOException
import java.util.UUID

class WirelessPairingTest {
    private val events = mutableListOf<String>()

    private fun register(id: UUID): Closeable {
        assertEquals("4de17a00-52cb-11e6-bdf4-0800200c9a66", id.toString())
        events += "published"
        return Closeable { events += "closed" }
    }

    @Test
    fun publishesBeforeSettingsAndWithdrawsBeforeReloadingDevices() = runTest {
        assertTrue(pairingWindow(::register) { events += "settings" })
        assertEquals(listOf("published", "settings", "closed"), events)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun leavingPickerOrTimingOutWithdrawsTheRecord() = runTest {
        val window = launch(start = CoroutineStart.UNDISPATCHED) {
            pairingWindow(::register) { awaitCancellation() }
        }
        assertEquals(listOf("published"), events)
        window.cancelAndJoin()
        assertEquals(listOf("published", "closed"), events)
        assertFalse(pairingWindow(::register) { awaitCancellation() })
        assertEquals(120_000L, testScheduler.currentTime)
        assertEquals(listOf("published", "closed", "published", "closed"), events)
    }

    @Test
    fun failedRegistrationNeverOpensSettingsAndFailedLaunchDoesNotLeak() {
        assertThrows(IOException::class.java) {
            runTest { pairingWindow({ throw IOException() }) { events += "settings" } }
        }
        assertTrue(events.isEmpty())
        assertThrows(SecurityException::class.java) {
            runTest { pairingWindow(::register) { throw SecurityException() } }
        }
        assertEquals(listOf("published", "closed"), events)
    }

    @Test
    fun onlyKnownServiceIdsConfirmTheCachedHint() {
        assertFalse(hasProjectionService(emptyList()))
        assertFalse(hasProjectionService(listOf(UUID(0L, 0L))))
        assertTrue(hasProjectionService(listOf(UUID(0L, 0L), PROJECTION_SERVICE)))
        assertTrue(hasProjectionService(listOf(UUID.fromString("669a0c20-0008-f4bd-e611-cb52007ae14d"))))
    }
}
