// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import android.content.Context
import android.os.PowerManager
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsPage as AssistantPage
import dev.quantumbagel.autobahn.assistant.port.AlertChoice
import dev.quantumbagel.autobahn.assistant.port.AutobahnPort
import dev.quantumbagel.autobahn.assistant.port.OwnPage
import dev.quantumbagel.autobahn.assistant.port.OwnSetting
import dev.quantumbagel.autobahn.assistant.port.OwnStatus
import dev.quantumbagel.autobahn.assistant.provider.Verbosity
import dev.quantumbagel.autobahn.banners.BannerAccess
import dev.quantumbagel.autobahn.banners.homeBanners
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.history.ConnectionHistory
import dev.quantumbagel.autobahn.car.history.Reached
import dev.quantumbagel.autobahn.car.output.Load
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.wireless.WirelessProjection
import dev.quantumbagel.autobahn.carlink.CarSource
import dev.quantumbagel.autobahn.carlink.loadLine
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.display.AppAlerts
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.display.KeepScreenOn
import dev.quantumbagel.autobahn.display.UnitChoice
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeController
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.prefs.StartChoice
import dev.quantumbagel.autobahn.settings.ICON_SCALES
import dev.quantumbagel.autobahn.settings.TEXT_SCALES
import dev.quantumbagel.autobahn.ui.CompanionLink
import dev.quantumbagel.autobahn.ui.PhonePages
import dev.quantumbagel.autobahn.ui.companionLink
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import java.util.Locale
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Autobahn's own settings, alerts, connection and pages for the assistant. Each goes to the owner that a person's own tap goes to, and
 * is read back there.
 */
internal class OwnAutobahn(
    private val context: Context,
    private val scope: CoroutineScope,
    private val controller: HomeController,
    private val pages: PhonePages,
    private val assistant: () -> AssistantHost,
    private val source: () -> CarSource,
    private val load: () -> Load,
    private val usedOn: () -> StartChoice?,
    private val now: () -> Long = System::currentTimeMillis,
) : AutobahnPort {
    private val display get() = DisplayPreferences.get(context)
    private val access get() = BannerAccess(context)

    override val onCar: Boolean get() = assistant().display == TalkSurfaceKind.CAR

    // ------------------------------------------------------------------ settings

    private fun theme(): ThemeRef? = controller.state.value.document?.theme

    private fun step(setting: OwnSetting, scales: List<Pair<Double, Int>>, scale: Double): String =
        setting.values[scales.indices.minBy { abs(scales[it].first - scale) }]

    override suspend fun settings(): Map<OwnSetting, String> = buildMap {
        theme()?.let {
            put(OwnSetting.TEXT_SIZE, step(OwnSetting.TEXT_SIZE, TEXT_SCALES, it.textScale))
            put(OwnSetting.ICON_SIZE, step(OwnSetting.ICON_SIZE, ICON_SCALES, it.iconScale))
        }
        put(
            OwnSetting.UNITS,
            when (display.units.value) {
                UnitChoice.AUTOMATIC -> "automatic"
                UnitChoice.METRIC -> "kilometers"
                UnitChoice.US -> "us"
                UnitChoice.UK -> "uk"
            },
        )
        put(OwnSetting.KEEP_SCREEN_ON, KeepScreenOn.of(display.chrome.value.keepScreenOn, usedOn()).name.lowercase())
        put(OwnSetting.ANSWER_LENGTH, assistant().runtime.settings.value.settings.provider.verbosity.name.lowercase())
    }

    override suspend fun set(setting: OwnSetting, value: String) {
        when (setting) {
            // As the Appearance page does it: for every display.
            OwnSetting.TEXT_SIZE -> look { it.copy(textScale = TEXT_SCALES[setting.values.indexOf(value)].first) }
            OwnSetting.ICON_SIZE -> look { it.copy(iconScale = ICON_SCALES[setting.values.indexOf(value)].first) }
            OwnSetting.UNITS -> display.setUnits(
                when (value) {
                    "kilometers" -> UnitChoice.METRIC
                    "us" -> UnitChoice.US
                    "uk" -> UnitChoice.UK
                    // Who says no more than miles keeps the degrees they are used to.
                    "miles" -> if (UnitSystem.of(Locale.getDefault().country) == UnitSystem.US) UnitChoice.US else UnitChoice.UK
                    else -> UnitChoice.AUTOMATIC
                },
            )

            OwnSetting.KEEP_SCREEN_ON -> display.updateChrome { it.copy(keepScreenOn = KeepScreenOn.valueOf(value.uppercase())) }
            OwnSetting.ANSWER_LENGTH -> {
                val wanted = Verbosity.valueOf(value.uppercase())
                assistant().runtime.onSettingsIntent(SettingsIntent.SetVerbosity(wanted))
                withTimeoutOrNull(TAKES_MS) { assistant().runtime.settings.first { it.settings.provider.verbosity == wanted } }
            }

            // These two are edits of the display the person asks from, which the tool makes itself.
            OwnSetting.THEME, OwnSetting.BUTTONS_SIDE -> Unit
        }
    }

    private suspend fun look(change: (ThemeRef) -> ThemeRef) {
        val wanted = change(theme() ?: return)
        controller.onIntent(EditIntent.SetTheme(wanted))
        withTimeoutOrNull(TAKES_MS) { controller.state.first { it.document?.theme == wanted } }
    }

    // ------------------------------------------------------------------ alerts

    override suspend fun alerts(packageName: String): AlertChoice = when (display.profile(packageName).alerts) {
        AppAlerts.BANNER -> AlertChoice.SHOW
        AppAlerts.SILENT -> AlertChoice.SILENT
        AppAlerts.MUTED -> AlertChoice.MUTE
    }

    override suspend fun setAlerts(packageName: String, choice: AlertChoice) {
        val alerts = when (choice) {
            AlertChoice.SHOW -> AppAlerts.BANNER
            AlertChoice.SILENT -> AppAlerts.SILENT
            AlertChoice.MUTE -> AppAlerts.MUTED
        }
        display.updateProfile(packageName) { it.copy(alerts = alerts) }
        withContext(Dispatchers.Main.immediate) { homeBanners.applyAlerts { display.profile(it).alerts } }
    }

    override val onlyCalls: Boolean get() = homeBanners.onlyCalls

    override suspend fun showOnlyCalls(on: Boolean) = withContext(Dispatchers.Main.immediate) { homeBanners.onlyCalls = on }

    override suspend fun messagesOff(): String? = when {
        !access.enabled -> context.getString(R.string.own_messages_off)
        !access.granted -> context.getString(R.string.own_messages_no_access)
        else -> null
    }

    override suspend fun callsOff(): String? = context.getString(R.string.own_calls_off).takeUnless { access.calls && access.granted }

    // ------------------------------------------------------------------ the connection

    override suspend fun status(): OwnStatus {
        val phase = source().state.value.phase
        val last = withContext(Dispatchers.IO) { ConnectionHistory.of(context).let { it.load(); it.records.value.firstOrNull() } }
        val age = last?.let { now() - it.startedAt - it.durationMs }
        val end = if (last == null || age !in 0..LATELY_MS) null else context.getString(
            if (last.reached == Reached.PICTURE) R.string.own_last_end else R.string.own_last_try, ago(age!!), context.getString(ConnectionWords.why(last)),
        )
        return OwnStatus(
            connected = phase == Phase.PROJECTING || phase == Phase.WAITING_FOR_CAR_SCREEN,
            connection = context.getString(ConnectionWords.now(phase, WirelessProjection.state.value.active)),
            // What is held back is known only while there is a car. How warm the phone is, Android says at any time.
            lastEnd = end, load = (loadLine(load()) ?: R.string.own_warm.takeIf { warm() })?.let(context::getString),
        )
    }

    private fun warm(): Boolean = context.getSystemService(PowerManager::class.java).currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE

    private fun ago(ms: Long): String {
        val minutes = (ms / 60_000).toInt()
        return when {
            minutes < 1 -> context.getString(R.string.own_just_now)
            minutes < 60 -> context.resources.getQuantityString(R.plurals.own_minutes_ago, minutes, minutes)
            else -> context.resources.getQuantityString(R.plurals.own_hours_ago, minutes / 60, minutes / 60)
        }
    }

    // ------------------------------------------------------------------ pages and Exit

    override suspend fun open(page: OwnPage): Boolean = withContext(Dispatchers.Main.immediate) {
        when (page) {
            OwnPage.PROVIDER_AND_KEY -> AssistantPage.PROVIDER
            OwnPage.WHEN_TO_ASK -> AssistantPage.ASKING
            OwnPage.PRIVATE_DATA, OwnPage.RECORDINGS -> AssistantPage.PRIVACY
            OwnPage.APP_PERMISSIONS -> AssistantPage.APPS
            OwnPage.READY_FOR_THE_CAR -> AssistantPage.READY
            OwnPage.SEARCH -> AssistantPage.SEARCH
            OwnPage.WHAT_CAN_I_SAY -> AssistantPage.SAYINGS
            OwnPage.ASSISTANT -> AssistantPage.MAIN
            else -> null
        }?.let { assistant().runtime.onSettingsIntent(SettingsIntent.Open(it, recordings = page == OwnPage.RECORDINGS)) }
        val wanted = when (page) {
            OwnPage.SETUP -> SettingsPage.SETUP
            OwnPage.APPEARANCE -> SettingsPage.APPEARANCE
            OwnPage.DASHBOARD -> SettingsPage.DASHBOARD
            OwnPage.LAYOUTS -> SettingsPage.LAYOUTS
            OwnPage.APPS -> SettingsPage.APPS
            OwnPage.APP_WINDOWS -> SettingsPage.APP_WINDOWS
            OwnPage.CAR_DISPLAY -> SettingsPage.CAR_SCREEN
            OwnPage.NOTIFICATIONS -> SettingsPage.NOTIFICATIONS
            OwnPage.AUTOMATIONS -> SettingsPage.AUTOMATIONS
            OwnPage.BACKUP -> SettingsPage.BACKUP
            OwnPage.HEALTH -> SettingsPage.HEALTH
            OwnPage.PRIVACY -> SettingsPage.PRIVACY
            OwnPage.ASSISTANT, OwnPage.PROVIDER_AND_KEY, OwnPage.WHEN_TO_ASK, OwnPage.PRIVATE_DATA, OwnPage.RECORDINGS, OwnPage.APP_PERMISSIONS,
            OwnPage.READY_FOR_THE_CAR, OwnPage.SEARCH, OwnPage.WHAT_CAN_I_SAY -> SettingsPage.ASSISTANT
        }
        pages.open(wanted)
        withTimeoutOrNull(TAKES_MS) { pages.request.first { it == null } }
        val there = pages.request.value == null
        // Nobody wants it any more once they were told that it didn't open.
        if (!there) pages.shown(wanted)
        there
    }

    override fun carComesBack(): String? {
        val car = source()
        val wireless = WirelessProjection.state.value.active
        // A simulated one is closed where it was started.
        if (car.simulated || companionLink(car.state.value.phase, wireless) == CompanionLink.NONE) return null
        return context.getString(if (wireless) R.string.own_back_wireless else R.string.own_back_cable)
    }

    override fun closeCar() {
        scope.launch {
            delay(CLOSES_MS)
            if (!source().simulated) CarProjection.stop(context)
        }
    }

    private companion object {
        const val TAKES_MS = 1_500L
        const val LATELY_MS = 24 * 3_600_000L

        /** Long enough for "Closing the car display." */
        const val CLOSES_MS = 2_500L
    }
}
