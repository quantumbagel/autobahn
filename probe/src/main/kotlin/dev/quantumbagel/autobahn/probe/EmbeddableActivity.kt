// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.probe

/**
 * Opted in to being placed on another app's display: `android:allowEmbedded="true"` and
 * `android:resizeableActivity="true"`. Also handles size and density changes itself.
 */
class EmbeddableActivity : ProbeActivityBase() {
    override val variant = "embeddable"
}
