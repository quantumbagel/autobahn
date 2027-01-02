// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import android.os.Handler
import android.os.Looper
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.display.AppSize
import dev.quantumbagel.autobahn.home.AppPaneAction
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.render.AppPaneRenderer
import dev.quantumbagel.autobahn.render.LocalResizeViews
import dev.quantumbagel.autobahn.render.PaneModel
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.LocalWorkspace
import dev.quantumbagel.autobahn.ui.SecondaryButton
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.PaneTarget
import dev.quantumbagel.autobahn.windows.pane.AppLeftReason
import dev.quantumbagel.autobahn.windows.pane.AppPane
import dev.quantumbagel.autobahn.windows.pane.AppPaneController
import dev.quantumbagel.autobahn.windows.pane.PaneCover
import dev.quantumbagel.autobahn.windows.pane.PaneDisplayParams
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneNotice
import dev.quantumbagel.autobahn.windows.pane.PaneState
import dev.quantumbagel.autobahn.windows.pane.rememberAppPaneController
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

/**
 * The composed app panes' `:windows` controllers by pane id, so Home's Back and keyboard focus reach the app.
 * Registered and used on the main thread; [back] and [focus] may be called from any thread.
 */
class AppPaneControllers(private val main: Handler = Handler(Looper.getMainLooper())) : AppPaneControl {
    // Several per pane while the phone and the car picture both compose it; one of them shows it.
    private class Binding(val generation: Int, val pane: PaneId, val car: Boolean, val controller: AppPaneController)
    private val controllers = HashMap<Int, MutableList<Binding>>()

    fun register(number: Int, generation: Int, pane: PaneId, car: Boolean, controller: AppPaneController) {
        controllers.getOrPut(number) { mutableListOf() }.add(Binding(generation, pane, car, controller))
    }

    fun unregister(number: Int, controller: AppPaneController) {
        controllers[number]?.let { list ->
            list.removeAll { it.controller === controller }
            if (list.isEmpty()) controllers.remove(number)
        }
    }

    /** The view that shows the pane now (not "Shown on another screen"). */
    internal fun showing(number: Int): AppPaneController? =
        controllers[number]?.lastOrNull { !it.controller.isShownElsewhere }?.controller

    /** A notification must never follow a task handed to another display or reopened in a new attempt. */
    internal fun owner(slot: AppPaneSlot, car: Boolean): AppPaneController? =
        controllers[slot.number]?.singleOrNull { !it.controller.isShownElsewhere }
            ?.takeIf { it.car == car && it.pane == slot.pane && it.generation == slot.generation }?.controller

    /** For a notification tap, only target an unambiguous, confirmed app display. Called on Main. */
    fun displayFor(packageName: String): Int? = controllers.keys.mapNotNull { displayFor(it, packageName) }.singleOrNull()

    fun displayFor(number: Int, packageName: String): Int? {
        val state = showing(number)?.state as? dev.quantumbagel.autobahn.windows.pane.PaneState.Interactive
        return state?.takeIf { it.component.substringBefore('/') == packageName && it.displayId > 0 }?.displayId
    }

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
 * A pane drawn as anything but [AppPaneShow.LIVE], or being moved, takes no input: `:windows` denies by default and asks for
 * every forwarded touch event, Back and focus request, and once a frame during a gesture.
 */
class WindowsAppPanes(
    private val controllers: AppPaneControllers,
    /** App windows' state and Turn on, as a window offers them. */
    private val helper: () -> WindowTurnOn,
    /** The phone's lock as the windows on the car or on the phone feel it. */
    private val lock: (onCar: Boolean) -> StateFlow<PhoneLock>,
    /** Whether the layout still has a window for the running app with this `:windows` id and generation. */
    private val hasWindow: (number: Int, generation: Int) -> Boolean,
    private val onEvent: (PaneEvent) -> Unit,
    private val onNotice: (PaneNotice) -> Unit = {},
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
        val size = frame?.prefs?.profiles?.collectAsState()?.value?.get(render.packageName)?.size ?: AppSize.AUTOMATIC
        val dpi = AppPanePresenter.densityDpi(pane.densityDpi, profile.densityDpi, LocalDensity.current.density * size.factor)
        val car = frame?.workspace?.car == true
        key(render.number) {
            val controller = rememberAppPaneController()
            val views = LocalResizeViews.current
            DisposableEffect(render.number, render.generation, controller, views, pane.id, car) {
                views?.put(pane.id, controller)
                controllers.register(render.number, render.generation, pane.id, car, controller)
                onDispose {
                    views?.remove(pane.id, controller)
                    controllers.unregister(render.number, controller)
                }
            }
            val turnOn = helper()
            val mode by turnOn.mode.collectAsState()
            val starting by turnOn.starting.collectAsState()
            val phone by lock(false).collectAsState()
            val here by lock(car).collectAsState()
            val cover = WindowCovers.of(render, WindowSituation(mode, starting, here, !car, phone))
            val press: (CoverAction) -> Unit = { button ->
                when (button) {
                    CoverAction.TURN_ON -> turnOn.turnOn()
                    CoverAction.DETAILS -> turnOn.details()
                    else -> button.home?.let { send(SurfaceIntent.AppPaneButton(pane.id, it)) }
                }
            }
            // The last declined input's hint, on the pane the tap came from; a new decline refreshes it.
            var hint by remember { mutableStateOf<Int?>(null) }
            var hintSeq by remember { mutableIntStateOf(0) }
            LaunchedEffect(hintSeq) {
                if (hint != null) {
                    delay(DeclineHints.SHOWN_MILLIS)
                    hint = null
                }
            }
            val words = cover?.words()
            val visible = render.show == AppPaneShow.LIVE && !render.transforming
            val allowed = { visible && lock(car).value == PhoneLock.OPEN && turnOn.mode.value is ModeState.On }
            val live = visible && render.interactiveHere && here == PhoneLock.OPEN && mode is ModeState.On &&
                render.covered == null && cover == null
            val keys = remember(render.generation, live) { HostedKeys() }
            // A display can have moved, locked or started resizing since the last frame.
            fun available() = live && allowed() && controller.state is PaneState.Interactive && !controller.isShownElsewhere
            fun openFullScreen(): Boolean {
                if (car || !available()) return false
                keys.leave()
                send(SurfaceIntent.AppPaneButton(pane.id, AppPaneAction.OPEN_ON_PHONE))
                return true
            }
            val canPress = live || (car && visible && cover?.action != null)
            val driven = if (!canPress) Modifier else Modifier.hostedKeys(
                keys,
                live = live,
                phoneLabel = render.label.takeUnless { car },
                openFullScreen = { openFullScreen() },
                onEnter = {
                    if (!available()) return@hostedKeys false
                    send(SurfaceIntent.AppPaneTouched(pane.id))
                    // Giving Android's physical keyboard to the virtual display would take Escape away from us.
                    if (car) controller.focusApp()
                    hint = if (car) R.string.hosted_keys_inside else R.string.hosted_keys_phone
                    hintSeq++
                    true
                },
                press = { cover?.action?.let(press) },
                forward = { available() && controller.key(it) },
            )
            Box(Modifier.fillMaxSize().then(driven), contentAlignment = Alignment.Center) {
                AppPane(
                    paneId = render.number,
                    generation = render.generation,
                    target = PaneTarget(render.packageName, label = render.label),
                    // A page on the phone, which is put away in the car.
                    onOpenGuide = { if (!car) turnOn.details() },
                    modifier = Modifier.fillMaxSize()
                        // Watches, never consumes: the app still gets the touch.
                        .pointerInput(pane.id, visible) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                if (allowed()) send(SurfaceIntent.AppPaneTouched(pane.id))
                            }
                        },
                    interactionAllowedProvider = allowed,
                    elsewhereLabel = render.elsewhereLabel,
                    displayParams = PaneDisplayParams(densityDpi = dpi, preferredFps = paneFps(load)),
                    controller = controller,
                    look = paneLook(),
                    cover = words,
                    onCoverAction = { cover?.action?.let(press) },
                    onCoverSecondAction = { cover?.secondAction?.let(press) },
                    onCoverThirdAction = { cover?.thirdAction?.let(press) },
                    // Settings, the companion page or no car display: the app goes on. A closed window closes it.
                    keepWhenReleased = { hasWindow(render.number, render.generation) },
                    onCar = car,
                    onEvent = onEvent,
                    onNotice = { n ->
                        onNotice(n)
                        DeclineHints.of(n)?.let {
                            hint = it
                            hintSeq++
                        }
                    },
                )
                if (words != null && car) KeyCover(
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
                    // Behind the phone's lock Back reaches nothing, and the cover says what to do.
                    render.covered?.takeIf { cover == null || phone == PhoneLock.OPEN }?.let { reason ->
                        CoveredBanner(
                            reason,
                            // In the car the phone is put away.
                            onPhone = { send(SurfaceIntent.AppPaneButton(pane.id, AppPaneAction.OPEN_ON_PHONE)) }
                                .takeIf { !car && reason == AppLeftReason.DENIED_SURFACE },
                        ) { send(SurfaceIntent.AppPaneButton(pane.id, AppPaneAction.BACK)) }
                    }
                    if (!car && live && keys.focused && !keys.inside) {
                        HintLine(stringResource(R.string.hosted_keys_enter, render.label))
                        SecondaryButton(stringResource(R.string.app_pane_open_full_screen), { openFullScreen() })
                    } else hint?.takeUnless { repeats(it, render.covered) }?.let {
                        if (keys.inside || (it != R.string.hosted_keys_inside && it != R.string.hosted_keys_phone)) HintLine(stringResource(it))
                    }
                }
            }
        }
    }
}

/** The same words with the app's name as their heading. */
internal fun PaneCover.naming(app: String): PaneCover =
    copy(message = app, detail = listOfNotNull(message, detail).joinToString("\n"))

/** The banner of a [covered] app says this already, and has the Back that this only talks about. */
internal fun repeats(@StringRes hint: Int, covered: AppLeftReason?): Boolean =
    covered != null && (hint == R.string.app_pane_declined_app_left || hint == R.string.app_pane_declined_denied_surface)

/**
 * "This app opened another screen", with Back, which returns to the app (it was not restarted). A permission question or another screen of
 * Android's can only be answered outside: [onPhone] opens the app there.
 */
@Composable
private fun CoveredBanner(reason: AppLeftReason, onPhone: (() -> Unit)?, onBack: () -> Unit) {
    val palette = LocalPalette.current
    val back: @Composable () -> Unit = { SecondaryButton(stringResource(R.string.app_pane_back), onBack) }
    Surface(color = palette.surfaceRaised.toColor(), shape = Dash.control) {
        Column(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f, fill = false)) {
                    Text(
                        stringResource(R.string.app_pane_covered),
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.onSurface.toColor(),
                    )
                    if (reason == AppLeftReason.DENIED_SURFACE) {
                        Text(
                            stringResource(if (onPhone == null) R.string.app_pane_covered_system else R.string.app_pane_covered_system_open),
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.onSurface.toColor(),
                        )
                    }
                }
                if (onPhone == null) Box(Modifier.padding(start = Dash.space2)) { back() }
            }
            if (onPhone != null) Row(
                Modifier.padding(top = Dash.space1), horizontalArrangement = Arrangement.spacedBy(Dash.space2),
            ) {
                SecondaryButton(stringResource(R.string.app_pane_open_full_screen), onPhone)
                back()
            }
        }
    }
}

/** Read out, and no obstacle: a touch on it goes to the app underneath. */
@Composable
private fun HintLine(hint: String) {
    val palette = LocalPalette.current
    Text(
        hint,
        style = MaterialTheme.typography.bodyLarge,
        color = palette.onSurface.toColor(),
        maxLines = 3,
        modifier = Modifier.padding(top = Dash.space2).clip(Dash.control).background(palette.surfaceRaised.toColor())
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(horizontal = Dash.space4, vertical = Dash.space2),
    )
}
