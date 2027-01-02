// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tool

import dev.quantumbagel.autobahn.assistant.port.Picture
import dev.quantumbagel.autobahn.assistant.port.PlaybackRequest
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.core.screen.PaneContent
import kotlinx.serialization.json.JsonElement
import java.security.MessageDigest

/** How a tool call ended. Every value is something the user can be told plainly. */
enum class ResultStatus {
    /** Done, and what was asked for was observed. */
    OK,

    /** Done, nothing matched. */
    EMPTY,

    /** Some parts were observed to succeed and others did not; the result says which. */
    PARTIAL,

    /** The thing cannot be done this way on this device (for example a catalog a third party cannot search). */
    UNSUPPORTED,

    /** The owning module refused (an edit rejected by `:core`, a rule rejected by `:vehicle`). */
    REJECTED,

    /** The person said no to the confirmation. Nothing happened. */
    DECLINED,

    /** A reference could not be resolved without guessing; the session asks. */
    NEEDS_CLARIFICATION,

    /** The app permission for this was not granted. */
    NOT_PERMITTED,

    /** Not while driving (or while the car's state is unknown). */
    RESTRICTED_WHILE_DRIVING,

    /** The capability is switched off or missing on this device. */
    UNAVAILABLE,

    /** Stopped part way by Stop, End, disconnect, takeover or a policy change. */
    CANCELLED,

    /** The same change already completed in this task; it was not repeated. */
    DUPLICATE,

    /** Malformed arguments or an unexpected failure. */
    ERROR,
    ;

    val succeeded: Boolean get() = this == OK || this == EMPTY
}

/**
 * One item of a structured result. [id] is stable: the same thing found twice has the same id (a place id, a catalog
 * id, a pane id, a hash of a URL), so references survive a repeated search.
 *
 * @param fields typed values. A provider sees those the tool declares: [Tool.ownFields] as they are, and
 *   [Tool.outsideFields] only inside a delimited data envelope.
 * @param placeAs what a pane would show for this item, when it can be placed on the screen.
 * @param appContentOf the package whose screen this item was read from; its outside fields are withheld from a
 *   provider unless that app's screen-sharing grant is on.
 */
data class ResultItem(
    val id: String,
    val kind: String,
    val fields: Map<String, JsonElement>,
    val placeAs: PaneContent? = null,
    val appContentOf: String? = null,
) {
    /** What a provider calls it: an [id] that an app made up can say anything. */
    val ref: String get() = plainId(id)
}

/** [raw] where it is a plain token, else a stable hash of it, so that an id from outside carries no words. */
fun plainId(raw: String): String = if (PLAIN_ID.matches(raw)) raw else "id-" + sha(raw)

private val PLAIN_ID = Regex("[A-Za-z0-9._:-]{1,128}")

internal fun sha(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(6).joinToString("") { "%02x".format(it) }

/** [steps] in [app] (its package) that worked, and what was so in the end. Only code sees it. */
data class WayTaken(val app: String, val steps: List<String>, val then: String?)

/** Where a result came from. The URL is a link, never fetched by Autobahn on the model's say-so. */
data class SourceLink(val url: String, val title: String? = null)

/**
 * What a tool returns. Everything here is produced by code from what was observed. [message] is a sentence of Autobahn's
 * own for the person.
 *
 * @param outsideWords [message] or [unverifiedReason] also has words from outside Autobahn in it, such as an app's name or
 *   why an edit did not fit the car's display. A provider then gets both as data.
 * @param facts structured values (ids, counts, enum words, times, revisions), disclosed by name like item fields.
 * @param dataFacts structured values that contain outside text; always delimited as data.
 * @param verified false when the outcome could not be observed (for example navigation handed to another app);
 *   [unverifiedReason] then says why. Items of an unverified result never become the selection silently.
 * @param selectable whether the items form a result set that "that one" and "the second one" can refer to.
 * @param select the item (by id) this result picked, for tools that choose ("which closes later").
 * @param pickable whether "that one" and "the second one" may mean its items: what was confirmed, unless a tool says that
 *   its items are only the person's own words.
 * @param clarification candidates when [status] is [ResultStatus.NEEDS_CLARIFICATION].
 * @param undo what a tool that [TakesBack] calls the change it made. Only code sees it.
 * @param gone the results whose change this one took back: their cards say what is no longer so.
 * @param question a question of Autobahn's own to end with, said after [message]: "Next, reply or stop?" It stands by itself because
 *   the microphone opens for its answer, and never for a question that somebody else wrote and [message] quotes.
 * @param card what the person sees of it, beside the reply. Never sent to a provider.
 * @param way the steps in an app that led where they should, if they can be taken again without asking anything.
 * @param picture what an app showed. The provider gets it for the rest of the turn at most, and nothing keeps it.
 */
data class ToolResult(
    val resultId: String,
    val tool: String,
    val status: ResultStatus,
    val message: String,
    val retrievedAtMs: Long,
    val verified: Boolean,
    val unverifiedReason: String? = null,
    val items: List<ResultItem> = emptyList(),
    val facts: Map<String, JsonElement> = emptyMap(),
    val dataFacts: Map<String, JsonElement> = emptyMap(),
    val sources: List<SourceLink> = emptyList(),
    val selectable: Boolean = false,
    val select: String? = null,
    val clarification: List<Candidate> = emptyList(),
    val pickable: Boolean = verified,
    val outsideWords: Boolean = true,
    val card: Card? = null,
    val undo: String? = null,
    val gone: Set<String> = emptySet(),
    val question: String? = null,
    val picture: Picture? = null,
    val way: WayTaken? = null,
    /** In-memory receipt for spoken Undo. Never sent to a provider. */
    internal val playback: PlaybackRequest? = null,
) {
    /**
     * What there is to show: [card], else the names of what can be chosen. An empty list is nothing to look at, and where the
     * person is asked which one, [clarification] is what they see.
     */
    val shown: Card?
        get() {
            if (clarification.isNotEmpty()) return null
            val it = card ?: if (!selectable) null else Card("Results", Card.Rows(items.map { i -> Row(ReferenceResolver.label(i), id = i.id) }))
            return it?.takeUnless { c -> (c.shape as? Card.Rows)?.rows?.isEmpty() == true }
        }
}

/**
 * One option offered when the assistant asks which thing was meant. [label] may be outside text; shown to the user. [detail] tells
 * it from another of the same name (whose number, which address), on the screen only.
 */
data class Candidate(val ref: String, val label: String, val detail: String? = null)
