// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

/**
 * Says every content can be shown, apps included. For tests only: it lives in `:core`'s test fixtures so that no `main`
 * source set (and so no release build) can contain it, and `NoAllowAllGateInMainTest` fails if one comes back.
 */
val CapabilityCheck.Companion.ANY: CapabilityCheck
    get() = CapabilityCheck { CapabilityVerdict.Supported }
