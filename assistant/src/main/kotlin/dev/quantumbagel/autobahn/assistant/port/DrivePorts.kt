// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.port

import java.time.LocalDate
import java.time.ZoneId

// The drive: the route that runs, where the person is, where the car stands, and the weather. Each has a deterministic fake.

// ---------------------------------------------------------------- the route

/** What a route may leave out. */
enum class Avoid(val words: String) {
    TOLLS("tolls"), HIGHWAYS("highways"), FERRIES("ferries");

    companion object {
        /** Those that [text] names, as a model writes them. */
        fun of(text: String?): Set<Avoid> = text?.lowercase().orEmpty().let { t ->
            entries.filter { a -> NAMES.getValue(a).any { it in t } }.toSet()
        }

        private val NAMES = mapOf(
            TOLLS to listOf("toll", "maut", "peage", "péage", "peaje", "pedag", "pedág"),
            HIGHWAYS to listOf("highway", "freeway", "motorway", "expressway", "interstate"),
            FERRIES to listOf("ferr"),
        )
    }
}

/** How to get to a [NavDestination]. A link replaces the route that runs, so a map app is always given all of it. */
data class Way(val stops: List<NavDestination> = emptyList(), val avoid: Set<Avoid> = emptySet(), val onFoot: Boolean = false) {
    companion object {
        val PLAIN = Way()
    }
}

/** What the map app says of its route in its own notification: every text is that app's, and null where it says nothing Autobahn understands. */
data class RouteNow(
    val distance: String? = null,
    val turn: String? = null,
    val road: String? = null,
    val eta: String? = null,
    val timeLeft: String? = null,
    val distanceLeft: String? = null,
) {
    // Where someone drives does not belong in a log.
    override fun toString(): String = "RouteNow"
}

sealed interface RouteLook {
    /** [app] has a route. [now] is null when it says so in words that Autobahn doesn't understand. */
    data class Running(val app: String, val now: RouteNow?) : RouteLook

    data object None : RouteLook

    /** The person hasn't let Autobahn look at the map app's notification, so nobody can tell. */
    data object Unseen : RouteLook
}

/** A map app by its [label], and what it takes from another app's link: how many [stops], and what to [avoid]. */
data class RouteApp(val packageName: String, val label: String, val stops: Int = 0, val avoid: Set<Avoid> = emptySet())

sealed interface RouteEnd {
    /** Seen to have ended. */
    data class Ended(val app: String) : RouteEnd

    /** The app was told to end it, and it still shows the route or can't be seen. */
    data class Told(val app: String) : RouteEnd

    /** That app lets nobody else end its route. */
    data class NoWay(val app: String) : RouteEnd

    data object NoRoute : RouteEnd
}

/** The map apps here, the one the person [chosen] for routes, and the one that has a route. */
data class RouteApps(val all: List<RouteApp>, val chosen: RouteApp?, val running: RouteApp?)

/** The route that a map app runs. Autobahn starts routes through [NavigationPort] and guides nobody itself. */
interface RoutePort {
    fun look(): RouteLook

    /** Where that route goes, with its stops. Null when Autobahn didn't start it, and so can't know. */
    fun trip(): NavDestination?

    /** The app that a route would go to now. Null when there is none. */
    fun app(): RouteApp?

    suspend fun end(): RouteEnd

    fun apps(): RouteApps

    /** Routes open in that app from now on; null: in the one Android takes. False when that couldn't be kept. */
    fun choose(packageName: String?): Boolean
}

// ---------------------------------------------------------------- here

/** Why it isn't known where the person is, in a sentence that says what to do. */
enum class NotHere(val words: String) {
    NOT_ALLOWED("Autobahn may not see where you are. You can allow it on your phone, in Settings, Setup."),
    OFF("Location is turned off on your phone."),

    /** The person allowed the approximate position only, which can be off by a mile. */
    ROUGH_ONLY("Autobahn only knows roughly where you are. For this it needs your precise location. You can allow it on your phone, in Settings, Setup."),

    /** Neither is Autobahn on screen nor a car connected in a way that lets it look. */
    NOT_NOW("Android doesn't let Autobahn see where you are right now. Open Autobahn on your phone once."),
    NO_FIX("Your phone can't tell where you are right now."),
}

sealed interface Here {
    data class At(val latitude: Double, val longitude: Double, val accuracyM: Double, val atMs: Long) : Here {
        // Where someone is does not belong in a log.
        override fun toString(): String = "At"
    }

    data class Unknown(val why: NotHere) : Here
}

/** Where the person is, asked when a request needs it and never otherwise. Nothing keeps it. */
fun interface HerePort {
    /** [precise]: to within a street, not a district. */
    suspend fun now(precise: Boolean): Here
}

// ---------------------------------------------------------------- the parked car

/**
 * Where the car was left. [sure]: the car said that it was in Park; otherwise its connection ended there. [movedOn]: it has been
 * driven since, and where it stands now isn't known.
 */
data class ParkedSpot(
    val latitude: Double, val longitude: Double, val accuracyM: Double, val atMs: Long, val sure: Boolean, val movedOn: Boolean = false,
) {
    override fun toString(): String = "ParkedSpot"
}

/** The last spot only, on the phone only. */
interface ParkedCarPort {
    /** The phone may know the precise position, which is all it takes to remember the spot. */
    val on: Boolean

    /** The phone is connected to the car now. */
    val inCar: Boolean

    suspend fun spot(): ParkedSpot?

    /** False when it couldn't be stored. */
    suspend fun keep(at: Here.At): Boolean

    suspend fun forget()
}

// ---------------------------------------------------------------- weather

/** A place on the map that weather is asked for. [name] is what a public list of places calls it; null for a position. */
data class Spot(val name: String?, val latitude: Double, val longitude: Double)

/** Metric, as measured. [rainChance] in percent; [code] is the WMO's. */
data class WeatherHour(
    val atMs: Long, val temperature: Double, val feelsLike: Double, val rainChance: Int?, val rainMm: Double, val code: Int,
    val windKmh: Double, val gustKmh: Double,
)

data class WeatherDay(
    val date: LocalDate, val low: Double, val high: Double, val rainChance: Int?, val rainMm: Double, val code: Int, val gustKmh: Double,
)

/** [hours] from the one that runs now on, [days] from today on, both by the clocks of that place ([zone]). */
data class Forecast(val zone: ZoneId, val now: WeatherHour, val hours: List<WeatherHour>, val days: List<WeatherDay>, val retrievedAtMs: Long)

/** An official warning. [event] is the weather service's name for it. */
data class WeatherWarning(val event: String, val severe: Boolean, val fromMs: Long?, val untilMs: Long?)

sealed interface WeatherAnswer<out T> {
    data class Found<T>(val value: T) : WeatherAnswer<T>

    /** [reason] is a clause. */
    data class Unavailable(val reason: String) : WeatherAnswer<Nothing>
}

/** A forecast and official warnings. What a service gets is a name, or a position rounded to about a kilometre. */
interface WeatherPort {
    /** Whose forecast it is, in the words the service wants to be named with. */
    val source: SourceName

    /** Towns called [name], the most likely first. */
    suspend fun find(name: String): WeatherAnswer<List<Spot>>

    suspend fun forecast(at: Spot): WeatherAnswer<Forecast>

    /** Null where nobody is asked for warnings, as outside the US. That is never "no warnings". */
    suspend fun warnings(at: Spot, zone: ZoneId): WeatherAnswer<List<WeatherWarning>>?
}

data class SourceName(val words: String, val url: String)
