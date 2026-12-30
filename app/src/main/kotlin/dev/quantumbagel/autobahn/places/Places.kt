// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import dev.quantumbagel.autobahn.assistant.port.Avoid
import dev.quantumbagel.autobahn.assistant.port.NavDestination
import dev.quantumbagel.autobahn.assistant.port.NavigationPort
import dev.quantumbagel.autobahn.assistant.port.NavigationResponse
import dev.quantumbagel.autobahn.assistant.port.NavigationShown
import dev.quantumbagel.autobahn.assistant.port.PlaceChange
import dev.quantumbagel.autobahn.assistant.port.Way
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import dev.quantumbagel.autobahn.vehicle.automation.StoreFiles
import dev.quantumbagel.autobahn.vehicle.automation.UnreadableStoreException
import dev.quantumbagel.autobahn.vehicle.automation.keepAside
import dev.quantumbagel.autobahn.vehicle.automation.keepCopy
import dev.quantumbagel.autobahn.vehicle.automation.replace
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.file.Path

/** The two places that always come first. */
@Serializable
enum class PlacePin { HOME, WORK }

/**
 * A place the person entered ([saved] when they kept it): a name and, where they gave one, an address or a position.
 * With neither, as every place was at first, the name is what the map app looks for.
 */
@Serializable
data class Place(
    val label: String,
    val saved: Boolean = false,
    val address: String? = null,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val pin: PlacePin? = null,
) {
    /** What the map app is asked for. The person's own name for an address would only mislead its search. */
    fun destination(): NavDestination =
        if (hasPosition || address == null) NavDestination(null, label, null, latitude, longitude)
        else NavDestination(null, address, null, null, null)

    val hasPosition: Boolean get() = latitude != null && longitude != null

    /** What it is called besides its name, by someone who says "home" or an automation that was told so. */
    val alsoCalled: List<String> get() = listOfNotNull(pin?.name?.lowercase())

    // Where someone lives does not belong in a log.
    override fun toString(): String = "Place(saved=$saved, pin=$pin)"
}

/** How a "go there" ended, in the navigation port's own terms. */
sealed interface NavOutcome {
    /**
     * [app] was handed the place: [inWindow] in its window on the display that asked, otherwise as its own app on the
     * phone. [placeOnly] when it was asked to show the place without a route (`geo:`).
     */
    data class Opened(val place: String, val app: String, val placeOnly: Boolean, val inWindow: Boolean = false) :
        NavOutcome

    data class Failed(val place: String, val reason: String) : NavOutcome

    /** A route is running, so nothing was opened: [place] waits for a yes ([PlacesState.instead]). */
    data class Waiting(val place: String) : NavOutcome
}

/**
 * Why the list may not be what the person last did, said where they save a place ([PlaceShareActivity]). Null when the last load and the
 * last change both reached storage.
 */
sealed interface PlacesProblem {
    /** The stored list could not be read; it was kept as [keptAs] (never deleted) and the list started empty. */
    data class KeptAside(val keptAs: String) : PlacesProblem

    /** The stored list could not be read nor moved aside, so nothing is saved over it until it can be. */
    data class Unreadable(val reason: String) : PlacesProblem

    /** The last change could not be written; the list shows what is stored. */
    data class NotSaved(val reason: String) : PlacesProblem
}

/** What keeping a place would do to the ones kept already ([PlacesService.conflict]), asked before anything changes. */
sealed interface PlaceConflict {
    /** [places] have its name, or are the Home or Work it would become, and would go. */
    data class Replaces(val places: List<Place>) : PlaceConflict

    /** As many are kept as there is room for. */
    data object Full : PlaceConflict
}

/** The list, and what is to be said or asked about it. Null [available] until the first look. */
data class PlacesState(
    val places: List<Place> = emptyList(),
    val available: Boolean? = null,
    val problem: PlacesProblem? = null,
    /** A place that was chosen while a route is running: it waits for a yes ([PlacesService.replaceRoute]). */
    val instead: Place? = null,
)

/** Where the list is kept. Every failure is an [IOException]; the service decides what the person sees. */
interface PlacesPersistence {
    /** The stored list, empty when nothing is stored; throws when something is stored but cannot be read. */
    fun load(): List<Place>

    /** Replaces the stored list; throws when it was not written. */
    fun save(places: List<Place>)

    /** Moves a stored list that [load] could not read aside, never deleting it, and says where; throws if it cannot. */
    fun keepAside(): String
}

class InMemoryPlaces(private var stored: List<Place> = emptyList()) : PlacesPersistence {
    override fun load(): List<Place> = stored

    override fun save(places: List<Place>) {
        stored = places
    }

    override fun keepAside(): String = "memory"
}

/**
 * Places: what was kept and gone to, and "go there" through `:assistant-android`'s `IntentNavigation` (the same public
 * intents the assistant uses). Nothing is read until [load], which the first use calls. The list is
 * private to this phone; only the places the person kept are part of a backup ([kept]).
 *
 * One writer: every read and change of the list runs on one serial view of [io], in the order asked, so no change is
 * lost to another. Nothing is saved before the stored list was read: a change asked before that reads it first, and a
 * list that cannot be read is moved aside (never deleted) before anything is written; if it cannot even be moved, no
 * change is saved. A change that cannot be written leaves the list as stored and says so in [PlacesState.problem].
 */
class PlacesService(
    private val persistence: PlacesPersistence,
    private val navigation: NavigationPort,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    /** A window with a map on the display that asked, tried first. */
    private val window: suspend (NavDestination, onCar: Boolean) -> WindowRoute? = { _, _ -> null },
    /** Whether a map app is running a route now, as far as Autobahn may know. */
    private val routing: () -> Boolean = { false },
) {
    private val serial = io.limitedParallelism(1)
    private val mutable = MutableStateFlow<PlacesState?>(null)
    val state: StateFlow<PlacesState?> = mutable.asStateFlow()
    private var loading = false

    /** The stored list; touched only on [serial]. Null until it was read (or kept aside). */
    private var stored: List<Place>? = null

    /** The first look, and another one as long as there is no map app: one may have been installed since. */
    fun load() {
        synchronized(this) {
            if (loading && state.value?.available != false) return
            loading = true
        }
        look()
    }

    /** Reads the list if that is still to be done, and looks whether there is a map app now. */
    fun look() {
        scope.launch(serial) {
            ensureLoaded()
            val available = try {
                navigation.available
            } catch (e: RuntimeException) {
                // The platform refused to answer (a package-visibility or binder failure): no app to offer.
                false
            }
            publish { it.copy(available = available) }
        }
    }

    /**
     * Starts navigation to a place of that name if there is one, else to the words themselves. In the map window of the
     * display that asked, else in the person's navigation app on the phone. On success it goes to the top of the recents.
     * While a route is running it asks first, unless the person has said already that this may end it ([replace]). Null for
     * a label with nothing in it.
     */
    suspend fun navigate(label: String, onCar: Boolean = false, replace: Boolean = false, avoid: Set<Avoid> = emptySet()): NavOutcome? {
        val clean = clean(label) ?: return null
        val place = withContext(serial) {
            ensureLoaded()
            stored.orEmpty().run { firstOrNull { same(it.label, clean) } ?: firstOrNull { p -> p.alsoCalled.any { same(it, clean) } } }
                ?: Place(clean)
        }
        if (!replace && routing()) return ask(place)
        return start(place, onCar, avoid)
    }

    private fun ask(place: Place): NavOutcome {
        publish { it.copy(instead = place) }
        return NavOutcome.Waiting(place.label)
    }

    /**
     * Goes to [place], for a caller that says how it ended and has asked already whether a running route may end. Null when
     * that is not known. It goes on when nobody waits for it any more.
     */
    suspend fun open(place: Place, onCar: Boolean): NavOutcome? {
        val clean = clean(place) ?: return null
        return toTheEnd { start(clean, onCar) }
    }

    /** Runs [work] whether or not the caller is still there. A failure is reported like any other here, and gives null. */
    private suspend fun <T : Any> toTheEnd(work: suspend () -> T): T? {
        val done = CompletableDeferred<T?>()
        scope.launch {
            var result: T? = null
            try {
                result = work()
            } finally {
                done.complete(result)
            }
        }
        return done.await()
    }

    /** Yes: end the running route for the place that waits. */
    fun replaceRoute(onCar: Boolean) {
        val waiting = state.value?.instead ?: return
        scope.launch { start(waiting, onCar) }
    }

    fun keepRoute() = publish { it.copy(instead = null) }

    private suspend fun start(place: Place, onCar: Boolean, avoid: Set<Avoid> = emptySet()): NavOutcome {
        publish { it.copy(instead = null) }
        return withContext(io) {
            val to = place.destination().copy(way = Way(avoid = avoid))
            val here = window(to, onCar)
            val outcome = if (here != null) NavOutcome.Opened(place.label, here.app, !here.route, inWindow = true)
            // The phone is in a pocket: on its own screen nobody would see the route.
            else if (onCar) NavOutcome.Failed(place.label, "the map didn't open on your car display")
            else when (val r = navigation.navigate(to, preview = false)) {
                is NavigationResponse.Requested ->
                    NavOutcome.Opened(place.label, r.app, r.shown == NavigationShown.PLACE_ONLY)

                is NavigationResponse.Unavailable -> NavOutcome.Failed(place.label, r.reason)
            }
            if (outcome is NavOutcome.Opened) withContext(serial) {
                change { places ->
                    val before = places.firstOrNull { same(it.label, place.label) }
                    // Gone to by its name alone it keeps the address it has. One the person saved changes only when they say so.
                    val now = if (before != null && (before.saved || place.address == null && !place.hasPosition)) before else place
                    listOf(now) + places.filterNot { same(it.label, place.label) }
                }
            }
            outcome
        }
    }

    /**
     * Keeps [place], in the stead of the one with its name or its pin: what it replaces is asked about first ([conflict]).
     * Whether it is kept now.
     */
    suspend fun store(place: Place): Boolean = toTheEnd { withContext(serial) { put(place) } } == true

    private fun put(place: Place): Boolean {
        val clean = clean(place)?.copy(saved = true) ?: return false
        // The last of too many would be dropped, and that is this one.
        if (!ensureLoaded() || conflict(stored.orEmpty(), clean) == PlaceConflict.Full) return false
        return change { places ->
            val index = places.indexOfFirst { same(it.label, clean.label) }
            val rest = places.filterNot { same(it.label, clean.label) || (clean.pin != null && it.pin == clean.pin) }
            if (index < 0) rest + clean else rest.toMutableList().apply { add(minOf(index, size), clean) }
        }
    }

    /** The kept places that keeping [place] would lose. */
    suspend fun losing(place: Place): List<Place> = withContext(serial) {
        ensureLoaded()
        lost(stored.orEmpty(), place)
    }

    private fun lost(places: List<Place>, place: Place) = (conflict(places, place) as? PlaceConflict.Replaces)?.places.orEmpty()

    /** [store], if [losing] is still exactly what it would lose: that is what the person said yes to. */
    suspend fun store(place: Place, losing: List<Place>): PlaceChange = onList { places ->
        when {
            conflict(places, place) == PlaceConflict.Full -> PlaceChange.FULL
            lost(places, place) != losing -> PlaceChange.GONE
            else -> if (put(place)) PlaceChange.DONE else PlaceChange.NOT_STORED
        }
    }

    /** Gives [place] the name [to]. Home stays Home. A place that was only its name keeps that as what the map app looks for. */
    suspend fun rename(place: Place, to: String): PlaceChange = onList { places ->
        val name = clean(to)
        when {
            name == null || place !in places -> PlaceChange.GONE
            places.any { it.saved && it != place && (same(it.label, name) || it.alsoCalled.any { word -> same(word, name) }) } -> PlaceChange.TAKEN
            else -> stored { all ->
                all.filterNot { it != place && same(it.label, name) }
                    .map { if (it == place) it.copy(label = name, address = it.address ?: it.label.takeIf { _ -> !it.hasPosition }) else it }
            }
        }
    }

    suspend fun remove(place: Place): PlaceChange = onList { places -> if (place !in places) PlaceChange.GONE else stored { it - place } }

    /** Forgets where the person went, and keeps what they saved. */
    suspend fun clearRecent(): PlaceChange = onList { stored { all -> all.filter { it.saved } } }

    /** Every place, those that were kept first. */
    suspend fun all(): List<Place> = withContext(serial) {
        ensureLoaded()
        stored.orEmpty()
    }

    private fun stored(block: (List<Place>) -> List<Place>) = if (change(block)) PlaceChange.DONE else PlaceChange.NOT_STORED

    private suspend fun onList(work: (List<Place>) -> PlaceChange): PlaceChange =
        toTheEnd { withContext(serial) { if (ensureLoaded()) work(stored.orEmpty()) else PlaceChange.NOT_STORED } } ?: PlaceChange.NOT_STORED

    /** The places the person kept, for a backup. */
    suspend fun kept(): List<Place> = withContext(serial) {
        ensureLoaded()
        stored.orEmpty().filter { it.saved }
    }

    /** Keeps [more] too (a backup's), after those kept here. Returns the ones that are not, for want of room or storage. */
    suspend fun keep(more: List<Place>): List<Place> = withContext(serial) {
        change { places ->
            val here = places.filter { it.saved }
            val new = more.mapNotNull(::clean).filterNot { m -> here.any { same(it.label, m.label) } }
                // A Home of one's own stays the only one.
                .map { m -> m.copy(saved = true, pin = m.pin.takeIf { pin -> here.none { it.pin == pin } }) }
            here + new + places.filterNot { it.saved }
        }
        val now = stored.orEmpty().filter { it.saved }
        more.filterNot { m -> now.any { same(it.label, clean(m.label).orEmpty()) } }
    }

    /** On [serial]: reads the stored list once; false while it cannot be read or moved aside. */
    private fun ensureLoaded(): Boolean {
        if (stored != null) return true
        val read = try {
            persistence.load()
        } catch (e: IOException) {
            try {
                val kept = persistence.keepAside()
                publish { it.copy(problem = PlacesProblem.KeptAside(kept)) }
                emptyList()
            } catch (aside: IOException) {
                publish { it.copy(problem = PlacesProblem.Unreadable(words(e))) }
                return false
            }
        }
        stored = order(read)
        publish { it.copy(places = order(read)) }
        return true
    }

    /** On [serial]: one read-modify-write of the stored list. Whether it is stored now as [block] wants it. */
    private fun change(block: (List<Place>) -> List<Place>): Boolean {
        if (!ensureLoaded()) return false
        val current = stored.orEmpty()
        val next = order(block(current))
        if (next == current) return true
        try {
            persistence.save(next)
        } catch (e: IOException) {
            publish { it.copy(problem = PlacesProblem.NotSaved(words(e))) }
            return false
        }
        stored = next
        publish { it.copy(places = next, problem = null) }
        return true
    }

    private fun publish(f: (PlacesState) -> PlacesState) = mutable.update { f(it ?: PlacesState()) }

    private fun words(e: IOException): String = e.message ?: e::class.java.simpleName

    companion object {
        const val MAX_LABEL: Int = 80
        const val MAX_RECENT: Int = 8
        const val MAX_SAVED: Int = 12

        fun clean(label: String, limit: Int = MAX_LABEL): String? =
            label.filterNot { it.isISOControl() }.trim().replace(Regex("\\s+"), " ").take(limit).ifEmpty { null }

        const val MAX_ADDRESS: Int = 160

        /** Null for one without a name. An impossible position is dropped, not guessed at. */
        fun clean(place: Place): Place? {
            val label = clean(place.label) ?: return null
            val lat = place.latitude?.takeIf { it.isFinite() && it in -90.0..90.0 }
            val lon = place.longitude?.takeIf { it.isFinite() && it in -180.0..180.0 }
            return place.copy(
                label = label, address = place.address?.let { clean(it, MAX_ADDRESS) },
                latitude = lat.takeIf { lon != null }, longitude = lon.takeIf { lat != null },
            )
        }

        /** What keeping [place] would do to the other [places]; null: nothing. */
        fun conflict(places: List<Place>, place: Place): PlaceConflict? {
            val clean = clean(place)?.copy(saved = true) ?: return null
            val (gone, stay) = places.filter { it.saved }
                .partition { same(it.label, clean.label) || (clean.pin != null && it.pin == clean.pin) }
            if (clean.pin == null && stay.count { it.pin == null } >= MAX_SAVED) return PlaceConflict.Full
            // Of a place that is only the same name nothing is lost.
            val lost = gone.filter { it != clean && (it.address != null || it.hasPosition || !same(it.label, clean.label)) }
            return if (lost.isEmpty()) null else PlaceConflict.Replaces(lost)
        }

        fun same(a: String, b: String): Boolean = a.trim().equals(b.trim(), ignoreCase = true)

        /** Home and Work, saved ones (in their order), then recent ones, without duplicates, each group capped. */
        fun order(places: List<Place>): List<Place> {
            val unique = places.sortedBy { it.pin == null }.distinctBy { it.label.trim().lowercase() }
            val pinned = PlacePin.entries.mapNotNull { pin -> unique.firstOrNull { it.pin == pin && it.saved } }
            val rest = unique - pinned.toSet()
            return pinned + rest.filter { it.saved }.take(MAX_SAVED).map { it.copy(pin = null) } +
                rest.filterNot { it.saved }.take(MAX_RECENT).map { it.copy(pin = null) }
        }
    }
}

/**
 * The list as it was kept before it moved to a file: one JSON string in a private preferences entry. [read] is null
 * when there is none; [clear] removes it once the file holds the list.
 */
interface LegacyPlaces {
    fun read(): String?

    fun clear()
}

/**
 * The list in one JSON file (`[{"label":"Home","saved":true}]`, the text the preferences entry held, with an address or
 * a position where a place has one), written
 * through `:vehicle`'s [StoreFiles.replace]: forced to storage before it is renamed over the old file, so a power cut
 * leaves the old list or the new one. While there is no file, the [legacy] entry is read instead, and removed after the
 * first successful save. A file (or entry) that cannot be read or decoded is an [IOException] from [load]; [keepAside]
 * then moves the file to `places.json.unreadable` (`-2`, ...: an earlier one is never replaced), or copies an
 * unreadable entry there before removing it. [pathOf] is resolved on first use (on the service's worker): finding the
 * app's files directory checks the disk.
 */
class FilePlaces(
    pathOf: () -> Path,
    private val legacy: LegacyPlaces? = null,
    private val files: StoreFiles = StoreFiles.SYSTEM,
) : PlacesPersistence {
    private val path by lazy(pathOf)
    private val serializer = ListSerializer(Place.serializer())
    private val json = Json { ignoreUnknownKeys = true }

    override fun load(): List<Place> {
        val text = if (files.exists(path)) String(files.read(path), Charsets.UTF_8) else legacyText() ?: return emptyList()
        return try {
            json.decodeFromString(serializer, text)
        } catch (e: SerializationException) {
            throw UnreadableStoreException("the places list is damaged (${e.message?.lineSequence()?.firstOrNull()})")
        } catch (e: IllegalArgumentException) {
            throw UnreadableStoreException("the places list is damaged (${e.message?.lineSequence()?.firstOrNull()})")
        }
    }

    override fun save(places: List<Place>) {
        files.replace(path, json.encodeToString(serializer, places).toByteArray(Charsets.UTF_8))
        // The file is read from now on, so a stale entry is never read again even if removing it fails.
        if (legacyText() != null) legacy?.clear()
    }

    override fun keepAside(): String {
        if (files.exists(path)) return files.keepAside(path).fileName.toString()
        val text = legacyText() ?: throw IOException("nothing to keep aside")
        val kept = files.keepCopy(path, text.toByteArray(Charsets.UTF_8))
        legacy?.clear()
        return kept.fileName.toString()
    }

    private fun legacyText(): String? = try {
        legacy?.read()
    } catch (e: RuntimeException) {
        // A preferences entry of another type, or a platform refusal: unreadable, not absent.
        throw UnreadableStoreException("the earlier places entry could not be read (${e.message})")
    }
}
