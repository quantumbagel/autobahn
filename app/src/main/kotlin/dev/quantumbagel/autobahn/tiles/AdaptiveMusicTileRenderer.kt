// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.tiles

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import dev.quantumbagel.autobahn.render.LocalTileTap
import dev.quantumbagel.autobahn.render.keyboardPress
import dev.quantumbagel.autobahn.render.tileControl
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.drive.VehicleFrame
import dev.quantumbagel.autobahn.media.AHEAD_MS
import dev.quantumbagel.autobahn.media.BACK_MS
import dev.quantumbagel.autobahn.media.MediaArtwork
import dev.quantumbagel.autobahn.media.MediaControl
import dev.quantumbagel.autobahn.media.MediaProgress
import dev.quantumbagel.autobahn.media.MediaSession
import dev.quantumbagel.autobahn.media.MediaSnapshot
import dev.quantumbagel.autobahn.media.MediaTileModel
import dev.quantumbagel.autobahn.media.MediaTileRenderer
import dev.quantumbagel.autobahn.media.MediaTileState
import dev.quantumbagel.autobahn.media.MusicOffers
import dev.quantumbagel.autobahn.media.Playback
import dev.quantumbagel.autobahn.media.TouchCell
import dev.quantumbagel.autobahn.media.TransportCell
import dev.quantumbagel.autobahn.media.musicControls
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import kotlinx.coroutines.flow.StateFlow

/** The media tile as the app registers it. [MediaTileRenderer] decides what it says, [MusicPlayer] draws playback. */
class AdaptiveMusicTileRenderer(
    media: StateFlow<MediaSnapshot?>,
    frames: StateFlow<VehicleFrame>,
    restrictions: StateFlow<Boolean>,
) : TileRenderer {
    private val tile = MediaTileRenderer(media, frames, restrictions)

    override val title: Int get() = tile.title

    @Composable
    override fun Content(context: TileContext) = tile.Content(context)
}

/** Below this a filled disc leaves too little room for its glyph, so the glyph is drawn alone. */
private const val MIN_DISC_DP = 44f

/**
 * What is playing, arranged for its window ([musicLayout]). The controls are drawn in the rectangles that
 * [musicControls] hit-tests, in physical positions like the taps, whatever the reading direction. [next] is the player
 * the switch goes to.
 */
@Composable
internal fun MusicPlayer(state: MediaTileState.Playing, next: MediaSession?, context: TileContext) {
    val scale = LocalDensity.current.fontScale
    val session = state.session
    val progress = session.progress
    val offers = if (state.blocked == null) MediaTileModel.offers(session, next) else MusicOffers()
    val controls = remember(context.widthDp, context.heightDp, offers) {
        musicControls(context.widthDp.toDouble(), context.heightDp.toDouble(), offers)
    }
    // A bar to touch has its own row; without one the progress is part of the credits.
    val inCredits = progress != null && controls.seek == null
    val layout = remember(controls, scale, inCredits) {
        musicLayout(context.widthDp, context.heightDp, scale, inCredits, controls.info.bottom.toFloat())
    }
    val open = stringResource(R.string.music_open, session.appLabel)
    Box(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
        Box(
            Modifier.at(controls.info).tileControl(controls.info, state.blocked == null)
                .semantics { role = Role.Button; contentDescription = open },
        )
        Column(
            Modifier.absoluteOffset(layout.leftDp.dp, layout.topDp.dp).size(layout.widthDp.dp, layout.heightDp.dp),
        ) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (layout.stacked) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(layout.gapDp.dp),
                    ) {
                        Cover(state.session.artwork, layout.coverDp)
                        Credits(state, layout, TextAlign.Center)
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(layout.gapDp.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (layout.coverDp > 0f) Cover(state.session.artwork, layout.coverDp)
                        Credits(state, layout, TextAlign.Start, Modifier.weight(1f))
                    }
                }
            }
            if (progress != null && inCredits && layout.progress != ProgressStyle.NONE) {
                Spacer(Modifier.height(PROGRESS_GAP_DP.dp))
                Progress(progress, layout)
            }
        }
        if (progress != null) controls.seek?.let { SeekBar(progress, it, scale) }
        controls.back?.let { Jump(it, back = true, exact = offers.seek) }
        controls.ahead?.let { Jump(it, back = false, exact = offers.seek) }
        if (next != null) controls.source?.let { SourceSwitch(it, next.appLabel) }
        layout.transport.cells.forEach { cell ->
            val enabled = state.blocked == null && MediaTileModel.transportFor(cell.control, session) != null
            Control(cell, enabled, playing = session.playback == Playback.PLAYING)
        }
    }
}

private fun Modifier.at(r: RectDp): Modifier =
    absoluteOffset(r.x.toFloat().dp, r.y.toFloat().dp).size(r.width.toFloat().dp, r.height.toFloat().dp)

/** [r] inside a box that is [target]. */
private fun Modifier.within(target: RectDp, r: RectDp): Modifier = at(r.copy(x = r.x - target.x, y = r.y - target.y))

/** 15 seconds back or 30 ahead, or with [exact] false the player's own step, whose length nobody tells. */
@Composable
private fun Jump(cell: TouchCell, back: Boolean, exact: Boolean) {
    val ink = LocalPalette.current.onSurface.toColor()
    val seconds = ((if (back) BACK_MS else AHEAD_MS) / 1_000).toInt()
    val spoken = if (exact) stringResource(if (back) R.string.music_back_seconds else R.string.music_ahead_seconds, seconds)
    else stringResource(if (back) R.string.music_back else R.string.music_ahead)
    val size = cell.button.width.toFloat()
    Box(
        Modifier.at(cell.target).tileControl(cell.target)
            .semantics { role = Role.Button; contentDescription = spoken },
        contentAlignment = AbsoluteAlignment.TopLeft,
    ) {
        Box(Modifier.within(cell.target, cell.button), contentAlignment = Alignment.Center) {
            if (exact) {
                // A glyph like the others, so it keeps their size whatever the text scale.
                val glyph = with(LocalDensity.current) { (size * 0.36f).dp.toSp() }
                Text(
                    stringResource(if (back) R.string.music_back_short else R.string.music_ahead_short, seconds),
                    Modifier.clearAndSetSemantics {}, color = ink, fontSize = glyph, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, softWrap = false,
                )
            } else {
                Icon(
                    painterResource(if (back) R.drawable.ic_rewind else R.drawable.ic_fast_forward),
                    contentDescription = null, tint = ink, modifier = Modifier.size((size * 0.52f).dp),
                )
            }
        }
    }
}

/** Names the player it switches to: the one shown is in the credits. */
@Composable
private fun SourceSwitch(cell: TouchCell, app: String) {
    val palette = LocalPalette.current
    val ink = palette.onSurface.toColor()
    val spoken = stringResource(R.string.music_switch, app)
    Box(
        Modifier.at(cell.target).tileControl(cell.target)
            .semantics { role = Role.Button; contentDescription = spoken },
        contentAlignment = AbsoluteAlignment.TopLeft,
    ) {
        Row(
            Modifier.within(cell.target, cell.button).clip(CircleShape).background(palette.surfaceRaised.toColor())
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(R.drawable.ic_swap), contentDescription = null, tint = ink, modifier = Modifier.size(24.dp))
            // Beside the icon there is room for a name, or for nothing readable.
            if (cell.button.width >= NAME_FROM_DP) {
                Text(
                    app, Modifier.weight(1f, fill = false).clearAndSetSemantics {}, color = ink, fontSize = 16.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private const val NAME_FROM_DP = 112.0

/**
 * The whole width of [row] is the track, so a touch and the bar agree at any text scale; the times are under it. With the
 * knob, the pad or a keyboard a press takes hold of the bar, turning or tilting moves it ([scrubStep]), and the next press
 * goes there. Moving on without that, Back or Escape lets go and changes nothing.
 */
@Composable
private fun SeekBar(progress: MediaProgress, row: RectDp, scale: Float) {
    val palette = LocalPalette.current
    val locale = LocalLocale.current.platformLocale
    val hours = progress.durationMs >= 3_600_000
    var held by remember { mutableStateOf<Float?>(null) }
    val fraction = held ?: progress.fraction
    val position = MediaProgress.clock((fraction * progress.durationMs).toLong(), hours, locale)
    val duration = MediaProgress.clock(progress.durationMs, hours, locale)
    val name = stringResource(R.string.music_position)
    val spoken = stringResource(R.string.adaptive_media_progress, position, duration)
    val tap = LocalTileTap.current
    fun seekTo(fraction: Float) {
        val x = row.x + row.width * fraction.coerceIn(0f, 1f)
        tap?.invoke(x.coerceAtMost(Math.nextDown(row.right)), row.y + row.height / 2)
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(
            Modifier.at(row)
                .then(
                    if (tap == null) Modifier else Modifier
                        .onFocusChanged { if (!it.isFocused) held = null }
                        .onPreviewKeyEvent { event ->
                            val at = held ?: return@onPreviewKeyEvent false
                            if (event.key == Key.Escape || event.key == Key.Back) {
                                if (event.type == KeyEventType.KeyUp) held = null
                                return@onPreviewKeyEvent true
                            }
                            val step = scrubStep(event.key, event.isShiftPressed) ?: return@onPreviewKeyEvent false
                            if (event.type == KeyEventType.KeyDown) held = (at + step * SCRUB).coerceIn(0f, 1f)
                            true
                        }
                        .keyboardPress(Dash.control) {
                            val at = held
                            held = if (at == null) progress.fraction else null
                            if (at != null) seekTo(at)
                        },
                )
                .clearAndSetSemantics {
                    contentDescription = name
                    stateDescription = spoken
                    progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                    if (tap != null) setProgress { seekTo(it); true }
                },
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        ) {
            Box(Modifier.fillMaxWidth().height(THUMB_DP.dp), contentAlignment = Alignment.CenterStart) {
                val done = row.width.toFloat() * fraction
                val thumb = (if (held == null) palette.onSurface else palette.accent).toColor()
                Box(Modifier.fillMaxWidth().height(BAR_DP.dp).clip(CircleShape).background(palette.outline.toColor())) {
                    Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(thumb))
                }
                Box(
                    Modifier.absoluteOffset((done - THUMB_DP / 2).coerceIn(0f, row.width.toFloat() - THUMB_DP).dp)
                        .size(THUMB_DP.dp).background(thumb, CircleShape),
                )
            }
            if (THUMB_DP + 4f + TIME_SP * CREDIT_LINE * scale <= row.height) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Time(position, TIME_SP)
                    Time(duration, TIME_SP)
                }
            }
        }
    }
}

/** Which way a key moves the bar that is held, or null for a key that does something else. */
internal fun scrubStep(key: Key, shift: Boolean): Int? = when (key) {
    // One turn of the knob is one Tab, with Shift to the left.
    Key.Tab -> if (shift) -1 else 1
    Key.DirectionRight, Key.DirectionUp -> 1
    Key.DirectionLeft, Key.DirectionDown -> -1
    else -> null
}

/** One step of a held bar: forty from end to end. */
private const val SCRUB = 0.025f
private const val BAR_DP = 6f
private const val THUMB_DP = 16f
private const val TIME_SP = 16f

/**
 * The two lines beside the cover. Something without a title (a station, a call) goes by its app's name, which is then not
 * said again.
 */
internal fun creditLines(title: String?, artist: String?, app: String): Pair<String, String?> =
    if (title == null) app to artist else title to listOfNotNull(artist, app).joinToString("  ·  ")

@Composable
private fun Credits(
    state: MediaTileState.Playing,
    layout: MusicLayout,
    align: TextAlign,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPalette.current
    val (title, credits) = state.session.run { creditLines(title, artist, appLabel) }
    val detail = state.blocked ?: credits
    Column(modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Text(
            if (!layout.showDetail && state.blocked != null) state.blocked else title,
            // The visible line may be all there is room for; spoken feedback still gets both.
            Modifier.fillMaxWidth().then(
                if (layout.showDetail) Modifier
                else Modifier.clearAndSetSemantics { text = AnnotatedString(listOfNotNull(title, detail).joinToString()) },
            ),
            color = palette.onSurface.toColor(),
            fontSize = layout.titleSp.sp,
            lineHeight = (layout.titleSp * CREDIT_LINE).sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = align,
            maxLines = layout.titleLines,
            overflow = TextOverflow.Ellipsis,
        )
        if (layout.showDetail && detail != null) {
            Text(
                detail,
                Modifier.fillMaxWidth(),
                color = palette.onSurfaceMuted.toColor(),
                fontSize = layout.detailSp.sp,
                lineHeight = (layout.detailSp * CREDIT_LINE).sp,
                textAlign = align,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun Cover(artwork: MediaArtwork?, edgeDp: Float) {
    val palette = LocalPalette.current
    val shape = RoundedCornerShape((edgeDp * 0.08f).coerceIn(7f, 16f).dp)
    val modifier = Modifier.size(edgeDp.dp).clip(shape)
    if (artwork != null) {
        Image(artwork.image, contentDescription = null, modifier = modifier)
    } else {
        Box(modifier.background(palette.surfaceRaised.toColor()), contentAlignment = Alignment.Center) {
            Icon(
                painterResource(R.drawable.ic_music), contentDescription = null,
                tint = palette.onSurfaceMuted.toColor(),
                modifier = Modifier.size((edgeDp * 0.4f).dp),
            )
        }
    }
}

/** Read-only: the bar has no thumb, because there is nothing to touch. It runs left to right like the controls. */
@Composable
private fun Progress(progress: MediaProgress, layout: MusicLayout) {
    val palette = LocalPalette.current
    val locale = LocalLocale.current.platformLocale
    val hours = progress.durationMs >= 3_600_000
    val position = MediaProgress.clock(progress.positionMs, hours, locale)
    val duration = MediaProgress.clock(progress.durationMs, hours, locale)
    val spoken = stringResource(R.string.adaptive_media_progress, position, duration)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            Modifier.fillMaxWidth().height(layout.progressDp.dp)
                .clearAndSetSemantics { contentDescription = spoken },
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (layout.progress == ProgressStyle.TIMES) Time(position, layout.timeSp)
            Box(
                Modifier.weight(1f).height(layout.barDp.dp).clip(CircleShape).background(palette.outline.toColor()),
            ) {
                Box(Modifier.fillMaxWidth(progress.fraction).fillMaxHeight().background(palette.onSurface.toColor()))
            }
            if (layout.progress == ProgressStyle.TIMES) Time(duration, layout.timeSp)
        }
    }
}

@Composable
private fun Time(text: String, sizeSp: Float) {
    Text(
        text,
        style = TABULAR,
        color = LocalPalette.current.onSurfaceMuted.toColor(),
        fontSize = sizeSp.sp,
        lineHeight = (sizeSp * CREDIT_LINE).sp,
        maxLines = 1,
    )
}

@Composable
private fun Control(cell: TransportCell, enabled: Boolean, playing: Boolean) {
    val palette = LocalPalette.current
    val (control, target, button) = cell
    val description = stringResource(label(control, playing))
    val size = button.width.toFloat()
    val room = size >= MIN_DISC_DP
    // Play and pause is the one filled control; without room for a disc it is a glyph like the others.
    val filled = control == MediaControl.PLAY_PAUSE && room
    Box(
        Modifier
            .absoluteOffset(target.x.toFloat().dp, target.y.toFloat().dp)
            .size(target.width.toFloat().dp, target.height.toFloat().dp)
            .tileControl(target, enabled)
            .semantics {
                role = Role.Button
                contentDescription = description
                if (!enabled) disabled()
            },
        contentAlignment = AbsoluteAlignment.TopLeft,
    ) {
        Box(
            Modifier
                .absoluteOffset((button.x - target.x).toFloat().dp, (button.y - target.y).toFloat().dp)
                .size(size.dp)
                .then(
                    if (filled) {
                        Modifier.background(
                            (if (enabled) palette.onSurface else palette.surfaceRaised).toColor(), CircleShape,
                        )
                    } else Modifier,
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(icon(control, playing)),
                contentDescription = null,
                tint = when {
                    !enabled -> palette.onSurfaceMuted.toColor().copy(alpha = 0.5f)
                    filled -> palette.surface.toColor()
                    else -> palette.onSurface.toColor()
                },
                modifier = Modifier.size((size * if (room) 0.52f else 1f).dp),
            )
        }
    }
}

@StringRes
private fun label(control: MediaControl, playing: Boolean): Int = when (control) {
    MediaControl.PREVIOUS -> R.string.media_previous
    MediaControl.NEXT -> R.string.media_next
    MediaControl.PLAY_PAUSE -> if (playing) R.string.media_pause else R.string.media_play
}

@DrawableRes
private fun icon(control: MediaControl, playing: Boolean): Int = when (control) {
    MediaControl.PREVIOUS -> R.drawable.ic_skip_previous
    MediaControl.NEXT -> R.drawable.ic_skip_next
    MediaControl.PLAY_PAUSE -> if (playing) R.drawable.ic_pause else R.drawable.ic_play
}
