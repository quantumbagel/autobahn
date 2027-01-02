// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsPage as AssistantPage
import dev.quantumbagel.autobahn.assistant.android.ui.CompactTalkSurface
import dev.quantumbagel.autobahn.assistant.android.ui.ConversationEntry
import dev.quantumbagel.autobahn.assistant.android.ui.TalkAvailability
import dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent
import dev.quantumbagel.autobahn.assistant.android.ui.TalkSurface
import dev.quantumbagel.autobahn.assistant.android.ui.TalkUiState
import dev.quantumbagel.autobahn.assistant.android.ui.showsExamples
import dev.quantumbagel.autobahn.assistant.android.ui.talkWidth
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.render.EdgePlace
import dev.quantumbagel.autobahn.render.RailTalk
import dev.quantumbagel.autobahn.talk.AssistantHost
import dev.quantumbagel.autobahn.talk.TalkMicrophone
import dev.quantumbagel.autobahn.talk.TalkSurfaceKind
import dev.quantumbagel.autobahn.theme.Dash
import kotlinx.coroutines.delay

/**
 * Talk on the surface it was opened from: [TalkSurface] on the phone, [CompactTalkSurface] on the car display. The edge says what it is
 * doing. Its page comes out only for what is being heard, and what has to be read or answered ([toRead]), or when it was pulled out.
 *
 * Compose it last inside a full-size `Box` over the dashboard, with [LocalRailEdge] (and, for the car, [LocalDashSurface]) around it.
 *
 * Close is [AssistantHost.closeTalk]: the task is cancelled, a reply stops, the microphone is released, the
 * conversation stays. On the car, the head unit's Back key is Close too; on the phone, system Back is (`AutobahnApp`,
 * asked before any other Back handler). Once it has nothing left to do or say it closes by itself, which stops nothing
 * ([AssistantHost.restTalk]). A surface that can show settings gives [onOpenSettings]: then "Open settings" is
 * offered, and goes to the assistant's own page. Talk closes first.
 *
 * Whether this surface is on screen is reported to the host from its lifecycle, so the microphone is never open while
 * its indicator cannot be seen.
 */
@Composable
fun TalkOverlay(container: AppContainer, surface: TalkSurfaceKind, onOpenSettings: (() -> Unit)? = null) {
    val a = container.assistant
    ReportOnScreen(a, surface)
    val car = surface == TalkSurfaceKind.CAR
    val workspace = if (car) container.carWorkspace else container.phoneWorkspace
    val slide = remember { PageSlide() }
    val openOn by a.openOn.collectAsState()
    val open = openOn == surface
    // Whoever starts over on the page goes on with it, until something is said. With nothing to read it would leave.
    var again by remember { mutableStateOf(false) }
    if (!open) LaunchedEffect(workspace) {
        workspace.talkOut = false
        again = false
    }
    val conversationOn by a.conversationOn.collectAsState()
    if (conversationOn != surface || !open && !slide.seen) return
    // The car screen's own back dispatcher: declared after the car's sheets, so it is asked first while Talk is open.
    if (car && open && !workspace.roadVisible) BackHandler { a.closeTalk() }
    val now by a.runtime.talk.collectAsState()
    // On its way back into the edge the page still says what it said.
    var last by remember { mutableStateOf(now) }
    if (open) SideEffect { last = now }
    val state = if (open) now else last
    if (open && state.write != null) LaunchedEffect(workspace) { workspace.talkOut = true }
    // While it works on what was just said the page stays, if it is out: going in and coming out again with the answer would be two movements for nothing.
    val out = open && (workspace.talkOut || again && showsExamples(state) || toRead(state) || state.busy && slide.at.targetValue > 0.5f)
    val quiet = open && !out && !state.busy && state.controlling == null &&
            (state.mic == MicState.OFF || state.mic == MicState.MUTED_BY_POLICY)
    // It has done what it was asked, and the edge has said so.
    if (quiet) LaunchedEffect(Unit) {
        delay(OVER_MILLIS)
        a.restTalk()
    }
    // Which microphone listens: a privacy fact, said in one quiet line of the page. Read again when the car changes.
    val link by container.car.state.collectAsState()
    val carMicrophone = remember(link) { a.microphone() == TalkMicrophone.CAR }
    val context = LocalContext.current
    val intent: (TalkIntent) -> Unit = {
        if (it == TalkIntent.End) again = true
        a.onTalkIntent(it)
    }
    Box(Modifier.fillMaxSize().padding(LocalRailEdge.current.room()).semantics { testTagsAsResourceId = true }) {
        EdgePage(
            slide, out, stringResource(R.string.edge_talk), surfaceStill(), a::closeTalk, from = EdgePlace.TALK, asks = state.confirmation?.id, tag = TAG_TALK_PANEL,
            most = talkWidth(state, LocalDensity.current.fontScale),
        ) {
            val fill = Modifier.weight(1f, fill = false)
            if (car) CompactTalkSurface(state, intent, fill, carMicrophone)
            else TalkSurface(
                state, intent, fill,
                onOpenSettings = onOpenSettings?.let { { a.closeTalk(); container.phonePages.open(SettingsPage.ASSISTANT) } },
                onAllowMicrophone = { openAppInfo(context) },
                carMicrophone = carMicrophone,
                talkBeside = talkInSight(),
                onSayings = onOpenSettings?.let {
                    {
                        a.closeTalk()
                        a.runtime.onSettingsIntent(SettingsIntent.Open(AssistantPage.SAYINGS))
                        container.phonePages.open(SettingsPage.ASSISTANT)
                    }
                },
            )
        }
    }
}

/** Whether Talk's place on the edge can be seen and pressed beside the card: a keyboard may lie over it, or the bar that Android shows with one. */
@Composable
private fun talkInSight(): Boolean {
    val edge = LocalRailEdge.current
    val at = edge.middle[EdgePlace.TALK] ?: return false
    val density = LocalDensity.current
    val over = with(density) { keyboardInsets().union(WindowInsets.navigationBars).getBottom(density).toDp() }
    if (edge.dock == DockPosition.BOTTOM) return over < edge.thickness / 2
    val high = with(density) { LocalWindowInfo.current.containerSize.height.toDp() }
    return at + Dash.TARGET / 2 <= high - over
}

/**
 * Whether Talk has something that needs eyes or an answer, also the words that are being heard. What it was asked to do can be seen to
 * happen, so a short word about that doesn't count. What didn't happen can't be seen, so that does, be it all or a part.
 */
internal fun toRead(s: TalkUiState): Boolean {
    if (s.availability != TalkAvailability.READY || s.confirmation != null || s.clarification != null || s.failure != null) return true
    if (s.micProblem != null || s.notice != null || s.hearing != null || s.write != null) return true
    // Who has never asked anything doesn't know what there is to ask.
    if (s.firstTime && showsExamples(s)) return true
    val said = s.entries.drop(s.entries.indexOfLast { it is ConversationEntry.You } + 1)
    return said.any { it is ConversationEntry.Shown } ||
            said.filterIsInstance<ConversationEntry.Reply>().any {
                it.status in UNFINISHED || it.text.isNotBlank() && !it.streaming && (it.report.isEmpty() || it.text.length > SHORT)
            }
}

private val UNFINISHED = setOf(TurnStatus.PARTIAL, TurnStatus.NOT_DONE, TurnStatus.BOUNDED)

/** What the edge shows of Talk while it is open. What goes ahead by itself in a moment isn't asked about. */
internal fun onEdge(s: TalkUiState): RailTalk = when {
    s.mic == MicState.LISTENING || s.mic == MicState.HEARING_SPEECH -> RailTalk.LISTENING
    s.confirmation?.goes == false -> RailTalk.ASKING
    s.busy || s.mic == MicState.REQUESTING -> RailTalk.BUSY
    else -> RailTalk.IDLE
}

private const val SHORT = 80
private const val OVER_MILLIS = 1_500L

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
