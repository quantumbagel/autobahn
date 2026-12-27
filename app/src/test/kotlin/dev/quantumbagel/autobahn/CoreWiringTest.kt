// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn

import dev.quantumbagel.autobahn.core.PROJECT_NAME
import org.junit.Assert.assertEquals
import org.junit.Test

class CoreWiringTest {
    @Test
    fun coreModuleIsOnTheAppTestClasspath() {
        assertEquals("Autobahn", PROJECT_NAME)
    }
}
