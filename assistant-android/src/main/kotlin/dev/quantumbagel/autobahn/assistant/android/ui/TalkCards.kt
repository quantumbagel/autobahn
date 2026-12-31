// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.os.SystemClock
import android.text.format.DateUtils
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.Fact
import dev.quantumbagel.autobahn.assistant.tool.Row as CardRow
import dev.quantumbagel.autobahn.assistant.voice.MicState
import kotlinx.coroutines.delay

// What Talk has to show and to ask. A card is drawn by its shape, never by the tool it came from. All of its words are plain
// text, whoever wrote them.

// ------------------------------------------------------------------------------------------------------- cards

/** [next]: the person can go on now, so a chosen row says how. A press on one only chooses it. */
@Composable
internal fun CardView(s: ShownCard, onIntent: (TalkIntent) -> Unit, car: Boolean, next: Boolean) {
    val card = s.card
    val large = (card.shape as? Card.Facts)?.large.orEmpty()
    // Of several countdowns, the last one to end.
    val left = large.takeIf { it.isNotEmpty() && it.all { f -> f.endsAtMs != null } }?.maxOf { it.endsAtMs!! }?.let { secondsLeft(it) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CardHead(s, car)
        when (val shape = card.shape) {
            is Card.Rows -> shape.rows.forEach { CardRowView(s, it, onIntent, car) }
            is Card.Facts -> Block { Facts(shape, left, car) }
            is Card.Text -> Reading(shape.text, MaterialTheme.typography.bodyLarge, car)
        }
        // Nothing is left to stop once it is over.
        card.action?.takeUnless { left == 0L }?.let { action ->
            BigButton(
                action.label, null, { onIntent(TalkIntent.Press(action)) }, Modifier.fillMaxWidth(), minHeight = if (car) 76 else 56,
            )
        }
        if (next && s.chosen != null) {
            Caption(stringResource(if (car) R.string.assistant_row_chosen_car else R.string.assistant_row_chosen), car)
        }
    }
}

/** What it is, who says so and as of when. Over a text the title is its headline, else a small name for what follows. */
@Composable
private fun CardHead(s: ShownCard, car: Boolean) {
    val type = MaterialTheme.typography
    val c = MaterialTheme.colorScheme
    val card = s.card
    val headline = card.shape is Card.Text
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (card.title.isNotBlank()) Text(
            card.title, Modifier.semantics { heading() },
            style = if (!headline) type.titleSmall else if (car) type.titleLarge else type.titleMedium,
            color = if (headline) c.onSurface else c.onSurfaceVariant,
        )
        val time = card.asOfMs?.let { cardTime(it) }
        when {
            card.source != null && time != null -> stringResource(R.string.assistant_card_source_time, card.source!!, time)
            time != null -> stringResource(R.string.assistant_card_time, time)
            else -> card.source
        }?.let { words ->
            val page = card.sourceUrl.takeUnless { car }
            if (page == null) Caption(words, car) else SourceLink(words, page)
        }
        card.note?.let { Caption(it, car) }
        if (!s.verified) BodyText(
            s.unverifiedReason?.takeIf { !car }?.let { stringResource(R.string.assistant_unverified, it) }
                ?: stringResource(R.string.assistant_unverified_plain),
            warning = true,
        )
    }
}

/** The source of a card that wants to be linked to. Where no app opens web pages nothing happens. */
@Composable
private fun SourceLink(words: String, page: String) {
    val browser = LocalUriHandler.current
    Text(
        words,
        Modifier.clickable(onClickLabel = stringResource(R.string.assistant_open_source), role = Role.Button) { runCatching { browser.openUri(page) } }
            .heightIn(min = 48.dp).wrapContentHeight(Alignment.CenterVertically),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary,
    )
}

/** The time of day, or the day when it was another one. */
@Composable
private fun cardTime(ms: Long): String {
    val context = LocalContext.current
    val flags = if (DateUtils.isToday(ms)) DateUtils.FORMAT_SHOW_TIME else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
    return remember(ms, flags) { DateUtils.formatDateTime(context, ms, flags) }
}

@Composable
private fun CardRowView(s: ShownCard, r: CardRow, onIntent: (TalkIntent) -> Unit, car: Boolean) {
    val action = r.action
    val id = r.id?.takeIf { s.choosable }
    ChoiceRow(
        title = r.title,
        detail = r.detail,
        extra = r.source?.takeIf { !car }?.let { stringResource(R.string.assistant_source, it) },
        selected = id?.let { it == s.chosen },
        done = r.done,
        car = car,
        clickLabel = action?.label ?: stringResource(R.string.assistant_select_item),
        onClick = when {
            action != null -> ({ onIntent(TalkIntent.Press(action)) })
            id != null -> ({ onIntent(TalkIntent.TapResult(s.resultId, id)) })
            else -> null
        },
    )
}

/** One value to glance at, or lines of a name and a large value, and the smaller ones under them. [left]: what a countdown is at. */
@Composable
private fun Facts(f: Card.Facts, left: Long?, car: Boolean) {
    val type = MaterialTheme.typography
    val only = f.large.singleOrNull()
    if (only != null) Column(Modifier.fillMaxWidth().stop(car).semantics(mergeDescendants = true) {}) {
        val value = if (only.endsAtMs != null && left != null && left > 0) DateUtils.formatElapsedTime(left) else only.value
        val said = if (value == only.value) value else spokenTime(left!!)
        Large(value, said, car)
        only.label?.let { Text(it, style = if (car) type.titleLarge else type.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
    else f.large.forEach {
        val now = it.endsAtMs?.let { end -> secondsLeft(end) }?.takeIf { s -> s > 0 }
        FactLine(
            if (now == null) it else it.copy(value = DateUtils.formatElapsedTime(now)), if (car) type.titleLarge else type.titleMedium,
            if (car) type.displaySmall else type.headlineMedium, Modifier.stop(car), said = now?.let { s -> spokenTime(s) },
        )
    }
    // Few enough for one stop, unless they are drawn large.
    val each = labelLines() > 1
    if (f.small.isNotEmpty()) Column(
        Modifier.fillMaxWidth().stop(car && !each), verticalArrangement = Arrangement.spacedBy(if (car) 8.dp else 4.dp),
    ) {
        f.small.forEach { FactLine(it, type.bodyLarge, type.bodyLarge, Modifier.stop(car && each), muted = true) }
    }
}

/** A name and its value at the two ends of a line, or below each other where they don't fit in one. */
@Composable
private fun FactLine(fact: Fact, name: TextStyle, value: TextStyle, modifier: Modifier, muted: Boolean = false, said: String? = null) {
    val c = MaterialTheme.colorScheme
    FlowRow(
        modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        fact.label?.let { Text(it, Modifier.padding(end = 16.dp), style = name, color = if (muted) c.onSurfaceVariant else c.onSurface) }
        // Digits of one width, as in [Large].
        Text(
            fact.value, Modifier.semantics { if (said != null) contentDescription = said },
            style = if (said == null) value else value.copy(fontFeatureSettings = "tnum"), color = c.onSurface,
        )
    }
}

/** As large as its longest word fits. It takes another line rather than being cut. */
@Composable
private fun Large(text: String, said: String, car: Boolean) {
    val type = MaterialTheme.typography
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val sizes = listOfNotNull(type.displayMedium.takeIf { car }, type.displaySmall, type.headlineMedium, type.titleLarge)
        val style = remember(text.length, constraints.maxWidth, sizes) {
            sizes.firstOrNull { s -> text.split(' ').all { measurer.measure(it, s, softWrap = false).size.width <= constraints.maxWidth } } ?: sizes.last()
        }
        Text(
            // Digits of one width: a countdown would shake otherwise.
            text, Modifier.semantics { if (said != text) contentDescription = said }, style = style.copy(fontFeatureSettings = "tnum"),
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** Whole seconds until [endsAtMs], 0 once it is over. */
@Composable
private fun secondsLeft(endsAtMs: Long): Long {
    fun left() = ((endsAtMs - System.currentTimeMillis() + 999) / 1000).coerceAtLeast(0)
    val left by produceState(left(), endsAtMs) {
        while (true) {
            value = left()
            if (value == 0L) break
            delay((endsAtMs - System.currentTimeMillis() - (value - 1) * 1000).coerceIn(20, 1000))
        }
    }
    return left
}

@Composable
private fun spokenTime(seconds: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    val parts = listOf(seconds / 3600 to MeasureUnit.HOUR, seconds / 60 % 60 to MeasureUnit.MINUTE, seconds % 60 to MeasureUnit.SECOND)
        .filter { it.first > 0 }.map { (n, unit) -> Measure(n, unit) }
    return MeasureFormat.getInstance(locale, MeasureFormat.FormatWidth.WIDE).formatMeasures(*parts.toTypedArray())
}

// ------------------------------------------------------------------------------------------------- rows and texts

/**
 * A plain row: the whole row is the target, and the chosen one shows a check ([selected] is null where a press chooses nothing).
 * One without a press only tells something. [whole]: the names have to be told apart, so nothing of them is left out.
 */
@Composable
internal fun ChoiceRow(
    title: String,
    detail: String?,
    car: Boolean,
    clickLabel: String,
    onClick: (() -> Unit)?,
    extra: String? = null,
    selected: Boolean? = null,
    done: Boolean = false,
    whole: Boolean = false,
) {
    val c = MaterialTheme.colorScheme
    val finished = stringResource(R.string.assistant_row_done)
    // In the car one line is enough to choose by. What is only told is all there is to see of it.
    val lines = if (whole) Int.MAX_VALUE else if (car && onClick != null) labelLines() else 2
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = if (car) CAR_TARGET else PHONE_TARGET)
            .clip(RoundedCornerShape(CONTROL_CORNER))
            .background(c.surfaceVariant)
            .then(
                if (onClick == null) Modifier.stop(car, around = false).semantics(mergeDescendants = true) {}
                else Modifier.clickable(role = Role.Button, onClickLabel = clickLabel, onClick = onClick)
                    .semantics { if (selected != null) this.selected = selected },
            )
            .semantics { if (done) stateDescription = finished }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = if (car) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                color = if (done) c.onSurfaceVariant else c.onSurface,
                maxLines = lines,
                overflow = TextOverflow.Ellipsis,
            )
            detail?.let {
                Text(
                    it,
                    style = if (car) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.bodyMedium,
                    color = c.onSurfaceVariant,
                    maxLines = lines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            extra?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelMedium,
                    color = c.onSurfaceVariant,
                    maxLines = labelLines(),
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (selected == true || done) {
            Spacer(Modifier.width(12.dp))
            Icon(
                painterResource(R.drawable.assistant_ic_check),
                contentDescription = null,
                tint = if (selected == true) c.primary else c.onSurfaceVariant,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

/** A clarification's candidates as rows. The question is the reply just above (the turn's reply is the question). */
@Composable
internal fun Choices(c: ClarificationUi, onIntent: (TalkIntent) -> Unit, car: Boolean) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        c.candidates.forEach { cand ->
            ChoiceRow(
                cand.label, cand.detail, car, stringResource(R.string.assistant_select_item), { onIntent(TalkIntent.Pick(cand)) }, whole = true,
            )
        }
    }
}

/**
 * A text in full. The knob scrolls only to what can take the focus, so on the car display there is a stop every few lines. Without
 * them it would go from the top of a long text straight to what is below it, past lines nobody saw.
 */
@Composable
internal fun Reading(text: String, style: TextStyle, car: Boolean, modifier: Modifier = Modifier) {
    val color = MaterialTheme.colorScheme.onSurface
    if (!car) return Text(text, modifier, style = style, color = color)
    var stops by remember(text) { mutableStateOf(emptyList<Float>()) }
    Box(modifier) {
        Text(text, style = style, color = color, onTextLayout = { stops = it.stops() })
        Column(Modifier.matchParentSize().clearAndSetSemantics {}) {
            stops.forEach { Box(Modifier.stop(true).fillMaxWidth().height(with(LocalDensity.current) { it.toDp() })) }
        }
    }
}

private fun TextLayoutResult.stops(): List<Float> =
    (0 until lineCount step STOP_LINES).map { getLineBottom(minOf(it + STOP_LINES, lineCount) - 1) - getLineTop(it) }

/** Few enough to fit the smallest car display at twice the text size. */
private const val STOP_LINES = 3

/**
 * Something to read that the knob stops at, so that it comes into sight. There is nothing to press. The ring goes [around] it, clear
 * of the letters and without moving them, unless it has an edge of its own to be drawn on.
 */
@Composable
private fun Modifier.stop(car: Boolean, around: Boolean = true): Modifier {
    if (!car) return this
    val source = remember { MutableInteractionSource() }
    val ring = Modifier.indication(source, LocalIndication.current).focusable(interactionSource = source)
    return if (around) then(Modifier.outset(8.dp, RING_ROOM)).then(ring).padding(8.dp, RING_ROOM) else then(ring)
}

/** Lets what follows reach over its place by this much on every side. */
internal fun Modifier.outset(x: Dp, y: Dp) = layout { inner, limits ->
    val (dx, dy) = x.roundToPx() to y.roundToPx()
    val placed = inner.measure(limits.offset(2 * dx, 2 * dy))
    layout(placed.width - 2 * dx, placed.height - 2 * dy) { placed.place(-dx, -dy) }
}

/** What the ring needs above and below a line. */
internal val RING_ROOM = 6.dp

// ---------------------------------------------------------------------------------------------------- questions

/**
 * The visible side of `ConfirmationPort`: exactly what will happen, then No and the affirmative answer side by side. A message has
 * who gets it and all of its words above them, and Change between them: on the phone it is typed over, in the car it is said.
 * Only a press on the affirmative or a spoken yes runs it. Stop answers No; closing Talk answers nothing.
 * That a step can cost money is said first: the question itself only names the control. In the car the buttons are not in here, but under it. [more] scrolls with it.
 */
@Composable
internal fun Question(
    state: TalkUiState, c: ConfirmationUi, onIntent: (TalkIntent) -> Unit, car: Boolean, modifier: Modifier = Modifier, more: @Composable () -> Unit = {},
) {
    val type = MaterialTheme.typography
    val draft = c.draft
    var typing by remember(c.id) { mutableStateOf(false) }
    var typed by remember(c.id, draft?.words?.spoken) {
        mutableStateOf(draft?.words?.text.orEmpty().let { TextFieldValue(it, TextRange(it.length)) })
    }
    val text = if (typing) typed.text else draft?.words?.text
    val answers: @Composable () -> Unit = {
        AnswerButtons(state, c, onIntent, car = false, text, typing) {
            onIntent(TalkIntent.Hold(c.id))
            typing = true
        }
    }
    // The answers stay in sight under what scrolls, unless a keyboard or large letters on a phone on its side leave no room for both.
    val apart = !car && !typing && !(lowPhone() && labelLines() > 1)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(
            if (car) Modifier else Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (c.kind == ConsequenceKind.SPEND_MONEY) Row(verticalAlignment = Alignment.CenterVertically) {
                    WarningMark(car)
                    Spacer(Modifier.width(8.dp))
                    Reading(stringResource(R.string.assistant_confirm_cost), if (car) type.titleLarge else type.titleMedium, car)
                }
                // Never cut short, any of it: this is the whole of what a yes allows.
                val title = when {
                    draft != null -> stringResource(if (c.goes) R.string.assistant_goes_message else R.string.assistant_draft_send, draft.name)
                    c.goes -> c.whatWillHappen
                    else -> asked(c.whatWillHappen)
                }
                Reading(title, if (car) type.titleLarge else type.titleMedium, car)
                // The words matter more than how they go.
                if (draft != null && !typing) Reading(draft.words.text, if (car) type.titleLarge.copy(fontWeight = FontWeight.Normal) else type.bodyLarge, car)
                if (draft != null) Text(draft.how, style = if (car) type.bodyLarge else type.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (typing) {
                val focus = remember { FocusRequester() }
                LaunchedEffect(focus) { focus.requestFocus() }
                OutlinedTextField(
                    typed,
                    {
                        if (it.text != typed.text) onIntent(TalkIntent.Edit(c.id, it.text))
                        typed = it
                    },
                    Modifier.fillMaxWidth().focusRequester(focus),
                    label = { Text(stringResource(R.string.assistant_draft_text)) }, textStyle = type.bodyLarge,
                )
            }
            confirmNote(c)?.let { Caption(stringResource(it), car) }
            // The car has them under all this.
            if (!car && !apart) answers()
            more()
        }
        if (apart) answers()
    }
}

/** "Call Anna, mobile." is said with "Yes or no?" behind it. Above two buttons it is the question itself. What has more sentences stays as it is. */
internal fun asked(what: String): String = if (what.endsWith('.') && ". " !in what) what.dropLast(1) + "?" else what

/** No, Change where there is a message, and the affirmative answer, which sends [text]. [type]: Change on the phone. */
@Composable
internal fun AnswerButtons(
    state: TalkUiState, c: ConfirmationUi, onIntent: (TalkIntent) -> Unit, car: Boolean, text: String? = c.draft?.words?.text, typing: Boolean = false, type: () -> Unit = {},
) {
    // The second press of a double one, or a press meant for the question before this one, is no answer to this one.
    val since = remember(c.id) { SystemClock.uptimeMillis() }
    fun answer(approved: Boolean) {
        // Stopping what would go ahead is never too early.
        if (c.goes && !approved || SystemClock.uptimeMillis() - since >= SETTLE_MS) onIntent(TalkIntent.Answer(c.id, approved, text.takeIf { approved }))
    }
    val height = if (car) 76 else 56
    Answers {
        BigButton(
            stringResource(if (c.goes) R.string.assistant_goes_cancel else R.string.assistant_confirm_no), null, { answer(false) }, primary = c.goes,
            minHeight = height, padding = 8.dp,
        )
        if (c.draft != null && !typing) BigButton(
            stringResource(R.string.assistant_draft_change), null, { if (car) onIntent(TalkIntent.Reword) else type() },
            minHeight = height, padding = 8.dp, enabled = !car || state.mic != MicState.MUTED_BY_POLICY,
            description = if (car) stringResource(R.string.assistant_draft_change_said) else null,
        )
        BigButton(
            stringResource(confirmVerb(c)), null, { answer(true) }, primary = !c.goes, minHeight = height, padding = 8.dp,
            enabled = c.draft == null || !text.isNullOrBlank(),
        )
    }
}

/** Buttons of one width beside each other, as many in a row as fit with all of their words. */
@Composable
private fun Answers(buttons: @Composable () -> Unit) = Layout(buttons, Modifier.fillMaxWidth()) { all, limits ->
    val gap = 12.dp.roundToPx()
    val widest = all.maxOf { it.maxIntrinsicWidth(Constraints.Infinity) }
    val beside = (all.size downTo 2).firstOrNull { widest * it + gap * (it - 1) <= limits.maxWidth } ?: 1
    val rows = all.chunked(beside).map { row ->
        val width = (limits.maxWidth - gap * (row.size - 1)) / row.size
        row.map { it.measure(Constraints(minWidth = width, maxWidth = width)) }
    }
    layout(limits.maxWidth, rows.sumOf { row -> row.maxOf { it.height } } + gap * (rows.size - 1)) {
        var y = 0
        for (row in rows) {
            row.forEachIndexed { i, button -> button.placeRelative(i * (button.width + gap), y) }
            y += row.maxOf { it.height } + gap
        }
    }
}

/** Nobody has read a question sooner than this. */
private const val SETTLE_MS = 400L
