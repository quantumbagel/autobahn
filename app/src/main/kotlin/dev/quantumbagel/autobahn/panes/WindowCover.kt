// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.home.AppPaneAction
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.ui.DashSurface
import dev.quantumbagel.autobahn.ui.LocalDashSurface
import dev.quantumbagel.autobahn.ui.paneFailureText
import dev.quantumbagel.autobahn.ui.targetSize
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.pane.AppLeftReason
import dev.quantumbagel.autobahn.windows.pane.PaneCover
import dev.quantumbagel.autobahn.windows.pane.PaneFailure
import dev.quantumbagel.autobahn.windows.pane.PaneLook
import dev.quantumbagel.autobahn.windows.R as WindowsR

/** A button in a window that does not show its app. [home] is what Home does for it; the others are the helper's. */
enum class CoverAction(@get:StringRes val label: Int, val home: AppPaneAction? = null) {
    TRY_AGAIN(R.string.action_retry, AppPaneAction.RETRY),
    OPEN_ON_PHONE(R.string.app_pane_open_on_phone, AppPaneAction.OPEN_ON_PHONE),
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
)

/** What decides, besides the window itself, whether its app can run on this display. */
data class WindowSituation(
    val mode: ModeState,
    val step: HelperStep = HelperStep.NONE,
    /** What keeps apps from running in this display's windows. */
    val lock: PhoneLock = PhoneLock.OPEN,
    val onPhone: Boolean = true,
    /** The phone's own lock, behind which the car's windows may go on. */
    val phone: PhoneLock = lock,
    /** They will, from the next time the phone is unlocked on. */
    val afterUnlock: Boolean = false,
)

/**
 * Decides what an app window says, the same on the phone and on the car display. Null leaves it to `:windows`: the app
 * itself, that it is starting, or that it is on another display. Pure.
 */
object WindowCovers {
    fun of(render: AppPaneRender, now: WindowSituation): WindowCover? = when {
        // Off screen a running app is drawn as off, too: only the mode says that it really is.
        render.show == AppPaneShow.OFF && now.mode !is ModeState.On -> off(render, now)

        // The car display goes on while the phone is locked, but the apps in its windows do not unless that was allowed. When it
        // is unlocked they are tried again without being asked, so there is no button.
        render.show == AppPaneShow.LIVE && !now.onPhone && now.lock != PhoneLock.OPEN -> WindowCover(
            if (now.lock == PhoneLock.LOCKED) R.string.window_phone_locked else R.string.window_phone_asleep,
            detail = R.string.window_phone_locked_then.takeIf { now.afterUnlock },
        )

        // What the app shows or asks there is only for the person at the phone, and its own screen can't be seen now either.
        render.show == AppPaneShow.LIVE && !now.onPhone && now.phone != PhoneLock.OPEN && onlyOnPhone(render) -> WindowCover(
            if (now.phone == PhoneLock.LOCKED) R.string.window_phone_locked else R.string.window_phone_asleep,
            detail = if (render.protected || render.failure == PaneFailure.PROTECTED) R.string.window_protected else R.string.window_asks_locked,
        )

        render.show == AppPaneShow.LIVE && (render.protected || render.failure == PaneFailure.PROTECTED) -> WindowCover(
            R.string.window_protected,
            action = CoverAction.OPEN_ON_PHONE,
            // A screen inside the app can be left. An app that is closed by it can only be tried again.
            secondAction = if (render.failed) CoverAction.TRY_AGAIN else CoverAction.BACK,
        )

        render.show == AppPaneShow.LIVE && render.failure == PaneFailure.ASKS_FIRST -> WindowCover(
            R.string.window_asks,
            detail = R.string.window_asks_detail,
            action = CoverAction.OPEN_ON_PHONE,
            secondAction = CoverAction.TRY_AGAIN,
        )

        render.show == AppPaneShow.LIVE && render.failed -> WindowCover(
            R.string.window_failed,
            detail = render.failure?.let(::paneFailureText),
            sentence = render.reason.takeIf { render.failure == null },
            action = CoverAction.TRY_AGAIN,
            secondAction = CoverAction.CLOSE,
        )

        else -> null
    }

    private fun onlyOnPhone(render: AppPaneRender): Boolean = render.covered == AppLeftReason.DENIED_SURFACE ||
            render.protected || render.failure == PaneFailure.PROTECTED || render.failure == PaneFailure.ASKS_FIRST

    private fun off(render: AppPaneRender, now: WindowSituation): WindowCover {
        val instead = if (render.offerOpenOnPhone) CoverAction.OPEN_ON_PHONE else CoverAction.CLOSE
        val mode = now.mode
        return when {
            mode is ModeState.Unsupported ->
                WindowCover(WindowsR.string.windows_pane_unsupported, action = CoverAction.DETAILS, secondAction = instead)

            mode == ModeState.Connecting || now.step == HelperStep.STARTING ->
                WindowCover(WindowsR.string.windows_pane_connecting)

            else -> WindowCover(
                // The phone opened the page that says it at length.
                stepOnPhone(now.step).takeUnless { now.onPhone }
                    ?: if (mode is ModeState.Lost) WindowsR.string.windows_pane_needs_restart
                    else WindowsR.string.windows_pane_off,
                action = CoverAction.TURN_ON,
                secondAction = instead,
            )
        }
    }

    /** What is left to do on the phone, in one sentence for the car display. */
    @StringRes
    private fun stepOnPhone(step: HelperStep): Int? = when (step) {
        HelperStep.NONE, HelperStep.STARTING -> null
        HelperStep.INSTALL_SHIZUKU -> R.string.window_phone_install
        HelperStep.START_SHIZUKU -> R.string.window_phone_start
        HelperStep.UPDATE_SHIZUKU -> R.string.window_phone_update
        HelperStep.ALLOW -> R.string.window_phone_allow
        HelperStep.RESTART_SHIZUKU -> R.string.window_phone_restart
        HelperStep.FAILED -> R.string.window_phone_failed
    }
}

/** The [cover] in this display's language, for `:windows` to draw. */
@Composable
internal fun WindowCover.words(): PaneCover = PaneCover(
    message = stringResource(message),
    detail = detail?.let { stringResource(it) } ?: sentence,
    action = action?.let { stringResource(it.label) },
    secondAction = secondAction?.let { stringResource(it.label) },
)

/** The theme and the sizes of the display being drawn, for what `:windows` writes in a window itself. */
@Composable
internal fun paneLook(): PaneLook {
    val palette = LocalPalette.current
    val density = LocalDensity.current
    val type = MaterialTheme.typography
    val car = LocalDashSurface.current == DashSurface.CAR
    val target = targetSize()
    return remember(palette, density, type, car, target) {
        with(density) {
            PaneLook(
                background = palette.surface,
                text = palette.onSurface,
                mutedText = palette.onSurfaceMuted,
                button = palette.accent,
                buttonText = palette.onAccent,
                secondButton = palette.surfaceRaised,
                secondButtonText = palette.onSurface,
                titlePx = (if (car) type.titleLarge else type.titleMedium).fontSize.toPx(),
                textPx = (if (car) type.bodyLarge else type.bodyMedium).fontSize.toPx(),
                buttonTextPx = (if (car) type.titleLarge else type.labelLarge).fontSize.toPx(),
                targetPx = target.roundToPx(),
                iconPx = 48.dp.roundToPx(),
                spacePx = Dash.space2.roundToPx(),
                cornerPx = Dash.controlCorner.toPx(),
            )
        }
    }
}
