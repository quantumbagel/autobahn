// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.port

/** What of the phone itself Android lets any app change. */
enum class PhoneControl { VOLUME, DO_NOT_DISTURB, FLASHLIGHT, BRIGHTNESS }

/** Where the person is while they ask, as far as it matters for these. */
data class PhoneSurroundings(
    /** They ask from the car display. */
    val onCar: Boolean = false,
    /** What plays on the phone is heard somewhere else than from its own speaker, such as over the car's Bluetooth. */
    val soundLeavesPhone: Boolean = false,
    /** The car display is connected without a cable. */
    val carIsWireless: Boolean = false,
)

/** All values are percentages. Something that is only on or off is 100 or 0. */
interface PhoneControlsPort {
    fun surroundings(): PhoneSurroundings

    /** Why [control] can't be changed now, in a sentence of its own with what the person can do. Null: it can. */
    suspend fun obstacle(control: PhoneControl): String?

    /** How it is. Null: that can't be told. */
    suspend fun read(control: PhoneControl): Int?

    /** Asks for the change and returns when it should show in [read]. Android may ignore it without a word. */
    suspend fun set(control: PhoneControl, percent: Int)
}
