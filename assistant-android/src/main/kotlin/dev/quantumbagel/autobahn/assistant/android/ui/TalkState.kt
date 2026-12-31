// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import dev.quantumbagel.autobahn.assistant.android.audio.AudioProblem
import dev.quantumbagel.autobahn.assistant.android.audio.RecognitionMode
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.ConfirmationPort
import dev.quantumbagel.autobahn.assistant.port.ConfirmationRequest
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.assistant.port.OpenDraft
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.select.Selection
import dev.quantumbagel.autobahn.assistant.session.ToolExecution
import dev.quantumbagel.autobahn.assistant.session.TurnFailure
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.tool.Candidate
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.CardAction
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.voice.MicState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive

/** Whether Talk can be used at all. */
enum class TalkAvailability {
    /** The assistant is switched off in settings: nothing assistant-related runs. */
    OFF,

    /** On, but no provider endpoint, model and key yet. */
    NEEDS_PROVIDER,
    READY,
}

/**
 * The card of one result ([Card]), with what the screen adds: the row that was chosen, and whether a press chooses one.
 * [verified] false shows an explicit "could not be verified" marker.
 */
data class ShownCard(
    val resultId: String,
    val card: Card,
    val verified: Boolean,
    val unverifiedReason: String?,
    val choosable: Boolean,
    val chosen: String? = null,
)

sealed interface ConversationEntry {
    val id: Long

    data class You(override val id: Long, val text: String, val mode: InputMode) : ConversationEntry

    /** [text] is the reply (or the clarifying question); [report] is code-built, one line per action. */
    data class Reply(
        override val id: Long,
        val text: String,
        val status: TurnStatus?,
        val report: List<String>,
        val streaming: Boolean,
        /** Where a navigation request in this turn ended up (never `UNSPECIFIED`; null when there was none). */
        val navigation: NavigationShown? = null,
        /** Why the provider request failed, typed; the surface shows the sentence for its kind. */
        val failure: TurnFailure? = null,
        /** The messages in [report] of look-ups that went well: what they found is on the screen, as a card or in [text]. */
        val seen: Set<String> = emptySet(),
    ) : ConversationEntry

    data class Shown(override val id: Long, val shown: ShownCard) : ConversationEntry
}

/** [tool] is what asks: a workflow is saved and forgotten under kinds that other tools use for other things. */
data class ConfirmationUi(
    val id: Long, val kind: ConsequenceKind, val whatWillHappen: String, val tool: String = "", val draft: DraftUi? = null,
    /** It isn't asked about: it goes ahead in a few seconds, unless the person stops it or turns to it. */
    val goes: Boolean = false,
)

/** The message a question is about: who gets it, and all of its words as they are now. */
data class DraftUi(val name: String, val how: String, val words: OpenDraft.Words)

/** [onPhone]: the names of [candidates] don't go to the provider, so picking one says which by its place. */
data class ClarificationUi(val question: String, val candidates: List<Candidate>, val onPhone: Boolean = false)

enum class TalkNotice {
    ASSISTANT_OFF,
    NEEDS_PROVIDER,
    SELECTION_REFUSED,

    /** Talk was pressed while a confirmation waits: it is not cancelled by Talk; answer it, or Stop declines it. */
    CONFIRMATION_PENDING,

    /** Nothing was said while the microphone was open. */
    NOTHING_HEARD;

    /** About one attempt: over with the next request or the next time the microphone opens. */
    internal val passing: Boolean get() = this != ASSISTANT_OFF && this != NEEDS_PROVIDER
}

data class TalkUiState(
    val availability: TalkAvailability = TalkAvailability.OFF,
    val mic: MicState = MicState.OFF,
    val micProblem: AudioProblem? = null,
    val recognition: RecognitionMode = RecognitionMode.UNAVAILABLE,
    val busy: Boolean = false,
    val entries: List<ConversationEntry> = emptyList(),
    /** What can be said now, for as long as nothing was. */
    val examples: List<String> = emptyList(),
    /** Nobody has asked anything here yet. */
    val firstTime: Boolean = false,
    /** What is to stand in the text field. */
    val write: String? = null,
    /** A provider and its key are there, whether the assistant is on or not. */
    val setUp: Boolean = true,
    val confirmation: ConfirmationUi? = null,
    val clarification: ClarificationUi? = null,
    val notice: TalkNotice? = null,
    val nextId: Long = 1,
    /** The last turn's provider failure, until the next turn starts (both surfaces show it; the car has no reply list). */
    val failure: TurnFailure? = null,
    /** The app an assisted-control run is operating now (its name), or null. Stop ends the run. */
    val controlling: String? = null,
    /** How many older entries were dropped to keep the list bounded; the surface says that earlier messages are not shown. */
    val hiddenEarlier: Int = 0,
    /** Steps in the workflow being recorded, 0 before the first; null when none is. It says nothing about the microphone. */
    val recordedSteps: Int? = null,
    /** The words so far while the person speaks. They can still change, and are gone when the microphone closes. */
    val hearing: String? = null,

    /** The words stand still, so they may be all, and the microphone is still open. */
    val settled: Boolean = false,
) {
    val selection: Pair<String, String>?
        get() = entries.firstNotNullOfOrNull { e -> (e as? ConversationEntry.Shown)?.shown?.let { s -> s.chosen?.let { s.resultId to it } } }
}

sealed interface TalkIntent {
    data object Talk : TalkIntent

    /** Cancel the task; keep the conversation. */
    data object Stop : TalkIntent

    /** Only ends a reply that is being said. Unlike [Stop] it keeps a workflow that is being recorded. */
    data object Silence : TalkIntent

    /** Stop, end capture and clear the conversation's transient context. */
    data object End : TalkIntent

    /**
     * The Talk surface was closed (its Close control, Back on the phone or the car): exactly Stop. The task is
     * cancelled, a spoken reply stops, capture is released, the conversation stays for the next time Talk opens. Only a
     * question that waits is not answered by it: it stays too, for as long as it would have waited.
     */
    data object Close : TalkIntent

    /**
     * Talk closed by itself, because what was asked is done. As [Close], but nobody stopped anything: the last request can
     * still be saved as a workflow, and a recording goes on.
     */
    data object Rest : TalkIntent

    /** [aloud]: an example pressed in the car, where the answer is for the ears. */
    data class Send(val text: String, val aloud: Boolean = false) : TalkIntent

    /** Talk opens with [text] in its field, to be changed and sent. Empty: only open, for a first question. */
    data class Write(val text: String) : TalkIntent

    /** The field has it. */
    data object Written : TalkIntent

    data class TapResult(val resultId: String, val itemId: String) : TalkIntent

    /** [text]: the message as it stood on the screen where this was pressed. */
    data class Answer(val confirmationId: Long, val approved: Boolean, val text: String? = null) : TalkIntent

    /** The person is about to change what would go ahead by itself: it waits for them now. */
    data class Hold(val confirmationId: Long) : TalkIntent

    /** The message a question is about, typed over. */
    data class Edit(val confirmationId: Long, val text: String) : TalkIntent

    /** Change, where nothing can be typed: the next thing said is the new text, or what to change in it. */
    data object Reword : TalkIntent

    /** A button on a card. */
    data class Press(val action: CardAction) : TalkIntent

    data class Pick(val candidate: Candidate) : TalkIntent

    data object DismissNotice : TalkIntent
}

/** The words `:assistant` matches itself, without a model. Commands, not labels: they are not translated. */
internal const val FINISH_RECORDING = "Finish recording"
internal const val CANCEL_RECORDING = "Cancel recording"

/** Pure state changes for the Talk surface. Every function returns a new state. */
object TalkReducer {
    /** At most this many entries are kept on screen; older ones are dropped and counted in [TalkUiState.hiddenEarlier]. */
    const val MAX_ENTRIES: Int = 80

    /** Drops the oldest entries above [MAX_ENTRIES] (the history the provider sees is the session's, unaffected). */
    private fun bounded(s: TalkUiState): TalkUiState {
        val over = s.entries.size - MAX_ENTRIES
        return if (over <= 0) s else s.copy(entries = s.entries.drop(over), hiddenEarlier = s.hiddenEarlier + over)
    }

    fun youSaid(s: TalkUiState, text: String, mode: InputMode): TalkUiState = bounded(
        s.copy(
            entries = s.entries + ConversationEntry.You(s.nextId, text, mode),
            nextId = s.nextId + 1,
            clarification = null,
            busy = true,
            failure = null,
            notice = s.notice?.takeUnless { it.passing },
        ),
    )

    fun replyDelta(s: TalkUiState, delta: String): TalkUiState {
        val last = s.entries.lastOrNull()
        return if (last is ConversationEntry.Reply && last.streaming) {
            s.copy(entries = s.entries.dropLast(1) + last.copy(text = last.text + delta))
        } else {
            s.copy(
                entries = s.entries + ConversationEntry.Reply(s.nextId, delta, null, emptyList(), true),
                nextId = s.nextId + 1
            )
        }
    }

    fun turnFinished(s: TalkUiState, outcome: TurnOutcome, selection: Selection?): TalkUiState {
        // A turn cut off by End reports after End cleared the conversation: nothing of it comes back.
        if (outcome.status == TurnStatus.ENDED) return s.copy(busy = false)
        val text = outcome.clarification?.question ?: outcome.reply
        var next = s.nextId
        val streamingLast = s.entries.lastOrNull() as? ConversationEntry.Reply
        val base = if (streamingLast?.streaming == true) s.entries.dropLast(1) else s.entries
        val reply = ConversationEntry.Reply(
            streamingLast?.takeIf { it.streaming }?.id ?: next++, text, outcome.status, outcome.report, false,
            navigation = outcome.executions.lastNotNullOrNull { navigationShown(it.result) },
            failure = outcome.failure,
            seen = outcome.executions.filter { it.onlyLooked && (it.result.shown != null || text.isNotBlank()) }.map { it.result.message }.toSet(),
        )
        val instead = outcome.answer?.instead.orEmpty()
        val cards = outcome.executions.filter { it.result.resultId !in instead }.mapNotNull { shown(it.result) } +
                outcome.answer?.cards.orEmpty().map { ShownCard("", it, verified = true, unverifiedReason = null, choosable = false) }
        // One about the same thing is out of date, in this turn as well.
        val kept = cards.filterIndexed { i, c -> c.card.about == null || cards.drop(i + 1).none { it.card.about == c.card.about } }
        val current = kept.mapNotNull { it.card.about }.toSet()
        val entries = base.filterNot { it is ConversationEntry.Shown && it.shown.card.about in current } + reply +
                kept.map { ConversationEntry.Shown(next++, it) }
        return bounded(
            select(
                s.copy(
                    entries = entries,
                    nextId = next,
                    busy = false,
                    clarification = outcome.clarification?.let { ClarificationUi(it.question, it.candidates, it.onPhone) },
                    failure = outcome.failure,
                ),
                selection,
            )
        )
    }

    /** [card] in the place of an older one about the same thing. Without one here it is no news. */
    fun renewed(s: TalkUiState, card: Card): TalkUiState = s.copy(
        entries = s.entries.map { e ->
            if (e is ConversationEntry.Shown && e.shown.card.about == card.about) e.copy(shown = e.shown.copy(card = card)) else e
        },
    )

    /** Marks the selected row (if it is an item shown here) and clears the others. */
    fun select(s: TalkUiState, selection: Selection?): TalkUiState {
        val item = selection as? Selection.Item
        return s.copy(
            entries = s.entries.map { e ->
                if (e !is ConversationEntry.Shown) e
                else e.copy(shown = e.shown.copy(chosen = item?.takeIf { it.resultId == e.shown.resultId }?.itemId))
            },
        )
    }

    fun confirmation(s: TalkUiState, c: ConfirmationUi?): TalkUiState = s.copy(
        confirmation = c, notice = s.notice.takeUnless { it == TalkNotice.CONFIRMATION_PENDING },
    )

    /** End: the conversation's transient context is gone. */
    fun ended(s: TalkUiState): TalkUiState =
        s.copy(
            entries = emptyList(), clarification = null, confirmation = null, busy = false,
            notice = null, hiddenEarlier = 0, failure = null,
        )

    fun stopped(s: TalkUiState): TalkUiState = confirmation(s, null).copy(busy = false)

    /** `:assistant`'s typed `shown` fact of a navigate result; `UNSPECIFIED` and anything else are null. */
    fun navigationShown(r: ToolResult): NavigationShown? {
        if (r.tool != "navigate") return null
        val wire = (r.facts["shown"] as? JsonPrimitive)?.content ?: return null
        return NavigationShown.entries.firstOrNull { it.name.equals(wire, ignoreCase = true) }
            ?.takeIf { it != NavigationShown.UNSPECIFIED }
    }

    private val ToolExecution.onlyLooked: Boolean
        get() = result.status == ResultStatus.OK && result.verified && definition?.changed(result) == false

    private inline fun <T, R : Any> List<T>.lastNotNullOrNull(f: (T) -> R?): R? = asReversed().firstNotNullOfOrNull(f)

    private fun shown(r: ToolResult): ShownCard? =
        r.shown?.let { ShownCard(r.resultId, it, r.verified, r.unverifiedReason, choosable = r.selectable) }
}

/**
 * [ConfirmationPort] as a question in Talk: [confirm] publishes the request through [onChange] and waits for [answer]. No answer
 * within [timeoutMs] is a timeout, which the gate also treats as no; the time starts again when the person comes back to the
 * question ([seen]) or changes its message. Closing Talk or losing sight of it is no answer. Stop and End cancel the waiting call,
 * which takes the question away.
 *
 * @param lost where it was asked it can't be answered now: that phone is locked. A question ends when this becomes so.
 */
class UiConfirmationPort(
    private val timeoutMs: Long = 60_000,
    private val lost: () -> Boolean = { false },
    private val onChange: (ConfirmationUi?) -> Unit,
) : ConfirmationPort {
    private class Waiting(val id: Long, val request: ConfirmationRequest) {
        val answer = CompletableDeferred<ConfirmationAnswer>()
        val seen = MutableStateFlow(0)

        fun ui() = ConfirmationUi(
            id, request.kind, request.whatWillHappen, request.tool, request.draft?.let { DraftUi(it.name, it.how, it.words.value) },
            goes = request.countdown?.running?.value == true,
        )
    }

    private var ids = 0L
    private var pending: Waiting? = null

    override suspend fun confirm(request: ConfirmationRequest): ConfirmationAnswer = coroutineScope {
        val waiting = Waiting(++ids, request)
        pending = waiting
        onChange(waiting.ui())
        val limit = launch {
            val touched = request.draft?.let { d -> combine(waiting.seen, d.words) { seen, words -> seen to words } } ?: waiting.seen
            touched.collectLatest {
                delay(timeoutMs)
                waiting.answer.complete(ConfirmationAnswer.TIMED_OUT)
            }
        }
        val words = request.draft?.let { d -> launch { d.words.collect { onChange(waiting.ui()) } } }
        val held = request.countdown?.let { c -> launch { c.running.collect { onChange(waiting.ui()) } } }
        val lock = if (lost()) null else launch {
            while (!lost()) delay(LOOK_MS)
            waiting.answer.complete(ConfirmationAnswer.LOCKED)
        }
        try {
            waiting.answer.await()
        } finally {
            listOfNotNull(limit, words, held, lock).forEach { it.cancel() }
            if (pending === waiting) {
                pending = null
                onChange(null)
            }
        }
    }

    /** The person came back to the question that waits. */
    fun seen() {
        pending?.seen?.update { it + 1 }
    }

    fun hold(id: Long) {
        pending?.takeIf { it.id == id }?.request?.countdown?.hold()
    }

    fun typed(id: Long, text: String) {
        pending?.takeIf { it.id == id }?.request?.draft?.typed(text)
    }

    /** The person's answer. Anything but an explicit yes is a no. [text]: the message as they saw it when they pressed. */
    fun answer(id: Long, approved: Boolean, text: String? = null) {
        val p = pending?.takeIf { it.id == id } ?: return
        p.answer.complete(if (approved) ConfirmationAnswer.APPROVED.copy(text = text) else ConfirmationAnswer.DECLINED)
    }

    /** Stop and End: No to the question on the screen, whoever asks it. A turn is over by them anyway, but not what no turn does. */
    fun decline() {
        pending?.answer?.complete(ConfirmationAnswer.DECLINED)
    }

    private companion object {
        const val LOOK_MS = 1_000L
    }
}
