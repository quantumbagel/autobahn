// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.car.output.LocalCarTouch
import dev.quantumbagel.autobahn.car.output.LocalCarVideoFormat
import dev.quantumbagel.autobahn.car.service.CarPictureOffer
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.carlink.CarPictures
import dev.quantumbagel.autobahn.carlink.CheckOutcome
import dev.quantumbagel.autobahn.carlink.CornerCheck
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.core.screen.ThemeRef
import dev.quantumbagel.autobahn.link.geometry.MarginSplit
import dev.quantumbagel.autobahn.link.geometry.TouchConvention
import dev.quantumbagel.autobahn.link.geometry.UiPoint
import dev.quantumbagel.autobahn.link.session.PictureCorrection
import dev.quantumbagel.autobahn.settings.ChoiceRow
import dev.quantumbagel.autobahn.settings.SettingsGroup
import dev.quantumbagel.autobahn.settings.SwitchRow
import dev.quantumbagel.autobahn.talk.TalkSurfaceKind
import dev.quantumbagel.autobahn.theme.AutobahnTheme
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.ThemeResolver
import dev.quantumbagel.autobahn.theme.toColor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a car said about its screen, for its corrections. */
private data class PictureCar(val key: String, val offer: CarPictureOffer?, val showing: Boolean) {
    /** False for a car driven by its knob alone: it has no marks to tap. */
    val hasTouch: Boolean get() = offer == null || offer.touchscreen != null
}

@Composable
private fun pictureCar(container: AppContainer): State<PictureCar?> {
    val source by container.carSources.collectAsState()
    return remember(source) {
        source.state.map { s ->
            CarPictures.key(s.carIdentity, s.pictureOffer)?.let { key ->
                PictureCar(key, s.pictureOffer, s.phase == Phase.PROJECTING)
            }
        }.distinctUntilChanged()
    }.collectAsState(null)
}

/** Null until it has been read. */
@Composable
private fun correction(pictures: CarPictures, key: String?): State<PictureCorrection?> =
    produceState<PictureCorrection?>(null, key) {
        value = null
        if (key != null) pictures.changes.collect { value = withContext(Dispatchers.IO) { pictures.get(key) } }
    }

/**
 * The car display's content with this car's touch correction applied as it changes, and the four-corner check over it
 * when the phone asked for one.
 */
@Composable
fun CarPictureHost(container: AppContainer, content: @Composable () -> Unit) {
    val pictures = container.carPictures
    val useTouch by rememberUpdatedState(LocalCarTouch.current)
    val format = LocalCarVideoFormat.current
    val car by pictureCar(container)
    val stored by correction(pictures, car?.key)
    val checking by pictures.checking.collectAsState()
    var check by remember { mutableStateOf<CornerCheck?>(null) }
    val touch = stored?.let { it.touchConvention ?: TouchConvention.SHOWN_AREA }

    LaunchedEffect(checking, touch != null, format) {
        check = if (checking && touch != null && format != null) CornerCheck(format.placement, format.densityDpi, touch) else null
    }
    val tapping = check?.next != null
    LaunchedEffect(touch, tapping) {
        // While marks are tapped, touch is read the one way that cuts nothing off; see CornerCheck.
        if (touch != null) useTouch(if (tapping) TouchConvention.SHOWN_AREA else touch)
    }
    DisposableEffect(pictures) { onDispose { pictures.endCheck() } }

    Box(Modifier.fillMaxSize()) {
        content()
        val now = check ?: return@Box
        val key = car?.key ?: return@Box
        val talk by container.assistant.openOn.collectAsState()
        // The microphone must never be open behind this page.
        LaunchedEffect(talk) { if (talk == TalkSurfaceKind.CAR) pictures.endCheck() }
        // Nobody is left looking at a page that covers the display.
        LaunchedEffect(now) {
            delay(CHECK_IDLE_MILLIS)
            pictures.endCheck()
        }
        AutobahnTheme(remember { ThemeResolver.resolve(ThemeRef(mode = ThemeMode.NIGHT), hostDark = true) }) {
            CompositionLocalProvider(LocalDashSurface provides DashSurface.CAR) {
                CornerCheckPage(
                    now,
                    corrected = stored?.isEmpty == false,
                    adjustable = car?.offer?.let { it.sizes.size > 1 || it.hasOddMargin } == true,
                    touch = car?.hasTouch != false,
                    onTap = { at ->
                        val next = now.tapped(at)
                        check = next
                        if (next.outcome == CheckOutcome.CORRECTED) {
                            pictures.change(key) { c ->
                                c.copy(touchConvention = next.fitting.takeIf { it != TouchConvention.SHOWN_AREA })
                            }
                        }
                    },
                    onAgain = { check = now.again(touch ?: now.current) },
                    onReset = {
                        pictures.reset(key)
                        pictures.endCheck()
                    },
                    onClose = pictures::endCheck,
                )
            }
        }
    }
}

/** How long the check stays without a tap. */
private const val CHECK_IDLE_MILLIS = 60_000L

/**
 * A white frame along the edge of the picture and a mark in each corner. Everything to press sits in the middle, where
 * a touch lands right even in a car whose touch is off. Without [touch] there is only the frame to look at.
 */
@Composable
private fun CornerCheckPage(
    check: CornerCheck,
    corrected: Boolean,
    adjustable: Boolean,
    touch: Boolean,
    onTap: (UiPoint) -> Unit,
    onAgain: () -> Unit,
    onReset: () -> Unit,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    val palette = LocalPalette.current
    val accent = palette.accent.toColor()
    val tapped by rememberUpdatedState(onTap)
    val next = check.next.takeIf { touch }
    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) { detectTapGestures { tapped(UiPoint(it.x.toDouble(), it.y.toDouble())) } },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val line = 3.dp.toPx()
            drawRect(Color.White, Offset(line / 2, line / 2), Size(size.width - line, size.height - line), style = Stroke(line))
            if (touch) check.marks.forEachIndexed { i, mark ->
                val at = Offset(mark.x.toFloat(), mark.y.toFloat())
                val active = i == next
                val color = if (active) accent else Color.Gray
                drawCircle(color, MARK_RADIUS.toPx(), at, style = Stroke((if (active) 4.dp else 2.dp).toPx()))
                drawCircle(color, 4.dp.toPx(), at)
            }
        }
        Column(
            Modifier
                .padding(horizontal = if (next != null) MARK_ROOM else Dash.space8, vertical = Dash.space6)
                .widthIn(max = 640.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dash.space4),
        ) {
            Text(
                stringResource(if (touch) checkTitle(check) else R.string.corner_look),
                style = MaterialTheme.typography.headlineMedium,
                color = palette.onSurface.toColor(),
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (next != null) {
                Body(stringResource(R.string.corner_progress, next + 1, CornerCheck.CORNERS), muted = true)
                SecondaryButton(stringResource(R.string.picture_check_stop), onClick = onClose)
            } else {
                Text(
                    stringResource(if (adjustable) R.string.corner_frame else R.string.corner_frame_fixed),
                    style = MaterialTheme.typography.bodyLarge,
                    color = palette.onSurfaceMuted.toColor(),
                    textAlign = TextAlign.Center,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Dash.space3, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(Dash.space3),
                ) {
                    PrimaryButton(stringResource(R.string.corner_done), onClick = onClose)
                    if (touch) SecondaryButton(stringResource(R.string.corner_again), onClick = onAgain)
                    if (corrected) SecondaryButton(stringResource(R.string.corner_reset), onClick = onReset)
                }
            }
        }
    }
}

private val MARK_RADIUS = 28.dp

/** Keeps the words clear of the marks at both sides. */
private val MARK_ROOM = 88.dp

private fun checkTitle(check: CornerCheck): Int = when (check.outcome) {
    CheckOutcome.FITS -> R.string.corner_fits
    CheckOutcome.CORRECTED -> R.string.corner_corrected
    CheckOutcome.OFF -> R.string.corner_off
    null -> when (check.next) {
        0 -> R.string.corner_top_left
        1 -> R.string.corner_top_right
        2 -> R.string.corner_bottom_right
        else -> R.string.corner_bottom_left
    }
}

/**
 * This car's picture and touch settings on the phone, from the moment the car has said what it offers, behind one row.
 * Only what can make a difference in this car is offered. [touchHint]: what `:car` says while no touch has come back.
 */
@Composable
internal fun CarPictureSection(container: AppContainer, touchHint: String? = null) {
    val pictures = container.carPictures
    val current by pictureCar(container)
    val car = current ?: return
    val stored by correction(pictures, car.key)
    val set = stored ?: return
    val checking by pictures.checking.collectAsState()
    val scope = rememberCoroutineScope()
    fun change(edit: (PictureCorrection) -> PictureCorrection) {
        scope.launch(Dispatchers.IO) { pictures.change(car.key, edit) }
    }

    val running = checking && car.showing
    var opened by rememberSaveable { mutableStateOf(false) }
    // A check that runs keeps its Stop in view.
    val open = opened || running
    FoldRow(
        stringResource(R.string.picture_title), open, { opened = it },
        detail = stringResource(if (set.isEmpty) R.string.picture_hint else R.string.picture_adjusted),
        icon = R.drawable.ic_fullscreen,
    )
    if (!open) return
    Folded {
        if (touchHint != null) Body(touchHint, muted = true)
        if (running) {
            ListRow(
                stringResource(R.string.picture_check_stop),
                detail = stringResource(if (car.hasTouch) R.string.picture_check_running else R.string.picture_check_look),
                icon = R.drawable.ic_close,
                onClick = pictures::endCheck,
            )
        } else {
            ListRow(
                stringResource(R.string.picture_check),
                detail = stringResource(
                    when {
                        !car.showing -> R.string.picture_check_unavailable
                        car.hasTouch -> R.string.picture_check_detail
                        else -> R.string.picture_check_look
                    },
                ),
                icon = R.drawable.ic_fullscreen,
                enabled = car.showing,
                onClick = pictures::startCheck,
            )
        }
        val offer = car.offer
        if (offer?.hasMargins == true) {
            SettingsGroup(Modifier.selectableGroup()) {
                val frame = set.touchConvention == TouchConvention.FULL_FRAME
                ChoiceRow(
                    stringResource(R.string.picture_touch_shown), selected = !frame,
                    detail = stringResource(R.string.picture_touch_shown_detail),
                ) { change { it.copy(touchConvention = null) } }
                ChoiceRow(
                    stringResource(R.string.picture_touch_frame), selected = frame,
                    detail = stringResource(R.string.picture_touch_frame_detail),
                ) { change { it.copy(touchConvention = TouchConvention.FULL_FRAME) } }
            }
        }
        val sizes = offer?.sizes.orEmpty().takeIf { it.size > 1 }.orEmpty()
        if (sizes.isNotEmpty()) {
            SectionTitle(stringResource(R.string.picture_size))
            SettingsGroup(Modifier.selectableGroup()) {
                ChoiceRow(
                    stringResource(R.string.picture_size_auto), selected = set.preferredFrame !in sizes,
                    detail = stringResource(R.string.picture_size_auto_detail),
                ) { change { it.copy(preferredFrame = null) } }
                sizes.forEach { size ->
                    ChoiceRow(
                        stringResource(R.string.picture_size_value, size.width, size.height),
                        selected = set.preferredFrame == size,
                    ) { change { it.copy(preferredFrame = size) } }
                }
            }
        }
        val shiftable = offer?.hasOddMargin == true
        if (shiftable) SettingsGroup {
            SwitchRow(
                stringResource(R.string.picture_shift), checked = set.marginSplit == MarginSplit.CEIL_FIRST,
                detail = stringResource(R.string.picture_shift_detail),
            ) { on -> change { it.copy(marginSplit = if (on) MarginSplit.CEIL_FIRST else null) } }
        }
        if (sizes.isNotEmpty() || shiftable) Body(stringResource(R.string.picture_next_time), muted = true)
        if (!set.isEmpty) ListRow(
            stringResource(R.string.picture_reset),
            icon = R.drawable.ic_undo,
            onClick = { change { PictureCorrection() } },
        )
    }
}
