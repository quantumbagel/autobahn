// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.app.Notification
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items

import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.banners.BannerAccess
import dev.quantumbagel.autobahn.banners.BannerPolicy
import dev.quantumbagel.autobahn.banners.BannerTarget
import dev.quantumbagel.autobahn.banners.HomeBanner
import dev.quantumbagel.autobahn.banners.MessageReader
import dev.quantumbagel.autobahn.banners.conversations
import dev.quantumbagel.autobahn.banners.homeBanners
import dev.quantumbagel.autobahn.render.FocusSurface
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
    restricted: Boolean,
    workspace: Workspace,
    launch: (HomeBanner, BannerTarget) -> Unit,
) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    if (lifecycle != Lifecycle.State.RESUMED) return
    val centerOpen = workspace.center
    val closeCenter = { workspace.center = false }
    // Kept here so that a step into a notification and back, or the frame without a host below, neither loses the
    // place in the list nor opens the panel a second time.
    val entrance = remember(centerOpen) { Animatable(0f) }
    val list = remember(centerOpen) { LazyListState() }
    DisposableEffect(workspace) { onDispose { workspace.bannerDetail = false } }
    var attached by remember(restricted) { mutableStateOf(false) }
    DisposableEffect(restricted) {
        val detach = homeBanners.attach(restricted)
        attached = true
        onDispose { detach() }
    }
    if (!attached) return
    val sharedRestriction by homeBanners.restricted.collectAsState()
    val blocked = restricted || sharedRestriction
    val still = blocked || surfaceStill()
    val current by homeBanners.visible.collectAsState()
    val history by homeBanners.history.collectAsState()
    val paused by temporaryControls.bannersPaused.collectAsState()
    var selected by remember(centerOpen, blocked) { mutableStateOf<HomeBanner?>(null) }
    var replying by remember(centerOpen, blocked) { mutableStateOf(false) }
    // Reply was pressed in the options: Back returns to them.
    var fromOptions by remember(centerOpen, blocked) { mutableStateOf(false) }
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
    LaunchedEffect(detail) { if (detail == null) closeDetail() }

    /** In the panel that is open: a notice would lie under it, or not show at all. Otherwise as a notice, [elsewhere]. */
    fun say(text: String, elsewhere: String = text, undo: (() -> Unit)? = null) {
        if (centerOpen || selected != null) told = Told(text, undo)
        else container.controller.tell(elsewhere, workspace.car)
    }
    LaunchedEffect(told) {
        val now = told ?: return@LaunchedEffect
        delay(if (now.undo == null) TOLD_MILLIS else TOLD_UNDO_MILLIS)
        told = null
    }
    val handed = stringResource(R.string.message_handed)
    val allowed = container.appInteraction::allowed
    val messages = container.spokenMessages
    val reader = messages.reader
    val reading by reader.state.collectAsState()
    // Why something could not be read is news once; it does not wait in the list for the next time.
    DisposableEffect(centerOpen) {
        onDispose { if (centerOpen && reader.state.value?.problem != null) reader.stop() }
    }
    val unlockFirst = stringResource(R.string.message_unlock_first)
    // The phone is locked: the alert is all there is until it is unlocked.
    fun waits(item: HomeBanner) = item.locked.also { if (it) say(unlockFirst) }
    val lockedReply = stringResource(R.string.message_locked_reply)
    val lockedOut = replying && selected?.let { was -> history.any { it.locked && it.key == was.key } } == true
    LaunchedEffect(lockedOut) {
        if (lockedOut) {
            closeDetail()
            say(lockedReply)
        }
    }
    val ui by workspace.ui.collectAsState()
    val windows by container.windows.mode.collectAsState()
    fun open(item: HomeBanner, target: BannerTarget) {
        if (blocked || waits(item)) return
        val claim = homeBanners.consume(item, fromHistory = centerOpen || detail != null, allowed = allowed) ?: return
        closeDetail()
        if (centerOpen) closeCenter()
        launch(claim, target)
    }

    fun tapped(item: HomeBanner) = open(item, tapTarget(workspace.car, ui.appsOnCar))

    fun options(item: HomeBanner, reply: Boolean = false) {
        if (!blocked && waits(item)) return
        if (!blocked && allowed() && homeBanners.canAct(item)) {
            homeBanners.markRead(item)
            selected = item
            replying = reply
            fromOptions = false
            told = null
            workspace.bannerDetail = true
        }
    }

    val shownDetail = detail.takeUnless { blocked }
    val answering = replying && shownDetail?.answerable(workspace.car) == true
    val muted = stringResource(R.string.home_banner_muted)
    val mutedWhere = stringResource(R.string.home_banner_muted_where)
    val actions: @Composable (HomeBanner) -> Unit = { item ->
        BannerActions(
            item, messages, allowed, replying = answering,
            choices = openChoices(
                workspace.car, ui.appsOnCar, windowsOn = windows is ModeState.On,
                hasWindow = workspace.window(item.packageName) != null,
            ),
            reply = {
                replying = true
                fromOptions = true
            },
            open = { open(item, it) }, handed = { app -> say(handed.format(app)) },
            muted = { app, undo -> say(muted.format(app), elsewhere = mutedWhere.format(app), undo = undo) },
            close = ::closeDetail,
        )
    }
    // Back on the rail and Android's own both return to the options first.
    DisposableEffect(workspace, answering && fromOptions) {
        workspace.bannerBack = if (answering && fromOptions) ::stepBack else null
        onDispose { workspace.bannerBack = null }
    }
    BackHandler(enabled = answering && fromOptions) { stepBack() }
    when {
        centerOpen -> ControlCenterPanel(
            if (shownDetail == null) stringResource(R.string.control_center_title) else detailTitle(shownDetail, answering),
            nested = shownDetail != null, entrance, still = still, asks = answering,
            close = if (shownDetail == null) closeCenter else ::stepBack,
        ) {
            told?.let { ToldLine(it) { told = null } }
            if (shownDetail != null) {
                key(shownDetail.key) { Box(Modifier.padding(bottom = Dash.space3)) { actions(shownDetail) } }
            } else {
                val context = LocalContext.current
                val access = remember(context) { BannerAccess(context).run { bannerAvailability(enabled, granted) } }
                val now by minuteClock()
                val groups = remember(history) { history.conversations() }
                ControlCenter(container, access, list, closeCenter) {
                    item { NotificationsHeading(clearable = history.isNotEmpty()) }
                    if (groups.isEmpty()) item { NoNotifications(access) }
                    notificationRows(groups, now, reader, allowed, open = ::tapped,
                        reply = { options(it, reply = true) }, options = { options(it) })
                }
            }
        }

        // A long press on the banner itself: its options stay where the banner was.
        shownDetail != null -> key(shownDetail.key) {
            BannerPanel(
                detailTitle(shownDetail, answering), asks = answering,
                back = if (answering && fromOptions) ::stepBack else null, close = ::closeDetail,
            ) {
                told?.let { ToldLine(it) { told = null } }
                actions(shownDetail)
            }
        }

        // What is being read aloud stays up also while banners are paused: its Stop is on it.
        else -> current?.takeIf {
            (!paused && temporaryControls.mayPopUp(it)) || (reading?.key == it.key && reading?.problem == null)
        }?.let { item ->
            key(item) {
                // Entrance only. A lock, dismissal or revocation must remove the pixels immediately.
                val entrance = remember { Animatable(if (still) 1f else 0f) }
                LaunchedEffect(still) {
                    if (still) entrance.snapTo(1f) else entrance.animateTo(1f, tween(180))
                }
                Box(
                    Modifier.align(Alignment.BottomCenter).padding(horizontal = Dash.space2, vertical = Dash.space3)
                        .widthIn(max = if (LocalDashSurface.current == DashSurface.CAR) 560.dp else 420.dp)
                        .graphicsLayer {
                            val fraction = if (still) 1f else entrance.value
                            alpha = fraction
                            translationY = (1f - fraction) * size.height * 0.4f
                        }) {
                    BannerRow(
                        item, blocked, reader, allowed,
                        open = { tapped(item) }, reply = { options(item, reply = true) },
                        options = { options(item) })
                }
            }
        }
    }
}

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

/** The host already pads for the rail. Keep even the options and editor in this window. [back]: one step inside it. */
@Composable
private fun BannerPanel(
    title: String, asks: Boolean, back: (() -> Unit)?, close: () -> Unit, content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalPalette.current
    val closeLabel = stringResource(R.string.action_close)
    val outside = stringResource(R.string.panel_outside)
    val focus = remember { FocusRequester() }
    FocusSurface(focus)
    if (asks) FocusSurface(focus, asks = true)
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.matchParentSize().background(Color.Black.copy(alpha = Dash.SCRIM_ALPHA))
                // Keys have Close and Back; focus on the dimmed area could not be seen.
                .focusProperties { canFocus = false }
                .semantics { contentDescription = outside }
                .clickable(
                    remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = closeLabel,
                    onClick = close
                )
        )
        Surface(
            modifier = Modifier.align(Alignment.BottomCenter).imePadding().padding(Dash.space2)
                .widthIn(max = Dash.pageWidth).fillMaxWidth().semantics { paneTitle = title }
                .focusRequester(focus).focusGroup(),
            shape = Dash.panel, color = palette.surface.toColor(), contentColor = palette.onSurface.toColor(),
        ) {
            Column(Modifier.padding(horizontal = Dash.space3).padding(bottom = Dash.space3)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (back != null) IconAction(R.drawable.ic_back, stringResource(R.string.action_back), onClick = back)
                    Text(
                        title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge,
                        maxLines = labelLines(), overflow = TextOverflow.Ellipsis
                    )
                    IconAction(R.drawable.ic_close, closeLabel, onClick = close)
                }
                content()
            }
        }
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
private fun NotificationsHeading(clearable: Boolean) {
    val palette = LocalPalette.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = targetSize()).padding(start = Dash.space2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dash.space2),
    ) {
        Text(
            stringResource(R.string.home_banner_center), Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.titleMedium, color = palette.onSurfaceMuted.toColor(),
            maxLines = labelLines(), overflow = TextOverflow.Ellipsis,
        )

        if (clearable) {
            TextButton(onClick = homeBanners::clearHistory, modifier = Modifier.heightIn(min = targetSize())) {
                Text(stringResource(R.string.home_banner_clear))
            }
        }
    }
}

@Composable
private fun NoNotifications(access: BannerAvailability) {
    val setUp = LocalControlCenterHost.current.openNotifications
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Dash.space2).padding(bottom = Dash.space2),
        verticalArrangement = Arrangement.spacedBy(Dash.space2),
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
    allowed: () -> Boolean,
    open: (HomeBanner) -> Unit,
    reply: (HomeBanner) -> Unit,
    options: (HomeBanner) -> Unit,
) {
    for (group in groups) {
        if (group.size > 1) item {
            Text(
                stringResource(R.string.home_banner_group, group.size), Modifier.padding(start = Dash.space2),
                style = smallStyle(), color = LocalPalette.current.onSurfaceMuted.toColor()
            )
        }
        items(group) { banner ->
            key(banner) {
                LaunchedEffect(banner) { homeBanners.markRead(banner) }
                BannerRow(
                    banner, false, reader, allowed, age = age(now - banner.receivedAt),
                    open = { open(banner) }, reply = { reply(banner) }, options = { options(banner) })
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
    item: HomeBanner, blocked: Boolean, reader: MessageReader, allowed: () -> Boolean, age: String? = null,
    open: () -> Unit, reply: () -> Unit, options: () -> Unit,
) {
    val palette = LocalPalette.current
    val app = bannerApp(item.packageName)
    val more = stringResource(R.string.home_banner_options)
    val hear = !blocked && reader.offers(item)
    val problem = reader.problem(item)
    val car = LocalDashSurface.current == DashSurface.CAR
    val answer = !blocked && item.answerable(car)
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
        shape = Dash.control, color = palette.surfaceRaised.toColor(), contentColor = palette.onSurface.toColor(),
        shadowElevation = if (age == null) 6.dp else 0.dp,
    ) {
        val press = Modifier.combinedClickable(
            enabled = !blocked,
            onClickLabel = when {
                item.locked -> stringResource(R.string.message_unlock_first)
                item.open == null -> more
                else -> stringResource(R.string.home_banner_open, app.label)
            },
            onLongClickLabel = more, onLongClick = options,
            onClick = if (item.open != null) open else options,
        ).padding(start = Dash.space3, end = Dash.space1, top = Dash.space1, bottom = Dash.space1)
        val dismiss: @Composable () -> Unit = {
            val both = homeBanners.carSession
            IconAction(
                R.drawable.ic_close, stringResource(if (both) R.string.home_banner_dismiss_both else R.string.home_banner_dismiss),
            ) { homeBanners.dismiss(item) }
        }
        if (age == null) Row(press, verticalAlignment = Alignment.CenterVertically) {
            BannerIdentity(item, app, blocked, Modifier.weight(1f), problem = problem)
            if (hear) HearIcon(item, reader, allowed)
            // On the phone the banner is too narrow for one more target; Reply is in its options and in the list.
            if (answer && car) {
                IconAction(R.drawable.ic_reply, stringResource(R.string.home_banner_reply_voice), onClick = reply)
            }
            dismiss()
        } else Column(press) {
            // Two car-size targets leave no width for a message beside them in this panel: it gets its own lines.
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppIcon(app)
                Column(Modifier.weight(1f).padding(horizontal = Dash.space3)) {
                    Text(
                        app.label, style = MaterialTheme.typography.titleMedium,
                        maxLines = labelLines(), overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        age, style = smallStyle(), color = palette.onSurfaceMuted.toColor(),
                        maxLines = 1
                    )
                }
                IconAction(R.drawable.ic_more, more, onClick = options)
                dismiss()
            }
            Text(
                bannerText(item, blocked), Modifier.padding(end = Dash.space2, bottom = Dash.space2),
                style = if (car) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                maxLines = 3, overflow = TextOverflow.Ellipsis
            )
            if (problem != null) Body(problem, muted = true)
            if (hear || answer) Row(
                Modifier.padding(end = Dash.space2, bottom = Dash.space2),
                horizontalArrangement = Arrangement.spacedBy(Dash.space2),
            ) {
                if (hear) HearButton(item, reader, allowed, Modifier.weight(1f))
                if (answer) ReplyButton(reply, Modifier.weight(1f))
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

/** The preview or the sender where this display may show it, otherwise only what kind of notification it is. */
@Composable
private fun bannerText(item: HomeBanner, blocked: Boolean): String =
    item.text(LocalDashSurface.current == DashSurface.CAR).takeUnless { blocked } ?: stringResource(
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
private fun AppIcon(app: BannerApp) {
    val size = Modifier.size(if (LocalDashSurface.current == DashSurface.CAR) 48.dp else 36.dp)
    if (app.icon != null) Image(app.icon, contentDescription = null, modifier = size)
    else Icon(painterResource(R.drawable.ic_window), contentDescription = null, modifier = size)
}

/** The app and what it says. Not [named] where the title above has the app's name. A [problem] never hides who it is about. */
@Composable
internal fun BannerIdentity(
    item: HomeBanner, app: BannerApp, blocked: Boolean, modifier: Modifier, named: Boolean = true, problem: String? = null,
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
                bannerText(item, blocked), color = LocalPalette.current.onSurfaceMuted.toColor(),
                maxLines = if (problem == null) 1 + labelLines() else 1, overflow = TextOverflow.Ellipsis, style = style,
            )
            if (problem != null) Text(problem, maxLines = labelLines(), overflow = TextOverflow.Ellipsis, style = style)
        }
    }
}
