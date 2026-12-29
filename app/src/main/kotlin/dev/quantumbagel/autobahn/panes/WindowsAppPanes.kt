// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.collectAsState
import dev.quantumbagel.autobahn.display.AppOrientation
import dev.quantumbagel.autobahn.ui.LocalWorkspace
import dev.quantumbagel.autobahn.ui.SecondaryButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.windows.pane.AppLeftReason
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.output.Load
import dev.quantumbagel.autobahn.carlink.paneFps
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.home.AppPaneAction
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.render.AppPaneRenderer
import dev.quantumbagel.autobahn.render.LocalResizeViews
import dev.quantumbagel.autobahn.render.LocalWindowMenu
import dev.quantumbagel.autobahn.render.PaneModel
import dev.quantumbagel.autobahn.windows.PaneTarget
import dev.quantumbagel.autobahn.windows.pane.AppPane
import dev.quantumbagel.autobahn.windows.pane.AppPaneController
import dev.quantumbagel.autobahn.windows.pane.PaneCover
import dev.quantumbagel.autobahn.windows.pane.PaneDisplayParams
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneNotice
import dev.quantumbagel.autobahn.windows.pane.PaneState
import dev.quantumbagel.autobahn.windows.pane.rememberAppPaneController

/**
 * The composed app panes' `:windows` controllers by pane id, so Home's Back and keyboard focus reach the app.
 * Registered and used on the main thread; [back] and [focus] may be called from any thread.
 */
class AppPaneControllers(private val main: Handler = Handler(Looper.getMainLooper())) : AppPaneControl {
    // Several per pane while the phone and the car picture both compose it; one of them shows it.
    private val controllers = HashMap<Int, MutableList<AppPaneController>>()

    fun register(number: Int, controller: AppPaneController) {
        controllers.getOrPut(number) { mutableListOf() }.add(controller)
    }

    fun unregister(number: Int, controller: AppPaneController) {
        controllers[number]?.let { list ->
            list.removeAll { it === controller }
            if (list.isEmpty()) controllers.remove(number)
        }
    }

    /** The view that shows the pane now (not "Shown on another screen"). */
    private fun showing(number: Int): AppPaneController? =
        controllers[number]?.lastOrNull { !it.isShownElsewhere }

    /** For a notification tap, only target an unambiguous, confirmed app display. Called on Main. */
    fun displayFor(packageName: String): Int? = controllers.keys.mapNotNull { number ->
        val state = showing(number)?.state as? dev.quantumbagel.autobahn.windows.pane.PaneState.Interactive
        state?.takeIf { it.component.substringBefore('/') == packageName && it.displayId > 0 }?.displayId
    }.singleOrNull()

    override fun back(number: Int) {
        main.post { showing(number)?.back() }
    }

    override fun focus(number: Int) {
        main.post { showing(number)?.focusApp() }
    }
}

/**
 * App panes through `:windows`' [AppPane], in whichever host composes the dashboard (the phone's window or the
 * car's `Presentation`). The pane id is `:core`'s pane's stable number and the generation its current attempt; the
 * app sees the density `:core` solved for it; every event goes to [onEvent], which hands it to Home's pane runtime.
 *
 * Input reaches the app only while [interactionGate] says so **at that moment** (verified Park or off-trip): `:windows`
 * asks it for every forwarded touch event, Back and focus request, and once a frame during a gesture, so the car
 * starting to move cancels a finger already on the app without waiting for a recomposition. A pane drawn as anything
 * but [AppPaneShow.LIVE] never takes input. `:windows` denies by default; this always supplies the live gate.
 */
class WindowsAppPanes(
    private val controllers: AppPaneControllers,
    /** App windows' state and Turn on, as a window offers them. */
    private val helper: () -> WindowTurnOn,
    private val lock: StateFlow<PhoneLock>,
    /** Whether the layout still has a window for the running app with this `:windows` id and generation. */
    private val hasWindow: (number: Int, generation: Int) -> Boolean,
    private val onEvent: (PaneEvent) -> Unit,
    private val onNotice: (PaneNotice) -> Unit = {},
    private val interactionGate: () -> Boolean = { false },
    /** `:vehicle`'s sentence while hosted apps may not be operated; null while they may. */
    private val restrictedSentence: () -> String? = { null },
) : AppPaneRenderer {
    @Composable
    override fun Content(
        render: AppPaneRender,
        pane: PaneModel,
        profile: DisplayProfile,
        send: (SurfaceIntent) -> Unit
    ) {
        val frame = LocalWorkspace.current
        val load = frame?.workspace?.load?.collectAsState()?.value ?: Load()
        val prefs = frame?.prefs?.profiles?.collectAsState()?.value?.get(render.packageName)
        val dpi = AppPanePresenter.densityDpi(
            prefs?.densityDpi ?: pane.densityDpi,
            profile.densityDpi,
            LocalDensity.current.density
        )
        val shape = when (prefs?.orientation) {
            AppOrientation.LANDSCAPE -> Modifier.aspectRatio(4f / 3f)
            AppOrientation.PORTRAIT -> Modifier.aspectRatio(3f / 4f)
            else -> Modifier.fillMaxSize()
        }
        key(render.number) {
            val controller = rememberAppPaneController()
            val views = LocalResizeViews.current
            DisposableEffect(render.number, controller, views, pane.id) {
                views?.put(pane.id, controller)
                controllers.register(render.number, controller)
                onDispose {
                    views?.remove(pane.id, controller)
                    controllers.unregister(render.number, controller)
                }
            }
            val front = frame?.front
            LaunchedEffect(front, render.generation) {
                if (front == null || front.pane != pane.id) return@LaunchedEffect
                // A resize can settle asynchronously. Never queue a focus request past this selection.
                repeat(80) {
                    val workspace = frame.workspace
                    if (workspace.front !== front || !workspace.canSwitch() || workspace.switching ||
                        workspace.guests.active.value || controller.isShownElsewhere) return@LaunchedEffect
                    val current = controller.state
                    if (current?.isTerminal == true) return@LaunchedEffect
                    if (current is PaneState.Interactive && current.displayId > 0 &&
                        current.component.substringBefore('/') == front.pkg) {
                        workspace.guests.history.used(front.pkg)
                        controller.focusApp()
                        return@LaunchedEffect
                    }
                    delay(150)
                }
            }
            // Choosing the app of a failed window again brings it to the front and tries it again.
            LaunchedEffect(front) {
                if (front != null && front.pane == pane.id && render.failed) {
                    send(SurfaceIntent.AppPaneButton(pane.id, AppPaneAction.RETRY))
                }
            }
            val turnOn = helper()
            val mode by turnOn.mode.collectAsState()
            val step by turnOn.step.collectAsState()
            val locked by lock.collectAsState()
            val cover = WindowCovers.of(render, WindowSituation(mode, step, locked, frame?.workspace?.car != true))
            val press: (CoverAction) -> Unit = { button ->
                when (button) {
                    CoverAction.TURN_ON -> turnOn.turnOn()
                    CoverAction.DETAILS -> turnOn.details()
                    else -> button.home?.let { send(SurfaceIntent.AppPaneButton(pane.id, it)) }
                }
            }
            // The last declined input's hint, on the pane the tap came from; a new decline refreshes it.
            var hint by remember { mutableStateOf<DeclineHint?>(null) }
            var hintSeq by remember { mutableIntStateOf(0) }
            // Don't leave it over the app once it no longer holds.
            LaunchedEffect(render.interactionAllowed) {
                if (render.interactionAllowed && hint is DeclineHint.Driving) hint = null
            }
            LaunchedEffect(hintSeq) {
                if (hint != null) {
                    delay(DeclineHints.SHOWN_MILLIS)
                    hint = null
                }
            }
            val words = cover?.words()
            // On the phone a keyboard types into the app itself once a finger or its pin chose it.
            val openMenu = LocalWindowMenu.current.takeIf { frame?.workspace?.car == true }
            val keys = remember { HostedKeys() }
            val driven = if (openMenu == null) Modifier else Modifier.hostedKeys(
                keys,
                live = cover == null && render.show == AppPaneShow.LIVE && render.interactionAllowed,
                onEnter = {
                    send(SurfaceIntent.AppPaneTouched(pane.id))
                    controller.focusApp()
                    hint = DeclineHint.Plain(R.string.hosted_keys_inside)
                    hintSeq++
                },
                press = { cover?.action?.let(press) },
                hold = { openMenu(pane.id) },
                forward = controller::key,
            )
            Box(Modifier.fillMaxSize().then(driven), contentAlignment = Alignment.Center) {
                AppPane(
                    paneId = render.number,
                    generation = render.generation,
                    target = PaneTarget(render.packageName, label = render.label),
                    onOpenGuide = turnOn::details,
                    modifier = shape
                        // Watches, never consumes: the app still gets the touch.
                        .pointerInput(pane.id) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                send(SurfaceIntent.AppPaneTouched(pane.id))
                            }
                        },
                    interactionAllowedProvider = {
                        render.show == AppPaneShow.LIVE && !render.transforming && interactionGate() &&
                                (front == null || (front.pane == pane.id && frame.workspace.front === front &&
                                        frame.workspace.guests.available(frame.workspace.car)))
                    },
                    elsewhereLabel = render.elsewhereLabel,
                    displayParams = PaneDisplayParams(densityDpi = dpi, preferredFps = paneFps(prefs?.preferredFps, load)),
                    controller = controller,
                    look = paneLook(),
                    cover = words,
                    onCoverAction = { cover?.action?.let(press) },
                    onCoverSecondAction = { cover?.secondAction?.let(press) },
                    // Settings, the companion page or no car display: the app goes on. A closed window closes it.
                    keepWhenReleased = { hasWindow(render.number, render.generation) },
                    onEvent = onEvent,
                    onNotice = { n ->
                        onNotice(n)
                        DeclineHints.of(n, restrictedSentence)?.let {
                            hint = it
                            hintSeq++
                        }
                    },
                )
                if (words != null && openMenu != null) KeyCover(
                    // Drawn over the words that name the app, so it says the name itself.
                    words.naming(render.label),
                    onAction = { cover.action?.let(press) }, onSecondAction = { cover.secondAction?.let(press) },
                )
                Column(
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(8.dp)
                        .widthIn(max = 560.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    render.covered?.let { reason ->
                        CoveredBanner(reason) { send(SurfaceIntent.AppPaneButton(pane.id, AppPaneAction.BACK)) }
                    }
                    hint?.takeUnless { it.repeats(render.covered) }?.let { HintLine(it) }
                }
            }
        }
    }
}

/** The same words with the app's name as their heading. */
internal fun PaneCover.naming(app: String): PaneCover =
    copy(message = app, detail = listOfNotNull(message, detail).joinToString("\n"))

/** The banner of a [covered] app says this already, and has the Back that this only talks about. */
internal fun DeclineHint.repeats(covered: AppLeftReason?): Boolean = covered != null && this is DeclineHint.Plain &&
        (text == R.string.app_pane_declined_app_left || text == R.string.app_pane_declined_denied_surface)

/** "This app opened another screen", with Back, which returns to the app (it was not restarted). */
@Composable
private fun CoveredBanner(reason: AppLeftReason, onBack: () -> Unit) {
    val palette = LocalPalette.current
    Surface(color = palette.surfaceRaised.toColor(), shape = Dash.control) {
        Row(
            Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f, fill = false)) {
                Text(
                    stringResource(R.string.app_pane_covered),
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.onSurface.toColor(),
                )
                if (reason == AppLeftReason.DENIED_SURFACE) {
                    Text(
                        stringResource(R.string.app_pane_covered_system),
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.onSurface.toColor(),
                    )
                }
            }
            SecondaryButton(stringResource(R.string.app_pane_back), onBack, Modifier.padding(start = Dash.space2), onCard = true)
        }
    }
}

/** Read out, and no obstacle: a touch on it goes to the app underneath. */
@Composable
private fun HintLine(hint: DeclineHint) {
    val palette = LocalPalette.current
    val text = when (hint) {
        is DeclineHint.Driving -> hint.sentence
        is DeclineHint.Plain -> stringResource(hint.text)
    }
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        color = palette.onSurface.toColor(),
        maxLines = 3,
        modifier = Modifier.padding(top = Dash.space2).clip(Dash.control).background(palette.surfaceRaised.toColor())
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = Dash.space4, vertical = Dash.space2),
    )
}
