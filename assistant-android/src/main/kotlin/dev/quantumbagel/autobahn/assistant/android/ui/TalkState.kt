// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ui

import dev.quantumbagel.autobahn.assistant.android.audio.AudioProblem
import dev.quantumbagel.autobahn.assistant.android.audio.RecognitionMode
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.ConfirmationPort
import dev.quantumbagel.autobahn.assistant.port.ConfirmationRequest
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.assistant.port.PlaybackChange
import dev.quantumbagel.autobahn.assistant.provider.InputMode
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.select.Selection
import dev.quantumbagel.autobahn.assistant.session.TurnFailure
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.tool.Candidate
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.voice.MicState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/** Whether Talk can be used at all. */
enum class TalkAvailability {
    /** The assistant is switched off in settings: nothing assistant-related runs. */
    OFF,

    /** On, but no provider endpoint, model and key yet. */
    NEEDS_PROVIDER,
    READY,
}

enum class ResultKind { PLACES, WEB, MEDIA, APPS, OTHER }

data class ResultRow(
    val itemId: String,
    val title: String,
    val detail: String?,
    val sourceUrl: String?,
    val selected: Boolean,
)

/** One structured result as a tappable list. [verified] false shows an explicit "could not be verified" marker. */
data class ResultGroup(
    val resultId: String,
    val tool: String,
    val kind: ResultKind,
    val retrievedAtMs: Long,
    val verified: Boolean,
    val unverifiedReason: String?,
    val rows: List<ResultRow>,
    val service: String?,
    /** Media search only: what the before/after playback observations can say; `UNVERIFIED` when either was unknown. */
    val playback: PlaybackChange? = null,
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
    ) : ConversationEntry

    data class Results(override val id: Long, val group: ResultGroup) : ConversationEntry
}

/** [tool] is what asks: a workflow is saved and forgotten under kinds that other tools use for other things. */
data class ConfirmationUi(
    val id: Long, val kind: ConsequenceKind, val whatWillHappen: String, val tool: String = "",
)

data class ClarificationUi(val question: String, val candidates: List<Candidate>)

enum class TalkNotice {
    ASSISTANT_OFF,
    NEEDS_PROVIDER,
    SELECTION_REFUSED,

    /** Talk was pressed while a confirmation waits: it is not cancelled by Talk; answer it, or Stop declines it. */
    CONFIRMATION_PENDING,
    LIVE_SETUP,
    LIVE_CONNECTION,

    /** Google did not answer at all: Talk listens with Android's recognizer for now. */
    LIVE_UNREACHABLE,

    /** The connection dropped and is being made again; the conversation goes on. */
    LIVE_RECONNECTING,

    /** It is back, but what was being said is lost. */
    LIVE_RESUMED,
    LIVE_AUDIO,

    /** Nothing was said while the microphone was open, whoever listened. */
    LIVE_NO_SPEECH,
    LIVE_TIMED_OUT,
    WORKFLOW_NOT_SENT;

    /** About one attempt: over with the next request or the next time the microphone opens. */
    internal val passing: Boolean
        get() = when (this) {
            SELECTION_REFUSED, CONFIRMATION_PENDING, LIVE_CONNECTION, LIVE_RESUMED, LIVE_AUDIO, LIVE_NO_SPEECH,
            LIVE_TIMED_OUT -> true

            else -> false
        }
}

data class TalkUiState(
    val availability: TalkAvailability = TalkAvailability.OFF,
    val mic: MicState = MicState.OFF,
    val micProblem: AudioProblem? = null,
    val recognition: RecognitionMode = RecognitionMode.UNAVAILABLE,
    val busy: Boolean = false,
    val entries: List<ConversationEntry> = emptyList(),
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
    /** A streaming voice service hears Talk, not Android's recognizer: Gemini Live, or with [duplex] the duplex service. */
    val geminiLive: Boolean = false,
    /** The task agent can keep working between Live voice turns. */
    val agentWorking: Boolean = false,
    /** Only with [geminiLive]: the microphone stays open during replies and tasks, and questions are answered by touch alone. */
    val duplex: Boolean = false,
    /** Steps in the workflow being recorded, 0 before the first; null when none is. It says nothing about the microphone. */
    val recordedSteps: Int? = null,
) {
    val selection: Pair<String, String>?
        get() = entries.asSequence().filterIsInstance<ConversationEntry.Results>()
            .flatMap { e -> e.group.rows.filter { it.selected }.map { e.group.resultId to it.itemId } }.firstOrNull()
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
     * cancelled, a spoken reply stops, capture is released, the conversation stays for the next time Talk opens.
     */
    data object Close : TalkIntent

    /**
     * Talk closed by itself, because what was asked is done. As [Close], but nobody stopped anything: the last request can
     * still be saved as a workflow, and a recording goes on.
     */
    data object Rest : TalkIntent

    data class Send(val text: String) : TalkIntent

    data class TapResult(val resultId: String, val itemId: String) : TalkIntent

    data class Answer(val confirmationId: Long, val approved: Boolean) : TalkIntent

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

    /** Final voice captions only. The task owns its turn state and any trailing reply being streamed. */
    fun liveTranscript(s: TalkUiState, input: String, output: String): TalkUiState {
        if (input.isBlank() && output.isBlank()) return s
        val entries = s.entries.toMutableList()
        // replyDelta and turnFinished both identify the task stream by its position, not its id.
        val last = entries.lastOrNull()
        var at = if (last is ConversationEntry.Reply && last.streaming) entries.lastIndex else entries.size
        var next = s.nextId
        if (input.isNotBlank()) entries.add(at++, ConversationEntry.You(next++, input.trim(), InputMode.SPEECH))
        if (output.isNotBlank()) {
            entries.add(at, ConversationEntry.Reply(next++, output.trim(), null, emptyList(), streaming = false))
        }
        return bounded(s.copy(entries = entries, nextId = next))
    }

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
        )
        val groups = outcome.executions.mapNotNull { e -> group(e.result) }
            .map { ConversationEntry.Results(next++, it) }
        val entries = base + reply + groups
        return bounded(
            select(
                s.copy(
                    entries = entries,
                    nextId = next,
                    busy = false,
                    clarification = outcome.clarification?.let { ClarificationUi(it.question, it.candidates) },
                    failure = outcome.failure,
                ),
                selection,
            )
        )
    }

    /** Marks the selected row (if it is an item shown here) and clears the others. */
    fun select(s: TalkUiState, selection: Selection?): TalkUiState {
        val item = selection as? Selection.Item
        return s.copy(
            entries = s.entries.map { e ->
                if (e !is ConversationEntry.Results) e else e.copy(
                    group = e.group.copy(
                        rows = e.group.rows.map { r ->
                            r.copy(selected = item != null && item.resultId == e.group.resultId && item.itemId == r.itemId)
                        },
                    ),
                )
            },
        )
    }

    fun confirmation(s: TalkUiState, c: ConfirmationUi?): TalkUiState = s.copy(
        confirmation = c, notice = s.notice.takeUnless { it == TalkNotice.CONFIRMATION_PENDING },
    )

    /** End: the conversation's transient context is gone. */
    fun ended(s: TalkUiState): TalkUiState =
        s.copy(
            entries = emptyList(), clarification = null, confirmation = null, busy = false, agentWorking = false,
            notice = null, hiddenEarlier = 0,
        )

    fun stopped(s: TalkUiState): TalkUiState = confirmation(s, null).copy(busy = false, agentWorking = false)

    /** `:assistant`'s typed `shown` fact of a navigate result; `UNSPECIFIED` and anything else are null. */
    fun navigationShown(r: ToolResult): NavigationShown? {
        if (r.tool != "navigate") return null
        val wire = (r.facts["shown"] as? JsonPrimitive)?.content ?: return null
        return NavigationShown.entries.firstOrNull { it.name.equals(wire, ignoreCase = true) }
            ?.takeIf { it != NavigationShown.UNSPECIFIED }
    }

    /**
     * A media search's `playback_change` fact. Anything missing or unreadable is `UNVERIFIED`: the UI must never say
     * "unchanged" without two real observations.
     */
    fun playbackChange(r: ToolResult): PlaybackChange {
        val wire = (r.facts["playback_change"] as? JsonPrimitive)?.content
        return PlaybackChange.entries.firstOrNull { it.name.equals(wire, ignoreCase = true) }
            ?: PlaybackChange.UNVERIFIED
    }

    private inline fun <T, R : Any> List<T>.lastNotNullOrNull(f: (T) -> R?): R? = asReversed().firstNotNullOfOrNull(f)

    fun group(r: ToolResult): ResultGroup? {
        if (!r.selectable || r.items.isEmpty()) return null
        val kind = when (r.tool) {
            "places_search" -> ResultKind.PLACES
            "web_search" -> ResultKind.WEB
            "media_search" -> ResultKind.MEDIA
            "installed_apps" -> ResultKind.APPS
            else -> ResultKind.OTHER
        }
        return ResultGroup(
            r.resultId, r.tool, kind, r.retrievedAtMs, r.verified, r.unverifiedReason,
            r.items.map { row(it, kind, r) }, (r.dataFacts["service"] as? JsonPrimitive)?.content,
            playback = if (kind == ResultKind.MEDIA) playbackChange(r) else null,
        )
    }

    private fun field(item: ResultItem, name: String): String? =
        (item.fields[name] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

    private fun row(item: ResultItem, kind: ResultKind, r: ToolResult): ResultRow {
        val detail = when (kind) {
            ResultKind.PLACES -> listOfNotNull(
                field(item, "address"),
                field(item, "closes_at")?.let { c -> field(item, "opens_at")?.let { o -> "$o-$c" } ?: c },
                field(item, "open_on_day")?.takeIf { it == "unknown" }?.let { "hours unknown" },
            ).joinToString(" \u00b7 ").ifEmpty { null }

            ResultKind.WEB -> field(item, "snippet")
            ResultKind.MEDIA -> listOfNotNull(field(item, "artist"), field(item, "media_kind")).joinToString(" \u00b7 ")
                .ifEmpty { null }

            ResultKind.APPS -> (item.fields["can_do"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }
                ?.joinToString(", ")?.replace('_', ' ')

            ResultKind.OTHER -> null
        }
        val source = field(item, "source") ?: field(item, "url")
        ?: r.sources.firstOrNull { s -> s.title == ReferenceResolver.label(item) }?.url
        return ResultRow(item.id, ReferenceResolver.label(item), detail, source, false)
    }
}

/**
 * [ConfirmationPort] as a dialog: [confirm] publishes the request through [onChange] and waits for [answer].
 * Dismissing (back, outside tap) is "No"; no answer within [timeoutMs] is a timeout, which the gate also treats as no.
 * Stop and End cancel the waiting call, which closes the dialog.
 */
class UiConfirmationPort(
    private val timeoutMs: Long = 60_000,
    private val onChange: (ConfirmationUi?) -> Unit,
) : ConfirmationPort {
    private var ids = 0L
    private var pending: Pair<ConfirmationUi, CompletableDeferred<ConfirmationAnswer>>? = null

    val showing: ConfirmationUi? get() = pending?.first

    override suspend fun confirm(request: ConfirmationRequest): ConfirmationAnswer {
        val deferred = CompletableDeferred<ConfirmationAnswer>()
        val ui = ConfirmationUi(++ids, request.kind, request.whatWillHappen, request.tool)
        pending?.second?.complete(ConfirmationAnswer.DECLINED)
        pending = ui to deferred
        onChange(ui)
        try {
            return withTimeoutOrNull(timeoutMs) { deferred.await() } ?: ConfirmationAnswer.TIMED_OUT
        } finally {
            if (pending?.first?.id == ui.id) {
                pending = null
                onChange(null)
            }
        }
    }

    /** A question that can no longer be seen (Talk closed or off screen) is answered No at once. */
    fun declinePending() {
        pending?.second?.complete(ConfirmationAnswer.DECLINED)
    }

    /** The person's answer. Anything but an explicit yes is a no. */
    fun answer(id: Long, approved: Boolean) {
        val p = pending ?: return
        if (p.first.id != id) return
        p.second.complete(if (approved) ConfirmationAnswer.APPROVED else ConfirmationAnswer.DECLINED)
    }
}
