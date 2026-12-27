// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ProjectNameTest {
    @Test
    fun projectNameIsAutobahn() {
        assertEquals("Autobahn", PROJECT_NAME)
    }
}
