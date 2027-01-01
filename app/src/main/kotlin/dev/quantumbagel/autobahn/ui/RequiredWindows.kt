// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.content.ActivityNotFoundException
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.input.CarInputMode
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.home.HomeApp
import dev.quantumbagel.autobahn.prefs.AppPrefs
import dev.quantumbagel.autobahn.render.FocusSurface
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.R as WindowsR
import dev.quantumbagel.autobahn.windows.ui.TurnOnAppWindowsPage

/** Both displays wait for the handshake and for Home to apply it. Safe start has its own recovery-only layout. */
internal fun requiredWindowSetup(mode: ModeState, applied: Boolean, safeStart: Boolean): ModeState? = when {
    safeStart -> null
    mode !is ModeState.On -> mode
    !applied -> ModeState.Connecting
    else -> null
}

/**
 * App windows ran before and nobody turned it off, so an update of Autobahn or a restart of the phone ended the helper. After either, all that is left
 * is [ModeState.Off].
 */
internal fun startsAgain(mode: ModeState, prefs: AppPrefs?): Boolean =
    mode == ModeState.Off && prefs?.appWindowsRan == true && prefs.keepAppWindowsOn

/**
 * What the car shows meanwhile: what is wrong, that the phone has the next step, and Exit, which is on the edge otherwise. It can take the
 * place of the dashboard at any moment, so a press that was meant for that only lights Exit.
 */
@Composable
internal fun RequiredOnPhone(container: AppContainer, mode: ModeState) {
    val starting by container.windowTurnOn.starting.collectAsState(false)
    val palette = LocalPalette.current
    val car = LocalInputModeManager.current as? CarInputMode
    val before = remember { car?.asked }
    val exit = remember { FocusRequester() }
    if (car?.asked != before) FocusSurface(exit)
    val comes = starting || mode is ModeState.Connecting
    Box(Modifier.fillMaxSize().padding(Dash.space6), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 720.dp), Arrangement.spacedBy(Dash.space3), Alignment.CenterHorizontally) {
            Text(
                stringResource(
                    when {
                        comes -> WindowsR.string.windows_pane_connecting
                        mode is ModeState.Lost -> WindowsR.string.windows_pane_needs_restart
                        mode is ModeState.Unsupported -> WindowsR.string.windows_pane_unsupported
                        else -> WindowsR.string.windows_pane_off
                    },
                ),
                Modifier.semantics {
                    heading()
                    liveRegion = LiveRegionMode.Polite
                },
                color = palette.onSurface.toColor(), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center,
            )
            if (!comes && mode !is ModeState.Unsupported) Text(
                stringResource(R.string.windows_required_on_phone), color = palette.onSurfaceMuted.toColor(),
                style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center,
            )
            Box(Modifier.padding(top = Dash.space3).widthIn(max = PAGE_WIDTH).focusRequester(exit).focusGroup()) { ExitButton(container) }
        }
    }
}

@Composable
internal fun RequiredWindows(container: AppContainer, mode: ModeState, car: CarStatus) {
    val context = LocalContext.current
    val prefs by container.prefs.state.collectAsState()
    val again = startsAgain(mode, prefs)
    CompositionLocalProvider(LocalOnPaper provides false) { Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            val width = Modifier.widthIn(max = 640.dp).fillMaxWidth()
            Text(
                stringResource(if (again) R.string.windows_required_again else R.string.windows_required_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = width.padding(horizontal = 20.dp, vertical = 12.dp).semantics { heading() },
            )
            if (again) Body(stringResource(R.string.windows_required_again_detail), width.padding(horizontal = 20.dp))
            val turnOn = container.windowTurnOn
            val starting by turnOn.startingItself.collectAsState()
            LifecycleResumeEffect(turnOn) {
                turnOn.inFront(true)
                onPauseOrDispose { turnOn.inFront(false) }
            }
            TurnOnAppWindowsPage(
                guide = container.windows.guide,
                mode = mode,
                onTurnOff = turnOn::turnOff,
                shizuku = turnOn.shizuku,
                modifier = width.weight(1f),
                showState = false,
                starting = starting,
                onAsked = turnOn::asked,
                again = again,
            )
            if (car.projecting) {
                val stop = if (car.simulated) container.developer?.stopSimulated else ({ CarProjection.stop(context) })
                if (stop != null) SecondaryButton(stringResource(R.string.car_companion_stop), stop)
            }
            // A reboot can leave this page behind Android's Home button, with no other launcher accessible.
            if (container.homeApp.held) {
                var missing by remember { mutableStateOf(false) }
                SecondaryButton(stringResource(R.string.windows_required_home), onClick = {
                    try {
                        context.startActivity(HomeApp.settings())
                    } catch (_: ActivityNotFoundException) {
                        missing = true
                    } catch (_: SecurityException) {
                        missing = true
                    }
                })
                if (missing) Body(stringResource(R.string.home_app_none))
            }
        }
    } }
}
