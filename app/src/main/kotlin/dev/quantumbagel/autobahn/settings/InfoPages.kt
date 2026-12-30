// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.SectionTitle

/**
 * What leaves the device, then, each closed until asked for, what is stored and what each permission is for. Every fact in
 * `docs/PRIVACY_AND_SECURITY.md` that a person decides about has its sentence here.
 */
@Composable
internal fun PrivacyPage(debugBuild: Boolean) {
    @Composable
    fun fact(title: Int, text: Int, more: Int? = null) =
        Fact(stringResource(title), stringResource(text), more?.let { stringResource(it) })

    SectionTitle(stringResource(R.string.privacy_leaves_title))
    Body(stringResource(R.string.info_leaves_summary))
    Body(stringResource(R.string.privacy_leaves_offline), muted = true)
    fact(R.string.privacy_leaves_car_title, R.string.privacy_leaves_car, R.string.privacy_leaves_car_more)
    fact(R.string.privacy_leaves_assistant_title, R.string.privacy_leaves_assistant, R.string.privacy_leaves_assistant_more)
    fact(R.string.info_leaves_speech_title, R.string.info_leaves_speech, R.string.info_leaves_speech_more)
    fact(R.string.info_leaves_weather_title, R.string.info_leaves_weather)
    fact(R.string.info_leaves_places_title, R.string.info_leaves_places)

    FoldGroup(stringResource(R.string.privacy_stored_title)) {
        InfoRow(R.string.privacy_stored_layouts_title, R.string.privacy_stored_layouts)
        InfoRow(R.string.info_stored_settings_title, R.string.info_stored_settings)
        InfoRow(R.string.privacy_stored_certificate_title, R.string.privacy_stored_certificate)
        InfoRow(R.string.privacy_stored_car_title, R.string.info_stored_cars, R.string.info_stored_cars_wireless)
        InfoRow(R.string.info_stored_connections_title, R.string.info_stored_connections)
        InfoRow(
            R.string.privacy_stored_assistant_title, R.string.privacy_stored_assistant, R.string.privacy_stored_assistant_more,
        )
        InfoRow(R.string.privacy_stored_places_title, R.string.privacy_stored_places)
        InfoRow(R.string.day_title, R.string.day_stored)
        InfoRow(R.string.privacy_stored_profiles_title, R.string.info_stored_backups)
        InfoRow(R.string.privacy_stored_health_title, R.string.privacy_stored_health)
        InfoRow(R.string.privacy_stored_windows_title, R.string.privacy_stored_windows)
    }
    FoldGroup(stringResource(R.string.info_asked)) {
        InfoRow(R.string.privacy_perm_mic_title, R.string.info_perm_mic)
        InfoRow(R.string.info_perm_calendar_title, R.string.info_perm_calendar)
        InfoRow(R.string.info_perm_quiet_title, R.string.info_perm_quiet)
        InfoRow(R.string.info_perm_location_title, R.string.info_perm_location)
        InfoRow(R.string.privacy_perm_notifications_title, R.string.privacy_perm_notifications)
        InfoRow(R.string.home_banner_media_title, R.string.home_banner_media_detail)
        InfoRow(R.string.home_banner_title, R.string.settings_banners_privacy, R.string.home_banner_limits)
        InfoRow(R.string.info_perm_consents_title, R.string.info_perm_consents)
        InfoRow(R.string.info_perm_people_title, R.string.info_perm_people)
        InfoRow(R.string.privacy_stored_windows_title, R.string.privacy_stored_windows_more)
        InfoRow(R.string.info_perm_wireless_title, R.string.info_perm_wireless)
        InfoRow(R.string.privacy_perm_usb_title, R.string.privacy_perm_usb)
        InfoRow(R.string.privacy_perm_battery_title, R.string.privacy_perm_battery)
        InfoRow(R.string.info_perm_files_title, R.string.info_perm_files)
    }
    FoldGroup(stringResource(R.string.info_granted)) {
        InfoRow(R.string.privacy_perm_internet_title, R.string.privacy_perm_internet)
        InfoRow(R.string.privacy_perm_fgs_title, R.string.privacy_perm_fgs)
        InfoRow(R.string.privacy_perm_wake_title, R.string.privacy_perm_wake)
        InfoRow(R.string.privacy_perm_network_title, R.string.privacy_perm_network)
        InfoRow(R.string.info_perm_state_title, R.string.info_perm_state)
        InfoRow(R.string.day_perm_alarms_title, R.string.day_perm_alarms)
        if (debugBuild) InfoRow(R.string.privacy_perm_debug_title, R.string.info_perm_debug)
    }
    Body(stringResource(R.string.info_delete), muted = true)
}

/** One fact in an opened group: its title, its sentence, and [more] where that is not all. */
@Composable
private fun InfoRow(@StringRes title: Int, @StringRes text: Int, @StringRes more: Int? = null) = GroupRow(
    stringResource(title), detail = listOfNotNull(stringResource(text), more?.let { stringResource(it) }).joinToString("\n"),
)

/** Version, the licence and where the source is; the third-party software in this build is closed until asked for. */
@Composable
internal fun AboutPage() {
    val context = LocalContext.current
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
    }
    Body(stringResource(R.string.about_version, version))
    Fact(stringResource(R.string.about_license_title), stringResource(R.string.about_license_body))
    Fact(stringResource(R.string.about_source_title), stringResource(R.string.about_source))
    val apache = stringResource(R.string.thirdparty_apache)
    FoldGroup(stringResource(R.string.about_third_party_title)) {
        // The runtime table of THIRD_PARTY_NOTICES.md.
        listOf(
            R.string.thirdparty_androidx,
            R.string.info_thirdparty_media,
            R.string.thirdparty_compose,
            R.string.thirdparty_kotlin,
            R.string.thirdparty_coroutines,
            R.string.thirdparty_serialization,
            R.string.info_thirdparty_others,
        ).forEach { GroupRow(stringResource(it), detail = apache) }
        GroupRow(stringResource(R.string.thirdparty_shizuku), detail = stringResource(R.string.thirdparty_mit))
        GroupRow(stringResource(R.string.about_weather))
        GroupRow(stringResource(R.string.about_places))
        GroupRow(stringResource(R.string.about_third_party_body))
    }
}
