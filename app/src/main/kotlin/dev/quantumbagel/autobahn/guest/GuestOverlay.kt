// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.guest

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.banners.BannerTarget
import dev.quantumbagel.autobahn.car.output.Load
import dev.quantumbagel.autobahn.carlink.paneFps
import dev.quantumbagel.autobahn.display.AppOrientation
import dev.quantumbagel.autobahn.display.AppProfile
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.home.LaunchableApp
import dev.quantumbagel.autobahn.panes.HostedKeys
import dev.quantumbagel.autobahn.panes.KeyCover
import dev.quantumbagel.autobahn.panes.hostedKeys
import dev.quantumbagel.autobahn.render.FocusSurface
import dev.quantumbagel.autobahn.render.focusRing
import dev.quantumbagel.autobahn.render.outOfReach
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.panes.paneLook
import dev.quantumbagel.autobahn.ui.LocalWorkspace
import dev.quantumbagel.autobahn.ui.PrimaryButton
import dev.quantumbagel.autobahn.ui.SecondaryButton
import dev.quantumbagel.autobahn.ui.bannerApp
import dev.quantumbagel.autobahn.ui.launchables
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.PaneTarget
import dev.quantumbagel.autobahn.windows.pane.AppPane
import dev.quantumbagel.autobahn.windows.pane.PaneCover
import dev.quantumbagel.autobahn.windows.pane.PaneDisplayParams
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.rememberAppPaneController
import kotlinx.coroutines.delay

@Composable
internal fun BoxScope.GuestOverlay(guests: GuestWindows, onCar: Boolean) {
    val ui by guests.home.collectAsState()
    if (ui.appsOnCar != onCar) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val resumed by lifecycle.currentStateFlow.collectAsState()
    if (resumed != Lifecycle.State.RESUMED) return
    val context = LocalContext.current.applicationContext
    DisposableEffect(guests, context, onCar, lifecycle) {
        val detach = guests.attach(context, onCar, lifecycle)
        onDispose { detach() }
    }

    val current by guests.state.collectAsState()
    val guest = current ?: return
    val prefs = remember(context) { DisplayPreferences.get(context) }
    val profiles by prefs.profiles.collectAsState()
    val chrome by prefs.chrome.collectAsState()
    val profile = profiles[guest.packageName] ?: AppProfile()
    val mode by guests.mode.collectAsState()
    val apps = remember(ui.pinCandidates) { ui.launchables }
    val name = guestName(guest, apps) ?: bannerApp(guest.packageName).label
    key(guest.generation) {
        val controller = rememberAppPaneController()
        var protected by remember { mutableStateOf(false) }
        // displayFor has no flow, and a retained controller may already be Interactive (no new event).
        LaunchedEffect(guest, mode, ui.appInteraction, ui.appPanes, profile) {
            while (guests.state.value === guest) {
                guests.refresh(guest, controller)
                delay(if (guest.stage == Stage.WAITING) 150L else 500L)
            }
        }
        LaunchedEffect(guest.claim, guest.stage) {
            if (guest.stage == Stage.LIVE && guests.canInteract(guest)) controller.focusApp()
        }
        if (guests.canShow(guest) && (!guest.hosted || mode is ModeState.On)) {
            GuestPanel(guests, guest, name, onCar, chrome.hideHeaders && guest.hosted) {
                if (guest.hosted) {
                    val size = when (profile.orientation) {
                        AppOrientation.AUTO -> Modifier.fillMaxSize()
                        AppOrientation.PORTRAIT -> Modifier.aspectRatio(3f / 4f)
                        AppOrientation.LANDSCAPE -> Modifier.aspectRatio(4f / 3f)
                    }
                    val frame = LocalWorkspace.current
                    val load = frame?.workspace?.load?.collectAsState()?.value ?: Load()
                    val focus = remember { FocusRequester() }
                    val keys = remember { HostedKeys() }
                    val driven = if (!onCar || frame == null) Modifier else Modifier.focusRequester(focus).hostedKeys(
                        keys,
                        live = guest.stage == Stage.LIVE && !protected && guests.canInteract(guest),
                        onEnter = controller::focusApp,
                        press = {},
                        hold = {
                            frame.workspace.showOptions(LaunchableApp(guest.packageName, name), frame.dispatch)
                        },
                        forward = controller::key,
                    )
                    if (guest.stage != Stage.HIDDEN) FocusSurface(focus)
                    val cover = if (!protected) null else PaneCover(
                        stringResource(R.string.window_protected),
                        action = stringResource(leaveLabel(onCar)),
                        secondAction = stringResource(R.string.app_pane_back),
                    )
                    Box(Modifier.fillMaxSize().then(driven), contentAlignment = Alignment.Center) {
                        AppPane(
                            paneId = GUEST_PANE,
                            generation = guest.generation,
                            target = PaneTarget(guest.packageName, label = guest.label),
                            onOpenGuide = { guests.unavailable(guest) },
                            modifier = size,
                            displayParams = PaneDisplayParams(
                                densityDpi = profile.densityDpi,
                                preferredFps = paneFps(profile.preferredFps, load),
                            ),
                            controller = controller,
                            look = paneLook(),
                            cover = cover,
                            onCoverAction = { guests.leaveToPhone(guest) },
                            onCoverSecondAction = { controller.back() },
                            interactionAllowedProvider = { guests.canInteract(guest) },
                            keepWhenReleased = { guests.waits(guest) },
                            onEvent = {
                                if (it is PaneEvent.Protected) protected = it.on
                                guests.event(guest, controller, it)
                            },
                        )
                        if (cover != null && onCar) KeyCover(cover, { guests.leaveToPhone(guest) }, controller::back)
                    }
                    if (guest.stage == Stage.COVERED) {
                        Surface(Modifier.fillMaxSize(), color = LocalPalette.current.surface.toColor()) {
                            Column(
                                Modifier.verticalScroll(rememberScrollState()).padding(Dash.space6),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(Dash.space4),
                            ) {
                                Text(
                                    stringResource(R.string.desktop_task_lost),
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = LocalPalette.current.onSurface.toColor(),
                                )
                                PrimaryButton(
                                    stringResource(R.string.desktop_task_back),
                                    { guests.returnToApp(guest, controller) },
                                )
                            }
                        }
                    }
                } else {
                    GuestMessage(
                        guest.stage, onCar,
                        // Only a window that failed here, and only while there is something to try it with.
                        retry = if (mode is ModeState.On && !guest.claim.notification) ({ guests.retry(guest) }) else null,
                    ) { guests.openPhone(guest) }
                }
            }
        }
    }
}

/**
 * The app as the launcher names it now. A window opened from a notification only has the end of the package name, which is
 * no name to show: null then, and the caller asks Android. The window itself stays bound to [Guest.label].
 */
internal fun guestName(guest: Guest, apps: Map<String, LaunchableApp>): String? = apps[guest.packageName]?.label
    ?: guest.label.takeUnless { it == guest.packageName || it == guest.packageName.substringAfterLast('.') }

private fun leaveLabel(onCar: Boolean): Int = if (onCar) R.string.app_pane_open_on_phone else R.string.workspace_external

@Composable
private fun BoxScope.GuestPanel(
    guests: GuestWindows, guest: Guest, name: String, onCar: Boolean, collapsible: Boolean, content: @Composable () -> Unit,
) {
    val palette = LocalPalette.current
    val hidden = guest.stage == Stage.HIDDEN
    val close = stringResource(R.string.guest_window_close)
    val outside = stringResource(R.string.panel_outside)
    val dismissWindow = { guests.close(guest) }
    val target = if (onCar) Dash.CAR_TARGET else Dash.TARGET
    var controls by remember(guest.claim, collapsible) { mutableStateOf(!collapsible) }
    BoxWithConstraints(Modifier.matchParentSize().clipToBounds()) {
        if (!hidden) {
            // Separate sibling, not an ancestor: a gesture in the card must never dismiss or hit Home.
            Box(
                Modifier.fillMaxSize().background(Color.Black.copy(alpha = Dash.SCRIM_ALPHA))
                    // Keys have the window's Close and Back; focus on the dimmed area could not be seen.
                    .focusProperties { canFocus = false }
                    .semantics { contentDescription = outside }
                    .clickable(onClickLabel = close, onClick = dismissWindow)
            )
        }
        val full = guest.expanded && guest.hosted
        val compact = maxWidth < 600.dp
        val width = if (compact || full) maxWidth else (maxWidth * 0.52f).coerceIn(360.dp, 680.dp)
        val dock = if (guest.target == BannerTarget.LEFT) AbsoluteAlignment.CenterLeft else AbsoluteAlignment.CenterRight
        // Keep the AndroidView measured, not just transparent: SurfaceView owns a separate surface.
        val placement = if (hidden) Modifier.clipToBounds().clearAndSetSemantics { }.layout { measurable, constraints ->
            val child = measurable.measure(constraints)
            layout(child.width, child.height) { child.place(0, -child.height * 2) }
        }.outOfReach() else Modifier.semantics {
            paneTitle = name
            dismiss(close) { dismissWindow(); true }
        }
        Surface(
            modifier = Modifier.align(dock).width(width).fillMaxHeight(if (compact && !full) 0.88f else 1f)
                .padding(if (full) 0.dp else Dash.space2).then(placement),
            color = palette.surface.toColor(),
            shape = if (full) RectangleShape else RoundedCornerShape(Dash.windowCorner),
            border = if (full) null else BorderStroke(1.dp, palette.outline.toColor()),
        ) {
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier.fillMaxSize().padding(top = if (collapsible) 0.dp else target),
                    contentAlignment = Alignment.Center,
                ) {
                    content()
                    if (guest.stage == Stage.STARTING) {
                        LinearProgressIndicator(Modifier.align(Alignment.BottomCenter).fillMaxWidth())
                    }
                }
                val workspace = LocalWorkspace.current
                val immersive = full && workspace?.hideRail == true
                // The car's narrowest window has no room for a fourth button. Apps has the same options.
                val options = workspace?.takeIf { guest.hosted && width >= target * 4 + 112.dp }
                if (controls && !immersive) {
                    Surface(color = palette.surfaceRaised.toColor()) {
                        Row(
                            Modifier.fillMaxWidth().padding(start = Dash.space4),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium, color = palette.onSurface.toColor()
                            )
                            if (collapsible) WindowButton(
                                target, R.drawable.ic_chevron_right, R.string.guest_window_hide, turn = -90f,
                            ) {
                                if (guests.canShow(guest)) controls = false
                            }
                            if (options != null) WindowButton(target, R.drawable.ic_more, R.string.app_options) {
                                options.workspace.showOptions(LaunchableApp(guest.packageName, name), options.dispatch)
                            }
                            if (guest.hosted) WindowButton(
                                target, if (full) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen,
                                if (full) R.string.guest_window_shrink else R.string.guest_window_expand,
                            ) { guests.toggle(guest) }
                            WindowButton(target, R.drawable.ic_close, R.string.guest_window_close, action = dismissWindow)
                        }
                    }
                } else {
                    val reveal = stringResource(R.string.guest_window_controls)
                    Box(
                        Modifier.align(Alignment.TopCenter).size(target * 1.5f, target)
                            .semantics { contentDescription = reveal }.combinedClickable(
                                onClickLabel = reveal,
                                onLongClickLabel = close, onLongClick = dismissWindow,
                                onClick = {
                                    if (guests.canShow(guest)) {
                                        if (immersive) workspace.workspace.reveal = true
                                        controls = true
                                    }
                                },
                            ),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        Box(Modifier.background(palette.surfaceRaised.toColor(), Dash.panel).padding(Dash.space2)) {
                            Box(Modifier.size(40.dp, 4.dp).background(palette.onSurface.toColor(), Dash.control))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WindowButton(size: Dp, icon: Int, description: Int, turn: Float = 0f, action: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val ring = Modifier.focusRing(interaction, LocalPalette.current.onSurface.toColor(), Dash.control)
    IconButton(onClick = action, modifier = Modifier.size(size).then(ring), interactionSource = interaction) {
        Icon(
            painterResource(icon), stringResource(description), Modifier.rotate(turn),
            tint = LocalPalette.current.onSurface.toColor(),
        )
    }
}

@Composable
private fun GuestMessage(stage: Stage, onCar: Boolean, retry: (() -> Unit)?, openPhone: () -> Unit) {
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(Dash.space4),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Dash.space4),
    ) {
        val message = when (stage) {
            Stage.WAITING -> R.string.guest_window_waiting
            Stage.OFFER_PHONE -> R.string.guest_window_unavailable
            else -> if (retry != null) R.string.guest_window_failed else R.string.guest_window_failed_final
        }
        Text(
            stringResource(message),
            style = MaterialTheme.typography.bodyLarge,
            color = LocalPalette.current.onSurface.toColor(),
        )
        val again = retry.takeIf { stage != Stage.WAITING }
        if (again != null) PrimaryButton(stringResource(R.string.action_retry), again)
        if (stage == Stage.OFFER_PHONE) {
            val label = stringResource(leaveLabel(onCar))
            if (again == null) PrimaryButton(label, openPhone) else SecondaryButton(label, openPhone)
        }
    }
}
