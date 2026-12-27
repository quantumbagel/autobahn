// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import dev.quantumbagel.autobahn.windows.pane.InteractionGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InteractionGateTest {
    @Test
    fun deniesUntilTheCallerSaysOtherwise() {
        val g = InteractionGate()
        assertFalse(g.isSet)
        assertFalse(g.allowed())
        g.fixed = true
        assertTrue(g.isSet)
        assertTrue(g.allowed())
        g.fixed = false
        assertFalse(g.allowed())
    }

    @Test
    fun aProviderIsAskedAtEveryEvaluationAndAloneDecides() {
        val g = InteractionGate()
        var calls = 0
        var allow = true
        g.fixed = false
        g.provider = { calls++; allow }
        assertTrue("the provider wins over the fixed value", g.allowed())
        allow = false
        assertFalse("no caching: the next evaluation sees the change", g.allowed())
        allow = true
        assertTrue(g.allowed())
        assertEquals(3, calls)
        g.provider = null
        assertFalse("back to the fixed value", g.allowed())
    }

    @Test
    fun aProviderThatThrowsDenies() {
        val g = InteractionGate()
        g.fixed = true
        g.provider = { error("monitor not ready") }
        assertFalse(g.allowed())
    }
}
