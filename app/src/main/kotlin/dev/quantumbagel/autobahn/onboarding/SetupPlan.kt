// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.onboarding

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.mounted.OpenWay

/**
 * Everything a person may have to set up, in display order within each section. App windows is not here: its own page
 * stands in front of all of this until it is on.
 */
enum class SetupItem(@param:StringRes val title: Int, @param:DrawableRes val icon: Int) {
    CAR(R.string.setup_car, R.drawable.ic_car),
    MUSIC(R.string.setup_music, R.drawable.ic_music),
    ALERTS(R.string.setup_alerts, R.drawable.ic_alerts),
    MESSAGES(R.string.setup_messages, R.drawable.ic_hear),
    CALLS(R.string.setup_calls, R.drawable.ic_call),
    TURNS(R.string.setup_turns, R.drawable.ic_navigation),
    ASSISTANT(R.string.settings_assistant, R.drawable.ic_mic),
    BATTERY(R.string.setup_battery, R.drawable.ic_bolt),
    NOTIFICATIONS(R.string.setup_notifications, R.drawable.ic_info),
    ;

    companion object {
        /** Each has a consent of its own in Autobahn, and all of them Android's one access to notifications. */
        val READ_NOTIFICATIONS: Set<SetupItem> = setOf(ALERTS, MESSAGES, CALLS, TURNS)
    }
}

/** What the one button of a row does. */
enum class SetupAction(@param:StringRes val label: Int) {
    OPEN_CAR(R.string.setup_do_open_car),
    USE_CAR(R.string.setup_do_use_car),
    TURN_ON_MUSIC(R.string.setup_do_turn_on),
    TURN_ON_ALERTS(R.string.setup_do_turn_on),
    TURN_ON_MESSAGES(R.string.setup_do_turn_on),
    TURN_ON_CALLS(R.string.setup_do_turn_on),
    TURN_ON_TURNS(R.string.setup_do_turn_on),
    MUSIC_SWITCH(R.string.setup_do_android),
    ALERTS_SWITCH(R.string.setup_do_android),
    ALLOW_RESTRICTED(R.string.setup_do_restricted),
    SET_UP_ASSISTANT(R.string.setup_do_set_up),
    TURN_ON_ASSISTANT(R.string.setup_do_turn_on),
    READY_FOR_CAR(R.string.setup_do_see_missing),
    ALLOW_BATTERY(R.string.setup_do_allow),
    ALLOW_BACKGROUND(R.string.setup_do_allow),
    ALLOW_NOTIFICATIONS(R.string.setup_do_allow),
    ALLOW_MICROPHONE(R.string.setup_do_allow),
}

enum class SetupMark {
    READY,

    /** Off or not used, which is fine: nothing the person turned on is waiting. */
    OPTIONAL,

    /** Something the person wants does not work until this is done. */
    NEEDS_YOU,
}

/** One row: its state in words, how it stands, what more there is to say, and the button, if there is anything to do. */
data class SetupRow(
    val item: SetupItem,
    @param:StringRes val state: Int,
    val mark: SetupMark,
    val action: SetupAction? = null,
    @param:StringRes val detail: Int? = null,
)

/**
 * One card: a single row, or the uses of notifications together, each still turned on by itself. [access] is what Android
 * asks for all of them at once, while it is missing.
 */
internal data class SetupCard(val mark: SetupMark, val rows: List<SetupRow>, val access: SetupRow? = null) {
    val grouped: Boolean get() = rows.size > 1
}

internal data class SetupSection(val mark: SetupMark, val cards: List<SetupCard>) {
    fun visibleCards(showCompleted: Boolean): List<SetupCard> =
        if (mark == SetupMark.READY && !showCompleted) emptyList() else cards
}

/** One of Android's special accesses: Autobahn's own switch for it and Android's. */
data class AccessFact(val wanted: Boolean, val granted: Boolean)

/** What is so on this device now. */
internal data class SetupFacts(
    val usesCar: Boolean,
    /** Null while the certificate file has not been read. */
    val certificate: Boolean?,
    val carConnected: Boolean,
    val music: AccessFact,
    val alerts: AccessFact,
    /** Alerts may show who wrote and what, on one of the displays: that is what is read aloud and answered. */
    val messages: Boolean,
    val calls: Boolean,
    val turns: Boolean,
    /** The microphone, to answer by voice. */
    val microphone: Boolean,
    /** Android hasn't allowed yet what some feature of the assistant needs. Which one, its page Ready for the car says. */
    val assistantWaits: Boolean,
    /** One of them is turned on already and does nothing without it. */
    val assistantStuck: Boolean,
    val assistantReady: Boolean,
    val assistantOn: Boolean,
    /** Android does not put Autobahn to sleep to save battery. */
    val batteryFree: Boolean,
    /** The person (or the phone) set Autobahn to "Restricted": Android stops it whenever it is not on screen. */
    val backgroundRestricted: Boolean,
    val notifications: Boolean,
    /** Android's restricted settings are in the way: an install that did not come from a store (Android 13 on). */
    val restricted: Boolean,
    /** Items whose Android switch was opened from here and came back without the access. */
    val triedSwitch: Set<SetupItem> = emptySet(),
    /** How Autobahn opens when charging starts (Settings, Dashboard); null while that is turned off. */
    val openOnPower: OpenWay? = null,
)

internal object SetupPlan {
    /** A button alone doesn't mean something is wrong: even a ready car can open its settings. */
    fun sections(rows: List<SetupRow>): List<SetupSection> {
        val byMark = cards(rows).groupBy { it.mark }
        return listOf(SetupMark.NEEDS_YOU, SetupMark.OPTIONAL, SetupMark.READY).mapNotNull { mark ->
            byMark[mark]?.let { SetupSection(mark, it) }
        }
    }

    /** [rows] with the uses of notifications on one card, where the first of them stands. */
    fun cards(rows: List<SetupRow>): List<SetupCard> {
        val (uses, others) = rows.partition { it.item in SetupItem.READ_NOTIFICATIONS }
        val access = uses.firstOrNull { it.mark == SetupMark.NEEDS_YOU }
        val together = SetupCard(
            when {
                access != null -> SetupMark.NEEDS_YOU
                uses.all { it.mark == SetupMark.READY } -> SetupMark.READY
                else -> SetupMark.OPTIONAL
            },
            // The one that asks Android is on like the others that wait; the card says what is missing.
            uses.map { if (it == access) chosen(it.item) else it },
            access,
        )
        return rows.mapNotNull { row ->
            when (row) {
                in others -> SetupCard(row.mark, listOf(row))
                uses.first() -> together
                else -> null
            }
        }
    }

    /** Turned on in Autobahn, while Android's access for it is still missing. */
    private fun chosen(item: SetupItem) = SetupRow(item, R.string.setup_on, SetupMark.OPTIONAL)

    fun rows(f: SetupFacts): List<SetupRow> = listOfNotNull(
        car(f),
        access(SetupItem.MUSIC, f.music, f, SetupAction.TURN_ON_MUSIC, SetupAction.MUSIC_SWITCH, R.string.setup_music_detail),
        reading(SetupItem.ALERTS, f, SetupAction.TURN_ON_ALERTS, R.string.setup_alerts_detail),
        messages(f),
        reading(SetupItem.CALLS, f, SetupAction.TURN_ON_CALLS, R.string.call_setting_detail),
        reading(SetupItem.TURNS, f, SetupAction.TURN_ON_TURNS, R.string.turn_setting_detail),
        assistant(f),
        battery(f),
        if (f.notifications) SetupRow(SetupItem.NOTIFICATIONS, R.string.setup_allowed, SetupMark.READY)
        else SetupRow(
            SetupItem.NOTIFICATIONS, R.string.setup_not_allowed,
            if (f.usesCar || f.openOnPower == OpenWay.NONE) SetupMark.NEEDS_YOU else SetupMark.OPTIONAL,
            SetupAction.ALLOW_NOTIFICATIONS,
            when {
                f.openOnPower == OpenWay.NONE -> R.string.setup_notifications_power_detail
                f.usesCar -> R.string.setup_notifications_detail
                else -> R.string.setup_notifications_device_detail
            },
        ),
    )

    private fun car(f: SetupFacts): SetupRow {
        val item = SetupItem.CAR
        return when {
            f.carConnected -> SetupRow(item, R.string.setup_car_connected, SetupMark.READY)
            !f.usesCar -> SetupRow(item, R.string.setup_car_off, SetupMark.OPTIONAL, SetupAction.USE_CAR)
            f.certificate == null -> SetupRow(item, R.string.setup_checking, SetupMark.OPTIONAL)
            !f.certificate -> SetupRow(
                item, R.string.setup_car_certificate, SetupMark.NEEDS_YOU, SetupAction.OPEN_CAR,
                R.string.setup_car_certificate_detail,
            )

            else -> SetupRow(item, R.string.setup_car_ready, SetupMark.READY, SetupAction.OPEN_CAR)
        }
    }

    private fun assistant(f: SetupFacts): SetupRow = when {
        !f.assistantReady -> SetupRow(
            SetupItem.ASSISTANT, R.string.setup_not_set_up, SetupMark.OPTIONAL, SetupAction.SET_UP_ASSISTANT,
            R.string.setup_assistant_detail,
        )

        !f.assistantOn -> SetupRow(SetupItem.ASSISTANT, R.string.setup_off, SetupMark.OPTIONAL, SetupAction.TURN_ON_ASSISTANT)
        f.assistantWaits -> SetupRow(
            SetupItem.ASSISTANT, R.string.setup_assistant_waiting, if (f.assistantStuck) SetupMark.NEEDS_YOU else SetupMark.OPTIONAL,
            SetupAction.READY_FOR_CAR,
        )

        else -> SetupRow(SetupItem.ASSISTANT, R.string.setup_on, SetupMark.READY)
    }

    /**
     * Only a car session lasts long enough in the background for Android's limits to end it. "Restricted" also keeps the
     * jobs from running that open Autobahn when charging starts.
     */
    private fun battery(f: SetupFacts): SetupRow {
        val mark = if (f.usesCar) SetupMark.NEEDS_YOU else SetupMark.OPTIONAL
        return when {
            f.backgroundRestricted -> SetupRow(
                SetupItem.BATTERY, R.string.setup_background_restricted,
                if (f.openOnPower != null) SetupMark.NEEDS_YOU else mark, SetupAction.ALLOW_BACKGROUND,
                R.string.setup_background_detail,
            )

            // Without a car there is no drive to interrupt, so nothing is said about one.
            !f.batteryFree -> SetupRow(
                SetupItem.BATTERY,
                if (f.usesCar) R.string.setup_battery_limited else R.string.setup_battery_limited_device,
                mark, SetupAction.ALLOW_BATTERY,
                if (f.usesCar) R.string.setup_battery_detail else null,
            )

            else -> SetupRow(SetupItem.BATTERY, R.string.setup_battery_free, SetupMark.READY)
        }
    }

    private fun wants(item: SetupItem, f: SetupFacts) = when (item) {
        SetupItem.ALERTS -> f.alerts.wanted
        SetupItem.MESSAGES -> f.alerts.wanted && f.messages
        SetupItem.CALLS -> f.calls
        else -> f.turns
    }

    /** One use of Android's access to notifications. The first that is wanted asks for it, for all of them. */
    private fun reading(item: SetupItem, f: SetupFacts, turnOn: SetupAction, @StringRes about: Int): SetupRow {
        val wanted = wants(item, f)
        if (wanted && !f.alerts.granted && SetupItem.READ_NOTIFICATIONS.first { wants(it, f) } != item) {
            return chosen(item)
        }
        val tried = f.triedSwitch.any { it in SetupItem.READ_NOTIFICATIONS }
        return access(
            item, AccessFact(wanted, f.alerts.granted), f.copy(triedSwitch = if (tried) setOf(item) else emptySet()),
            turnOn, SetupAction.ALERTS_SWITCH, about,
        )
    }

    private fun messages(f: SetupFacts): SetupRow {
        val row = reading(SetupItem.MESSAGES, f, SetupAction.TURN_ON_MESSAGES, R.string.setup_messages_detail)
        return if (row.mark != SetupMark.READY || f.microphone) row
        else SetupRow(
            SetupItem.MESSAGES, R.string.setup_messages_no_voice, SetupMark.OPTIONAL, SetupAction.ALLOW_MICROPHONE,
            R.string.setup_messages_no_voice_detail,
        )
    }

    /**
     * Autobahn's switch, then Android's. For an install from a file Android shows its switch greyed out until restricted
     * settings are allowed in App info, and offers that there only after the switch was tried once. So the button leads
     * to the switch first, then to App info when the person came back without the access, and then to the switch again.
     */
    private fun access(
        item: SetupItem,
        fact: AccessFact,
        f: SetupFacts,
        turnOn: SetupAction?,
        switch: SetupAction,
        @StringRes about: Int,
    ): SetupRow = when {
        fact.wanted && fact.granted -> SetupRow(item, R.string.setup_on, SetupMark.READY)
        !fact.wanted -> SetupRow(item, R.string.setup_off, SetupMark.OPTIONAL, turnOn, about)
        f.restricted && item in f.triedSwitch -> SetupRow(
            item, R.string.setup_blocked, SetupMark.NEEDS_YOU, SetupAction.ALLOW_RESTRICTED, R.string.setup_restricted_detail,
        )

        else -> SetupRow(
            item, R.string.setup_waiting_android, SetupMark.NEEDS_YOU, switch,
            if (f.restricted) R.string.setup_switch_restricted_detail else R.string.setup_switch_detail,
        )
    }

    /** How many rows wait for the person. */
    fun waiting(rows: List<SetupRow>): Int = rows.count { it.mark == SetupMark.NEEDS_YOU }
}
