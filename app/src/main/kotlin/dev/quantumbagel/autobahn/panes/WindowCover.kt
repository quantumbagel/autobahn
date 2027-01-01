// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import android.graphics.Typeface
import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.home.AppPaneAction
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.RoadFont
import dev.quantumbagel.autobahn.ui.DashSurface
import dev.quantumbagel.autobahn.ui.LocalDashSurface
import dev.quantumbagel.autobahn.ui.paneFailureText
import dev.quantumbagel.autobahn.ui.targetSize
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.R as WindowsR
import dev.quantumbagel.autobahn.windows.pane.AppLeftReason
import dev.quantumbagel.autobahn.windows.pane.PaneCover
import dev.quantumbagel.autobahn.windows.pane.PaneFailure
import dev.quantumbagel.autobahn.windows.pane.PaneLook

/** A button in a window that does not show its app. [home] is what Home does for it; the others are the helper's. */
enum class CoverAction(@get:StringRes val label: Int, val home: AppPaneAction? = null) {
    TRY_AGAIN(R.string.action_retry, AppPaneAction.RETRY),
    OPEN_ON_PHONE(R.string.app_pane_open_full_screen, AppPaneAction.OPEN_ON_PHONE),
    TURN_ON(WindowsR.string.windows_pane_open_guide),
    BACK(R.string.app_pane_back, AppPaneAction.BACK),
    DETAILS(WindowsR.string.windows_pane_details_guide),
    CLOSE(R.string.action_close, AppPaneAction.CLOSE),
}

/** What a window says instead of showing its app, and what can be done about it right there. */
data class WindowCover(
    @get:StringRes val message: Int,
    @get:StringRes val detail: Int? = null,
    /** `:core`'s own sentence, for a reason that has no words here. */
    val sentence: String? = null,
    val action: CoverAction? = null,
    val secondAction: CoverAction? = null,
    val thirdAction: CoverAction? = null,
)

/** What decides, besides the window itself, whether its app can run on this display. */
data class WindowSituation(
    val mode: ModeState,
    /** App windows is being started. */
    val starting: Boolean = false,
    /** What keeps apps from running in this display's windows. */
    val lock: PhoneLock = PhoneLock.OPEN,
    val onPhone: Boolean = true,
    /** The phone's own lock, behind which the car's windows may go on. */
    val phone: PhoneLock = lock,
)

/**
 * Decides what an app window says on the phone and on the car display. Null leaves it to `:windows`: the app itself, that it
 * is starting, or that it is on another display. The phone is put away in the car, so a window there offers nothing that opens
 * on it: it can be closed, and tried again where that can help. Pure.
 */
object WindowCovers {
    fun of(render: AppPaneRender, now: WindowSituation): WindowCover? = when {
        // Off screen a running app is drawn as off, too: only the mode says that it really is.
        render.show == AppPaneShow.OFF && now.mode !is ModeState.On -> off(render, now)

        // The car display goes on while the phone is locked, but the apps in its windows do not unless that was allowed. When it
        // is unlocked they are tried again without being asked, so there is no button.
        render.show == AppPaneShow.LIVE && !now.onPhone && now.lock != PhoneLock.OPEN -> WindowCover(
            if (now.lock == PhoneLock.LOCKED) R.string.window_phone_locked else R.string.window_phone_asleep,
        )

        // What the app shows or asks there is only for the person at the phone, and its own screen can't be seen now either.
        render.show == AppPaneShow.LIVE && !now.onPhone && now.phone != PhoneLock.OPEN && onlyOnPhone(render) -> WindowCover(
            if (now.phone == PhoneLock.LOCKED) R.string.window_phone_locked else R.string.window_phone_asleep,
            detail = if (render.protected || render.failure == PaneFailure.PROTECTED) R.string.window_protected else R.string.window_asks_locked,
        )

        // A screen inside the app can be left. An app that is closed by it can only be tried again.
        render.show == AppPaneShow.LIVE && (render.protected || render.failure == PaneFailure.PROTECTED) -> WindowCover(
            R.string.window_protected,
        ).offering(if (render.failed) CoverAction.TRY_AGAIN else CoverAction.BACK, now)

        render.show == AppPaneShow.LIVE && render.failure == PaneFailure.ASKS_FIRST -> WindowCover(
            R.string.window_asks,
            detail = if (now.onPhone) R.string.window_asks_detail else R.string.window_asks_later,
        ).offering(CoverAction.TRY_AGAIN, now)

        render.show == AppPaneShow.LIVE && render.failed -> WindowCover(
            R.string.window_failed,
            detail = render.failure?.let(::paneFailureText),
            sentence = render.reason.takeIf { render.failure == null },
            action = CoverAction.TRY_AGAIN,
            secondAction = CoverAction.CLOSE,
        )

        else -> null
    }

    /** For an app that only the phone's own screen can show: [here] is what can be done in the window itself. */
    private fun WindowCover.offering(here: CoverAction, now: WindowSituation) =
        if (now.onPhone) copy(action = CoverAction.OPEN_ON_PHONE, secondAction = here, thirdAction = CoverAction.CLOSE)
        else copy(action = here, secondAction = CoverAction.CLOSE)

    private fun onlyOnPhone(render: AppPaneRender): Boolean = render.covered == AppLeftReason.DENIED_SURFACE ||
            render.protected || render.failure == PaneFailure.PROTECTED || render.failure == PaneFailure.ASKS_FIRST

    private fun off(render: AppPaneRender, now: WindowSituation): WindowCover {
        val mode = now.mode
        val says = when {
            mode is ModeState.Unsupported -> WindowCover(WindowsR.string.windows_pane_unsupported)
            mode == ModeState.Connecting || now.starting -> return WindowCover(WindowsR.string.windows_pane_connecting)
            mode is ModeState.Lost -> WindowCover(WindowsR.string.windows_pane_needs_restart)
            else -> WindowCover(WindowsR.string.windows_pane_off)
        }
        if (!now.onPhone) return says.copy(
            detail = R.string.window_start_on_phone.takeUnless { mode is ModeState.Unsupported }, action = CoverAction.CLOSE,
        )
        return says.copy(
            action = if (mode is ModeState.Unsupported) CoverAction.DETAILS else CoverAction.TURN_ON,
            secondAction = CoverAction.OPEN_ON_PHONE.takeIf { render.offerOpenOnPhone },
            thirdAction = CoverAction.CLOSE,
        )
    }
}

/** The [cover] in this display's language, for `:windows` to draw. */
@Composable
internal fun WindowCover.words(): PaneCover = PaneCover(
    message = stringResource(message),
    detail = detail?.let { stringResource(it) } ?: sentence,
    action = action?.let { stringResource(it.label) },
    secondAction = secondAction?.let { stringResource(it.label) },
    thirdAction = thirdAction?.let { stringResource(it.label) },
)

/** The theme and the sizes of the display being drawn, for what `:windows` writes in a window itself. */
@Composable
internal fun paneLook(): PaneLook {
    val palette = LocalPalette.current
    val density = LocalDensity.current
    val type = MaterialTheme.typography
    val car = LocalDashSurface.current == DashSurface.CAR
    val target = targetSize()
    val fonts = LocalFontFamilyResolver.current
    fun font(weight: FontWeight) = fonts.resolve(RoadFont, weight)
    val title by font(FontWeight.SemiBold)
    val text by font(FontWeight.Normal)
    val button by font(FontWeight.Bold)
    return remember(palette, density, type, car, target, title, text, button) {
        with(density) {
            PaneLook(
                background = palette.surface,
                text = palette.onSurface,
                mutedText = palette.onSurfaceMuted,
                button = palette.signal,
                buttonText = palette.onSignal,
                secondButton = palette.surfaceRaised,
                secondButtonText = palette.onSurface,
                titlePx = (if (car) type.titleLarge else type.titleMedium).fontSize.toPx(),
                textPx = (if (car) type.bodyLarge else type.bodyMedium).fontSize.toPx(),
                buttonTextPx = (if (car) type.titleLarge else type.labelLarge).fontSize.toPx(),
                targetPx = target.roundToPx(),
                iconPx = 48.dp.roundToPx(),
                spacePx = Dash.space2.roundToPx(),
                cornerPx = Dash.controlCorner.toPx(),
                titleFont = title as? Typeface, textFont = text as? Typeface, buttonFont = button as? Typeface,
            )
        }
    }
}
