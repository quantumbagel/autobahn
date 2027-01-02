// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.app.Notification
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.banners.BannerAccess
import dev.quantumbagel.autobahn.banners.BannerPolicy
import dev.quantumbagel.autobahn.banners.HomeBanner
import dev.quantumbagel.autobahn.banners.MessageReader
import dev.quantumbagel.autobahn.banners.conversations
import dev.quantumbagel.autobahn.banners.homeBanners
import dev.quantumbagel.autobahn.panes.PhoneLock
import dev.quantumbagel.autobahn.render.EdgePlace
import dev.quantumbagel.autobahn.render.enter
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.labelLines
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.windows.ModeState
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun BoxScope.HomeNotificationBanner(
    container: AppContainer,
    workspace: Workspace,
    /** Opens it where its app opens. */
    launch: (HomeBanner) -> Unit,
) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val centerOpen = workspace.center
    val closeCenter = { workspace.center = false }
    DisposableEffect(workspace) { onDispose { workspace.bannerDetail = false } }
    val history by homeBanners.history.collectAsState()
    var selected by remember(centerOpen) { mutableStateOf<HomeBanner?>(null) }
    var replying by remember(centerOpen) { mutableStateOf(false) }
    // Reply was pressed in the options: Back returns to them.
    var fromOptions by remember(centerOpen) { mutableStateOf(false) }
    var told by remember(centerOpen) { mutableStateOf<Told?>(null) }
    // A long press promotes the card to a session item. The five-second timer no longer owns it. One more message in the
    // same conversation must not close an answer that is being said or written.
    val detail = remember(selected, history) { selected?.let(homeBanners::latest) }?.takeIf { workspace.bannerDetail }
    fun closeDetail() {
        selected = null
        replying = false
        fromOptions = false
        workspace.bannerDetail = false
    }
    fun stepBack() {
        if (replying && fromOptions) {
            replying = false
            fromOptions = false
        } else closeDetail()
    }
    /** In the panel that is open: a notice would lie under it, or not show at all. Otherwise as a notice, [elsewhere]. */
    fun say(text: String, elsewhere: String = text, undo: (() -> Unit)? = null) {
        if (centerOpen || selected != null) told = Told(text, undo)
        else container.controller.tell(elsewhere, workspace.car)
    }
    // A camera or permission prompt can cover a reviewed answer briefly. Keep it in this
    // composition only. A different thread, car, grant or lock ends that right immediately.
    val messages = container.spokenMessages
    val lock by container.phoneLock.state.collectAsState()
    val car by container.carWhileLocked.state.collectAsState()
    val started = remember(selected, replying) { lock to car.stay }
    val lockedOut = lock != PhoneLock.OPEN && (started.first == PhoneLock.OPEN || !workspace.car || !car.trusted)
    val invalid = replying && workspace.bannerDetail && (lockedOut || started.second != car.stay ||
            detail?.canReply != true || workspace.car && car.open != true)
    val reply = if (!invalid && replying && detail?.canReply == true) remember(detail.thread) { messages.reply(detail) } else null
    if (reply != null) {
        LifecycleResumeEffect(reply) { onPauseOrDispose { reply.interrupt() } }
        DisposableEffect(reply) { onDispose { reply.discard() } }
    }
    val lost = stringResource(if (lockedOut) R.string.message_locked_reply else R.string.reply_changed)
    LaunchedEffect(invalid, detail) {
        if (invalid) {
            if (centerOpen) say(lost) else container.controller.tell(lost, workspace.car)
        }
        if (invalid || detail == null) closeDetail()
    }
    if (lifecycle != Lifecycle.State.RESUMED) return
    // Leaving for Settings or Talk removes this panel. Never replay its exit on the way back.
    val slide = remember(workspace) { PageSlide(initiallyShown = centerOpen) }
    // Keep the same rows on screen through an interrupted close and while reading one of them.
    val list = remember(centerOpen || slide.seen) { LazyListState() }
    var attached by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        val detach = homeBanners.attach()
        attached = true
        onDispose { detach() }
    }
    if (!attached) return
    if (reply != null && (detail == null || !homeBanners.canAct(detail))) {
        LaunchedEffect(reply) {
            closeDetail()
            container.controller.tell(lost, workspace.car)
        }
        return
    }
    val still = surfaceStill()
    val current by homeBanners.visible.collectAsState()
    LaunchedEffect(told) {
        val now = told ?: return@LaunchedEffect
        delay(if (now.undo == null) TOLD_MILLIS else TOLD_UNDO_MILLIS)
        told = null
    }
    val handed = stringResource(R.string.message_handed)
    val reader = messages.reader
    val reading by reader.state.collectAsState()
    // Why something could not be read is news once; it does not wait in the list for the next time.
    DisposableEffect(centerOpen) {
        onDispose { if (centerOpen && reader.state.value?.problem != null) reader.stop() }
    }
    val unlockFirst = stringResource(R.string.message_unlock_first)
    // The phone is locked: the alert is all there is until it is unlocked.
    fun waits(item: HomeBanner) = item.locked.also { if (it) say(unlockFirst) }
    val windows by container.windows.mode.collectAsState()
    fun open(item: HomeBanner) {
        if (waits(item)) return
        // It would open in a window, and those stop with the lock, also in a car where messages can be answered.
        if (workspace.car && container.phoneLock.hidesApps(onCar = true)) return say(unlockFirst)
        val claim = homeBanners.consume(item, fromHistory = centerOpen || detail != null) ?: return
        closeDetail()
        if (centerOpen) closeCenter()
        launch(claim)
    }

    fun options(item: HomeBanner, reply: Boolean = false) {
        if (waits(item)) return
        if (homeBanners.canAct(item)) {
            homeBanners.markRead(item)
            selected = item
            replying = reply
            fromOptions = false
            told = null
            workspace.bannerDetail = true
        }
    }

    val answering = reply != null
    val muted = stringResource(R.string.home_banner_muted)
    val mutedWhere = stringResource(R.string.home_banner_muted_where)
    val actions: @Composable (HomeBanner, Boolean) -> Unit = { item, answers ->
        BannerActions(
            item, messages, replying = reply.takeIf { answers },
            reply = {
                replying = true
                fromOptions = true
            },
            open = { open(item) }.takeIf { !workspace.car || windows is ModeState.On }, handed = { app -> say(handed.format(app)) },
            muted = { app, undo -> say(muted.format(app), elsewhere = mutedWhere.format(app), undo = undo) },
            close = { closeDetail() },
        )
    }
    // Back on the rail and Android's own both return to the options first.
    DisposableEffect(workspace, answering && fromOptions) {
        workspace.bannerBack = if (answering && fromOptions) ({ stepBack() }) else null
        onDispose { workspace.bannerBack = null }
    }
    BackHandler(enabled = answering && fromOptions && !workspace.roadVisible) { stepBack() }
    // What one notification leads to is a step into the list, or comes out by itself for the one that is being read aloud.
    val out = centerOpen || detail != null
    // On its way back into the edge the card still shows what it showed.
    var last by remember { mutableStateOf<Pair<HomeBanner?, Boolean>>(null to false) }
    if (out) SideEffect { last = detail to answering }
    else if (!slide.seen) SideEffect { last = null to false }
    val (inside, answers) = if (out) detail to answering else last
    val clear = !out && (answers || inside != null && !homeBanners.canAct(inside))
    EdgePage(
        slide, out, if (inside == null) stringResource(R.string.home_banner_center) else detailTitle(inside, answers),
        still || clear, { if (centerOpen) closeCenter() else closeDetail() }, from = EdgePlace.NOW, back = if (inside == null) null else ::stepBack,
        asks = answering.takeIf { it }, tag = "page_now", most = if (LocalDashSurface.current == DashSurface.CAR) CAR_WIDTH else PHONE_WIDTH,
    ) {
        told?.let { ToldLine(it) { told = null } }
        // BannerActions scrolls by itself.
        if (inside != null) Column(Modifier.weight(1f, fill = false).padding(start = Dash.space3, end = Dash.space3, bottom = Dash.space3)) {
            key(inside.thread) { actions(inside, answers) }
        } else {
            val context = LocalContext.current
            val access = remember(context, centerOpen) { BannerAccess(context).run { bannerAvailability(enabled, granted) } }
            val now by minuteClock()
            val groups = remember(history) { history.conversations() }
            // What was dismissed and the one beside it, by their keys.
            var left by remember(centerOpen) { mutableStateOf<Pair<String?, String?>?>(null) }
            fun dismiss(item: HomeBanner) {
                val all = groups.flatten()
                val at = all.indexOf(item)
                left = item.key to (all.getOrNull(at + 1) ?: all.getOrNull(at - 1))?.key
                homeBanners.dismiss(item)
            }
            // The list follows a moment later, and its rows are made anew then.
            val goOn = left?.takeIf { (gone, _) -> history.none { it.key == gone } }?.second
            // Only as wide as its one sentence.
            if (groups.isEmpty()) Column(Modifier.width(IntrinsicSize.Max)) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    ConnectionLine(container)
                    NoNotifications(access)
                }
                ExitButton(container)
            } else {
                LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth(), list, contentPadding = PaddingValues(vertical = Dash.space1)) {
                    item { ConnectionLine(container) }
                    notificationRows(groups, now, reader, open = { open(it) }, reply = { options(it, reply = true) }, options = { options(it) }, dismiss = ::dismiss, goOn = goOn) { left = null }
                }
                ExitButton(container)
            }
        }
    }
    if (out) return
    current?.takeIf { reading?.key == it.key && reading?.problem == null }?.let { item ->
        // The edge says that something came. Only what is being read aloud is up here too: its Stop is on it.
        key(item) {
            Box(
                Modifier.align(Alignment.BottomCenter).padding(horizontal = Dash.space2, vertical = Dash.space3)
                    .widthIn(max = if (LocalDashSurface.current == DashSurface.CAR) 560.dp else 420.dp),
            ) { BannerRow(item, reader, open = { open(item) }, reply = { options(item, reply = true) }, options = { options(item) }) }
        }
    }
}

/** A row has up to three keys beside its words, which are larger in the car. */
private val CAR_WIDTH = 496.dp
private val PHONE_WIDTH = 440.dp

/** The words of a message have at least this much beside the keys, or Hear it is only in its options: who holds a small phone can read. */
private val WORDS = 160.dp

private const val TOLD_MILLIS = 5_000L

/** As long as a notice with Undo stays. */
private const val TOLD_UNDO_MILLIS = 10_000L

/** What was just done here, or why it was not, with a way to take it back. No generated toString: it can name an app. */
private class Told(val text: String, val undo: (() -> Unit)?)

@Composable
private fun ToldLine(told: Told, done: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = Dash.space2, bottom = Dash.space2),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dash.space2),
    ) {
        Text(
            told.text, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.titleMedium,
        )
        told.undo?.let { undo ->
            SecondaryButton(stringResource(R.string.action_undo), {
                undo()
                done()
            })
        }
    }
}

/** Who gets the answer, or which app the options are about. */
@Composable
private fun detailTitle(item: HomeBanner, answering: Boolean): String {
    val app = bannerApp(item.packageName).label
    return when {
        answering -> item.sender?.let { stringResource(R.string.home_banner_reply_to, it) }
            ?: stringResource(R.string.home_banner_reply)

        else -> app.ifEmpty { stringResource(R.string.home_banner_options) }
    }
}

@Composable
private fun minuteClock(): State<Long> = produceState(System.currentTimeMillis()) {
    while (true) {
        delay(30_000)
        value = System.currentTimeMillis()
    }
}

@Composable
private fun NoNotifications(access: BannerAvailability) {
    val setUp = LocalEdgeHost.current.openNotifications
    Column(
        Modifier.fillMaxWidth().padding(Dash.space4),
    ) {
        if (access != BannerAvailability.READY && setUp != null) {
            SecondaryButton(stringResource(R.string.home_banner_set_up), setUp, Modifier.fillMaxWidth())
        } else {
            Body(stringResource(access.hint(LocalDashSurface.current == DashSurface.CAR)), muted = true)
        }
    }
}

/** Small print: a caption on the phone, and never under 16 on the car display. */
@Composable
private fun smallStyle() = if (LocalDashSurface.current == DashSurface.CAR) MaterialTheme.typography.bodyMedium
else MaterialTheme.typography.labelMedium

private fun LazyListScope.notificationRows(
    groups: List<List<HomeBanner>>,
    now: Long,
    reader: MessageReader,
    open: (HomeBanner) -> Unit,
    reply: (HomeBanner) -> Unit,
    options: (HomeBanner) -> Unit,
    dismiss: (HomeBanner) -> Unit,
    /** The one beside what was just dismissed, by its key. The knob goes on from there, and not from the top. */
    goOn: String?,
    wentOn: () -> Unit,
) {
    for (group in groups) {
        if (group.size > 1) item {
            Text(
                stringResource(R.string.home_banner_group, group.size), Modifier.padding(start = Dash.space4, top = Dash.space2),
                style = smallStyle(), color = LocalPalette.current.onSurfaceMuted.toColor()
            )
        }
        items(group) { banner ->
            key(banner) {
                LaunchedEffect(banner) { homeBanners.markRead(banner) }
                val cross = remember { FocusRequester() }
                val byKeys = LocalInputModeManager.current.inputMode == InputMode.Keyboard
                if (goOn != null && goOn == banner.key) LaunchedEffect(goOn) {
                    withFrameNanos { }
                    if (byKeys) cross.enter()
                    wentOn()
                }
                BannerRow(
                    banner, reader, age = age(now - banner.receivedAt), cross = cross,
                    open = { open(banner) }, reply = { reply(banner) }, options = { options(banner) }, dismiss = { dismiss(banner) })
            }
        }
    }
}

@Composable
private fun age(elapsed: Long): String {
    val minutes = elapsed / 60_000
    return when {
        minutes < 1 -> stringResource(R.string.home_banner_now)
        minutes < 60 -> stringResource(R.string.home_banner_minutes, minutes)
        minutes < 1440 -> stringResource(R.string.home_banner_hours, minutes / 60)
        else -> stringResource(R.string.home_banner_days, minutes / 1440)
    }
}

@Composable
private fun BannerRow(
    item: HomeBanner, reader: MessageReader, age: String? = null, cross: FocusRequester? = null,
    open: () -> Unit, reply: () -> Unit, options: () -> Unit, dismiss: () -> Unit = { homeBanners.dismiss(item) },
) {
    val palette = LocalPalette.current
    val app = bannerApp(item.packageName)
    val more = stringResource(R.string.home_banner_options)
    val hear = reader.offers(item)
    val problem = reader.problem(item)
    val car = LocalDashSurface.current == DashSurface.CAR
    val answer = item.canReply
    var drag by remember(item) { mutableFloatStateOf(0f) }
    Surface(
        modifier = Modifier.fillMaxWidth().graphicsLayer {
            translationX = drag
            alpha = 1f - (abs(drag) / size.width.coerceAtLeast(1f)).coerceAtMost(0.8f)
        }.pointerInput(item) {
            detectHorizontalDragGestures(
                onDragCancel = { drag = 0f },
                onDragEnd = {
                    if (abs(drag) > size.width * 0.32f) homeBanners.dismiss(item)
                    drag = 0f
                },
            ) { _, distance -> drag += distance }
        },
        shape = Dash.control, color = (if (age == null) palette.surfaceRaised else palette.surface).toColor(), contentColor = palette.onSurface.toColor(),
        shadowElevation = if (age == null) 6.dp else 0.dp,
    ) {
        val press = Modifier.combinedClickable(
            onClickLabel = when {
                item.locked -> stringResource(R.string.message_unlock_first)
                item.open == null -> more
                else -> stringResource(R.string.home_banner_open, app.label)
            },
            onLongClickLabel = more, onLongClick = options,
            onClick = if (item.open != null) open else options,
        ).padding(start = Dash.space3, end = Dash.space1).padding(vertical = if (car) 0.dp else Dash.space1)
        val away: @Composable () -> Unit = {
            val both = homeBanners.carSession
            IconAction(
                R.drawable.ic_close, stringResource(if (both) R.string.home_banner_dismiss_both else R.string.home_banner_dismiss),
                if (cross == null) Modifier else Modifier.focusRequester(cross), onClick = dismiss,
            )
        }
        if (age == null) Row(press, verticalAlignment = Alignment.CenterVertically) {
            BannerIdentity(item, app, Modifier.weight(1f), problem = problem)
            if (hear) HearIcon(item, reader)
            // On the phone the banner is too narrow for one more target; Reply is in its options and in the list.
            if (answer && car) {
                IconAction(R.drawable.ic_reply, stringResource(R.string.home_banner_reply_voice), onClick = reply)
            }
            away()
        } else BoxWithConstraints(press) {
            // Beside large letters they would leave a word or two to a line.
            val under = labelLines() > 1
            val icon = iconSize()
            val tight = !under && answer && maxWidth - icon - Dash.space3 - targetSize() * 3 < WORDS
            val reading = reader.reads(item)
            val keys: @Composable () -> Unit = {
                // What is being read can always be stopped here.
                if (hear && (!tight || reading)) HearIcon(item, reader)
                // On the car display Reply starts to listen, and shows so before it is pressed.
                if (answer) IconAction(
                    if (car) R.drawable.ic_mic else R.drawable.ic_reply,
                    stringResource(if (car) R.string.home_banner_reply_voice else R.string.home_banner_reply), onClick = reply,
                )
                away()
            }
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).padding(vertical = Dash.space2), horizontalArrangement = Arrangement.spacedBy(Dash.space3)) {
                        AppIcon(app)
                        Column(Modifier.weight(1f)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
                                Text(
                                    item.sender ?: app.label, Modifier.weight(1f, fill = false).alignByBaseline(),
                                    style = MaterialTheme.typography.titleMedium, maxLines = labelLines(), overflow = TextOverflow.Ellipsis,
                                )
                                Text(age, Modifier.alignByBaseline(), style = smallStyle(), color = palette.onSurfaceMuted.toColor(), maxLines = 1)
                            }
                            Text(
                                listText(item), color = palette.onSurfaceMuted.toColor(),
                                style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis,
                            )
                            if (problem != null) Body(problem, muted = true)
                        }
                    }
                    if (!under) keys()
                }
                if (under) Row(Modifier.align(Alignment.End)) { keys() }
            }
        }
    }
}

/** [label] is empty until Android gave the name: a package name must be neither seen nor read out meanwhile. */
internal class BannerApp(val label: String, val icon: ImageBitmap?)

@Composable
internal fun bannerApp(pkg: String): BannerApp = key(pkg) {
    val pm = LocalContext.current.packageManager
    // Never load a notification-supplied URI, icon or RemoteViews.
    val app by produceState(BannerApp("", null)) {
        value = withContext(Dispatchers.IO) {
            val label = runCatching { BannerPolicy.line(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)), 40) }
                .getOrNull() ?: pkg.take(40)
            val icon = runCatching { pm.getApplicationIcon(pkg).toBitmap(128, 128).asImageBitmap() }.getOrNull()
            BannerApp(label, icon)
        }
    }
    app
}

/** Under the name of who wrote it, which the text begins with everywhere else. */
@Composable
private fun listText(item: HomeBanner): String {
    val text = bannerText(item, who = null)
    return item.sender?.let { text.removePrefix("$it:").trim() }?.ifEmpty { null } ?: text
}

/** The message or [who] wrote, as far as it may be shown, otherwise only what kind of notification it is. */
@Composable
private fun bannerText(item: HomeBanner, who: String? = item.sender): String =
    item.preview ?: who ?: stringResource(
        when (item.category) {
            Notification.CATEGORY_MESSAGE -> R.string.home_banner_message
            Notification.CATEGORY_EMAIL -> R.string.home_banner_email
            Notification.CATEGORY_SOCIAL -> R.string.home_banner_social
            Notification.CATEGORY_EVENT -> R.string.home_banner_event
            Notification.CATEGORY_REMINDER -> R.string.home_banner_reminder
            Notification.CATEGORY_ALARM -> R.string.banner_alarm
            Notification.CATEGORY_MISSED_CALL -> R.string.banner_missed_call
            else -> R.string.home_banner_new
        },
    )

@Composable
private fun iconSize(): Dp = if (LocalDashSurface.current == DashSurface.CAR) 48.dp else 36.dp

@Composable
private fun AppIcon(app: BannerApp) {
    val size = Modifier.size(iconSize())
    if (app.icon != null) Image(app.icon, contentDescription = null, modifier = size)
    else Icon(painterResource(R.drawable.ic_window), contentDescription = null, modifier = size)
}

/** The app and what it says. Not [named] where the title above has the app's name. A [problem] never hides who it is about. */
@Composable
internal fun BannerIdentity(
    item: HomeBanner, app: BannerApp, modifier: Modifier, named: Boolean = true, problem: String? = null,
) {
    val car = LocalDashSurface.current == DashSurface.CAR
    Row(
        modifier.padding(vertical = Dash.space2), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dash.space3)
    ) {
        AppIcon(app)
        Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
            if (named) Text(
                app.label, maxLines = labelLines(), overflow = TextOverflow.Ellipsis,
                style = if (car) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium
            )
            val style = if (car) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium
            Text(
                bannerText(item), color = LocalPalette.current.onSurfaceMuted.toColor(),
                maxLines = if (problem == null) 1 + labelLines() else 1, overflow = TextOverflow.Ellipsis, style = style,
            )
            if (problem != null) Text(problem, maxLines = labelLines(), overflow = TextOverflow.Ellipsis, style = style)
        }
    }
}
