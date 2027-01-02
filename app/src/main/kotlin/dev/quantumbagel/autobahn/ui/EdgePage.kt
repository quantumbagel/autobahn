// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.animation.ValueAnimator
import androidx.annotation.StringRes
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.AbsoluteRoundedCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.wireless.WirelessProjection
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.WirelessStatus
import dev.quantumbagel.autobahn.carlink.loadLine
import dev.quantumbagel.autobahn.core.screen.DockPosition
import dev.quantumbagel.autobahn.render.EdgePlace
import dev.quantumbagel.autobahn.render.FocusSurface
import dev.quantumbagel.autobahn.render.LocalKeyFocus
import dev.quantumbagel.autobahn.render.enter
import dev.quantumbagel.autobahn.render.outOfReach
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.labelLines
import dev.quantumbagel.autobahn.theme.toColor
import kotlinx.coroutines.launch

/** False when the person turned animations off in Android, or a power mode did. */
internal fun animationsOn(): Boolean = ValueAnimator.areAnimatorsEnabled()

/** What only the host of a display can give its pages. A part that is missing is not offered. */
internal data class EdgeHost(
    /** Ends a simulated session, which `CarProjection` does not own; null hides Exit for one. */
    val stopSimulated: (() -> Unit)? = null,
    /** Opens Settings, Apps. Used on the phone only; null leaves the sentence that says where it is. */
    val openNotifications: (() -> Unit)? = null,
)

internal val LocalEdgeHost = compositionLocalOf { EdgeHost() }

/** How far a page is out, 0 to 1. Reopening it during its exit reverses the same movement. */
internal class PageSlide(initiallyShown: Boolean = false) {
    val at = Animatable(if (initiallyShown) 1f else 0f)
    val seen by derivedStateOf { at.value > 0.001f }
}

/**
 * A card that comes out of Autobahn's edge over the windows beside it, where the place [from] is that opened it: as large as what is in it, up to a
 * limit, and then that scrolls. The host already pads for the edge, so that stays in reach and in sight. It grows and shrinks calmly with its
 * content, can be pushed back, and a press anywhere else closes it.
 *
 * [most] is how wide it may be at the side of a display ([cardWidth]). [title] heads only a page that is a step further in ([back]). [asks]: the
 * question inside, which came up by itself, so a key already on its way must not answer it, nor the one after it ([FocusSurface]).
 */
@Composable
internal fun EdgePage(
    slide: PageSlide, shown: Boolean, title: String, still: Boolean, close: () -> Unit, from: EdgePlace, back: (() -> Unit)? = null, asks: Any? = null, tag: String = "page",
    most: Dp = PAGE_WIDTH, content: @Composable ColumnScope.() -> Unit,
) {
    LaunchedEffect(slide, shown, still) { if (still) slide.at.snapTo(if (shown) 1f else 0f) else slide.at.animateTo(if (shown) 1f else 0f, SLIDE) }
    if (!shown && (still || !slide.seen)) return
    val palette = LocalPalette.current
    val edge = LocalRailEdge.current
    val dock = edge.dock
    val focus = remember { FocusRequester() }
    if (shown) FocusSurface(focus)
    if (shown && asks != null) key(asks) { FocusSurface(focus, asks = true) }
    // Without a knob's landing the first key after a touch would go to the windows, which are in sight around the card.
    val keys = LocalInputModeManager.current.inputMode == InputMode.Keyboard
    val touched = remember(shown) { !keys }
    var inside by remember { mutableStateOf(false) }
    if (LocalKeyFocus.current == null) LaunchedEffect(keys, shown) {
        if (!shown || !keys || !touched || inside) return@LaunchedEffect
        withFrameNanos { }
        focus.enter()
    }
    val scope = rememberCoroutineScope()
    val outside = stringResource(R.string.panel_outside)
    val closeLabel = stringResource(R.string.action_close)
    val side = dock != DockPosition.BOTTOM
    val sign = if (dock == DockPosition.END || dock == DockPosition.BOTTOM) -1 else 1
    // The bar that Android shows with a keyboard counts as well. The edge along the foot keeps it clear of both by as much already.
    val keyboard = keyboardInsets().union(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)).exclude(WindowInsets(bottom = if (side) 0.dp else edge.thickness))
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(keyboard).clipToBounds()) {
        val large = labelLines() > 1
        // A keyboard that comes makes it no wider.
        val whole = maxHeight + with(LocalDensity.current) { keyboard.getBottom(this).toDp() }
        val wide = cardWidth(most, maxWidth, whole, side, large)
        val high = cardHeight(maxHeight, side, large)
        val gap = with(LocalDensity.current) { FIELD.toPx() }
        // How far it goes to be out of sight. Read by the hand only.
        val way = remember { floatArrayOf(1f) }
        // A focus that moves scrolls what it lands on into sight, and says so just as a finger would.
        val finger = remember { booleanArrayOf(false) }
        // A late drag or fling mustn't cancel the exit and leave a card hanging over the dashboard.
        val active by rememberUpdatedState(shown)
        fun push(by: Float) = scope.launch {
            if (active) slide.at.snapTo((slide.at.value + by * sign / way[0]).coerceIn(0f, 1f))
        }
        val letGo by rememberUpdatedState { speed: Float ->
            val toward = speed * sign / way[0]
            if (active) {
                if (slide.at.value + toward * 0.5f < 0.5f) close()
                else scope.launch { if (active) slide.at.animateTo(1f, SLIDE, toward) }
            }
        }
        // A list fills its card, so along the foot what it can't scroll any further pushes the card.
        val rest = remember(side) {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset = take(available, source, slide.at.value < 1f && available.y * sign > 0)
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset = take(available, source, available.y * sign < 0)
                override suspend fun onPreFling(available: Velocity): Velocity = if (!active || side || slide.at.value == 1f) Velocity.Zero else available.also { letGo(it.y) }
                private fun take(by: Offset, source: NestedScrollSource, ours: Boolean): Offset =
                    if (!active || side || !ours || !finger[0] || source != NestedScrollSource.UserInput) Offset.Zero else Offset(0f, by.y).also { push(it.y) }
            }
        }
        if (shown) Box(
            Modifier.fillMaxSize()
                // Keys have Close and Back; focus on what is outside could not be seen.
                .focusProperties { canFocus = false }
                .semantics { contentDescription = outside }
                .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = closeLabel, onClick = close),
        )
        Column(
            Modifier
                .layout { card, room ->
                    val field = FIELD.roundToPx()
                    val around = 2 * field
                    val placed = card.measure(
                        if (side) Constraints(maxWidth = wide.roundToPx() + field, maxHeight = high.roundToPx() + around)
                        else Constraints(maxWidth = wide.roundToPx() + around, maxHeight = high.roundToPx() + field),
                    )
                    val long = if (side) room.maxHeight else room.maxWidth
                    val at = cardStart((if (side) placed.height else placed.width) - around, long, edge.middle[from]?.roundToPx() ?: 0, REACH.roundToPx()) - field
                    layout(room.maxWidth, room.maxHeight) {
                        if (side) placed.place(if (dock == DockPosition.END) room.maxWidth - placed.width else 0, at) else placed.place(at, room.maxHeight - placed.height)
                    }
                }
                .onSizeChanged { way[0] = (if (side) it.width else it.height) + gap }
                .graphicsLayer {
                    val by = (slide.at.value - 1) * ((if (side) size.width else size.height) + gap) * sign
                    if (side) translationX = by else translationY = by
                }
                .draggable(
                    rememberDraggableState { push(it) }, if (side) Orientation.Horizontal else Orientation.Vertical, enabled = shown, onDragStopped = { letGo(it) },
                )
                .nestedScroll(rest)
                // Windows end at the field between them, and so does this. Along the rim of the display the field lies outside.
                .background(palette.background.toColor(), ring(dock))
                .absolutePadding(
                    left = if (dock == DockPosition.END || !side) FIELD else 0.dp, right = if (dock == DockPosition.END) 0.dp else FIELD,
                    top = FIELD, bottom = if (side) FIELD else 0.dp,
                )
                .clip(RoundedCornerShape(16.dp))
                .background(palette.surface.toColor())
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            val changes = awaitPointerEvent(PointerEventPass.Initial).changes
                            finger[0] = active && changes.any { it.pressed }
                            if (!active) changes.forEach { it.consume() }
                        }
                    }
                }
                .then(if (shown) Modifier else Modifier.clearAndSetSemantics { }.outOfReach())
                .semantics { paneTitle = title }
                .testTag(tag)
                .onFocusChanged { inside = it.hasFocus }.focusRequester(focus).focusGroup()
                .then(if (still) Modifier else Modifier.animateContentSize(GROW)),
        ) {
            if (back != null) Row(verticalAlignment = Alignment.CenterVertically) {
                IconAction(R.drawable.ic_back, stringResource(R.string.action_back), onClick = back)
                Text(
                    title, Modifier.weight(1f).padding(horizontal = Dash.space2).semantics { heading() }, color = palette.onSurface.toColor(),
                    style = MaterialTheme.typography.titleLarge, maxLines = labelLines(), overflow = TextOverflow.Ellipsis,
                )
            }
            content()
        }
    }
}

/**
 * Under everything on the page, where no thumb lands by accident: ends the car's picture. Shown for as long as there is a connection, also
 * while it is only being made, and never disabled: asking again is safe, and a session that hangs must not take its way out away.
 */
@Composable
internal fun ExitButton(container: AppContainer) {
    val source by container.carSources.collectAsState()
    val projection by source.state.collectAsState()
    val wireless by WirelessProjection.state.collectAsState()
    val host = LocalEdgeHost.current
    if (companionLink(projection.phase, wireless.active) == CompanionLink.NONE || (source.simulated && host.stopSimulated == null)) return
    val context = LocalContext.current
    val palette = LocalPalette.current
    Box(
        Modifier.fillMaxWidth().heightIn(min = targetSize()).clip(Dash.control)
            .background(palette.surfaceRaised.toColor()).edged(Dash.control)
            .clickable(role = Role.Button) {
                // Read now: a cable can replace a simulated session at any moment.
                if (container.carSources.value.simulated) host.stopSimulated?.invoke() else CarProjection.stop(context.applicationContext)
            }.testTag("exit").padding(4.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            stringResource(R.string.page_exit), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            color = palette.onSurface.toColor(), modifier = Modifier.padding(vertical = 14.dp),
        )
    }
}

/** What is wrong with the connection or the phone, in words, while something is. The edge only shows that there is something. */
@Composable
internal fun ConnectionLine(container: AppContainer) {
    val source by container.carSources.collectAsState()
    val projection by source.state.collectAsState()
    val wireless by WirelessProjection.state.collectAsState()
    val load = loadLine(container.carLoad.collectAsState().value)
    val phase: Phase = projection.phase
    val session = companionSession(projection)
    val link = companionLink(phase, wireless.active)
    val detail = connectionDetail(link, phase, wireless, session.reason, session.black)?.let { stringResource(it) } ?: session.reason
    for (line in listOfNotNull(load?.let { stringResource(it) }, detail, parkAutomationWarning(container))) Text(
        line, Modifier.padding(horizontal = Dash.space4, vertical = Dash.space2), style = MaterialTheme.typography.bodyMedium,
        color = LocalPalette.current.onSurfaceMuted.toColor(),
    )
}

/** As wide as a window beside the ground. */
internal val PAGE_WIDTH = 384.dp

/**
 * How wide a card may be in [room]. Along the foot of a tablet it has a little more than at the side, and the whole width only where what would be left
 * is no use. What is long ([most]) gets more, above all on a low display, which would show a line or two of it. Large letters need the most.
 */
internal fun cardWidth(most: Dp, room: Dp, high: Dp, side: Boolean, large: Boolean): Dp = when {
    large -> minOf(640.dp, if (side) room - 56.dp else room)
    side -> minOf(most, if (high < LOW) 640.dp else 480.dp, room - 56.dp)
    room < 520.dp -> room
    else -> most.coerceIn(440.dp, 480.dp)
}.coerceAtLeast(0.dp)

/** How high a card may be in [room]. A list that is longer scrolls, and some of the windows stays in sight. */
internal fun cardHeight(room: Dp, side: Boolean, large: Boolean): Dp =
    if (side && room < LOW) room else minOf(maxOf(422.dp, room * if (large) 0.9f else 0.6f), if (side) room else room - 56.dp).coerceAtLeast(0.dp)

/**
 * Where a card of [size] begins along an edge that is [room] long: in the corner that is nearer to the [middle] of its place, and out of it only as far
 * as a small one needs to get [reach] past that. One that nearly does stays in the corner, without a strip of the window beside it.
 */
internal fun cardStart(size: Int, room: Int, middle: Int, reach: Int): Int {
    val first = middle * 2 <= room
    val short = (if (first) middle else room - middle) + reach - size
    val off = minOf(short, 2 * short - 3 * reach).coerceAtLeast(0)
    return if (first) off else room - size - off
}

/** A display that has no height to give away: a car's, or a phone on its side. */
private val LOW = 600.dp

/** What parts a card from the windows under it, and how much of its place a small one stands beside. */
private val FIELD = 8.dp
private val REACH = 28.dp

/** The field that parts a card from the windows under it follows its corners. */
private fun ring(dock: DockPosition?): Shape = when (dock) {
    DockPosition.END -> AbsoluteRoundedCornerShape(topLeft = 24.dp, bottomLeft = 24.dp)
    DockPosition.BOTTOM -> RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    else -> AbsoluteRoundedCornerShape(topRight = 24.dp, bottomRight = 24.dp)
}

/** What is in it grows with every few words, and with an answer all at once: both as slowly as it comes out. */
private val GROW = spring(Spring.DampingRatioNoBouncy, stiffness = 305f, visibilityThreshold = IntSize.VisibilityThreshold)

/** Critically damped, 0.36 s: what carries a window ([dev.quantumbagel.autobahn.render.Glide]). */
private val SLIDE = spring<Float>(Spring.DampingRatioNoBouncy, stiffness = 305f)

/** Whether there can be notifications here at all. Granting access stays in the phone's settings. */
internal enum class BannerAvailability(@param:StringRes private val onPhone: Int, @param:StringRes private val onCar: Int) {
    OFF(R.string.control_center_banners_setup, R.string.control_center_banners_setup_car),
    NEEDS_ACCESS(R.string.control_center_banners_permission, R.string.control_center_banners_permission_car),
    READY(R.string.home_banner_empty, R.string.home_banner_empty);

    /** What an empty list says: why, and where to change it from the display it is on. */
    @StringRes
    fun hint(car: Boolean): Int = if (car) onCar else onPhone
}

internal fun bannerAvailability(enabled: Boolean, granted: Boolean): BannerAvailability = when {
    !enabled -> BannerAvailability.OFF
    !granted -> BannerAvailability.NEEDS_ACCESS
    else -> BannerAvailability.READY
}

/**
 * What the connection is doing beyond its status line or, with no car, why wireless failed. Null: [reason], the
 * session's own explanation, is the one to show, if there is one. "Connecting" is not explained: the status line says it.
 */
@StringRes
internal fun connectionDetail(link: CompanionLink, phase: Phase, wireless: WirelessStatus, reason: String?, black: Boolean = false): Int? = when {
    link != CompanionLink.NONE -> companionDetail(link, phase, wireless, black)
    wireless.failure == WirelessStage.SESSION && wireless.problem == null && reason != null -> null
    else -> wirelessDetail(wireless, phase)
}.takeUnless { it == R.string.car_phase_connecting_detail }
