// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tool

import dev.quantumbagel.autobahn.core.screen.PaneContent
import kotlinx.serialization.json.JsonElement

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
 * @param fields typed values. Field names listed in [untrusted] hold text from outside Autobahn (a web page, an app,
 *   a places directory); the provider only ever sees them inside a delimited data envelope.
 * @param placeAs what a pane would show for this item, when it can be placed on the screen.
 * @param appContentOf the package whose screen this item was read from; its untrusted fields are withheld from a
 *   provider unless that app's screen-sharing grant is on.
 */
data class ResultItem(
    val id: String,
    val kind: String,
    val fields: Map<String, JsonElement>,
    val untrusted: Set<String> = emptySet(),
    val placeAs: PaneContent? = null,
    val appContentOf: String? = null,
)

/** Where a result came from. The URL is a link, never fetched by Autobahn on the model's say-so. */
data class SourceLink(val url: String, val title: String? = null)

/**
 * What a tool returns. Everything here is produced by code from what was observed; [message] contains no text from
 * outside Autobahn, so it is safe to show and to send to a provider as is.
 *
 * @param facts trusted structured values (ids, counts, enum words, times, revisions).
 * @param dataFacts structured values that contain outside text; delimited as data like untrusted item fields.
 * @param verified false when the outcome could not be observed (for example navigation handed to another app);
 *   [unverifiedReason] then says why. Items of an unverified result never become the selection silently.
 * @param selectable whether the items form a result set that "that one" and "the second one" can refer to.
 * @param select the item (by id) this result picked, for tools that choose ("which closes later").
 * @param pickable whether "that one" and "the second one" may mean its items: what was confirmed, unless a tool says that
 *   its items are only the person's own words.
 * @param clarification candidates when [status] is [ResultStatus.NEEDS_CLARIFICATION].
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
)

/** One option offered when the assistant asks which thing was meant. [label] may be outside text; shown to the user. */
data class Candidate(val ref: String, val label: String)
