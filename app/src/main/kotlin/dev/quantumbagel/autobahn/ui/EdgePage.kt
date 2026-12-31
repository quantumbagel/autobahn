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
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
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
import dev.quantumbagel.autobahn.render.FocusSurface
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
    /** Opens Settings, Notifications. Used on the phone only; null leaves the sentence that says where it is. */
    val openNotifications: (() -> Unit)? = null,
)

internal val LocalEdgeHost = compositionLocalOf { EdgeHost() }

/** How far a page is out, 0 to 1. There is one for as long as the display is shown, so a page can be caught on its way. */
internal class PageSlide {
    val at = Animatable(0f)
    val seen by derivedStateOf { at.value > 0.001f }
}

/**
 * A page that comes out of Autobahn's edge over the windows beside it, as high as they are; along the foot of a phone, as wide. The host
 * already pads for the edge, so that stays in reach and in sight. It can be pushed back, and a press anywhere else closes it.
 *
 * With [most] it is a card instead: only as big as what is in it, at most so wide where the edge is at the side, and beside the end of the edge that has
 * Talk. It grows and shrinks calmly with its content.
 *
 * [title] heads only a page that is a step further in ([back]). [asks]: the question inside, which came up by itself, so a key already
 * on its way must not answer it, nor the one after it ([FocusSurface]).
 */
@Composable
internal fun EdgePage(
    slide: PageSlide, shown: Boolean, title: String, still: Boolean, close: () -> Unit, back: (() -> Unit)? = null, asks: Any? = null, tag: String = "page", most: Dp? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    LaunchedEffect(slide, shown, still) { if (still) slide.at.snapTo(if (shown) 1f else 0f) else slide.at.animateTo(if (shown) 1f else 0f, SLIDE) }
    if (!shown && !slide.seen) return
    val palette = LocalPalette.current
    val dock = LocalRailEdge.current.dock
    val focus = remember { FocusRequester() }
    if (shown) FocusSurface(focus)
    if (asks != null) key(asks) { FocusSurface(focus, asks = true) }
    val scope = rememberCoroutineScope()
    val outside = stringResource(R.string.panel_outside)
    val closeLabel = stringResource(R.string.action_close)
    val side = dock == DockPosition.START || dock == DockPosition.END || dock == null
    val sign = if (dock == DockPosition.END || dock == DockPosition.BOTTOM) -1 else 1
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val card = most != null
        val long = if (side) minOf(most ?: PAGE_WIDTH, maxWidth - 56.dp) else minOf(maxOf(PAGE_HEIGHT, maxHeight * if (labelLines() > 1) UPRIGHT_LARGE else UPRIGHT), maxHeight - 56.dp)
        val gap = with(LocalDensity.current) { 8.dp.toPx() }
        // How far it goes to be out of sight. Read by the hand only.
        val way = remember { floatArrayOf(1f) }
        if (shown) Box(
            Modifier.fillMaxSize()
                // Keys have Close and Back; focus on what is outside could not be seen.
                .focusProperties { canFocus = false }
                .semantics { contentDescription = outside }
                .clickable(remember { MutableInteractionSource() }, indication = null, onClickLabel = closeLabel, onClick = close),
        )
        Column(
            Modifier
                .align(
                    when (dock) {
                        DockPosition.END -> if (card) AbsoluteAlignment.BottomRight else AbsoluteAlignment.TopRight
                        DockPosition.BOTTOM -> Alignment.BottomCenter
                        DockPosition.START -> if (card) AbsoluteAlignment.BottomLeft else AbsoluteAlignment.TopLeft
                        else -> AbsoluteAlignment.TopLeft
                    },
                )
                .then(
                    when {
                        card && side -> Modifier.sizeIn(maxWidth = long + 8.dp, maxHeight = maxHeight)
                        card -> Modifier.width(maxWidth).heightIn(max = long + 8.dp)
                        side -> Modifier.size(long, maxHeight)
                        else -> Modifier.size(maxWidth, long)
                    },
                )
                .onSizeChanged { way[0] = (if (side) it.width else it.height) + gap }
                .graphicsLayer {
                    val by = (slide.at.value - 1) * ((if (side) size.width else size.height) + gap) * sign
                    if (side) translationX = by else translationY = by
                }
                .draggable(
                    rememberDraggableState { by -> scope.launch { slide.at.snapTo((slide.at.value + by * sign / way[0]).coerceIn(0f, 1f)) } },
                    if (side) Orientation.Horizontal else Orientation.Vertical,
                    onDragStopped = { speed ->
                        val toward = speed * sign / way[0]
                        if (slide.at.value + toward * 0.5f < 0.5f) close()
                        else scope.launch { slide.at.animateTo(1f, SLIDE, toward) }
                    },
                )
                // Windows end at the field between them, and so does this.
                .background(palette.background.toColor(), if (card) ring(dock) else RectangleShape)
                .padding(
                    start = if (dock == DockPosition.END) 8.dp else 0.dp, end = if (dock == DockPosition.END || !side) 0.dp else 8.dp,
                    top = if (card && dock != DockPosition.TOP) 8.dp else 0.dp, bottom = if (card && dock == DockPosition.TOP) 8.dp else 0.dp,
                )
                .clip(RoundedCornerShape(16.dp))
                .background(palette.surface.toColor())
                .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent() } }
                .semantics { paneTitle = title }
                .testTag(tag)
                .focusRequester(focus).focusGroup()
                .then(if (card && !still) Modifier.animateContentSize(GROW) else Modifier)
                // The edge along the foot keeps it clear of the keyboard by as much already.
                .windowInsetsPadding(WindowInsets.ime.exclude(WindowInsets(bottom = if (dock == DockPosition.BOTTOM) LocalRailEdge.current.thickness else 0.dp))),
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
        Modifier.fillMaxWidth().heightIn(min = targetSize()).padding(4.dp).clip(Dash.control)
            .clickable(role = Role.Button) {
                // Read now: a cable can replace a simulated session at any moment.
                if (container.carSources.value.simulated) host.stopSimulated?.invoke() else CarProjection.stop(context.applicationContext)
            }.testTag("exit"),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            stringResource(R.string.page_exit), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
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
    val detail = connectionDetail(link, phase, wireless, session.reason)?.let { stringResource(it) } ?: session.reason
    for (line in listOfNotNull(load?.let { stringResource(it) }, detail)) Text(
        line, Modifier.padding(horizontal = Dash.space4, vertical = Dash.space2), style = MaterialTheme.typography.bodyMedium,
        color = LocalPalette.current.onSurfaceMuted.toColor(),
    )
}

/** As wide as a window beside the ground. */
internal val PAGE_WIDTH = 384.dp
internal val PAGE_HEIGHT = 422.dp

/** Of a display that is held upright. An answer or a list there is longer than a window is high. */
private const val UPRIGHT = 0.7f

/** The same in large letters, which leave less of an answer in sight. */
private const val UPRIGHT_LARGE = 0.9f

/** The field that parts a card from the windows under it follows its corners. */
private fun ring(dock: DockPosition?): Shape = when (dock) {
    DockPosition.END -> AbsoluteRoundedCornerShape(topLeft = 24.dp)
    DockPosition.BOTTOM -> RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    DockPosition.TOP -> RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp)
    else -> AbsoluteRoundedCornerShape(topRight = 24.dp)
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
internal fun connectionDetail(link: CompanionLink, phase: Phase, wireless: WirelessStatus, reason: String?): Int? = when {
    link != CompanionLink.NONE -> companionDetail(link, phase, wireless)
    wireless.failure == WirelessStage.SESSION && wireless.problem == null && reason != null -> null
    else -> wirelessDetail(wireless, phase)
}.takeUnless { it == R.string.car_phase_connecting_detail }
