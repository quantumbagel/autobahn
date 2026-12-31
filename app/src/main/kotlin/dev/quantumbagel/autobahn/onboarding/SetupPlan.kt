// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.onboarding

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.banners.BannerAccess
import dev.quantumbagel.autobahn.mounted.OpenWay

/**
 * Everything a person may have to set up, in display order within each section. App windows is not here: its own page
 * stands in front of all of this until it is on.
 */
enum class SetupItem(@param:StringRes val title: Int, @param:DrawableRes val icon: Int) {
    CAR(R.string.setup_car, R.drawable.ic_car),
    MUSIC(R.string.setup_music, R.drawable.ic_music),
    ALERTS(R.string.setup_alerts, R.drawable.ic_alerts),
    ASSISTANT(R.string.settings_assistant, R.drawable.ic_mic),
    BATTERY(R.string.setup_battery, R.drawable.ic_bolt),
    NOTIFICATIONS(R.string.setup_notifications, R.drawable.ic_info),
}

/** What the one button of a row does. */
enum class SetupAction(@param:StringRes val label: Int) {
    OPEN_CAR(R.string.setup_do_open_car),
    USE_CAR(R.string.setup_do_use_car),
    TURN_ON_MUSIC(R.string.setup_do_turn_on),
    TURN_ON_ALERTS(R.string.setup_do_turn_on),
    MUSIC_SWITCH(R.string.setup_do_android),
    ALERTS_SWITCH(R.string.setup_do_android),
    ALLOW_RESTRICTED(R.string.setup_do_restricted),
    SET_UP_ASSISTANT(R.string.setup_do_set_up),
    TURN_ON_ASSISTANT(R.string.setup_do_turn_on),
    READY_FOR_CAR(R.string.setup_do_see_missing),
    ALLOW_BATTERY(R.string.setup_do_allow),
    ALLOW_BACKGROUND(R.string.setup_do_allow),
    ALLOW_NOTIFICATIONS(R.string.setup_do_allow),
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

internal data class SetupSection(val mark: SetupMark, val rows: List<SetupRow>) {
    fun visible(showCompleted: Boolean): List<SetupRow> = if (mark == SetupMark.READY && !showCompleted) emptyList() else rows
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
        val byMark = rows.groupBy { it.mark }
        return listOf(SetupMark.NEEDS_YOU, SetupMark.OPTIONAL, SetupMark.READY).mapNotNull { mark ->
            byMark[mark]?.let { SetupSection(mark, it) }
        }
    }

    fun rows(f: SetupFacts): List<SetupRow> = listOfNotNull(
        car(f),
        access(SetupItem.MUSIC, f.music, f, SetupAction.TURN_ON_MUSIC, SetupAction.MUSIC_SWITCH, R.string.setup_music_detail),
        access(SetupItem.ALERTS, f.alerts, f, SetupAction.TURN_ON_ALERTS, SetupAction.ALERTS_SWITCH, BannerAccess.ASKS),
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
