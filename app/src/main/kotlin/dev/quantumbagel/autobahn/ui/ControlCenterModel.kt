// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.annotation.StringRes
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.WirelessStatus
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.talk.TalkMicrophone
import dev.quantumbagel.autobahn.theme.Appearance

/**
 * The corner of the content area nearest the rail's status target, which is the first slot of every rail. A bar's first
 * slot is on the left in every language. Side rails also use physical, not text-relative, coordinates.
 */
internal fun controlCenterAnchor(dock: DockPosition?): Alignment = when (dock) {
    DockPosition.START, DockPosition.TOP, null -> AbsoluteAlignment.TopLeft
    DockPosition.END -> AbsoluteAlignment.TopRight
    DockPosition.BOTTOM -> AbsoluteAlignment.BottomLeft
}

/** Whether there can be banners at all. Control Center only says so; granting access stays in the phone's settings. */
internal enum class BannerAvailability(@param:StringRes private val onPhone: Int, @param:StringRes private val onCar: Int) {
    OFF(R.string.control_center_banners_setup, R.string.control_center_banners_setup_car),
    NEEDS_ACCESS(R.string.control_center_banners_permission, R.string.control_center_banners_permission_car),
    READY(R.string.home_banner_empty, R.string.home_banner_empty);

    /** What an empty list says: why, and where to change it from the display it is on. */
    @StringRes
    fun hint(car: Boolean): Int = if (car) onCar else onPhone
}

internal fun bannerAvailability(enabled: Boolean, granted: Boolean): BannerAvailability = when {
    !enabled -> BannerAvailability.OFF
    !granted -> BannerAvailability.NEEDS_ACCESS
    else -> BannerAvailability.READY
}

@StringRes
internal fun bannersState(availability: BannerAvailability, paused: Boolean): Int = when (availability) {
    BannerAvailability.OFF -> R.string.control_center_banners_off
    BannerAvailability.NEEDS_ACCESS -> R.string.control_center_banners_access
    BannerAvailability.READY -> if (paused) R.string.control_center_paused else R.string.control_center_on
}

/** [forNow]: Control Center changed it, and the saved theme is another one. */
@StringRes
internal fun nightState(drawn: Appearance, forNow: Boolean = false): Int = when (drawn) {
    Appearance.NIGHT -> if (forNow) R.string.control_center_on_for_now else R.string.control_center_on
    Appearance.DAY -> if (forNow) R.string.control_center_off_for_now else R.string.control_center_off
    Appearance.HIGH_CONTRAST -> R.string.control_center_high_contrast
}

/**
 * The microphone that is open now, or null. [carOpen] is the car session's own report. [talkListening] is Talk's, which
 * can be on the other display; [talkUses] is the one it captures from.
 */
internal fun openMicrophone(carOpen: Boolean, talkListening: Boolean, talkUses: TalkMicrophone): TalkMicrophone? = when {
    carOpen -> TalkMicrophone.CAR
    talkListening -> talkUses
    else -> null
}

@StringRes
internal fun microphoneState(open: TalkMicrophone?): Int = when (open) {
    TalkMicrophone.CAR -> R.string.control_center_microphone_car
    TalkMicrophone.PHONE -> R.string.control_center_microphone_phone
    null -> R.string.control_center_microphone_off
}

/**
 * What the connection is doing beyond its status line or, with no car, why wireless failed. Null: [reason], the
 * session's own explanation, is the one to show, if there is one. "Connecting" is not explained: the status line says it.
 */
@StringRes
internal fun connectionDetail(link: CompanionLink, phase: Phase, wireless: WirelessStatus, reason: String?): Int? = when {
    link != CompanionLink.NONE -> companionDetail(link, phase, wireless)
    wireless.failure == WirelessStage.SESSION && wireless.problem == null && reason != null -> null
    else -> wirelessDetail(wireless, phase)
}.takeUnless { it == R.string.car_phase_connecting_detail }
