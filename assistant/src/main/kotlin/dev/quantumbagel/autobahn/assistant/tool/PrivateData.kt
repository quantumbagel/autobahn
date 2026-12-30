// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tool

/**
 * The kinds of private data a tool's results can hold ([Tool.holds]), in the order the person sees them. For each they choose
 * whether results go to the AI service or are told by the phone alone ([SharingPort]). What an app shows isn't among them: that
 * has a permission of its own for every app.
 */
enum class PrivateData {
    MESSAGES,
    CALLS_AND_CONTACTS,
    CALENDAR,

    /** What the person wrote down: lists, notes, reminders and what a timer is called. */
    LISTS_AND_REMINDERS,

    /** Places that were found or kept, and the way there. */
    PLACES_AND_ROUTE,

    /** Where the person or their car is. */
    LOCATION,

    /** What plays, and what is in a music app. */
    NOW_PLAYING,
}

/** What the person keeps on the phone. Read at every call and every request, so a change counts at once. What can't be read is kept. */
fun interface SharingPort {
    fun kept(): Set<PrivateData>

    companion object {
        /** Everything may go to the AI service. */
        val ALL: SharingPort = SharingPort { emptySet() }
    }
}
