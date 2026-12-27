// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.edit

/*
 * Gates that say yes to everything, for tests only. They live in `:core`'s test fixtures so that no `main` source set
 * (and so no release build) can contain one: CONTRIBUTING.md forbids an unrestricted driving policy there, and
 * `NoAllowAllGateInMainTest` fails if one comes back.
 */

/** Allows every edit whatever the car does. */
val DrivingCheck.Companion.UNRESTRICTED: DrivingCheck
    get() = DrivingCheck { DrivingVerdict.Allowed }

/** Says every content can be shown, apps included. */
val CapabilityCheck.Companion.ANY: CapabilityCheck
    get() = CapabilityCheck { CapabilityVerdict.Supported }
