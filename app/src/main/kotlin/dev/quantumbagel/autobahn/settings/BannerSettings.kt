// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.banners.BannerAccess
import dev.quantumbagel.autobahn.banners.CarBanners
import dev.quantumbagel.autobahn.banners.homeBanners
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.PrimaryButton
import dev.quantumbagel.autobahn.ui.SectionTitle
import dev.quantumbagel.autobahn.ui.bannerApp

/**
 * What Autobahn takes from Android's notifications, each use with a switch of its own. What a switch lets others see is said
 * on it, and what Android's access covers over the button that asks for it. How it all works is one step away.
 */
@Composable
internal fun BannerSettings(onOpenApps: () -> Unit) {
    val context = LocalContext.current
    val access = remember(context) { BannerAccess(context) }
    var enabled by remember(access) { mutableStateOf(access.enabled) }
    var calls by remember(access) { mutableStateOf(access.calls) }
    var turns by remember(access) { mutableStateOf(access.turns) }
    var assistant by remember(access) { mutableStateOf(access.assistant) }
    var granted by remember(access) { mutableStateOf(access.granted) }
    var previews by remember(access) { mutableStateOf(access.previews) }
    var includePrivate by remember(access) { mutableStateOf(access.includePrivate) }
    var onCar by remember(access) { mutableStateOf(access.onCar) }
    var onCarLocked by remember(access) { mutableStateOf(access.onCarLocked) }
    var unavailable by remember { mutableStateOf(false) }

    // One choice can end another: what is drawn is always what is stored.
    fun look() {
        enabled = access.enabled
        calls = access.calls
        turns = access.turns
        assistant = access.assistant
        granted = access.granted
        previews = access.previews
        includePrivate = access.includePrivate
        onCar = access.onCar
        onCarLocked = access.onCarLocked
    }

    fun use(change: BannerAccess.() -> Unit) {
        access.change()
        look()
        unavailable = false
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { look() }

    SettingsGroup {
        SwitchRow(stringResource(R.string.home_banner_enable), enabled, detail = stringResource(R.string.home_banner_summary)) {
            use { enable(it) }
        }
        SwitchRow(stringResource(R.string.call_setting), calls, detail = stringResource(R.string.call_setting_detail)) {
            use { showCalls(it) }
        }
        SwitchRow(stringResource(R.string.turn_setting), turns, detail = stringResource(R.string.turn_setting_detail)) {
            use { showTurns(it) }
        }
        SwitchRow(stringResource(R.string.assistant_messages_setting), assistant, detail = stringResource(R.string.assistant_messages_setting_detail)) {
            use { forAssistant(it) }
        }
    }
    val used = enabled || calls || turns || assistant
    val openAndroid = { unavailable = !access.openAndroidSettings() }
    if (used && granted) SettingsGroup {
        SettingRow(
            stringResource(R.string.home_banner_access), value = stringResource(R.string.home_banner_granted),
            detail = stringResource(R.string.home_banner_revoke),
        ) { openAndroid() }
    } else if (used) {
        Body(stringResource(R.string.home_banner_needs_access))
        PrimaryButton(stringResource(R.string.home_banner_manage), openAndroid, Modifier.fillMaxWidth())
    }
    if (unavailable) Body(stringResource(R.string.home_banner_unavailable))
    DetailsStep(
        listOf(
            R.string.home_banner_about, R.string.home_banner_limits, R.string.home_banner_calls_about,
            R.string.home_banner_replies_about, R.string.banner_unsorted_none,
        ).map { stringResource(it) }.joinToString("\n\n"),
        label = stringResource(R.string.home_banner_help),
    )
    if (!enabled) return

    val privateText: @Composable () -> Unit = {
        SwitchRow(
            stringResource(R.string.home_banner_private), includePrivate,
            detail = stringResource(R.string.home_banner_private_detail),
        ) { use { showPrivate(it) } }
    }
    SectionTitle(stringResource(R.string.home_banner_shown))
    SettingsGroup {
        SwitchRow(
            stringResource(R.string.home_banner_previews), previews,
            detail = stringResource(R.string.home_banner_preview_detail),
        ) { use { showPreviews(it) } }
        if (previews) privateText()
        SettingRow(
            stringResource(R.string.home_banner_by_app), detail = stringResource(R.string.home_banner_modes), onClick = onOpenApps,
        )
    }

    SectionTitle(stringResource(R.string.banner_car_title))
    SettingsGroup(Modifier.selectableGroup()) {
        for (choice in CarBanners.entries) ChoiceRow(stringResource(carBannersLabel(choice)), selected = choice == onCar) {
            use { showOnCar(choice) }
        }
    }
    if (access.onCarSays) SettingsGroup {
        SwitchRow(
            stringResource(R.string.banner_car_locked), onCarLocked, detail = stringResource(R.string.banner_car_locked_detail),
        ) { use { showOnCarLocked(it) } }
        // Once on the page: with summaries on it is beside those.
        if (!previews) privateText()
    } else Body(stringResource(R.string.banner_car_locked_app), muted = true)

    // Only what a display shows in full can be heard and answered.
    if (previews || onCar == CarBanners.TEXT) Body(stringResource(R.string.home_banner_actions_detail), muted = true)
    UnsortedApps(access)
}

/** Apps whose alerts do not say what kind they are, each with its own switch. Nothing until there is one. */
@Composable
private fun UnsortedApps(access: BannerAccess) {
    val unsorted by homeBanners.unsorted.collectAsState()
    var allowed by remember(access) { mutableStateOf(access.allowedApps) }
    val apps = remember(unsorted, access) { (unsorted + access.allowedApps).sorted() }
    if (apps.isEmpty()) return
    SectionTitle(stringResource(R.string.banner_unsorted_title))
    SettingsGroup {
        for (pkg in apps) key(pkg) {
            SwitchRow(bannerApp(pkg).label, pkg in allowed) {
                access.allowApp(pkg, it)
                allowed = access.allowedApps
            }
        }
    }
    Body(stringResource(R.string.banner_unsorted_detail), muted = true)
}

@StringRes
internal fun carBannersLabel(choice: CarBanners): Int = when (choice) {
    CarBanners.SAME -> R.string.banner_car_same
    CarBanners.APP -> R.string.banner_car_app
    CarBanners.SENDER -> R.string.banner_car_sender
    CarBanners.TEXT -> R.string.banner_car_text
}
