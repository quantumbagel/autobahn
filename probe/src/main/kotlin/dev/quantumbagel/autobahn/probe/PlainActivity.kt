// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.probe

/** The control: an ordinary activity with no embedding opt-in, recreated on size changes like most apps. */
class PlainActivity : ProbeActivityBase() {
    override val variant = "plain"
}
