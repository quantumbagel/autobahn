// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.provider

/** Debug builds: plain http to localhost and 127.0.0.1 is allowed (and permitted by the debug network security config). */
internal object BuildPolicy {
    const val LOOPBACK_HTTP: Boolean = true
}
