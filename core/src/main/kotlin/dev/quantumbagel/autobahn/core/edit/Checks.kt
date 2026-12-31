// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

import dev.quantumbagel.autobahn.core.screen.PaneContent

sealed interface CapabilityVerdict {
    data object Supported : CapabilityVerdict

    /** [passing]: the person can change that, so it may be otherwise by the time it is asked again (App windows is off). */
    data class Unsupported(val reason: String, val passing: Boolean = false) : CapabilityVerdict
}

/**
 * Can this device show [PaneContent] ("can this phone run this app in a window")? Implemented by the Android side; the
 * pipeline asks it about every content an edit introduces.
 */
fun interface CapabilityCheck {
    fun check(content: PaneContent): CapabilityVerdict

    companion object {
        /**
         * The restrictive answer when nobody said what this device can show: Autobahn's own content (tiles, empty
         * panes) only; apps are refused. Tests that need "everything" use the test fixtures' check; no `main` source
         * set has one.
         */
        val OWN_CONTENT_ONLY: CapabilityCheck = CapabilityCheck { content ->
            if (content is PaneContent.App) {
                CapabilityVerdict.Unsupported("Not sure this phone can show ${content.packageName}.")
            } else {
                CapabilityVerdict.Supported
            }
        }
    }
}
