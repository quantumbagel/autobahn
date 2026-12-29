// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.banners.homeBanners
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
import dev.quantumbagel.autobahn.media.MediaTileModel
import dev.quantumbagel.autobahn.media.Playback
import dev.quantumbagel.autobahn.media.Transport
import dev.quantumbagel.autobahn.places.routeAhead
import dev.quantumbagel.autobahn.render.DashboardState
import dev.quantumbagel.autobahn.render.DeskApp
import dev.quantumbagel.autobahn.render.DeskApps
import dev.quantumbagel.autobahn.render.DeskAsk
import dev.quantumbagel.autobahn.render.DeskSurface
import dev.quantumbagel.autobahn.render.EdgePlace
import dev.quantumbagel.autobahn.render.EdgeState
import dev.quantumbagel.autobahn.render.RailTalk
import dev.quantumbagel.autobahn.render.key
import dev.quantumbagel.autobahn.core.screen.HostingMode
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Whether [pkg] can be seen in a window of the set on screen. */
private fun ScreenDocument.shows(pkg: String): Boolean =
    layout.shownPanes.any { (it.content as? PaneContent.App)?.packageName == pkg }

/** What the edge of one display says now, from the services that know it. An app that can be seen says it itself. */
@Composable
internal fun edgeState(container: AppContainer, ui: HomeUiState, frame: WorkspaceFrame, talking: Boolean): EdgeState {
    val car = frame.workspace.car
    val doc = ui.document ?: return EdgeState()
    val time by container.clockService.reading.collectAsState()
    val media by container.mediaFeed.state.collectAsState()
    val turn by routeAhead.turn.collectAsState()
    val banners by homeBanners.history.collectAsState()
    val unread by homeBanners.unread.collectAsState()
    val source by container.carSources.collectAsState()
    val projection by source.state.collectAsState()
    val wireless by WirelessProjection.state.collectAsState()
    val link = companionLink(projection.phase, wireless.active)
    val talk = container.environment.railTalk()
    val session = media?.takeIf { it.consent == MediaConsent.GRANTED }?.let(MediaTileModel::pick)
    val message = banners.lastOrNull()?.packageName?.takeIf { unread > 0 && !doc.shows(it) }
    val sheet = ui.sheetFor(car)
    return remember(time, session, turn, message, link, talk, doc, sheet, ui.offer, frame.talkEnabled, talking) {
        EdgeState(
            time = time?.time,
            message = message,
            trouble = link == CompanionLink.RECONNECTING,
            turn = turn?.takeUnless { doc.shows(it.packageName) }?.let { EdgeState.Turn(it.packageName, it.distance, it.road ?: it.turn, container.apps.apps.value?.firstOrNull { app -> app.packageName == it.packageName }?.label) },
            playing = session?.takeUnless { doc.shows(it.packageName) }?.let {
                EdgeState.Playing(it.packageName, it.title ?: it.appLabel, it.artwork?.image, it.playback == Playback.PLAYING)
            },
            last = doc.lastSet?.layout?.takeUnless { it.isBare }?.shownPanes?.map { it.content }.orEmpty(),
            back = car,
            // Whoever opened it, an open microphone is seen here.
            talk = if (projection.microphoneOpen) RailTalk.LISTENING else talk.takeIf { frame.talkEnabled },
            open = sheet != null,
            undo = ui.offer != null,
        )
    }
}

/** The apps of the set view: all of them by name, with where the open ones are. [playing] is the app whose music goes on. */
@Composable
private fun deskApps(own: String, container: AppContainer, doc: ScreenDocument, playing: String?, settings: Boolean): DeskApps {
    LaunchedEffect(container) { withContext(Dispatchers.IO) { runCatching { container.apps.list() } } }
    val installed by container.apps.apps.collectAsState()
    val recent by container.guests.history.packages.collectAsState()
    val turn by routeAhead.turn.collectAsState()
    val guiding = turn?.packageName
    val resources = LocalResources.current
    val ownName = stringResource(R.string.app_name)
    return remember(installed, recent, doc, playing, guiding, resources, settings) {
        val open = doc.openPanes.associate { it.content.key to it.id }
        fun titleOf(content: PaneContent) = when (content) {
            is PaneContent.App -> content.label ?: content.packageName
            is PaneContent.Tile -> resources.getString(container.tiles[content.tileId].title)
            else -> ""
        }

        fun where(pkg: String): String? {
            val id = open[pkg] ?: return null
            if (pkg == playing) return resources.getString(R.string.where_playing)
            if (pkg == guiding) return resources.getString(R.string.where_guiding)
            if (id in doc.layout.ids) return resources.getString(R.string.where_on_screen)
            val home = doc.sets.others.firstOrNull { id in it.layout.ids } ?: return resources.getString(R.string.where_resting)
            val with = home.layout.panes.filter { it.id != id }
            return when (with.size) {
                0 -> resources.getString(R.string.where_alone)
                1 -> resources.getString(R.string.where_with, titleOf(with.single().content))
                else -> resources.getString(R.string.where_with_more, with.size)
            }
        }
        val listed = installed.orEmpty().map { it to PaneContent.App(it.packageName, HostingMode.EMBEDDED, it.label) }
            .map { (app, content) -> DeskApp(content, app.label, app.packageName in open, where(app.packageName)) }
        // Autobahn's own settings are among the apps. They are on the phone or tablet only.
        val ours = if (!settings || listed.isEmpty()) emptyList() else listOf(DeskApp(PaneContent.App(own, HostingMode.EMBEDDED, ownName), ownName, own = true))
        val tiles = container.tileApps.map { (id, title) ->
            val content = PaneContent.Tile(id)
            DeskApp(content, resources.getString(title), content.key in open, where(content.key))
        }
        val known = (listed + ours + tiles).associateBy { it.key }
        // What isn't installed any more, and what an older layout still has.
        val others = doc.openPanes.filter { it.content.key !in known && it.content != PaneContent.Empty }
            .map { DeskApp(it.content, titleOf(it.content), true, where(it.content.key)) }
        val all = (known.values + others).sortedBy { it.label.lowercase() }
        DeskApps(all, (doc.rail.shortcuts.map { it.packageName } + recent + open.keys).distinct())
    }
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
    var ask by remember { mutableStateOf<DeskAsk?>(null) }
    val asked = ui.sheetFor(car) == Sheet.HomeMenu
    LaunchedEffect(asked) {
        if (!asked) return@LaunchedEffect
        ask = DeskAsk(true)
        send(ShellIntent.CloseSheet)
    }
    DeskSurface(
        state, profile, container.environment, send, modifier, edge = edge, apps = deskApps(own, container, state.document, edge.playing?.takeIf { it.on }?.packageName, onOpenSettings != null),
        car = car, ask = ask, onOwn = { if (it == own) onOpenSettings?.invoke(); it == own },
        onUndo = { ui.offer?.let { send(EditIntent.TakeBack(it)) } },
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
