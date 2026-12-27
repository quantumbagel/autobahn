// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.prompt

import dev.quantumbagel.autobahn.assistant.json.obj
import kotlinx.serialization.json.JsonObject
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** The person's local date, time and time zone, and the language their phone is set to. No position. */
data class HereAndNow(val time: ZonedDateTime, val language: Locale) {
    /** For the context message of a task: read anew at every request. */
    fun json(): JsonObject = obj(
        "date" to time.toLocalDate().toString(),
        "weekday" to weekday(),
        "time" to time.format(CLOCK),
        "time_zone" to time.zone.id,
        "utc_offset" to time.offset.id,
        "phone_language" to language.toLanguageTag(),
    )

    /** For instructions that are given once, at the start of a conversation. */
    fun sentence(): String =
        "At the start of this conversation it is ${weekday()}, ${time.toLocalDate()}, ${time.format(CLOCK)} in the time zone " +
                "${time.zone.id}. The phone's language is ${language.getDisplayLanguage(Locale.ENGLISH)} (${language.toLanguageTag()})."

    private fun weekday() = time.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)

    private companion object {
        val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
    }
}
