// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.provider

/** Release builds: https only. Plain http is refused for every host, loopback included. */
internal object BuildPolicy {
    const val LOOPBACK_HTTP: Boolean = false
}
