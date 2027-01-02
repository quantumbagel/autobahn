// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.render

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.arrange.Arranger
import dev.quantumbagel.autobahn.core.arrange.Drop
import dev.quantumbagel.autobahn.core.arrange.Standing
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.Side
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor

/** What becomes of the set when a window goes somewhere else in it. Without a [drop] it goes into the edge. */
internal class Move(val next: Standing, val drop: Drop? = null)

/**
 * A window of the set on screen that somebody has taken up, by hand or ([byHand] is false) with a press, and then the knob or a second press
 * says where to. The others stand as they would then, which is only drawn. Everything is in dp of the display.
 */
@Stable
internal class Taken(glides: Glides, val id: PaneId, val from: Standing, private val rules: Arranger, val revision: Long, x: Double, y: Double, val byHand: Boolean) {
    private val hand = rules.take(from, id, inPlace = true)

    /** The middle of its handle while a finger has it, and on the way back to the window after that. */
    val x = Glide(glides, x)
    val y = Glide(glides, y)
    var held by mutableStateOf(true)
    var aim by mutableStateOf<Move?>(null)
    private var last: Drop? = null

    /** Every other place it can go to, and at the end the edge. */
    val ways: List<Move> by lazy { waysOf(rules, from, id) }

    /** What letting go at ([x], [y]) would do. Null: it stays where it is. */
    fun over(x: Double, y: Double): Move? {
        val area = rules.room.area
        val out = when (rules.room.edge) {
            Side.START -> x < area.x
            Side.END -> x > area.right
            Side.TOP -> y < area.y
            Side.BOTTOM -> y > area.bottom
        }
        if (out) return rules.putAway(from, id)?.let { Move(it) }
        val drop = hand?.over(x, y, last) ?: return null
        last = drop
        return if (!hand.changes(drop)) null else if (drop.sameAs(aim?.drop)) aim else Move(drop.next, drop)
    }

    /** The next of the [ways], or the one before. */
    fun turned(by: Int): Move? {
        val now = ways.indexOf(aim)
        return ways.getOrNull(if (now < 0) (if (by > 0) 0 else ways.lastIndex) else Math.floorMod(now + by, ways.size))
    }
}

internal fun waysOf(rules: Arranger, from: Standing, id: PaneId): List<Move> =
    rules.take(from, id)?.elsewhere().orEmpty().map { Move(it.next, it) } + listOfNotNull(rules.putAway(from, id)?.let { Move(it) })

/** Whether the windows on screen are being arranged, and the one that is taken up. The apps get no touch meanwhile, and go on. */
@Stable
internal class Arranging(private val glides: Glides) {
    var on by mutableStateOf(false)
        private set

    /** How far the windows are dimmed and their handles there, 0 to 1. */
    val out = Glide(glides, 0.0, 0.26, 0.004)
    var taken by mutableStateOf<Taken?>(null)

    /** Handles that were let go of and are still on their way, when another window has been taken up since. */
    val swinging = mutableStateMapOf<PaneId, Taken>()

    /** What a window was let go for, until the document says so too. */
    var sent by mutableStateOf<Move?>(null)

    /** The windows stand, or are about to, where the document doesn't have them. */
    val loose: Boolean get() = taken != null || sent != null

    /** Where the handle of [id] is, if that isn't the middle of its window: in a hand, or on its way from one. */
    fun handle(id: PaneId): Pair<Double, Double>? = (taken?.takeIf { it.id == id } ?: swinging[id])?.takeIf { it.byHand }?.let { it.x.value to it.y.value }

    fun begin() {
        on = true
        out.to(1.0)
    }

    fun end() {
        on = false
        out.to(0.0)
    }
}

/** What the handles do, whoever presses them. Places are in dp of the display. */
internal class HandleActions(
    val take: (PaneId, Double, Double) -> Boolean, val move: (Double, Double) -> Unit, val drop: (cancelled: Boolean) -> Unit,
    /** A press that is no drag: on a handle, and anywhere else in a window. */
    val press: (PaneId) -> Unit, val tap: (Double, Double) -> Unit,
    val turn: (Int) -> Unit, val put: (PaneId, Move) -> Unit, val done: () -> Unit,
)

/** Over the windows while they are arranged: each has its app's icon in its middle, which is its handle, and beside it a button to put it away. */
@Composable
internal fun Handles(
    desk: Desk, places: Map<PaneId, RectDp>, content: RectDp, contents: (PaneId) -> PaneContent?, ways: (PaneId) -> List<Move>, words: (PaneId, Move) -> String,
    images: DashboardImages, target: Double, actions: HandleActions,
) {
    val arranging = desk.arranging
    val inside = remember { FocusRequester() }
    val title = stringResource(R.string.desk_arrange)
    val done = stringResource(R.string.desk_done)
    if (arranging.on) {
        FocusSurface(inside)
        // Beside the windows, and for a screen reader the way out.
        Box(
            Modifier.layoutId(content).pointerInput(Unit) { awaitEachGesture { awaitFirstDown().consume() } }
                .hand({ content.x to content.y }, { _, _ -> false }, actions) { _, _ -> actions.done() }
                .semantics { paneTitle = title; contentDescription = done; role = Role.Button; onClick { actions.done(); true } }.testTag("arrange_done"),
        )
        // A window can be taken anywhere. It is where the document has it that counts, so nothing moves under the finger.
        for ((id, r) in places) key(id.value, "window") {
            Box(Modifier.layoutId(r).hand({ r.x to r.y }, { x, y -> actions.take(id, x, y) }, actions, actions.tap))
        }
    }
    // No semantics of its own: as large as the display, it would hide the way out from a screen reader.
    Desktop(Modifier.focusRequester(inside).focusGroup()) {
        for ((id, r) in places) key(id.value, "handle") {
            val app = contents(id)
            if (app != null) Handle(id, r, desk, app, if (arranging.on) ways(id) else emptyList(), { words(id, it) }, images, target, actions)
        }
    }
}

@Composable
private fun Handle(
    id: PaneId, r: RectDp, desk: Desk, app: PaneContent, ways: List<Move>, words: (Move) -> String, images: DashboardImages, target: Double, actions: HandleActions,
) {
    val arranging = desk.arranging
    val palette = LocalPalette.current
    val name = nameOf(app)
    val high = maxOf(target, 76.0)
    val at = RectDp(r.x + r.width / 2 - (high + target) / 2, r.y + r.height / 2 - high / 2, high + target, high)
    /** Where the middle of it is now. */
    fun middle(): Pair<Double, Double> = arranging.handle(id)
        ?: (desk.pose(id) ?: r).let { it.x + it.width / 2 to it.y + it.height / 2 }
    val mine = arranging.taken?.takeIf { it.id == id }
    val move = stringResource(R.string.desk_move, name)
    val away = stringResource(R.string.desk_put_away, name)
    var focused by remember { mutableStateOf<String?>(null) }
    if (arranging.on && mine == null && focused != null) {
        Box(
            Modifier.layoutId(r).clearAndSetSemantics { }.padding(bottom = (high + 56).dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                focused.orEmpty(), Modifier.clip(RoundedCornerShape(12.dp)).background(palette.surface.toColor()).padding(horizontal = 12.dp, vertical = 6.dp),
                style = MaterialTheme.typography.titleMedium, color = palette.onSurface.toColor(), maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
        }
    }
    val grip = RoundedCornerShape(20.dp)
    Row(
        Modifier.layoutId(at).graphicsLayer {
            val (x, y) = middle()
            val there = arranging.out.value.coerceIn(0.0, 1.0).toFloat()
            translationX = ((x - at.x - at.width / 2) * density).toFloat()
            translationY = ((y - at.y - at.height / 2) * density).toFloat()
            scaleX = 0.9f + 0.1f * there
            scaleY = 0.9f + 0.1f * there
            alpha = there
        }.clip(grip).background(if (mine?.held == true) palette.surfaceRaised.toColor() else palette.surface.toColor())
            .then(if (arranging.on) Modifier else Modifier.clearAndSetSemantics { }.outOfReach()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(high.dp).then(
                if (!arranging.on) Modifier
                else Modifier.hand({ middle().let { (x, y) -> x - at.width / 2 to y - high / 2 } }, { x, y -> actions.take(id, x, y) }, actions) { _, _ -> actions.press(id) }
                    .semantics {
                        contentDescription = move
                        role = Role.Button
                        onClick { actions.press(id); true }
                        customActions = ways.map { way -> CustomAccessibilityAction(words(way)) { actions.put(id, way); true } }
                    }
                    .testTag("handle_${app.key}")
                    .onFocusChanged { if (it.isFocused) focused = move else if (focused == move) focused = null }
                    .onPreviewKeyEvent { event -> if (mine != null && mine.held && !mine.byHand) turnOf(event)?.also { if (it != 0) actions.turn(it) } != null else false }
                    .keyboardPress(grip) { actions.press(id) },
            ),
            contentAlignment = Alignment.Center,
        ) { ContentIcon(app, images, 52.dp) }
        val source = remember { MutableInteractionSource() }
        val pressed by source.collectIsPressedAsState()
        Box(
            Modifier.size(target.dp, high.dp).then(
                if (!arranging.on) Modifier else Modifier
                    .onFocusChanged { if (it.isFocused) focused = away else if (focused == away) focused = null }
                    .keyboardPress(grip) { ways.lastOrNull { it.drop == null }?.let { actions.put(id, it) } }
                    .touchPress(source) { ways.lastOrNull { it.drop == null }?.let { actions.put(id, it) } }
                    .semantics { contentDescription = away }.testTag("away_${app.key}"),
            ),
            contentAlignment = Alignment.Center,
        ) {
            if (pressed) Box(Modifier.fillMaxSize().padding(6.dp).clip(RoundedCornerShape(14.dp)).background(palette.surfaceRaised.toColor()))
            Icon(painterResource(R.drawable.ic_tuck), null, Modifier.size(22.dp), palette.onSurfaceMuted.toColor())
        }
    }
}

/** Beside the handle that is held: what letting go would do. It stays on the display, over the finger where there is room. */
@Composable
internal fun HandleWords(desk: Desk, taken: Taken, words: Pair<String, String?>, content: RectDp) {
    val palette = LocalPalette.current
    Box(Modifier.layoutId(content).clearAndSetSemantics { }) {
        Column(
            Modifier.graphicsLayer {
                val pose = desk.pose(taken.id)
                val x = (if (taken.byHand || pose == null) taken.x.value else pose.x + pose.width / 2) - content.x
                val y = (if (taken.byHand || pose == null) taken.y.value else pose.y + pose.height / 2) - content.y
                val gap = 8.dp.toPx()
                val from = (x * density).toFloat() - size.width / 2
                translationX = from.coerceIn(gap, maxOf(gap, (content.width * density).toFloat() - size.width - gap))
                val over = (y * density).toFloat() - BESIDE.dp.toPx() - size.height
                translationY = if (over >= gap) over else (y * density).toFloat() + BESIDE.dp.toPx()
            }.clip(RoundedCornerShape(14.dp)).background(palette.background.toColor()).padding(horizontal = 14.dp, vertical = 8.dp).widthIn(max = 320.dp),
        ) {
            Text(words.first, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold), color = palette.onSurface.toColor(), maxLines = 1)
            words.second?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = palette.onSurfaceMuted.toColor(), maxLines = 1) }
        }
    }
}

/**
 * A finger on something that stands for a window. Moved, it takes that up ([take], asked until it says yes: a change may still be on its way),
 * and else it is a [tap]. [corner] is where this is drawn when the finger comes down. What is held moves along, so the way is summed.
 */
@Composable
private fun Modifier.hand(corner: () -> Pair<Double, Double>, take: (Double, Double) -> Boolean, actions: HandleActions, tap: (Double, Double) -> Unit): Modifier {
    val from by rememberUpdatedState(corner)
    val takes by rememberUpdatedState(take)
    val now by rememberUpdatedState(actions)
    val taps by rememberUpdatedState(tap)
    return pointerInput(Unit) {
        awaitEachGesture {
            val first = awaitFirstDown()
            first.consume()
            val (cx, cy) = from()
            val x0 = cx + first.position.x / density
            val y0 = cy + first.position.y / density
            var by = Offset.Zero
            var meant = false
            var took = false
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == first.id } ?: break
                    if (change.cancelled) break
                    by += change.positionChange()
                    change.consume()
                    val x = x0 + by.x / density
                    val y = y0 + by.y / density
                    if (by.getDistance() > viewConfiguration.touchSlop) meant = true
                    if (meant && !took && change.pressed) took = takes(x, y)
                    if (took) now.move(x, y)
                    if (!change.pressed) {
                        if (!meant) taps(x, y)
                        if (took) now.drop(false)
                        took = false
                        break
                    }
                }
            } finally {
                if (took) now.drop(true)
            }
        }
    }
}

/** What a key turns a window that is taken up by: the knob's steps are Tab. 0 for the end of such a key, null for any other. */
private fun turnOf(event: KeyEvent): Int? {
    val by = when (event.key) {
        Key.Tab -> if (event.isShiftPressed) -1 else 1
        Key.DirectionRight, Key.DirectionDown -> 1
        Key.DirectionLeft, Key.DirectionUp -> -1
        else -> return null
    }
    return if (event.type == KeyEventType.KeyDown) by else 0
}

/** From the middle of a handle to the words over it. */
private const val BESIDE = 50.0
