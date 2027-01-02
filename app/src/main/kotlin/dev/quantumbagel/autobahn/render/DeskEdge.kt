// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.link.message.Maneuver
import dev.quantumbagel.autobahn.media.MediaSession
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.RoadFont
import dev.quantumbagel.autobahn.theme.iconScale
import dev.quantumbagel.autobahn.theme.toColor
import kotlinx.coroutines.delay

/** The six places on the edge, in two groups: what is said to you, and what is yours to press. None of them ever moves. */
enum class EdgePlace(val said: Boolean = false) { NOW(true), TURN(true), PLAY(true), LAST, TALK, APPS }

/** What the edge says and offers now. What has nothing to say isn't there. */
@Immutable
data class EdgeState(
    val time: String? = null,
    /** The app with an unread message, by package. */
    val message: String? = null,
    /** The connection to the car has a problem. */
    val trouble: Boolean = false,
    val turn: Turn? = null,
    val playing: Playing? = null,
    /** The apps of the set that was on screen before. Empty: there is only one. */
    val last: List<PaneContent> = emptyList(),
    /** The last set's place is Back here: a car's touchscreen has no other. */
    val back: Boolean = false,
    val canReturn: Boolean = false,
    val backApp: PaneContent.App? = null,
    /** Null: there is no Talk. */
    val talk: RailTalk? = null,
    /** Apps is open, so its place closes it. */
    val open: Boolean = false,
    val undo: Boolean = false,
    val closedSets: Int = 0,
) {
    @Immutable
    data class Turn(
        val packageName: String, val distance: String, val road: String?, val label: String?,
        val maneuver: Maneuver, val instruction: String?, val visible: Boolean = false,
    )

    /** [title] is null where only the app may be named. */
    @Immutable
    data class Playing(
        val packageName: String, val title: String?, val art: ImageBitmap?, val on: Boolean, val call: Boolean = false,
        val visible: Boolean = false, val session: MediaSession? = null, val hasChoices: Boolean = false,
    ) {
        val available: Boolean get() = call || session == null || if (on) session.canPause else session.canPlay
    }

    /** What can be pulled out into a window has a small line beside it. */
    fun pulls(place: EdgePlace): Boolean = when (place) {
        EdgePlace.TURN -> turn?.visible == false
        EdgePlace.PLAY -> playing?.visible == false
        else -> false
    }

    /** What a screen reader says, and whether the place is there at all. */
    fun has(place: EdgePlace): Boolean = when (place) {
        EdgePlace.NOW, EdgePlace.APPS -> true
        EdgePlace.TURN -> turn != null
        EdgePlace.PLAY -> playing != null
        EdgePlace.LAST -> back || last.isNotEmpty()
        EdgePlace.TALK -> talk != null
    }
}

/** Where each place is on the strip [bounds], which is on the display's side or, not [vertical], along its foot or head. */
internal fun edgePlaces(bounds: RectDp, vertical: Boolean): Map<EdgePlace, RectDp> {
    // Keep all six places fixed. A short edge uses the space beside it for temporary Undo.
    val long = if (vertical) bounds.height else bounds.width
    val count = EdgePlace.entries.size
    val gap = if (long >= (count + 1) * FarPlan.TARGET) FarPlan.TARGET else 0.0
    val side = minOf(SIDE_DP, (long - gap) / count)
    return EdgePlace.entries.associateWith { place ->
        val from = if (place.said) place.ordinal * side else long - (count - place.ordinal) * side
        if (vertical) RectDp(bounds.x, bounds.y + from, bounds.width, side) else RectDp(bounds.x + from, bounds.y, side, bounds.height)
    }
}

internal fun undoBounds(places: Map<EdgePlace, RectDp>, vertical: Boolean): RectDp {
    val from = places.getValue(EdgePlace.PLAY)
    val to = places.getValue(EdgePlace.LAST)
    val gap = if (vertical) to.y - from.bottom else to.x - from.right
    if (gap < FarPlan.TARGET - 0.01) {
        val side = FarPlan.TARGET
        return if (vertical) RectDp(if (from.x > 0) from.x - side else from.right, from.bottom - side / 2, side, side)
        else RectDp(from.right - side / 2, from.y - side, side, side)
    }
    val side = minOf(gap, 84.0)
    return if (vertical) RectDp(from.x, from.bottom + (gap - side) / 2, from.width, side)
    else RectDp(from.right + (gap - side) / 2, from.y, side, from.height)
}

@Composable
internal fun DeskEdge(
    edge: EdgeState, bounds: RectDp, vertical: Boolean, images: DashboardImages, onPress: (EdgePlace) -> Unit, onUndo: () -> Unit,
    bare: Boolean = false, onChoosePlayer: () -> Unit = {},
) {
    val palette = LocalPalette.current
    Box(Modifier.layoutId(bounds).background(palette.background.toColor()))
    val places = remember(bounds, vertical) { edgePlaces(bounds, vertical) }
    val undoAt = remember(places) { undoBounds(places, vertical) }
    var directions by remember(edge.turn?.packageName, edge.turn?.instruction, edge.open) { mutableStateOf(false) }
    val hideApps = bare && !edge.open
    for ((place, at) in places) {
        if (!edge.has(place) || (place == EdgePlace.APPS && hideApps)) continue
        Cell(
            at, place, vertical, label(edge, place), enabled = true, open = place == EdgePlace.TALK && edge.talk == RailTalk.LISTENING,
            onPress = { directions = false; onPress(place) }, home = place == (if (hideApps) EdgePlace.NOW else EdgePlace.APPS),
            pulls = edge.pulls(place) && !edge.open, state = status(edge, place),
            expand = when {
                place == EdgePlace.TURN -> ({ directions = !directions })
                place == EdgePlace.PLAY && edge.playing?.hasChoices == true -> onChoosePlayer
                else -> null
            },
        ) { ink ->
            CompositionLocalProvider(LocalLayoutDirection provides LocalDeskDirection.current) { Said(edge, place, at, vertical, images, ink) }
        }
    }
    if (directions && edge.turn != null) {
        val timeout = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(6_000, containsText = true) ?: 6_000L
        LaunchedEffect(timeout) { delay(timeout); directions = false }
        val right = vertical && bounds.x > 0
        val align = if (!vertical) Alignment.BottomStart else if (right) Alignment.TopEnd else Alignment.TopStart
        val start = if (vertical) places.getValue(EdgePlace.TURN).y.dp else 0.dp
        Box(
            Modifier.fillMaxSize().absolutePadding(
                left = if (vertical && !right) bounds.width.dp else 0.dp, right = if (right) bounds.width.dp else 0.dp,
                top = start, bottom = if (!vertical) bounds.height.dp else 0.dp,
            ), contentAlignment = align,
        ) {
            val turn = edge.turn
            val words = listOfNotNull(turn.distance, turn.instruction, turn.road).distinct().joinToString(" · ")
            CompositionLocalProvider(LocalLayoutDirection provides LocalDeskDirection.current) {
                Text(
                    words, Modifier.widthIn(max = 480.dp).clip(RoundedCornerShape(16.dp)).background(palette.surface.toColor())
                        .touchPress(remember { MutableInteractionSource() }) { directions = false }.padding(16.dp),
                    style = MaterialTheme.typography.titleLarge, color = palette.onSurface.toColor(), overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    val shown by animateFloatAsState(if (edge.undo) 1f else 0f, tween(180), label = "undo")
    val count = edge.closedSets
    val undoLabel = if (count > 1) pluralStringResource(R.plurals.undo_closed_sets, count, count) else stringResource(R.string.action_undo)
    if (shown > 0.01f) Cell(undoAt, null, vertical, undoLabel, edge.undo, open = true, onUndo, shown) { ink ->
        Glyph(R.drawable.ic_undo, ink, if (count > 1) 19.dp else grown(if (vertical) 26f else 22f))
        if (count > 1) Words(pluralStringResource(R.plurals.closed_sets, count, count), 13f, FontWeight.Bold, ink, least = 10f)
    }
}

/** One place. [open]: the only filled thing on the edge, which is an open microphone, or Undo while it lasts. */
@Composable
private fun Cell(
    at: RectDp, place: EdgePlace?, vertical: Boolean, label: String, enabled: Boolean, open: Boolean, onPress: () -> Unit, shown: Float = 1f, pulls: Boolean = false, home: Boolean = false,
    state: String? = null, expand: (() -> Unit)? = null,
    content: @Composable ColumnScope.(Color) -> Unit,
) {
    val palette = LocalPalette.current
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val shape = RoundedCornerShape(12.dp)
    val fill = when {
        open -> palette.onSurface.toColor()
        pressed -> palette.surfaceRaised.toColor()
        else -> Color.Transparent
    }
    Box(
        // A pull out of the edge starts where Android's back swipe does. Along the rest of the edge, and the whole other side, that one stays.
        Modifier.layoutId(at).then(if (vertical && (pulls || place == EdgePlace.NOW)) Modifier.systemGestureExclusion() else Modifier).graphicsLayer { alpha = shown }
            // Where the knob begins when it has nowhere to go back to.
            .then(LocalKeyFocus.current?.home?.takeIf { home }?.let { Modifier.focusRequester(it) } ?: Modifier)
            // Before the finger's: the first of the two says whether the button has the focus.
            .then(when {
                !enabled -> Modifier.clearAndSetSemantics { }
                expand == null -> Modifier.keyboardPress(shape, onPress).touchPress(source, onPress = onPress)
                else -> Modifier.keyboardPress(shape, expand, onPress).focusProperties { canFocus = false }
                    .combinedClickable(source, null, role = Role.Button, onLongClickLabel = stringResource(if (place == EdgePlace.PLAY) R.string.choose_player else R.string.edge_expand_turn),
                        onLongClick = expand, onClick = onPress)
            })
            .semantics {
                contentDescription = label
                if (state != null) stateDescription = state
            },
        contentAlignment = Alignment.Center,
    ) {
        // An icon that is filled stands on a square, whatever the room around it.
        Box(
            (if (open && place == null) Modifier.fillMaxSize().padding(5.dp) else if (open) Modifier.size(minOf(at.width, at.height).toFloat().dp - 16.dp) else Modifier.fillMaxSize().padding(4.dp))
                .clip(shape).background(fill),
        )
        Column(
            Modifier.fillMaxSize().padding(horizontal = if (vertical) 8.dp else 2.dp, vertical = if (vertical) 4.dp else 6.dp).clearAndSetSemantics { },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp, if (place?.said == true && !vertical) Alignment.Top else Alignment.CenterVertically),
        ) { content(if (open) palette.background.toColor() else palette.onSurface.toColor()) }
        if (pulls) Box(
            Modifier.align(if (vertical) (if (at.x > 1) Alignment.CenterStart else Alignment.CenterEnd) else Alignment.TopCenter)
                .then(if (vertical) Modifier.size(3.dp, 20.dp) else Modifier.size(20.dp, 3.dp))
                .clip(RoundedCornerShape(2.dp)).background(palette.control.toColor()),
        )
    }
}

@Composable
private fun ColumnScope.Said(edge: EdgeState, place: EdgePlace, at: RectDp, vertical: Boolean, images: DashboardImages, ink: Color) {
    val small = if (vertical) 16f else 13f
    val font = LocalDensity.current.fontScale
    val glyph = grown(if (vertical) 26f else 22f)
    // What the place has inside its padding, and what one line of words leaves of that for the icon over it.
    val wide = (at.width - if (vertical) 16 else 4).toFloat()
    val high = (at.height - if (vertical) 8 else 12).toFloat()
    val over = high - 2 - small * font * 1.2f
    when (place) {
        // Along the foot the time stands on the icons' middle line, with or without a sign under it.
        EdgePlace.NOW -> if (!vertical) Box(Modifier.fillMaxSize()) {
            edge.time?.let { Box(Modifier.align(Alignment.Center)) { Words(it, 21f, FontWeight.Bold, ink, least = small / maxOf(1f, LocalDensity.current.fontScale)) } }
            Box(Modifier.align(Alignment.BottomCenter)) {
                if (edge.trouble) Icon(painterResource(R.drawable.ic_warning), null, Modifier.size(18.dp), LocalPalette.current.warning.toColor())
                else edge.message?.let { AppFace(it, images, 18.dp) }
            }
        } else {
            // The time and the sign under it grow alike, as far as there is room for both.
            val sign = grown(28f, room = 28 * (high - 2) / (28 * 1.2f + 28))
            edge.time?.let { Box(Modifier.weight(1f, fill = false)) { Words(it, 28f, FontWeight.Bold, ink, least = small) } }
            when {
                edge.trouble -> Glyph(R.drawable.ic_warning, LocalPalette.current.warning.toColor(), sign)
                edge.message != null -> AppFace(edge.message, images, sign)
            }
        }

        EdgePlace.TURN -> edge.turn?.let { turn ->
            val arrow = when (turn.maneuver) {
                Maneuver.LEFT, Maneuver.RIGHT -> R.drawable.ic_turn
                Maneuver.U_TURN_LEFT, Maneuver.U_TURN_RIGHT -> R.drawable.ic_u_turn
                else -> null
            }
            val right = turn.maneuver == Maneuver.RIGHT || turn.maneuver == Maneuver.U_TURN_RIGHT
            val detail = if (arrow != null) turn.road else turn.instruction ?: turn.road
            if (arrow != null) {
                Icon(
                    painterResource(arrow), null,
                    Modifier.size(if (vertical && high >= 76) 28.dp else 22.dp).graphicsLayer { scaleX = if (right) -1f else 1f }, ink,
                )
            }
            // Give the number and unit the whole width. Never let a sentence push the unit off the edge.
            Words(turn.distance, if (vertical) 22f else 17f, FontWeight.Bold, ink, least = if (vertical) 16f else 14f, lines = if (arrow == null) 2 else 1)
            if (detail != null && (arrow == null || vertical && high >= 76 && font <= 1.15f)) {
                Words(detail, small, FontWeight.Medium, ink, lines = if (arrow == null) 2 else 1)
            }
        }

        EdgePlace.PLAY -> edge.playing?.let { playing ->
            val icon = if (playing.call) R.drawable.ic_call else if (playing.on) R.drawable.ic_pause else R.drawable.ic_play
            val room = if (playing.title == null) high else over
            if (!playing.available) AppFace(playing.packageName, images, grown(if (vertical) 32f else 24f, room))
            else if (playing.art == null) Glyph(icon, ink, grown(if (vertical) 26f else 22f, room)) else Box(contentAlignment = Alignment.Center) {
                val art = grown(if (vertical) 32f else 24f, room)
                Image(playing.art, null, Modifier.size(art).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
                Box(Modifier.size(art).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = PLAYBACK_SCRIM)))
                Icon(painterResource(icon), null, Modifier.size(art * 0.64f), Color.White)
            }
            playing.title?.let { Words(it, small, FontWeight.Medium, if (playing.on) ink else LocalPalette.current.onSurfaceMuted.toColor(), lines = 2) }
        }

        EdgePlace.LAST -> if (edge.back) Row(
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Glyph(R.drawable.ic_back, ink, if (edge.backApp == null) glyph else if (vertical) 26.dp else 19.dp)
            edge.backApp?.let { AppFace(it.packageName, images, if (vertical) 30.dp else 21.dp) }
        } else Row(
            Modifier.clip(RoundedCornerShape(8.dp)).background(LocalPalette.current.surfaceRaised.toColor()).padding(5.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            // Two are named, and more than two are still the set those two are in.
            edge.last.take(2).forEach { ContentIcon(it, images, grown(if (vertical) 26f else 18f, room = (wide - 15) / 2)) }
        }

        EdgePlace.TALK -> Box {
            Glyph(if (edge.talk == RailTalk.ASKING) R.drawable.ic_question else R.drawable.ic_mic, ink, glyph)
            if (edge.talk == RailTalk.BUSY) Box(Modifier.align(Alignment.BottomEnd).size(14.dp).clip(CircleShape).background(LocalPalette.current.background.toColor())) {
                Glyph(R.drawable.ic_clock, ink, 14.dp)
            }
        }
        EdgePlace.APPS -> Glyph(if (edge.open) R.drawable.ic_close else R.drawable.ic_apps, ink, glyph)
    }
}

/** State only, never a live region. Focusing the clock reports the cue without reading message contents. */
@Composable
private fun status(edge: EdgeState, place: EdgePlace): String? = when (place) {
    EdgePlace.NOW -> listOfNotNull(
        if (edge.trouble) stringResource(R.string.car_phase_reconnecting) else null,
        edge.message?.let {
            val app = LocalAppNames.current[it]
            if (app == null) stringResource(R.string.edge_unread) else stringResource(R.string.edge_unread_in, app)
        },
    ).joinToString().ifEmpty { null }
    EdgePlace.TALK -> when (edge.talk) {
        RailTalk.IDLE -> stringResource(R.string.edge_idle)
        RailTalk.LISTENING -> stringResource(R.string.edge_mic_open)
        RailTalk.BUSY -> stringResource(R.string.edge_busy)
        RailTalk.ASKING, null -> null // The button itself names the question.
    }
    EdgePlace.PLAY -> if (edge.playing?.available == false) stringResource(R.string.edge_transport_unavailable) else null
    else -> null
}

@Composable
private fun label(edge: EdgeState, place: EdgePlace): String = when (place) {
    EdgePlace.NOW -> listOfNotNull(edge.time, stringResource(R.string.edge_now)).joinToString()
    EdgePlace.TURN -> listOfNotNull(stringResource(R.string.edge_turn), edge.turn?.distance, edge.turn?.instruction, edge.turn?.road).distinct().joinToString()
    EdgePlace.PLAY -> listOfNotNull(stringResource(if (edge.playing?.call == true) R.string.edge_call else if (edge.playing?.on == true) R.string.edge_pause else R.string.edge_play), edge.playing?.title).joinToString()
    EdgePlace.LAST -> when {
        !edge.back -> stringResource(R.string.edge_last)
        edge.backApp != null -> stringResource(R.string.edge_back_in, nameOf(edge.backApp))
        else -> stringResource(R.string.action_back)
    }
    EdgePlace.TALK -> stringResource(if (edge.talk == RailTalk.ASKING) R.string.edge_talk_asks else R.string.edge_talk)
    EdgePlace.APPS -> stringResource(if (edge.open) R.string.edge_close else R.string.edge_apps)
}

@Composable
private fun Glyph(@DrawableRes icon: Int, ink: Color, size: Dp) = Icon(painterResource(icon), null, Modifier.size(size), ink)

/** An icon that is [size] dp large beside normal letters grows with them, as far as there is [room]. */
@Composable
private fun grown(size: Float, room: Float = Float.MAX_VALUE): Dp =
    (size * iconScale(LocalDensity.current.fontScale)).coerceAtMost(room).coerceAtLeast(size).dp

/** As large as fits without breaking a word, and not smaller than can be read. */
private data class WholeWords(val least: Float, val most: Float) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit {
        var size = most
        while (size > least) {
            val laid = performLayout(constraints, text, size.sp)
            if (!laid.hasVisualOverflow && laid.multiParagraph.intrinsics.minIntrinsicWidth <= constraints.maxWidth) break
            size -= 1f
        }
        return maxOf(size, least).sp
    }
}

@Composable
internal fun Words(text: String, size: Float, weight: FontWeight, ink: Color, least: Float = size * 0.66f, lines: Int = 1) =
    // A text that sizes itself keeps the size it found when Android's letters change, so it starts anew then.
    key(LocalDensity.current.fontScale) {
        BasicText(
            text, maxLines = lines, overflow = TextOverflow.Ellipsis,
            style = TextStyle(fontFamily = RoadFont, color = ink, fontWeight = weight, textAlign = TextAlign.Center, fontFeatureSettings = "tnum", lineHeight = 1.2.em()),
            autoSize = remember(least, size) { WholeWords(minOf(least, size), size) },
        )
    }

private fun Double.em() = androidx.compose.ui.unit.TextUnit(toFloat(), androidx.compose.ui.unit.TextUnitType.Em)

/** What a window holds, as an icon: the app's own, or for one of ours its mark on a square like theirs. */
@Composable
internal fun ContentIcon(content: PaneContent, images: DashboardImages, size: Dp, modifier: Modifier = Modifier) {
    if (content is PaneContent.App) return AppFace(content.packageName, images, size, modifier)
    val palette = LocalPalette.current
    Box(modifier.size(size).clip(RoundedCornerShape(size / 4)).background(palette.accent.toColor()), contentAlignment = Alignment.Center) {
        Icon(painterResource(R.drawable.ic_window), null, Modifier.size(size * 0.56f), palette.onAccent.toColor())
    }
}

/** An app's own icon. Until it is there, or without one, the room it takes. */
@Composable
internal fun AppFace(packageName: String, images: DashboardImages, size: Dp, modifier: Modifier = Modifier) {
    val icon by produceState(images.readyIcon(packageName), packageName) { value = images.appIcon(packageName) }
    icon?.let { Image(it, null, modifier.size(size)) }
        ?: Box(modifier.size(size).clip(RoundedCornerShape(size / 4)).background(LocalPalette.current.surfaceRaised.toColor()))
}

private const val SIDE_DP = 96.0
internal const val PLAYBACK_SCRIM = 0.6f

/** The same by its name, for a page about one app: its first letter stands for it until the icon is there. */
@Composable
internal fun NamedAppFace(packageName: String, label: String, images: DashboardImages, size: Dp) {
    val icon by produceState(images.readyIcon(packageName), packageName) { value = images.appIcon(packageName) }
    icon?.let { return Image(it, null, Modifier.size(size)) }
    val palette = LocalPalette.current
    Box(Modifier.size(size).clip(RoundedCornerShape(size / 4)).background(palette.surfaceRaised.toColor()), contentAlignment = Alignment.Center) {
        BasicText(label.take(1).uppercase(), style = TextStyle(fontFamily = RoadFont, color = palette.onSurface.toColor(), fontWeight = FontWeight.SemiBold, fontSize = 18.sp))
    }
}
