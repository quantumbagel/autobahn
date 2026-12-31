// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.port

/**
 * The settings of Autobahn that can be changed by voice: how things look and read. None of them lets anybody see or do more, and each
 * can be set back. [values] are what a request can set; [says] is the setting in a sentence.
 */
enum class OwnSetting(val says: String, vararg val values: String) {
    THEME("the theme", "auto", "day", "night", "high_contrast"),
    BUTTONS_SIDE("the side Autobahn's edge is on", "left", "right", "top", "bottom", "automatic"),
    TEXT_SIZE("the text size", "standard", "large", "larger", "largest"),
    ICON_SIZE("the icon size", "small", "standard", "large", "largest"),
    UNITS("the units", "automatic", "miles", "kilometers", "us", "uk"),
    KEEP_SCREEN_ON("when the phone's screen stays on", "off", "while_charging", "always"),
    ANSWER_LENGTH("how long my answers are", "brief", "normal", "detailed"),
}

/**
 * Settings pages of the phone. [where] is the way there, as the person reads it. [also]: what else people call the page or something on it,
 * with the names of pages that went into it. Whoever asks for one of these gets there.
 */
enum class OwnPage(val where: String, val also: String? = null) {
    SETUP("Settings, Setup"),
    APPEARANCE("Settings, Appearance"),
    DASHBOARD("Settings, Dashboard"),
    LAYOUTS("Settings, Dashboard, Layouts"),
    APPS("Settings, Apps"),
    APP_WINDOWS("Settings, Apps, App windows"),
    CAR_DISPLAY("Settings, Car display"),
    NOTIFICATIONS("Settings, Notifications"),
    AUTOMATIONS("Settings, Automations"),
    BACKUP("Settings, Backup & restore"),
    HEALTH("Settings, Health"),
    PRIVACY("Settings, Privacy & security"),
    ASSISTANT("Settings, Assistant"),
    PROVIDER_AND_KEY("Settings, Assistant, Provider and key"),
    WHEN_TO_ASK("Settings, Assistant, When to ask"),
    PRIVATE_DATA("Settings, Assistant, Privacy", "the assistant's privacy, what the provider gets"),
    RECORDINGS("Settings, Assistant, Privacy, Record what happens", "record what happens, recordings of the assistant"),
    APP_PERMISSIONS("Settings, Assistant, Apps", "the assistant's apps, assisted control, media access"),
    READY_FOR_THE_CAR("Settings, Assistant, Ready for the car"),
    SEARCH("Settings, Assistant, Search"),
    WHAT_CAN_I_SAY("Settings, Assistant, What can I say?"),
}

/** What a display shows of an app's notifications. */
enum class AlertChoice { SHOW, SILENT, MUTE }

/** How the connection and the phone are, each a sentence of Autobahn's own without a name or a technical word. */
data class OwnStatus(
    val connected: Boolean,
    val connection: String,
    /** How the last connection ended and what helps, if there was one lately. */
    val lastEnd: String? = null,
    /** The phone is too warm or too short of memory to do everything, and what helps. Null: neither. */
    val load: String? = null,
)

/** Autobahn itself: what its own settings pages and the page behind the time do by hand. */
interface AutobahnPort {
    /** The person asks from the car display. Their phone is away. */
    val onCar: Boolean

    /** What each setting is now, in its own [OwnSetting.values]. One that isn't there can't be changed here. */
    suspend fun settings(): Map<OwnSetting, String>

    /** Returns once [settings] should have it. */
    suspend fun set(setting: OwnSetting, value: String)

    suspend fun alerts(packageName: String): AlertChoice

    suspend fun setAlerts(packageName: String, choice: AlertChoice)

    /** Only calls come up until the car is gone, or without one until it is taken back. The rest waits in the list. */
    val onlyCalls: Boolean

    suspend fun showOnlyCalls(on: Boolean)

    /** Why there are no messages to show at all, with where that is turned on. Null: they show. */
    suspend fun messagesOff(): String?

    /** The same for calls. */
    suspend fun callsOff(): String?

    suspend fun status(): OwnStatus

    /** Opens [page] on the phone's own screen. True once it is there. */
    suspend fun open(page: OwnPage): Boolean

    /** What it takes to get the car display back once it is closed. Null: there is none to close. */
    fun carComesBack(): String?

    /** Closes the car display a moment later, so that the answer can still be heard. */
    fun closeCar()
}
