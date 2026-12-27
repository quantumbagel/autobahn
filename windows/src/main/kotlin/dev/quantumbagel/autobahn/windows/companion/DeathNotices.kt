// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

/** Which app-process death notice the companion acts on. Pure. */
internal object DeathNotices {
    /**
     * True only when [dead] is the event channel of the connection that is current now. A notice for an earlier
     * process (delivered late, after the app had started again and connected) or after the release (no connection)
     * changes nothing.
     */
    fun isCurrent(current: Any?, dead: Any): Boolean = current != null && current === dead
}

/** What the companion's log may say about other apps. Pure. */
internal object LogText {
    /** The package of a flattened component (`pkg/.Activity` or `pkg/pkg.Activity`), never the activity; null stays null. */
    fun packageOf(component: String?): String? = component?.substringBefore('/')
}
