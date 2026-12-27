// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.render.FocusSurface
import dev.quantumbagel.autobahn.theme.Appearance
import dev.quantumbagel.autobahn.theme.AutobahnTheme
import dev.quantumbagel.autobahn.theme.ThemeResolver
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.assistant.android.ui.CompactTalkSurface
import dev.quantumbagel.autobahn.assistant.android.ui.talkDetailsVisible
import dev.quantumbagel.autobahn.assistant.android.ui.TalkSurface
import dev.quantumbagel.autobahn.talk.AssistantHost
import dev.quantumbagel.autobahn.talk.TalkMicrophone
import dev.quantumbagel.autobahn.talk.TalkSurfaceKind
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor

/**
 * The assistant's Talk panel over Home, on the surface it was opened from: [TalkSurface] on the phone,
 * [CompactTalkSurface] on the car display. It is a panel, not a page: it never covers the rail
 * ([LocalRailEdge]), nothing behind it is dimmed, and a touch outside it reaches the dashboard as usual.
 *
 * Placement: compose it last inside a full-size `Box` over the dashboard, with [LocalRailEdge] (and, for the car,
 * [LocalDashSurface]) provided around it. It is a short bar at the Home end of the rail, and grows into the conversation
 * from the same corner at the same width. Movement is drawn only (see `SurfaceMotion.kt`): opening and expanding show
 * the microphone's state from the first frame, and closing removes everything in the same frame.
 *
 * Close is [AssistantHost.closeTalk]: the task is cancelled, a reply stops, the microphone is released, the
 * conversation stays. On the car, the head unit's Back key is Close too; on the phone, system Back is (`AutobahnApp`,
 * asked before any other Back handler). A surface that can show settings gives [onOpenSettings]: then "Open settings" is
 * offered, and goes to the assistant's own page. Talk closes first.
 *
 * Whether this surface is on screen is reported to the host from its lifecycle, so the microphone is never open while
 * its indicator cannot be seen.
 */
@Composable
fun TalkOverlay(container: AppContainer, surface: TalkSurfaceKind, onOpenSettings: (() -> Unit)? = null) {
    val a = container.assistant
    ReportOnScreen(a, surface)
    val open by a.openOn.collectAsState()
    if (open != surface) return
    // The car screen's own back dispatcher: declared after the car's sheets, so it is asked first while Talk is open.
    if (surface == TalkSurfaceKind.CAR) BackHandler { a.closeTalk() }
    val state by a.runtime.talk.collectAsState()
    // Which microphone listens: a privacy fact, said in one quiet line of the panel. Read again when the car changes.
    val link by container.car.state.collectAsState()
    val carMicrophone = remember(link) { a.microphone() == TalkMicrophone.CAR }
    val context = LocalContext.current
    val home by container.controller.stateOn(surface == TalkSurfaceKind.CAR).collectAsState()
    // Closing Talk drops this preference. A confirmation temporarily takes precedence without changing it.
    var expanded by remember(surface) { mutableStateOf(false) }
    var toggles by remember(surface) { mutableIntStateOf(0) }
    val details = talkDetailsVisible(state, expanded)
    val toggle: (() -> Unit)? = if (state.confirmation == null) ({ expanded = !expanded; toggles++ }) else null
    TalkPanel(home.document?.theme ?: ThemeRef(), details, toggles, surfaceStill()) { fill ->
        when (surface) {
            TalkSurfaceKind.PHONE -> TalkSurface(
                state, a::onTalkIntent, fill,
                onClose = a::closeTalk,
                onOpenSettings = onOpenSettings?.let { { a.closeTalk(); container.phonePages.open(SettingsPage.ASSISTANT) } },
                onAllowMicrophone = { openAppInfo(context) },
                carMicrophone = carMicrophone,
                details = details,
                onToggleDetails = toggle,
            )

            TalkSurfaceKind.CAR -> CompactTalkSurface(
                state,
                a::onTalkIntent,
                fill,
                onClose = a::closeTalk,
                carMicrophone = carMicrophone,
                details = details,
                onToggleDetails = toggle,
            )
        }
    }
}

/** Android's page for this app, with its permissions: once the microphone was refused for good, Android asks no more. */
private fun openAppInfo(context: Context) {
    val page = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
    try {
        context.startActivity(page)
    } catch (e: RuntimeException) {
        Log.w("Autobahn", "could not open the app's Android settings: ${e.javaClass.simpleName}")
    }
}

/**
 * The bar and the conversation share one frame, as tall as what is in it. No scrim; only the frame takes touches.
 * [toggles] counts the times it was expanded or minimized by hand: the pressed control goes away with the old form. A
 * confirmation that expands it by itself moves no focus, so a key pressed at that moment cannot answer it.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TalkPanel(
    theme: ThemeRef, details: Boolean, toggles: Int, still: Boolean, content: @Composable (Modifier) -> Unit,
) {
    val rail = LocalRailEdge.current
    // Talk is drawn in the rail's own dark tones in every theme: part of the rail, never lost against a window.
    val hostDark = LocalPalette.current.appearance != Appearance.DAY
    val palette = remember(theme.mode, theme.accent, hostDark) { ThemeResolver.overlay(theme, hostDark) }
    val room = rail.room()
    val corner = homeCorner(rail.dock)
    val outline = if (palette.appearance == Appearance.HIGH_CONTRAST) palette.outline.toColor() else Color.Unspecified
    val arrived = settled(remember { Animatable(if (still) 1f else 0f) }, still, TALK_MILLIS)
    val growth = rememberGrowth(details, still)
    val focus = remember { FocusRequester() }
    RecoverFocus(focus, toggles, lost = toggles > 0)
    FocusSurface(focus, asks = true)
    BoxWithConstraints(
        // On its way in it must not cross the rail.
        Modifier.fillMaxSize().padding(room).consumeWindowInsets(room).clipToBounds()
            .semantics { testTagsAsResourceId = true },
    ) {
        // On a short, wide area the conversation may use the whole height; on a tall one the dashboard stays in view.
        // Measured without the keyboard: above it the panel uses what is left.
        val tallest = if (maxHeight < SHORT_BELOW && maxWidth >= WIDE_FROM) maxHeight else maxHeight * 0.6f
        AutobahnTheme(palette) {
            Box(Modifier.fillMaxSize().imePadding().padding(Dash.space2)) {
                Box(
                    Modifier
                        .align(corner)
                        .widthIn(max = PANEL_WIDTH)
                        .fillMaxWidth()
                        .heightIn(max = if (details) tallest else Dp.Unspecified)
                        // Never faded in: an open microphone is announced from the first frame.
                        .arriving(rail.dock, travels = true, fromAlpha = 1f, arrived)
                        .growingSurface(growth, corner, palette.surface.toColor(), outline)
                        .testTag(TAG_TALK_PANEL)
                        // No pane title: a screen reader would say it into the microphone that is opening.
                        .semantics { isTraversalGroup = true }
                        // Touches on the panel stay in it (none falls through to a window behind); it adds no action.
                        .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
                        .focusRequester(focus)
                        .focusGroup()
                        .graphicsLayer { alpha = 0.5f + 0.5f * growth.shown() },
                ) {
                    // The controls are at the bottom. Hanging from a rail at the top, a reply that gets longer would
                    // push Stop down under the finger, so there the panel has its full height from the start.
                    content(if (details && corner.verticalBias < 0f) Modifier.fillMaxHeight() else Modifier)
                }
            }
        }
    }
}

private val SHORT_BELOW = 620.dp
private val WIDE_FROM = 640.dp

/** The bar and the conversation, so expanding only adds height. */
private val PANEL_WIDTH = 472.dp

/**
 * Tells the host while this surface can show the Talk overlay: the phone's activity at least started (it stays started
 * behind the permission prompt), the car's screen resumed (`:car` keeps it only started while the car shows its own
 * screen). Leaving composition (activity recreation, Home leaving the screen) counts as off screen.
 */
@Composable
private fun ReportOnScreen(host: AssistantHost, surface: TalkSurfaceKind) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(host, surface, lifecycle) {
        val needed = if (surface == TalkSurfaceKind.CAR) Lifecycle.State.RESUMED else Lifecycle.State.STARTED
        var shown = false
        fun sync() {
            val now = lifecycle.currentState.isAtLeast(needed)
            if (now != shown) {
                shown = now
                host.onSurfaceShown(surface, now)
            }
        }

        val observer = LifecycleEventObserver { _, _ -> sync() }
        lifecycle.addObserver(observer)
        sync()
        onDispose {
            lifecycle.removeObserver(observer)
            if (shown) host.onSurfaceShown(surface, false)
        }
    }
}
