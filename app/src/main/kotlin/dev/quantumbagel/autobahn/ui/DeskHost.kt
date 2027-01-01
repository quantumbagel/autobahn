// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.banners.homeBanners
import dev.quantumbagel.autobahn.banners.phoneCalls
import dev.quantumbagel.autobahn.car.identity.IdentityStatus
import dev.quantumbagel.autobahn.car.wireless.WirelessProjection
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.RailItem
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.isBare
import dev.quantumbagel.autobahn.core.screen.lastSet
import dev.quantumbagel.autobahn.core.screen.openPanes
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.media.MediaConsent
import dev.quantumbagel.autobahn.media.MediaFeed
import dev.quantumbagel.autobahn.media.MediaSnapshot
import dev.quantumbagel.autobahn.media.Playback
import dev.quantumbagel.autobahn.media.Transport
import dev.quantumbagel.autobahn.panes.AppDisplay
import dev.quantumbagel.autobahn.places.routeAhead
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.render.DashboardState
import dev.quantumbagel.autobahn.render.DeskApp
import dev.quantumbagel.autobahn.render.DeskApps
import dev.quantumbagel.autobahn.render.DeskAsk
import dev.quantumbagel.autobahn.render.DeskSurface
import dev.quantumbagel.autobahn.render.EdgePlace
import dev.quantumbagel.autobahn.render.EdgeState
import dev.quantumbagel.autobahn.render.HomeWay
import dev.quantumbagel.autobahn.render.RailTalk
import dev.quantumbagel.autobahn.render.key
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectIndexed
import kotlinx.coroutines.withContext

/** A finger is quicker to take something back than the knob is. */
private const val UNDO_BY_HAND_MS = 5_000L

/** Whether [pkg] can be seen in a window of the set on screen. */
private fun ScreenDocument.shows(pkg: String): Boolean =
    layout.panes.any { (it.content as? PaneContent.App)?.packageName == pkg && (fullscreen == null || fullscreen == it.id) }

/**
 * What plays, while this edge can be seen: a stopped activity keeps its composition, and would have it read all day. Back again,
 * the edge stays as it was until the first read.
 */
@Composable
private fun playing(feed: MediaFeed): MediaSnapshot? {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return produceState<MediaSnapshot?>(null, feed, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            feed.state.collectIndexed { i, now -> if (i > 0 || now != null) value = now }
        }
    }.value
}

/** What the edge of one display says now, from the services that know it. An app that can be seen says it itself. */
@Composable
internal fun edgeState(container: AppContainer, ui: HomeUiState, frame: WorkspaceFrame, talking: Boolean): EdgeState {
    val car = frame.workspace.car
    val doc = ui.document ?: return EdgeState()
    val time by container.clockService.reading.collectAsState()
    val media = playing(container.mediaFeed)
    val turn by routeAhead.turn.collectAsState()
    val fresh by homeBanners.fresh.collectAsState()
    val source by container.carSources.collectAsState()
    val projection by source.state.collectAsState()
    val wireless by WirelessProjection.state.collectAsState()
    val link = companionLink(projection.phase, wireless.active)
    val talk = container.environment.railTalk()
    val session = media?.takeIf { it.consent == MediaConsent.GRANTED }?.current
    val message = fresh?.takeUnless(doc::shows)
    val sheet = ui.sheetFor(car)
    val resources = LocalResources.current
    val going by phoneCalls.going.collectAsState()
    val byKnob = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    var undo by remember(ui.offer) { mutableStateOf(ui.offer != null) }
    if (undo && !byKnob) LaunchedEffect(ui.offer) {
        delay(UNDO_BY_HAND_MS)
        undo = false
    }
    return remember(time, session, turn, message, link, talk, doc, sheet, undo, going, frame.talkEnabled, talking) {
        EdgeState(
            time = time,
            message = message,
            trouble = link == CompanionLink.RECONNECTING,
            turn = turn?.takeUnless { doc.shows(it.packageName) }?.let { EdgeState.Turn(it.packageName, it.distance, it.road ?: it.turn, container.apps.apps.value?.firstOrNull { app -> app.packageName == it.packageName }?.label) },
            // A call has the sound, so it has the place of what plays.
            playing = going?.let { EdgeState.Playing(it.packageName, it.who ?: resources.getString(R.string.edge_call), null, on = true, call = true) } ?: session?.takeUnless { doc.shows(it.packageName) }?.let {
                EdgeState.Playing(it.packageName, it.title ?: it.appLabel, it.artwork?.image, it.playback == Playback.PLAYING)
            },
            last = doc.lastSet?.layout?.takeUnless { it.isBare }?.panes?.map { it.content }.orEmpty(),
            back = car,
            // Whoever opened it, an open microphone is seen here.
            talk = if (projection.microphoneOpen) RailTalk.LISTENING else talk.takeIf { frame.talkEnabled },
            open = sheet != null,
            undo = undo,
        )
    }
}

/** The apps of the set view: all of them by name, with where the open ones are. [playing] is the app whose music goes on. */
@Composable
private fun deskApps(own: String, container: AppContainer, doc: ScreenDocument, playing: String?, settings: Boolean): DeskApps {
    LaunchedEffect(container) { withContext(Dispatchers.IO) { runCatching { container.apps.list() } } }
    val installed by container.apps.apps.collectAsState()
    val recent by container.history.packages.collectAsState()
    val turn by routeAhead.turn.collectAsState()
    val guiding = turn?.packageName
    val resources = LocalResources.current
    val ownName = stringResource(R.string.app_name)
    return remember(installed, recent, doc, playing, guiding, resources, settings) {
        val open = doc.openPanes.associate { it.content.key to it.id }
        fun titleOf(content: PaneContent) = container.contentName(content, resources)

        fun where(pkg: String): String? {
            val id = open[pkg] ?: return null
            if (pkg == playing) return resources.getString(R.string.where_playing)
            if (pkg == guiding) return resources.getString(R.string.where_guiding)
            if (doc.layout.panes.any { it.id == id }) return resources.getString(R.string.where_on_screen)
            if (doc.sets.tucked.any { id in it.ids }) return resources.getString(R.string.where_tucked)
            val home = doc.sets.others.firstOrNull { set -> set.members.any { it.id == id } } ?: return resources.getString(R.string.where_resting)
            val with = home.layout.panes.filter { it.id != id }
            return when (with.size) {
                0 -> resources.getString(R.string.where_alone)
                1 -> resources.getString(R.string.where_with, titleOf(with.single().content))
                else -> resources.getQuantityString(R.plurals.where_with_more, with.size, with.size)
            }
        }
        val listed = installed.orEmpty().map { it to PaneContent.App(it.packageName, it.label) }
            .map { (app, content) -> DeskApp(content, app.label, app.packageName in open, where(app.packageName)) }
        // Autobahn's own settings are among the apps. They are on the phone or tablet only.
        val ours = if (!settings || listed.isEmpty()) emptyList() else listOf(DeskApp(PaneContent.App(own, ownName), ownName, own = true))
        val known = (listed + ours).associateBy { it.key }
        // What isn't installed any more.
        val others = doc.openPanes.filter { it.content.key !in known && it.content != PaneContent.Empty }
            .map { DeskApp(it.content, titleOf(it.content), true, where(it.content.key)) }
        val all = (known.values + others).sortedBy { it.label.lowercase() }
        DeskApps(all, (recent + open.keys).distinct())
    }
}

/**
 * On the phone, the way to what isn't set up. The car comes first, because it can be put away: whoever wants none has the assistant's line from
 * then on, and there is never more than one.
 */
@Composable
private fun homeWay(container: AppContainer, car: Boolean): HomeWay? {
    if (car) return null
    val prefs = container.prefs.state.collectAsState().value ?: return null
    if (!prefs.carLineClosed) when (container.certificate.collectAsState().value) {
        // Not read yet, and a line that comes must not be another a moment later.
        null -> return null
        IdentityStatus.None -> {
            val words = stringResource(R.string.home_car)
            return remember(words) {
                HomeWay(words, R.drawable.ic_car, close = { container.prefs.update { it.copy(carLineClosed = true) } }) {
                    container.phonePages.open(SettingsPage.CAR_SCREEN)
                }
            }
        }

        else -> Unit
    }
    val offered by container.assistant.offered.collectAsState()
    val enabled by container.assistant.enabled.collectAsState()
    if (enabled || !offered) return null
    val words = stringResource(R.string.home_assistant)
    return remember(words) { HomeWay(words, R.drawable.ic_mic) { container.phonePages.open(SettingsPage.ASSISTANT) } }
}

/** The desk of one display, with what its edge does. */
@Composable
internal fun DeskHost(
    container: AppContainer, ui: HomeUiState, frame: WorkspaceFrame, state: DashboardState, profile: DisplayProfile, talking: Boolean, modifier: Modifier,
    onOpenSettings: (() -> Unit)? = null,
) {
    val car = frame.workspace.car
    val send = frame.send
    val own = LocalContext.current.packageName
    val edge = edgeState(container, ui, frame, talking)
    // The assistant, a key or an old shortcut may ask for the apps. They are the set view.
    val workspace = frame.workspace
    val asked = ui.sheetFor(car) == Sheet.HomeMenu
    LaunchedEffect(asked) {
        if (!asked) return@LaunchedEffect
        workspace.ask = DeskAsk(true)
        send(ShellIntent.CloseSheet)
    }
    DeskSurface(
        state, profile, container.environment, send, modifier, edge = edge, apps = deskApps(own, container, state.document, edge.playing?.takeIf { it.on }?.packageName, onOpenSettings != null),
        car = car, memory = container.controller.deskMemory(if (car) AppDisplay.CAR else AppDisplay.PHONE), ask = workspace.ask, onFar = { workspace.far = it }, covered = talking || edge.open || workspace.center || workspace.bannerDetail,
        onOwn = { if (it == own) onOpenSettings?.invoke(); it == own },
        onReveal = workspace::reset,
        onUndo = { ui.offer?.let { send(EditIntent.TakeBack(it)) } },
        way = homeWay(container, car),
        onPage = { place ->
            when (place) {
                EdgePlace.NOW -> { if (!frame.workspace.center) frame.alerts(); true }
                EdgePlace.TALK -> edge.talk != null && true.also {
                    frame.workspace.talkOut = true
                    if (!talking) send(SurfaceIntent.RailTapped(RailItem.Talk))
                }

                else -> false
            }
        },
        onEdge = { place ->
            when (place) {
                EdgePlace.NOW -> frame.alerts()
                EdgePlace.PLAY -> edge.playing?.let {
                    container.mediaTransport(it.packageName, if (it.on) Transport.PAUSE else Transport.PLAY)
                }

                EdgePlace.LAST -> send(ShellIntent.Back)
                EdgePlace.TALK -> send(SurfaceIntent.RailTapped(RailItem.Talk))
                EdgePlace.APPS -> send(ShellIntent.CloseSheet)
                EdgePlace.TURN -> Unit
            }
        },
    )
}
