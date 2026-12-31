// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.content.ActivityNotFoundException
import android.os.Build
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.mounted.HomeApp
import dev.quantumbagel.autobahn.prefs.PreloadedAppPrefs
import dev.quantumbagel.autobahn.windows.ModeState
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
 * is [ModeState.Off]. [PreloadedAppPrefs.Answer.keepAppWindowsOn] alone doesn't say it ran: the first press on Get Shizuku stores that, too.
 */
internal fun startsAgain(mode: ModeState, answer: PreloadedAppPrefs.Answer?): Boolean =
    mode == ModeState.Off && answer?.choice != null && answer.keepAppWindowsOn

@Composable
internal fun RequiredWindows(container: AppContainer, mode: ModeState, car: CarStatus) {
    val context = LocalContext.current
    val answer by container.prefs.answer.collectAsState()
    val again = startsAgain(mode, answer)
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            val width = Modifier.widthIn(max = 640.dp).fillMaxWidth()
            Text(
                stringResource(if (again) R.string.windows_required_again else R.string.windows_required_title),
                style = MaterialTheme.typography.headlineSmall,
                modifier = width.padding(horizontal = 24.dp, vertical = 12.dp).semantics { heading() },
            )
            if (again) Body(stringResource(R.string.windows_required_again_detail), width.padding(horizontal = 24.dp))
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                Body(stringResource(R.string.windows_required_android), width.padding(horizontal = 24.dp))
            } else {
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
            }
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
                if (missing) Body(stringResource(R.string.mounted_home_none))
            }
        }
    }
}
