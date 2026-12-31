// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.port

import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.time.DayOfWeek
import kotlin.math.abs

// Every port the Android app implements. Each has a deterministic fake in `fake/` that tests and the benchmark use.

// ---------------------------------------------------------------- web search

/** @param snippet words of the page itself, never a summary somebody made of it: a score is checked against them. */
data class WebHit(val title: String, val url: String, val snippet: String, val publishedAtMs: Long? = null)

sealed interface WebSearchResponse {
    data class Results(val hits: List<WebHit>, val retrievedAtMs: Long, val service: String) : WebSearchResponse

    data class Unavailable(val reason: String) : WebSearchResponse
}

/** What narrows a search. A service that has no such thing leaves it out, and the tool drops what is dated outside of [days]. */
data class SearchScope(
    val news: Boolean = false,
    /** Nothing older than this. */
    val days: Int? = null,
    /** Only pages of this site: a host name. */
    val site: String? = null,
    /** Two letters. What is from there comes first. */
    val country: String? = null,
    /** Two letters: what the person reads. */
    val language: String? = null,
)

/** A current web search service. The app wires one the user chose and configured. */
interface WebSearchPort {
    val available: Boolean

    /** The best ones first. More than [limit] are welcome: the tool leaves out what the person can't read. */
    suspend fun search(query: String, limit: Int, scope: SearchScope = SearchScope()): WebSearchResponse
}

// ---------------------------------------------------------------- places

/** One opening interval in minutes after midnight; [closesMin] may pass 1440 for "until 1 am". */
data class OpenInterval(val opensMin: Int, val closesMin: Int) {
    init {
        require(opensMin in 0 until 1440 && closesMin > opensMin && closesMin <= 2880) { "bad interval $opensMin-$closesMin" }
    }
}

sealed interface DayHours {
    data object Closed : DayHours

    data class Open(val intervals: List<OpenInterval>) : DayHours {
        init {
            require(intervals.isNotEmpty()) { "an open day needs at least one interval" }
        }

        val opensMin: Int get() = intervals.minOf { it.opensMin }
        val closesMin: Int get() = intervals.maxOf { it.closesMin }
    }
}

/** Opening hours per weekday. A weekday that is absent is unknown, never assumed open or closed. */
data class WeeklyHours(val days: Map<DayOfWeek, DayHours>) {
    fun on(day: DayOfWeek): DayHours? = days[day]
}

data class PlaceRecord(
    val id: String,
    val name: String,
    val address: String,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val hours: WeeklyHours? = null,
    val sourceUrl: String,
    val category: String? = null,
)

sealed interface PlacesResponse {
    /**
     * @param credit how the service wants to be named where its places are shown, if that is more than [service].
     * @param area the town that was looked in, as the service calls it.
     * @param onTheWay they are in the order of how little they lead off the way.
     * @param doubt what it couldn't tell, as a sentence without its end.
     * @param noHours nobody could be asked for opening hours just now, which says nothing about whether they are known.
     */
    data class Results(
        val places: List<PlaceRecord>, val retrievedAtMs: Long, val service: String,
        val credit: SourceName? = null, val area: String? = null, val onTheWay: Boolean = false, val doubt: String? = null,
        val noHours: Boolean = false,
    ) : PlacesResponse

    data class Unavailable(val reason: String) : PlacesResponse
}

/**
 * A places directory with structured opening hours. [here]: look around this position, rounded, because the person asked for what is near
 * them. [openNow]: a service that can leaves out what is closed; what it returns is checked all the same. [towards]: where they are going, for what
 * should be on the way.
 */
interface PlacesPort {
    val available: Boolean

    /** It can only look around a town or a position. */
    val needsArea: Boolean get() = false

    suspend fun search(
        query: String, near: String?, limit: Int, here: Here.At? = null, openNow: Boolean = false, towards: NavDestination? = null,
    ): PlacesResponse
}

// ---------------------------------------------------------------- installed apps

/** What an app is for, as somebody asks for "my music apps". The names are the words for it. */
enum class AppKind {
    /** Whatever plays sound: songs, podcasts, radio, books. */
    MUSIC, VIDEO, MAPS, GAMES, NEWS, PHOTOS, SOCIAL;

    companion object {
        /** The kind that is called [text], one or many: "game", "Games". */
        fun called(text: String): AppKind? = text.trim().lowercase().removeSuffix("s").let { t -> entries.firstOrNull { it.name.lowercase().removeSuffix("s") == t } }
    }
}

/**
 * An installed app and what Autobahn can honestly do with it on this device.
 *
 * @param hostingModes the ways it can appear in a pane here (often only [HostingMode.SHORTCUT] on stock Android).
 * @param mediaBrowsable whether its media library accepted Autobahn as a browsing client.
 * @param controlMechanism how its UI could be operated (for example a consented accessibility service), or null.
 * @param kind null where neither the app nor what it can do tells.
 */
data class InstalledApp(
    val packageName: String,
    val label: String,
    val hostingModes: Set<HostingMode>,
    val mediaBrowsable: Boolean,
    val controlMechanism: String?,
    val kind: AppKind? = null,
)

interface AppCatalogPort {
    fun installed(): List<InstalledApp>

    /** The version of [packageName] that is installed. 0 where that isn't known. */
    fun version(packageName: String): Long = 0

    /** The package of the app of that kind that the person uses, such as the one that played last. Null where nothing tells. */
    fun usual(kind: AppKind): String? = null
}

// ---------------------------------------------------------------- media

enum class MediaKind { TRACK, ALBUM, ARTIST, PLAYLIST, PODCAST, EPISODE, OTHER }

/** [playable]: false for one that the app only opens as a folder. */
data class MediaItem(val id: String, val title: String, val artist: String?, val kind: MediaKind, val playable: Boolean = true)

enum class PlaybackStatus { PLAYING, PAUSED, STOPPED, NONE, UNKNOWN }

/**
 * Playback as observed from the app's media session; [UNKNOWN] when it cannot be observed. [title] and [artist] are what the app
 * calls what plays: many give it another id than their library does, or none.
 */
data class PlaybackState(
    val status: PlaybackStatus,
    val itemId: String? = null,
    val title: String? = null,
    val artist: String? = null,
)

/**
 * What two observations of the same app's playback can honestly say. A state that could not be observed ([PlaybackStatus.UNKNOWN])
 * on either side makes the comparison [UNVERIFIED]: not "unchanged" (nothing was seen) and not "changed" (nothing was seen to
 * change from).
 */
enum class PlaybackChange {
    UNCHANGED,
    CHANGED,
    UNVERIFIED;

    companion object {
        fun of(before: PlaybackState, after: PlaybackState): PlaybackChange = when {
            before.status == PlaybackStatus.UNKNOWN || after.status == PlaybackStatus.UNKNOWN -> UNVERIFIED
            before.status == after.status && before.itemId == after.itemId -> UNCHANGED
            else -> CHANGED
        }
    }
}

sealed interface MediaSearchResponse {
    data class Results(val items: List<MediaItem>, val retrievedAtMs: Long) : MediaSearchResponse

    /**
     * The app shows nobody its catalog, but plays what it is asked for by name. [item] stands for the words themselves:
     * nothing was found or checked, and what it plays for them is the app's choice.
     */
    data class ByName(val item: MediaItem, val retrievedAtMs: Long) : MediaSearchResponse

    /** The app's catalog cannot be searched by a third-party controller; [reason] says why. */
    data class Unsupported(val reason: String) : MediaSearchResponse
}

enum class MediaAction { PLAY, PAUSE, NEXT, PREVIOUS, QUEUE }

sealed interface MediaControlResponse {
    data object Sent : MediaControlResponse

    data class Unsupported(val reason: String) : MediaControlResponse

    data class Failed(val reason: String) : MediaControlResponse
}

interface MediaCatalogPort {
    /** Searches [packageName]'s catalog. Must not start, change or prepare playback. */
    suspend fun search(packageName: String, query: String, limit: Int): MediaSearchResponse

    fun playback(packageName: String): PlaybackState

    suspend fun control(packageName: String, action: MediaAction, itemId: String?): MediaControlResponse
}

/** The player the person's own playback keys are for: the one on the edge, or with none active the last one. */
interface PlayerPort {
    /** Null while no player is active, or its state may not be read. */
    suspend fun current(): Player?

    /** The package of the app that played last, also long after it stopped. Null when that isn't known. */
    fun last(): String? = null

    suspend fun perform(action: MediaAction): PlayerAnswer
}

data class Player(val packageName: String, val label: String, val playing: Boolean)

sealed interface PlayerAnswer {
    data object Sent : PlayerAnswer

    /** Media access is off, so no player can be seen or asked. */
    data object NeedsAccess : PlayerAnswer
    data object NothingPlaying : PlayerAnswer

    /** The app does not offer this, or did not take it. */
    data class Declined(val app: String) : PlayerAnswer

    /** The last player was asked to go on and was not heard. */
    data object Silent : PlayerAnswer
}

// ---------------------------------------------------------------- navigation

/** The two places that everybody has. */
enum class PlaceRole { HOME, WORK }

/**
 * A place the person keeps, or was last at. [name] is theirs for it; [also] are words that mean the same one ("home"). With neither
 * address nor position the map app looks for the name.
 */
data class SavedPlace(
    val name: String,
    val also: List<String> = emptyList(),
    val address: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val role: PlaceRole? = null,
) {
    // Where someone lives does not belong in a log.
    override fun toString(): String = "SavedPlace"
}

/** What became of a change to the kept places. */
enum class PlaceChange {
    DONE,

    /** There is no such place, or it isn't what it was any more. */
    GONE,

    /** Another one has that name. */
    TAKEN,
    FULL,

    /** The list couldn't be read or written, and is as it was. */
    NOT_STORED,
}

/**
 * The places the person keeps on this phone, those they went to last, and going to one as their own tap on it does. Nothing that was
 * kept is replaced or removed here without being named: whoever calls has asked the person about exactly that.
 */
interface SavedPlacesPort {
    suspend fun list(): List<SavedPlace>

    /** Where they went last without keeping it, the latest first. */
    suspend fun recent(): List<SavedPlace> = emptyList()

    /** Goes to the place called [name], in place of a running route: whoever calls asks first, or says so. */
    suspend fun go(name: String, avoid: Set<Avoid> = emptySet()): NavigationResponse

    /** The kept places that keeping [place] would lose. */
    suspend fun losing(place: SavedPlace): List<SavedPlace> = emptyList()

    /** Keeps [place] in the stead of [losing], if those are still all it would lose. */
    suspend fun keep(place: SavedPlace, losing: List<SavedPlace>): PlaceChange = PlaceChange.NOT_STORED

    suspend fun rename(place: SavedPlace, name: String): PlaceChange = PlaceChange.NOT_STORED

    suspend fun forget(place: SavedPlace): PlaceChange = PlaceChange.NOT_STORED

    /** Forgets where they went, and keeps what they kept. */
    suspend fun clearRecent(): PlaceChange = PlaceChange.NOT_STORED
}

data class NavDestination(
    val placeId: String?,
    val label: String,
    val address: String?,
    val latitude: Double?,
    val longitude: Double?,
    val way: Way = Way.PLAIN,
)

/**
 * Where a navigation request ended up. A port that cannot tell says [UNSPECIFIED] (the default), which keeps what
 * the assistant says as it was.
 */
enum class NavigationShown {
    /** The navigation app was opened on the phone's own screen. */
    OPENED_ON_PHONE,

    /** The navigation app is shown in an Autobahn pane (on the phone or the car). */
    SHOWN_IN_PANE,

    /** Only the place is shown, on a map: no route was started or requested. */
    PLACE_ONLY,

    /** The port did not say where. */
    UNSPECIFIED,
}

sealed interface NavigationResponse {
    /**
     * Handed to [app]. [guidanceObserved] is true only if the app reported guidance actually started. [shown] says
     * where it ended up, so the reply can say "opened on the phone", "shown in a pane" or "place shown, no route".
     */
    data class Requested(
        val app: String,
        val guidanceObserved: Boolean,
        val shown: NavigationShown = NavigationShown.UNSPECIFIED,
    ) : NavigationResponse

    data class Unavailable(val reason: String) : NavigationResponse
}

interface NavigationPort {
    val available: Boolean

    /** A map app is running a route now, as far as can be known. A new one ends it, and whoever starts one says so. */
    val routeRunning: Boolean get() = false

    suspend fun navigate(destination: NavDestination, preview: Boolean): NavigationResponse
}

// ---------------------------------------------------------------- the phone's lock

/** What keeps apps from showing, in windows on either display and on the phone itself, until the person does [todo]. */
enum class PhoneAway(val todo: String) {
    LOCKED("Unlock your phone"),
    ASLEEP("Turn on your phone's screen"),
}

/** Asked at the moment something would open or use an app. */
fun interface PhoneLockPort {
    /** Null while apps can show. */
    fun away(): PhoneAway?
}

// ---------------------------------------------------------------- app control

/** Nodes an operator must never touch; the loop stops and hands over when it sees one. */
enum class SensitiveKind { PASSWORD, PAYMENT, SYSTEM_PERMISSION_DIALOG }

enum class UiActionKind {
    CLICK, TYPE,

    /** Enter on the keyboard in a text field: search, go, send, whatever the field makes of it. */
    SUBMIT,
    SCROLL_FORWARD, SCROLL_BACKWARD, BACK,

    /** A long press. */
    HOLD,

    /** A slider, to so much of its way as the text says, 0 to 100. */
    SET,

    /** Pressed, held and let go on another control: the one whose id the text is. */
    DRAG,

    /** Opens a browser's address bar, also where a page has pushed it out of sight. On no control. */
    ADDRESS_BAR,

    /** Has the app show what it finds for a text, through the search it offers to other apps. On no control. Refused where it offers none. */
    SEARCH,
}

/**
 * One element of an app's current screen. [label] is the app's own text (untrusted). [sensitive] and [consequence]
 * are set by the port from platform facts (input type, window type, known commit buttons), never by a model.
 */
data class UiNode(
    val id: String,
    val role: String,
    val label: String?,
    val actions: Set<UiActionKind>,
    val sensitive: SensitiveKind? = null,
    val consequence: ConsequenceKind? = null,
    /** In one of the app's windows behind its front one (a page under a dialog, or under a list of suggestions). */
    val behind: Boolean = false,
    /** What the app's maker calls it, where it shows no words: its tooltip, or its name in the code ("send", "like"). */
    val name: String? = null,
    /** The text of the dialog it is in, or right beside it. Only for a control that says too little by itself. */
    val around: String? = null,
    /** It is in a dialog, a menu or a sheet over the app. */
    val dialog: Boolean = false,
    /** On or off, for what can be either. */
    val on: Boolean? = null,
    /** The one that is chosen now, of tabs, chips or rows. */
    val chosen: Boolean = false,
    /** Open or closed, for what opens in place. */
    val open: Boolean? = null,
    /** The control that this is a part of, and that takes a press on it. Null for what is pressed itself, or stands alone. */
    val within: String? = null,
    /** On a web page, which hears of every letter that is typed. */
    val web: Boolean = false,
    /** The field offers no Enter of its own, only the keyboard's. */
    val byKey: Boolean = false,
    /** How it stands, in the app's words or as a number: "3 of 5", "40 %". */
    val value: String? = null,
)

/**
 * What an app shows.
 *
 * @param title what the page in front calls itself, above everything that scrolls: in a chat, whose it is. The app's own text, null
 *   where no such line can be told.
 * @param left how many more controls and texts are on it than [nodes] has.
 * @param notice the app only tells something and waits for it to be closed.
 * @param loading it was still loading.
 */
data class AppScreen(
    val windowToken: String, val packageName: String, val nodes: List<UiNode>, val title: String? = null, val left: Int = 0,
    val notice: Boolean = false, val loading: Boolean = false,
)

/**
 * What an app's window shows, as a picture ([jpeg]), for an app that draws its buttons itself. Only this object holds it, in memory, until [drop].
 *
 * @param look how bright it is in a few places, row by row: enough to tell whether something changed, and nothing to recognize.
 */
class Picture(jpeg: ByteArray, val width: Int, val height: Int, private val look: ByteArray) {
    @Volatile
    var jpeg: ByteArray? = jpeg
        private set

    fun drop() {
        jpeg = null
    }

    /** How different [other] looks, from 0 for not at all to 255. */
    fun differs(other: Picture): Int =
        if (look.isEmpty() || look.size != other.look.size) 255 else look.indices.sumOf { abs((look[it].toInt() and 0xff) - (other.look[it].toInt() and 0xff)) } / look.size

    override fun toString(): String = "a picture, $width by $height"
}

/** [anyway]: also where the control offers nothing of the kind. In a window a place can be tapped, and a field gets Enter from the keyboard. */
data class UiAction(val kind: UiActionKind, val nodeId: String? = null, val text: String? = null, val anyway: Boolean = false)

sealed interface ActOutcome {
    data object Done : ActOutcome

    data class Refused(val reason: String) : ActOutcome

    /** The control isn't as it was when the app was last inspected. Nothing was done; look again. */
    data object Stale : ActOutcome

    /** The window is gone or replaced. */
    data object Gone : ActOutcome
}

/**
 * Which pane, which attach generation and which place an app-action run is bound to. [windowToken] names the app where it
 * runs, not one of its screens: another activity or a dialog of the same app there keeps it.
 */
data class PaneBinding(val pane: PaneId, val generation: Long, val windowToken: String, val packageName: String)

sealed interface ControlAvailability {
    data class Available(val mechanism: String) : ControlAvailability

    /** [passing]: it can be otherwise a moment later (an app that is only just appearing). */
    data class Unavailable(val reason: String, val passing: Boolean = false) : ControlAvailability
}

/**
 * Operating another app's UI. On stock Android this is often unavailable (it needs a user-enabled accessibility
 * service, may be blocked for sideloaded installs, and may not be shown the display a window's app runs on); the port
 * says so.
 */
interface AppControlPort {
    /** Why no app at all can be operated now, in a sentence of Autobahn's own that says where to turn it on. Null: some may be. */
    val off: String? get() = null

    fun availability(packageName: String): ControlAvailability

    /**
     * Whether this mechanism can reach the app the way [pane] shows [content] now. An app running in a window is on a
     * display of its own, which the mechanism may not be shown; the default reaches everything.
     */
    fun reach(pane: PaneId, content: PaneContent.App): ControlAvailability = ControlAvailability.Available("")

    /** The attempt of the app in [pane], for a host without a pane runtime of its own. Null when it runs in no window. */
    fun generation(pane: PaneId): Long? = null

    /** The app currently shown in [pane], or null. */
    fun windowToken(pane: PaneId): String?

    /** [windowToken], waiting a bounded moment for an app that is only just appearing. */
    suspend fun awaitWindow(pane: PaneId): String? = windowToken(pane)

    /** [find]: only what has one of these words, wherever it is on a long screen. */
    suspend fun inspect(binding: PaneBinding, find: String? = null): AppScreen?

    /** Whether the words an app shows here are in a language [InAppActions][dev.quantumbagel.autobahn.assistant.tools.InAppActions] can judge. */
    val understood: Boolean get() = true

    /** IDs known to show only placeholders, not text of their own, in the last inspection of this binding. */
    fun emptyFields(binding: PaneBinding): Set<String> = emptySet()

    suspend fun act(binding: PaneBinding, action: UiAction): ActOutcome

    /**
     * What the app shows now, once it stands still or a moment has passed. Null where no picture may be taken: the app protects its screen, asks for a
     * password or a payment, isn't in front there or isn't in a window of Autobahn's.
     */
    suspend fun picture(binding: PaneBinding): Picture? = null

    /** One press of a finger where the last [picture] shows something: [x] of its width from the left and [y] of its height from the top, 0 to 1. */
    suspend fun touch(binding: PaneBinding, x: Float, y: Float): ActOutcome = ActOutcome.Refused("nothing can be pressed by its place here")

    /** Waits until something changed in the app since the last [inspect], for at most [withinMs]. False when nothing did, as far as can be told. */
    suspend fun changed(binding: PaneBinding, withinMs: Long): Boolean {
        delay(withinMs)
        return false
    }

    /** After [act]: returns once the app's screen stopped changing, or after a bounded time. */
    suspend fun settle(binding: PaneBinding) = Unit

    /** The run on [binding] is over: nothing of the app needs to be followed any more. */
    fun release(binding: PaneBinding) = Unit
}

// ---------------------------------------------------------------- confirmation

/** [countdown] is set where the person wants no question: they are only shown what happens next, and can still stop it. */
data class ConfirmationRequest(
    val kind: ConsequenceKind, val tool: String, val whatWillHappen: String, val draft: OpenDraft? = null, val countdown: Countdown? = null,
)

/**
 * What nobody asks about, but can't be taken back once it is done, waits [seconds] so that it can be stopped. As soon as the person does
 * anything about it, it waits for them like a question.
 */
class Countdown(val seconds: Int) {
    private val mutable = MutableStateFlow(true)

    /** It goes ahead by itself. */
    val running: StateFlow<Boolean> = mutable.asStateFlow()

    fun hold() {
        mutable.value = false
    }
}

/** A [Draft][dev.quantumbagel.autobahn.assistant.tool.Draft] while its question waits. The person can change its words by hand and by voice. */
class OpenDraft(val name: String, val how: String, text: String) {
    /**
     * @param rewording the next thing the person says is the new text, or what to change in it.
     * @param spoken how often the text was changed by voice, for a field that is being typed in at the same time.
     */
    data class Words(val text: String, val rewording: Boolean = false, val spoken: Int = 0)

    private val mutable = MutableStateFlow(Words(text))
    val words: StateFlow<Words> = mutable.asStateFlow()

    fun typed(text: String) = mutable.update { Words(text, spoken = it.spoken) }

    fun said(text: String) = mutable.update { Words(text, spoken = it.spoken + 1) }

    fun reword(on: Boolean) = mutable.update { it.copy(rewording = on) }
}

/** How a question ended. [text] comes with a yes to a draft: its words as the person saw them at that moment. */
data class ConfirmationAnswer(val end: End, val text: String? = null) {
    enum class End {
        APPROVED, DECLINED, TIMED_OUT,

        /** The phone it was asked on was locked before anybody answered. */
        LOCKED,
    }

    companion object {
        val APPROVED = ConfirmationAnswer(End.APPROVED)
        val DECLINED = ConfirmationAnswer(End.DECLINED)
        val TIMED_OUT = ConfirmationAnswer(End.TIMED_OUT)
        val LOCKED = ConfirmationAnswer(End.LOCKED)
    }
}

/**
 * Shows exactly what will happen and waits for the person. The gate asks one question at a time. Cancellation (Stop, End) must
 * dismiss it.
 */
fun interface ConfirmationPort {
    suspend fun confirm(request: ConfirmationRequest): ConfirmationAnswer
}

// ---------------------------------------------------------------- rail

/** The shell's own navigation. Must return at once; it never waits on the assistant. */
interface RailNavigator {
    fun home()

    fun back()
}

/** Which day it is where the car is, for "open today". */
fun interface Today {
    fun weekday(): DayOfWeek

    /** The time there, in minutes after midnight. Null when it isn't known. */
    fun minuteOfDay(): Int? = null
}
