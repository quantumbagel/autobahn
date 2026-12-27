// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.control

import dev.quantumbagel.autobahn.assistant.gate.AppPermissions
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.core.Clock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * F-09: the accessibility service starts deaf (its XML names no app). The packages the person allowed must reach its
 * event filter when it connects, even though the settings change that chose them came earlier, or a person's touch in a
 * controlled app is never seen and manual takeover never fires.
 */
class EventFilterTest {
    private class Host : A11yHost {
        var restricted: Set<String>? = null
        override val seesOtherDisplays = true
        override fun windows(displayId: Int): List<A11yWindow> = emptyList()
        override fun displayOf(windowId: Int): Int? = null
        override fun globalBack(): Boolean = false
        override fun restrictEventsTo(packages: Set<String>) {
            restricted = packages
        }
    }

    @After
    fun reset() {
        AssistedControlHub.connected(null)
        AssistedControlHub.watch(emptySet())
    }

    @Test
    fun `packages chosen before the service connects are applied when it connects`() {
        val permissions = AppPermissions().apply { grant("org.example.music", Grant.CONTROL) }
        // Built as the runtime builds it: the filter goes to the hub, which outlives any one service connection.
        val control = AssistedAppControl(
            host = { AssistedControlHub.host }, optedIn = { true },
            grants = permissions, paneApp = { null }, clock = Clock { 0 }, watch = AssistedControlHub::watch,
        )
        control.watchedPackages(setOf("org.example.music")) // the person opted in; the service is not on yet
        val service = Host()
        AssistedControlHub.connected(service) // they turn it on in Android's settings afterwards
        assertEquals(setOf("org.example.music"), service.restricted)

        control.watchedPackages(setOf("org.example.music", "org.example.maps")) // a later grant reaches it at once
        assertEquals(setOf("org.example.music", "org.example.maps"), service.restricted)

        // A reconnect (the service restarted) applies the current filter again.
        val again = Host()
        AssistedControlHub.connected(again)
        assertEquals(setOf("org.example.music", "org.example.maps"), again.restricted)
    }
}
