// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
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
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.NoticeKind
import dev.quantumbagel.autobahn.home.Sheet
import dev.quantumbagel.autobahn.home.ShellIntent
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.media.MediaConsent
import dev.quantumbagel.autobahn.media.MediaFeed
import dev.quantumbagel.autobahn.media.MediaSnapshot
import dev.quantumbagel.autobahn.media.Playback
import dev.quantumbagel.autobahn.media.Transport
import dev.quantumbagel.autobahn.panes.AppDisplay
import dev.quantumbagel.autobahn.places.Maneuvers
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
import kotlinx.coroutines.withContext

private val REJECTIONS = setOf(
    NoticeKind.REJECTED_REQUEST, NoticeKind.REJECTED_FIT, NoticeKind.REJECTED_REVISION, NoticeKind.REJECTED_CAPABILITY, NoticeKind.SAVE_FAILED,
)

/** Whether [pkg] can be seen in a window of the set on screen. */
private fun ScreenDocument.shows(pkg: String): Boolean =
    layout.panes.any { (it.content as? PaneContent.App)?.packageName == pkg && (fullscreen == null || fullscreen == it.id) }

/**
 * Read only while this edge is on screen. Clear a stale cover when access changes or a read fails.
 */
@Composable
private fun playing(feed: MediaFeed): MediaSnapshot? {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return produceState<MediaSnapshot?>(null, feed, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            feed.state.collect { value = it }
        }
    }.value
}

/** What the edge of one display says now, from the services that know it. The media controls and directions stay available inside an app, too. */
@Composable
internal fun edgeState(container: AppContainer, ui: HomeUiState, frame: WorkspaceFrame, talking: Boolean): EdgeState {
    val car = frame.workspace.car
    val doc = ui.document ?: return EdgeState()
    val time by container.clockService.reading.collectAsState()
    val media = playing(container.mediaFeed)
    val turn by routeAhead.turn.collectAsState()
    val unread by homeBanners.freshApps.collectAsState()
    val source by container.carSources.collectAsState()
    val projection by source.state.collectAsState()
    val wireless by WirelessProjection.state.collectAsState()
    val link = companionLink(projection.phase, wireless.active)
    val talk = container.environment.railTalk()
    val session = media?.takeIf { it.consent == MediaConsent.GRANTED }?.current
    val hasChoices = session != null && media.sessions.size > 1
    val message = unread.firstOrNull { pkg ->
        !doc.shows(pkg) || ui.appsElsewhere.any { (doc.layout.content(it) as? PaneContent.App)?.packageName == pkg }
    }
    val sheet = ui.sheetFor(car)
    val resources = LocalResources.current
    val going by phoneCalls.going.collectAsState()
    val undo = ui.offer != null
    val clockwise = projection.driverOnRight
    val backApp = ui.backApp?.content.takeIf { car }
    return remember(time, session, hasChoices, turn, message, link, talk, doc, sheet, undo, ui.offer, going, frame.talkEnabled, talking, backApp, ui.returnSet, car, clockwise) {
        EdgeState(
            time = time,
            message = message,
            trouble = link == CompanionLink.RECONNECTING,
            turn = turn?.let { next ->
                val step = Maneuvers.step(next, clockwise)
                val label = container.apps.apps.value?.firstOrNull { it.packageName == next.packageName }?.label
                EdgeState.Turn(next.packageName, next.distance, step.road, label, step.maneuver, next.turn, visible = doc.shows(next.packageName))
            },
            // A call has the sound, so it has the place of what plays.
            playing = going?.let { EdgeState.Playing(it.packageName, it.who ?: resources.getString(R.string.edge_call), null, on = true, call = true) } ?: session?.let {
                EdgeState.Playing(it.packageName, it.title ?: it.appLabel, it.artwork?.image, it.playback == Playback.PLAYING, visible = doc.shows(it.packageName), session = it, hasChoices = hasChoices)
            },
            last = doc.lastSet?.layout?.takeUnless { it.isBare }?.panes?.map { it.content }.orEmpty(),
            back = car,
            canReturn = ui.returnSet != null,
            backApp = backApp,
            // Whoever opened it, an open microphone is seen here.
            talk = if (projection.microphoneOpen) RailTalk.LISTENING else talk.takeIf { frame.talkEnabled },
            open = sheet != null,
            undo = undo,
            closedSets = ui.offer?.closedSets ?: 0,
        )
    }
}

/** The apps of the set view: all of them by name, with where the open ones are. [playing] is the app whose music goes on. */
@Composable
private fun deskApps(container: AppContainer, doc: ScreenDocument, playing: String?, frame: WorkspaceFrame): DeskApps {
    var attempt by remember(container) { mutableIntStateOf(0) }
    var failed by remember(container, attempt) { mutableStateOf(false) }
    val installed by container.apps.apps.collectAsState()
    LaunchedEffect(container, attempt) {
        try {
            withContext(Dispatchers.IO) {
                if (attempt == 0) container.apps.list() else container.apps.retry()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            failed = true
        }
    }
    val profiles by frame.prefs.profiles.collectAsState()
    val sleeping by container.sleepingApps.collectAsState()
    val guiding by routeAhead.running.collectAsState()
    val resources = LocalResources.current
    return remember(installed, profiles, sleeping, doc, playing, guiding, resources, failed, attempt) {
        val open = doc.openPanes.associate { it.content.key to it.id }
        fun titleOf(content: PaneContent) = container.contentName(content, resources)

        fun where(pkg: String): String? {
            val id = open[pkg] ?: return null
            if (pkg == playing) return resources.getString(R.string.where_playing)
            if (pkg == guiding) return resources.getString(R.string.where_guiding)
            if (!doc.shows(pkg) && pkg in sleeping) return resources.getString(R.string.where_sleeping)
            if (doc.shows(pkg)) return resources.getString(R.string.where_on_screen)
            if (id in doc.layout.ids) return resources.getString(R.string.where_behind_fullscreen)
            val home = doc.lastSet?.takeIf { set -> set.members.any { it.id == id } }
                ?: doc.sets.others.firstOrNull { set -> set.members.any { it.id == id } } ?: return resources.getString(R.string.where_resting)
            val with = home.layout.panes.filter { it.id != id }
            return when (with.size) {
                0 -> resources.getString(R.string.where_alone)
                1 -> resources.getString(R.string.where_with, titleOf(with.single().content))
                else -> resources.getQuantityString(R.plurals.where_with_more, with.size, with.size)
            }
        }
        fun addHere(pkg: String): Boolean {
            val id = open[pkg] ?: return false
            return !doc.layout.isBare && id !in doc.layout.ids && doc.sets.others.any { set -> set.members.any { it.id == id } }
        }
        val listed = installed.orEmpty().map { it to PaneContent.App(it.packageName, it.label) }
            .map { (app, content) -> DeskApp(content, app.label, app.packageName in open, where(app.packageName), canAddHere = addHere(app.packageName)) }
        val known = listed.associateBy { it.key }
        // What isn't installed any more.
        val others = doc.openPanes.filter { it.content.key !in known && it.content != PaneContent.Empty }
            .map { DeskApp(it.content, titleOf(it.content), true, where(it.content.key), canAddHere = addHere(it.content.key)) }
        val all = (known.values + others).sortedBy { it.label.lowercase() }
        val pins = profiles.keys.filter { profiles[it]?.pin != null }.sortedBy { profiles[it]?.pin }
        val retry = if (installed.isNullOrEmpty() && (failed || installed != null)) ({ attempt++; Unit }) else null
        DeskApps(all, pins, loading = installed == null && !failed, retry = retry)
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
    onOpenCompanion: (() -> Unit)? = null, onOpenSettings: (() -> Unit)? = null,
) {
    val car = frame.workspace.car
    val send = frame.send
    val edge = edgeState(container, ui, frame, talking)
    // The assistant, a key or an old shortcut may ask for the apps. They are the set view.
    val workspace = frame.workspace
    LifecycleResumeEffect(workspace) {
        workspace.dashboardShown.value = true
        onPauseOrDispose { workspace.dashboardShown.value = false }
    }
    val sleepingApps by container.sleepingApps.collectAsState()
    val full = stringResource(R.string.sets_full)
    val asked = ui.sheetFor(car) == Sheet.HomeMenu
    LaunchedEffect(asked) {
        if (!asked) return@LaunchedEffect
        workspace.ask = DeskAsk(true)
        send(ShellIntent.CloseSheet)
    }
    DeskSurface(
        state, profile, container.environment, send, modifier, edge = edge, apps = deskApps(container, state.document, edge.playing?.takeIf { it.on && !it.call }?.packageName, frame),
        car = car, pauseWhenHidden = sleepingApps, memory = container.controller.deskMemory(if (car) AppDisplay.CAR else AppDisplay.PHONE), ask = workspace.ask, onFar = { workspace.far = it }, covered = talking || edge.open || workspace.center || workspace.bannerDetail || workspace.roadVisible,
        rejection = ui.notice?.takeIf { it.kind in REJECTIONS }?.id,
        systemControls = {
            if (car) ExitButton(container)
            else Row {
                onOpenCompanion?.let { IconAction(R.drawable.ic_car, stringResource(R.string.dashboard_companion), onClick = it) }
                onOpenSettings?.let { IconAction(R.drawable.ic_settings, stringResource(R.string.dashboard_settings), onClick = it) }
            }
        },
        onReveal = workspace::reset,
        onFull = { container.controller.tell(full, car) },
        undo = ui.offer,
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
                    it.session?.let { session -> container.mediaTransport(session, if (it.on) Transport.PAUSE else Transport.PLAY, car) }
                }

                EdgePlace.LAST -> send(ShellIntent.Back)
                EdgePlace.TALK -> send(SurfaceIntent.RailTapped(RailItem.Talk))
                EdgePlace.APPS -> send(ShellIntent.CloseSheet)
                EdgePlace.TURN -> Unit
            }
        },
    )
}
