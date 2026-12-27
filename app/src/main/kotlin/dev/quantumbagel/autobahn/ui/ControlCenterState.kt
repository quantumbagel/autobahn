// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.runtime.compositionLocalOf
import dev.quantumbagel.autobahn.banners.HomeBanner
import dev.quantumbagel.autobahn.banners.homeBanners
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.theme.Appearance
import java.lang.ref.WeakReference
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** One set for both displays, like the notifications they show. */
internal val temporaryControls by lazy { TemporaryControls { homeBanners.visible.value } }

/**
 * What Control Center changes for now. It lives in memory only: the saved theme, the banner settings, each app's alerts
 * and Android's notification access are never written, so ending an override always returns to exactly those. Main
 * thread. [showing] is the banner that is up at this moment.
 */
internal class TemporaryControls(private val showing: () -> HomeBanner? = { null }) {
    private val nightOverride = MutableStateFlow<Boolean?>(null)

    /** Night (true) or day (false) instead of the saved theme; null follows it. Apply it with [withNight]. */
    val night: StateFlow<Boolean?> = nightOverride.asStateFlow()

    private val paused = MutableStateFlow(false)

    /** No banner pops up on either display. Notifications still arrive, count as unread and are listed. */
    val bannersPaused: StateFlow<Boolean> = paused.asStateFlow()

    // Weak: a cleared notification's text must not stay in memory because of a pause.
    private var missed = WeakReference<HomeBanner?>(null)

    /**
     * [saved] is what the saved theme gives on the display that asks. Asking for just that ends the override, so an
     * automatic theme follows the light again. High contrast is an accessibility choice and is never overridden.
     */
    fun showNight(on: Boolean, saved: Appearance) {
        if (saved == Appearance.HIGH_CONTRAST) return
        nightOverride.value = on.takeIf { it != (saved == Appearance.NIGHT) }
    }

    fun pauseBanners(on: Boolean) {
        // The one that arrived during the pause is in the list; it must not pop up late.
        if (paused.value && !on) missed = WeakReference(showing())
        paused.value = on
    }

    fun mayPopUp(banner: HomeBanner): Boolean = !paused.value && missed.get() !== banner

    fun reset() {
        nightOverride.value = null
        pauseBanners(false)
    }

    /**
     * Ends the overrides with what they were made for: Night when the saved theme mode changes (in Settings, or a car's
     * remembered one), both when a car session ends. A dropped link that may come back is still the same session.
     * Collect it once, from app start. Without it an override lasts until it is switched back or the process ends. [onCar]
     * is what the car display shows, which may have a mode of its own; without a layout there it is the phone's.
     */
    suspend fun follow(
        home: Flow<HomeUiState>, car: Flow<CarStatus>, onCar: Flow<HomeUiState> = home,
    ): Unit = coroutineScope {
        launch {
            combine(home, onCar) { phone, its -> phone.mode?.let { it to (its.mode ?: it) } }
                .filterNotNull().distinctUntilChanged().collect { nightOverride.value = null }
        }
        launch {
            car.map { it.phase != CarLinkPhase.NONE }.distinctUntilChanged().collect { live -> if (!live) reset() }
        }
    }
}

private val HomeUiState.mode: ThemeMode? get() = document?.theme?.mode

/** The theme to draw while [TemporaryControls.night] is [night]. Never save the result. */
internal fun ThemeRef.withNight(night: Boolean?): ThemeRef =
    if (night == null || mode == ThemeMode.HIGH_CONTRAST) this
    else copy(mode = if (night) ThemeMode.NIGHT else ThemeMode.DAY)

/** What only the host of a display can give Control Center. A control whose part is missing is not drawn. */
internal data class ControlCenterHost(
    /**
     * What the saved theme resolves to on this display, without the override. Set it only where the display is drawn
     * with [withNight]; null hides Night.
     */
    val savedAppearance: Appearance? = null,
    /** Shows the phone's companion page. Used on the phone only. */
    val openCompanion: (() -> Unit)? = null,
    /** Ends a simulated session, which `CarProjection` does not own; null hides Stop for one. */
    val stopSimulated: (() -> Unit)? = null,
    /** Opens Settings, Notifications. Used on the phone only; null leaves the sentence that says where it is. */
    val openNotifications: (() -> Unit)? = null,
)

internal val LocalControlCenterHost = compositionLocalOf { ControlCenterHost() }
