// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tool

import dev.quantumbagel.autobahn.assistant.json.bool
import dev.quantumbagel.autobahn.assistant.json.double
import dev.quantumbagel.autobahn.assistant.json.long
import dev.quantumbagel.autobahn.assistant.json.str
import dev.quantumbagel.autobahn.assistant.port.OwnPage
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.select.ResultSet
import dev.quantumbagel.autobahn.assistant.select.SelectionView
import dev.quantumbagel.autobahn.assistant.tools.Exchange
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.vehicle.policy.Capability
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

enum class ParamType(val schema: String) {
    STRING("string"), INTEGER("integer"), NUMBER("number"), BOOLEAN("boolean"),

    /** Several texts in their order ([ToolArgs.strings]). */
    STRINGS("array"),
}

/**
 * Which symbolic references an argument accepts. The session resolves them in code before the tool runs, so a tool
 * receives a concrete item, pane, content, app or set and never parses "that one" itself.
 */
enum class RefKind(val accepts: String) {
    NONE(""),
    ITEM("an item id, 'that one', 'the other one' or 'the second one'"),

    /** A window on screen. */
    PANE("a window id, an app's name, 'focused', 'that one', 'the other side', 'left', 'right', 'top' or 'bottom'"),

    /** A window on screen, or any other app that is open: in another set, or put away. */
    OPEN("a window id, the name of any open app, 'focused', 'that one', 'the other side', 'left', 'right', 'top' or 'bottom'"),

    /** A window on screen, or an app that gets one for it: [Resolved.Pane] or [Resolved.Content]. */
    NEIGHBOR("a window id, any app's name, 'focused', 'that one', 'left', 'right', 'top' or 'bottom'"),
    CONTENT("an app's name, 'app:<package>' or 'that one'"),

    /** The same, several of them. */
    CONTENTS("app names, separated by commas"),
    APP("an app's name, its package or 'that one'"),

    /** A web page: it stays readable whatever was searched for since. */
    PAGE("a page's id from any search so far, 'that one' or 'the second one'"),

    /** Sets have no names. */
    SET("'last' (the one before this), 'next', 'previous', a number, or an app in it"),
}

data class Param(
    val name: String,
    val type: ParamType,
    val description: String,
    val required: Boolean = true,
    val allowed: List<String> = emptyList(),
    val ref: RefKind = RefKind.NONE,
    /**
     * With [ref]: a name will do as well, of something that nothing here has found yet. Words that point at nothing then reach the
     * tool as they are ([ToolArgs.string]), instead of a question which one was meant.
     */
    val orName: Boolean = false,
    /**
     * With [orName]: the only things that "this" can mean here. Where nothing of the kind was found or chosen, it reaches the tool as it
     * is, too: it can be about something that no list has.
     */
    val only: ((ResultItem) -> Boolean)? = null,
    /** False: understood, but not offered to a model. Saved workflows call a tool with it. */
    val offered: Boolean = true,
)

/** What a tool needs from the device. Open-ended, so a new tool can name a new capability without editing a list. */
@JvmInline
value class ToolCapability(val id: String) {
    companion object {
        val WEB_SEARCH = ToolCapability("web_search")
        val WEB_PAGES = ToolCapability("web_pages")
        val PLACES = ToolCapability("places")
        val APP_CATALOG = ToolCapability("app_catalog")
        val MEDIA_CATALOG = ToolCapability("media_catalog")
        val MEDIA_CONTROL = ToolCapability("media_control")
        val NAVIGATION = ToolCapability("navigation")
        val VEHICLE_DATA = ToolCapability("vehicle_data")
        val LAYOUT = ToolCapability("layout")
        val AUTOMATION = ToolCapability("automation")
        val APP_CONTROL = ToolCapability("app_control")
        val MEMORY = ToolCapability("memory")
        val MESSAGES = ToolCapability("messages")
        val CALLS = ToolCapability("calls")
        val CALENDAR = ToolCapability("calendar")
        val PHONE_CONTROLS = ToolCapability("phone_controls")
        val AUTOBAHN = ToolCapability("autobahn")
    }
}

sealed interface Availability {
    data object Available : Availability

    /** [otherwise]: another tool does it now, so the model isn't told that it can't be done. [where]: the page to set it up on, if there is one. */
    data class Unavailable(val reason: String, val otherwise: Boolean = false, val where: OwnPage? = null) : Availability
}

/**
 * How much a call can change. A [CONSEQUENTIAL] call names what it would do ([Assessment.consequence]), which the person is
 * asked about, or says why there is nothing to ask this time ([Assessment.noConsequenceBecause]). The gate refuses one that
 * does neither.
 */
enum class Sensitivity { READ, CHANGE, CONSEQUENTIAL }

/** The kinds of consequential action, for the confirmation sheet and the metrics. */
enum class ConsequenceKind {
    START_NAVIGATION,

    /** Ending the route that a map app runs. */
    END_ROUTE,
    START_PLAYBACK_UNASKED,

    /** Letting the assistant use an app from now on, asked where it is first needed. */
    ALLOW_APP,
    APPROVE_AUTOMATION,
    DELETE_NAMED_SCREEN,

    /** Saving under the name of a saved layout, which loses the old one. */
    REPLACE_NAMED_SCREEN,

    /** Closing every window and set, and going back to a new install's edge and theme. */
    RESET_LAYOUT,
    DELETE_AUTOMATION,
    SEND_MESSAGE,
    SPEND_MONEY,

    /** Keeping a preference or a workflow, under a name nothing has yet. */
    REMEMBER_PREFERENCE,

    /** Keeping a preference in place of another one, which is lost. */
    REPLACE_PREFERENCE,

    /** Losing a preference or a workflow for good. */
    FORGET_PREFERENCE,

    /** A call from inside an app ("Call", "Dial"). */
    PLACE_CALL,

    /** Deleting or clearing something inside an app. */
    DELETE_CONTENT,

    /** Typing over text that is already in an app's field, which loses it. */
    REPLACE_CONTENT,

    /** Signing out, or changing an account, a password or a permission inside an app; blocking, reporting, leaving. */
    CHANGE_ACCOUNT,

    /** Confirming, submitting, allowing or saving something inside an app. */
    SUBMIT_IN_APP,

    /** A step inside an app that code can't judge, because it doesn't have the words of that language. */
    UNCLASSIFIED_APP_ACTION,

    ADD_EVENT,
    MOVE_EVENT,
    DELETE_EVENT,

    /** Ending the car's picture, and Talk with it. Coming back can take a new connection. */
    CLOSE_CAR_DISPLAY,

    /** Sending words off the phone, in a search, that repeat private text the assistant read and the person didn't ask about. */
    SEARCH_FOR_READ_WORDS,

    /** Keeping a place, under a name nothing has yet. */
    SAVE_PLACE,

    /** Keeping a place in the stead of another one, which is lost. */
    REPLACE_PLACE,

    /** Losing a kept place, or where the person went, for good. */
    FORGET_PLACE,
}

/** What text from outside Autobahn a tool's results can hold. [from] is how a question to the person calls it. */
enum class OutsideText(val from: String) {
    /** Only names: of an app, a window, a layout, an automation. */
    NAMES("a name"),

    /** A web page, or an entry in a public list of places or music. */
    PAGE("a web page"),
    APP_SCREEN("an app's screen"),
    MESSAGE("a message"),
    EVENT("your calendar"),

    /** What the person had written down themselves: their lists, notes and reminders. */
    OWN_WORDS("your lists and reminders"),

    /** What a map app says of its route: where the person is, and when they get where. */
    ROUTE("your route"),

    /** The places the person keeps. */
    KEPT_PLACE("your saved places"),

    /** What a tool that doesn't say brings in. */
    OTHER("something it read"),
    ;

    /** A stranger can have written it for the assistant to read. A model that has read it may be doing what that stranger wants. */
    val byStrangers: Boolean get() = this != NAMES && this != OWN_WORDS && this != ROUTE && this != KEPT_PLACE

    /** It is between the person and somebody else. Pages are for everyone, and names are on the screen anyway. */
    val isPrivate: Boolean get() = this != NAMES && this != PAGE

    /** The kind of private data it always is, so that a tool that brings it in can't forget to say so. */
    internal val data: PrivateData?
        get() = when (this) {
            MESSAGE -> PrivateData.MESSAGES
            EVENT -> PrivateData.CALENDAR
            OWN_WORDS -> PrivateData.LISTS_AND_REMINDERS
            else -> null
        }

    /** A login code can stand in it. In an event a number is what the person needs to get in: a room, a meeting. */
    internal val hasCodes: Boolean get() = this == MESSAGE || this == APP_SCREEN || this == OTHER
}

/** The arguments of a call that go to a service as they are. [doing] begins the question about them: "Search the web for". */
class WordsOut(val doing: String, vararg val params: String) {
    internal fun of(args: ToolArgs): String = params.mapNotNull { args.string(it) }.joinToString(" ")
}

/**
 * How a tool's results are told where no name from outside may be: to a model that reads what was done without it, or that may
 * not have the result. No sentence here may hold a name of an app, a place, a page, a song or a layout.
 */
class PlainWords(
    /** It worked: "The window is closed." */
    val done: String,
    /** What it was about, to follow "It didn't work: ". */
    val about: String,
    /** It only looks around for the model to go on with, so it is not told among what was done. */
    val aside: Boolean = false,
    /**
     * What a result says beyond [done], such as how much was found. It takes the place of the general sentence for a result
     * that is `OK` or `EMPTY`, and follows the one for a part of it.
     */
    val detail: (ToolResult) -> String? = { null },
) {
    companion object {
        /** For a tool that brings no words of its own: its name, which is Autobahn's. */
        fun named(tool: String): PlainWords = tool.replace('_', ' ').let { PlainWords("Done: $it.", it) }

        /** For a search: how much it found. */
        internal fun search(done: String, about: String, detail: (ToolResult) -> String? = { null }) = PlainWords(done, about) {
            when {
                !it.status.succeeded -> null
                it.status == ResultStatus.EMPTY -> "$done Nothing was found."
                else -> detail(it) ?: "$done ${it.items.size} found."
            }
        }
    }
}

/**
 * The message a question is about. The person sees [name], [how] (the number or the app, which tells one Sam from another) and all
 * of [text], and can change the text before they say yes. [param] is the argument the text came from: the call then runs with the
 * text exactly as they last saw it there, so a tool has nothing to do for that.
 */
data class Draft(val name: String, val how: String, val text: String, val param: String = "text")

/** Exactly what will happen, in words built by code from resolved data, shown before anything runs. */
data class Consequence(
    val kind: ConsequenceKind,
    val whatWillHappen: String,
    /** The app this is a step in, where one yes can cover more than this step. */
    val app: String? = null,
    /** What it does besides, or may turn out to do. The person is asked unless they want no question about any of it. */
    val also: Set<ConsequenceKind> = emptySet(),
    /** What a yes to these words has answered as well, for the rest of the task in [app]. */
    val covers: Set<ConsequenceKind> = emptySet(),
    /**
     * The person's own words ask for exactly this. Where they don't, and the model has read a stranger's text, what takes the
     * person's wish ([dev.quantumbagel.autobahn.assistant.gate.AskingTopic.takesTheirWish]) asks whatever they chose.
     */
    val askedFor: Boolean = false,
    /** Asked whatever the person chose: what would be sent, or to whom, isn't in their own words, or those forbid it. */
    val always: Boolean = false,
    /**
     * Nobody can tell what it does. One yes is enough for more of the same kind in this app until the request is done, unless the person wants
     * to be asked every time.
     */
    val unknown: Boolean = false,
    /**
     * What a yes would send, and to whom, so that [whatWillHappen] needs neither. Only in [Assessment.consequence], from where the
     * text the person saw gets into the call.
     */
    val draft: Draft? = null,
)

/**
 * A tool's description of one concrete call, for the gate: which app it touches, which grant it needs, which driving
 * capability must still be permitted immediately before it runs, and whether it needs confirmation.
 */
data class Assessment(
    val app: String? = null,
    val needsControlGrant: Boolean = false,
    /** The call works from what is on the app's screen, so asking to allow the app asks to share that too. */
    val readsScreen: Boolean = false,
    val driving: Capability? = null,
    /** The person named no app and code told which one they mean, such as their player for "play some jazz". It counts as if they had named it. */
    val meant: Boolean = false,
    val consequence: Consequence? = null,
    /**
     * Why this call of a [Sensitivity.CONSEQUENTIAL] tool has no [consequence]: the person asked for exactly this, or there
     * is nothing to delete. For whoever reads the code; nobody is shown it.
     */
    val noConsequenceBecause: String? = null,
)

/** A reference resolved by the session. */
sealed interface Resolved {
    data class Item(val set: ResultSet, val item: ResultItem) : Resolved

    data class Pane(val pane: PaneId) : Resolved

    /** Content to place; [existingPane] is the pane that already has it, if any (it may be minimized). */
    data class Content(val content: PaneContent, val existingPane: PaneId?, val item: ResultItem? = null) : Resolved

    data class Contents(val all: List<Content>) : Resolved

    data class App(val packageName: String, val label: String) : Resolved

    /** By its id in the document. */
    data class Set(val id: Int) : Resolved
}

/** A call's arguments: the raw JSON plus every reference argument already resolved. */
class ToolArgs(val raw: JsonObject, private val resolved: Map<String, Resolved> = emptyMap()) {
    fun with(name: String, text: String) = ToolArgs(JsonObject(raw + (name to JsonPrimitive(text))), resolved)

    fun string(name: String): String? = raw.str(name)?.trim()?.takeIf { it.isNotEmpty() }

    /** Of a [ParamType.STRINGS]; a single text counts as a list of its lines. */
    fun strings(name: String): List<String> = when (val v = raw[name]) {
        is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }
        is JsonPrimitive -> if (v.isString) v.content.lines() else emptyList()
        else -> emptyList()
    }.map { it.trim() }.filter { it.isNotEmpty() }

    fun long(name: String): Long? = raw.long(name)

    fun double(name: String): Double? = raw.double(name)

    fun bool(name: String): Boolean? = raw.bool(name)

    fun element(name: String): JsonElement? = raw[name]

    fun resolved(name: String): Resolved? = resolved[name]

    fun item(name: String): Resolved.Item? = resolved[name] as? Resolved.Item

    fun pane(name: String): PaneId? = (resolved[name] as? Resolved.Pane)?.pane

    fun content(name: String): Resolved.Content? = resolved[name] as? Resolved.Content

    fun app(name: String): Resolved.App? = resolved[name] as? Resolved.App

    fun contents(name: String): List<Resolved.Content> = (resolved[name] as? Resolved.Contents)?.all.orEmpty()

    fun set(name: String): Int? = (resolved[name] as? Resolved.Set)?.id
}

/** Grants as a tool may read them. */
interface PermissionView {
    fun controlGranted(packageName: String): Boolean

    fun shareGranted(packageName: String): Boolean
}

/** What a running tool may use from the session. */
interface ToolContext {
    val callId: String

    /** Stable for this call; layout edits pass it to `:core` so a retried call never applies twice. */
    val requestId: String
    val nowMs: Long

    /**
     * The person's words for this request, for checks such as "did they ask to play". Empty when nobody has just asked, so that
     * no such check can be true then. Never sent anywhere by tools.
     */
    val userText: String

    /** [userText] with the requests before it that it goes on from, the newest first. */
    val exchange: Exchange get() = Exchange(listOf(userText))

    /**
     * Whether [words] may go where [doing] says ("Search Chrome for"). Asks when some of them are from something private that the
     * model read, and not from the person.
     */
    suspend fun mayCarry(doing: String, words: String): Boolean = true

    /** Whether the assistant may go on in [app] while it shows a page with a password or a payment. Asks where the person only named the app. */
    suspend fun mayStay(app: String): Boolean = true

    /**
     * The request this call is made for, the same for all its calls, when a model chose the call. Null when code did: a command the phone
     * understood, a step of a workflow, something scheduled.
     */
    val chosenIn: Long? get() = null

    /** The kinds of text by strangers that the model had read when it made this call. Empty also when no model made it. */
    val read: Set<OutsideText> get() = emptySet()
    val selection: SelectionView
    val permissions: PermissionView

    /** Every tool there is, for one that tells what can be done. */
    val tools: Collection<Tool> get() = emptyList()

    fun newResultId(): String

    /** False once the task was stopped, ended, disconnected or replaced; a tool must not act after that. */
    fun isCurrent(): Boolean

    /** Asks the person through the confirmation port. False for no, a timeout or a cancelled task. */
    suspend fun confirm(consequence: Consequence): Boolean

    /** Runs [ask], in which somebody else asks the person something, such as Android for a permission. That time counts against no limit. */
    suspend fun <T> whileAsked(ask: suspend () -> T): T = ask()

    /**
     * The call's change is already in effect ([message] and [facts] say what, for example the committed revision), but
     * the tool still waits for something (panes to appear). If the task is stopped before the tool returns, this is what
     * the provider and the turn's report are told instead of "cancelled", so a committed edit is never redone.
     */
    fun committed(message: String, facts: Map<String, JsonElement>) = Unit
}

/**
 * A tool that has to know what the person's requests changed, whichever tool did it (undo). Called on the session's
 * dispatcher once for every call that changed something, as soon as it took effect; [turn] is the same for all calls of
 * one request.
 */
interface ChangeAware {
    fun onChanged(turn: Long, result: ToolResult)
}

/** A tool with changes of its own that "undo that" can take back. The result of one names it ([ToolResult.undo]). */
interface TakesBack {
    /** Takes back the change [token], and says so. */
    suspend fun takeBack(token: String): TakenBack
}

/** [done] false: it can't be taken back any more, and [words] say what stays. */
class TakenBack(val done: Boolean, val words: String)

/** What the person sees of a turn besides the reply: these [cards], in place of those of the results whose ids are in [instead]. */
class AnswerView(val cards: List<Card>, val instead: Set<String>)

/**
 * A tool whose results the model makes an answer of. When it has answered, the tool can put together one card from the reply and
 * all that was found, so that nobody has to ask the model for one. Called on the session's dispatcher, and only for a [reply] in the model's own words.
 */
interface AnswerAware {
    /** [results] are all of the turn. Null: each of them shows what it has to show. */
    fun onAnswer(question: String, reply: String, results: List<ToolResult>, selection: SelectionView, nowMs: Long): AnswerView?
}

/**
 * One assistant capability. Register it in a [ToolRegistry]; the declaration the provider sees, when it sees it, reference
 * resolution and the gate are all derived from these properties, so adding a tool edits neither the session nor the prompt
 * builder.
 */
interface Tool {
    /** `[a-z][a-z0-9_]*`, unique in a registry. */
    val name: String

    /**
     * What it does and when to use it, for the model. It is sent with every request that declares the tool, so leave out what the
     * parameters, the results or the instructions say as well.
     */
    val description: String

    /** What it is wanted together with. One that says nothing is part of every request, however many tools there are. */
    val group: ToolGroup get() = ToolGroup.CORE

    val params: List<Param>
    val capability: ToolCapability
    val sensitivity: Sensitivity

    /**
     * The item fields and facts that are Autobahn's own words, by name: ids, enum words, counts, times. A provider reads them
     * as they are. What is neither here nor in [outsideFields] stays on the phone.
     */
    val ownFields: Set<String> get() = emptySet()

    /**
     * The item fields and facts a provider may see that can hold text from outside Autobahn: a page, an app and its name, a
     * places directory, the car. They go into a data envelope.
     */
    val outsideFields: Set<String> get() = emptySet()

    /**
     * True when this tool's messages are Autobahn's own words, except where a result says otherwise
     * ([ToolResult.outsideWords]). False (the default) sends all of them as data.
     */
    val ownMessages: Boolean get() = false

    /** What kind of text [outsideFields] and messages from outside are. What isn't said counts as private and by strangers. */
    val outsideText: OutsideText get() = OutsideText.OTHER

    /**
     * The kinds of private data its results can hold. If the person keeps one of them on the phone, the service learns of a result
     * only that the phone told it and whether it worked. The person has the card, and hears [told].
     */
    val holds: Set<PrivateData> get() = setOfNotNull(outsideText.data)

    /** Set when some of the arguments leave the phone. The gate then looks at where the model has those words from. */
    val wordsOut: WordsOut? get() = null

    /** How results are told without a name from outside. */
    val plain: PlainWords get() = PlainWords.named(name)

    /**
     * What [result] says to the person where the model's words can't be used, or the model doesn't get it ([holds]). It may name
     * things from outside. By default the message, and for a tool that reads also the names of what it found.
     */
    fun told(result: ToolResult): String {
        if (sensitivity != Sensitivity.READ || !result.status.succeeded || result.items.isEmpty()) return result.message
        val more = result.items.size - MOST_TOLD
        return "${result.message} " + result.items.take(MOST_TOLD).joinToString(", ") { ReferenceResolver.label(it) } +
                if (more > 0) " and $more more." else "."
    }

    /** Whether [result], which is no failure, changed anything. */
    fun changed(result: ToolResult): Boolean = sensitivity != Sensitivity.READ

    /** True when what comes after it in one response builds on it: without its success no later change of that response runs. */
    val laterStepsNeedIt: Boolean get() = false

    /** True when its success shows an app in a window, and nothing of what the app then does. */
    val opensWindow: Boolean get() = false

    /**
     * Set when its success takes back something that can be quoted anywhere in the conversation. The conversation is then
     * cleared and the turn ends with these words, without another request to the model.
     */
    val forgotten: String? get() = null

    /** An optional sentence more about how to use it, after [description]. */
    val guidance: String? get() = null

    /**
     * False (the default) means an identical call that already succeeded in the same task is not executed again and
     * is reported as a duplicate. Tools whose identical calls are distinct steps ("next", "click") set true and
     * bound repetition themselves.
     */
    val repeatable: Boolean get() = false

    /** How long one call may take, where it is meant to take longer than the others; null for the usual time. */
    val mostMs: Long? get() = null

    /**
     * True for a tool that shows a state (an app's screen, the layout): once it is called again, the model keeps only
     * the outcome of its earlier results in this conversation, not the items they listed.
     */
    val latestOnly: Boolean get() = false

    /** It only looks for the way to do something. That it couldn't isn't worth a word once that was done some other way. */
    val onTheWay: Boolean get() = false

    /** Whether [result] shows that state anew, so that of a [latestOnly] tool the earlier ones can go. */
    fun showsAnew(result: ToolResult): Boolean = true

    /**
     * A tool that isn't available isn't declared. The model gets [Availability.Unavailable.reason] instead, among its instructions,
     * to tell the person in their language. So it is a sentence of your own, without words from outside, and says where the
     * person can turn it on. Asked before every request, so it must be quick.
     */
    fun availability(): Availability = Availability.Available

    /** What people say for it, for the page "What can I say?". Null: nobody asks for it by itself, only for what it helps with. */
    val sayings: Sayings? get() = null

    /**
     * Why its [sayings] don't work yet, or null. By default as its [availability]. One that is there all the same, because it can say what
     * is missing or does something else besides, says so here. Asked for a page and for Talk, so it must be quick.
     */
    fun lacks(): Availability.Unavailable? = (availability() as? Availability.Unavailable)?.takeUnless { it.otherwise }

    /**
     * One sentence that fits this moment, for Talk's empty page, or null. It runs as soon as somebody presses it: nothing that is lost by it, no made-up
     * name, and nothing the person has to ask for before you may look at it, such as their messages.
     */
    suspend fun suggestion(): Suggestion? = null

    /**
     * Looks up what [assess] needs, where that takes a moment, such as who a name means. It changes nothing. A result ends the call
     * there, before the person is asked about something that can't be done, or for "which one?".
     */
    suspend fun prepare(args: ToolArgs, ctx: ToolContext): ToolResult? = null

    /**
     * The arguments of the call that [words] are, whole and alone, where the phone can tell that by itself. [reachable]: a model
     * could be asked as well, so only what is certain and can't wait for it, such as "answer" while the phone rings. [after] is the last
     * tool that ran for the request before this one: "next" after a message was read is about messages.
     */
    fun spoken(words: String, reachable: Boolean, after: Tool?): JsonObject? = null

    fun assess(args: ToolArgs, ctx: ToolContext): Assessment = Assessment()

    suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult

    private companion object {
        const val MOST_TOLD = 5
    }
}

/** Shorthand for building results inside tools. */
fun ToolContext.result(
    tool: Tool,
    status: ResultStatus,
    message: String,
    verified: Boolean = true,
    unverifiedReason: String? = null,
    items: List<ResultItem> = emptyList(),
    facts: Map<String, JsonElement> = emptyMap(),
    dataFacts: Map<String, JsonElement> = emptyMap(),
    sources: List<SourceLink> = emptyList(),
    selectable: Boolean = false,
    select: String? = null,
    clarification: List<Candidate> = emptyList(),
    outsideWords: Boolean = !tool.ownMessages,
    card: Card? = null,
    textFrom: OutsideText? = null,
    question: String? = null,
): ToolResult = ToolResult(
    newResultId(), tool.name, status, message, nowMs, verified, unverifiedReason, items, facts, dataFacts, sources,
    selectable, select, clarification, outsideWords = outsideWords, card = card, textFrom = textFrom, question = question,
)
