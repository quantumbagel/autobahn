// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.tool.TakenBack
import dev.quantumbagel.autobahn.assistant.tool.TakesBack
import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.vehicle.signals.Units
import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.day.Day
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.assistant.memory.Preference
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.port.AppCatalogPort
import dev.quantumbagel.autobahn.assistant.port.AppControlPort
import dev.quantumbagel.autobahn.assistant.people.PeopleBook
import dev.quantumbagel.autobahn.assistant.people.PeopleDesk
import dev.quantumbagel.autobahn.assistant.port.AutobahnPort
import dev.quantumbagel.autobahn.assistant.port.CalendarPort
import dev.quantumbagel.autobahn.assistant.port.HerePort
import dev.quantumbagel.autobahn.assistant.port.MediaCatalogPort
import dev.quantumbagel.autobahn.assistant.port.NavigationPort
import dev.quantumbagel.autobahn.assistant.port.PageOpener
import dev.quantumbagel.autobahn.assistant.port.PeoplePorts
import dev.quantumbagel.autobahn.assistant.port.PhoneControlsPort
import dev.quantumbagel.autobahn.assistant.port.ParkedCarPort
import dev.quantumbagel.autobahn.assistant.port.PhoneLockPort
import dev.quantumbagel.autobahn.assistant.port.PlacesPort
import dev.quantumbagel.autobahn.assistant.port.PlayerPort
import dev.quantumbagel.autobahn.assistant.port.RoutePort
import dev.quantumbagel.autobahn.assistant.port.SavedPlacesPort
import dev.quantumbagel.autobahn.assistant.port.Today
import dev.quantumbagel.autobahn.assistant.port.WebPagePort
import dev.quantumbagel.autobahn.assistant.port.WeatherPort
import dev.quantumbagel.autobahn.assistant.port.WebSearchPort
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sayings
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.Topic
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.assistant.ways.SearchDoors
import dev.quantumbagel.autobahn.assistant.ways.WayBook
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import java.util.Locale
import kotlinx.serialization.json.JsonPrimitive

/** What is kept under the call's key now, if that can be told. */
private fun LongTermMemory.under(args: ToolArgs): Preference? = runCatching {
    val key = LongTermMemory.normalizeKey(args.string("key")!!)
    view().firstOrNull { it.key == key }
}.getOrNull()

/**
 * Keeps a preference for future conversations. Where there is a question, it says exactly what will be kept, and what that
 * replaces. "Undo that" forgets something new again.
 */
class RememberPreferenceTool(private val memory: LongTermMemory) : Tool, TakesBack {
    override val name = "remember_preference"
    override val group = ToolGroup.MEMORY
    override val sayings = Sayings(Topic.MEMORY, "Remember that I like jazz")
    override val plain = PlainWords("That is remembered.", "remembering that")
    override val description =
        "Keep something for future conversations, only when the person asks to remember it. It is sent with every request, so never keep an address or where a place is: place_keep does that."
    override val params = listOf(
        Param("key", ParamType.STRING, "A short name, such as weekend_screen."),
        Param("value", ParamType.STRING, "What to remember."),
    )
    override val capability = ToolCapability.MEMORY
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val ownFields = setOf("key")
    override val ownMessages = true

    /** What each call's question said would be replaced. */
    private val replaced = Assessed<Preference>()

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        if (Addresses.isOne(args.string("key"), args.string("value"))) return Assessment(noConsequenceBecause = "It is an address, which is refused.")
        val words = "Remember ${args.string("key")}: ${args.string("value")}."
        val old = memory.under(args)?.takeIf { it.value != args.string("value") }
        replaced.put(ctx, old)
        // What is kept counts as the person's wish in every later conversation, so a stranger must not be able to write it.
        val said = ctx.said(args.string("value"))
        return Assessment(
            consequence = if (old == null) Consequence(ConsequenceKind.REMEMBER_PREFERENCE, words, askedFor = said) else Consequence(
                ConsequenceKind.REPLACE_PREFERENCE, "$words This replaces \"${old.value}\", which can't be brought back.",
                always = ctx.read.isNotEmpty() && !said,
            ),
        )
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        if (Addresses.isOne(args.string("key"), args.string("value"))) return ctx.result(
            this, ResultStatus.REJECTED,
            "Not remembered this way, because it would be sent with every request. An address belongs with your saved places, which stay on your phone.",
        )
        val asked = replaced.take(ctx)
        val old = memory.under(args)?.takeIf { it.value != args.string("value") }
        if (old != null && old != asked) {
            return ctx.result(
                this, ResultStatus.REJECTED, "Nothing changed. Something else is remembered as ${old.key} now. Ask again to replace it.",
            )
        }
        val kept = runCatching { memory.remember(args.string("key")!!, args.string("value")!!) }.getOrElse {
            return ctx.result(this, ResultStatus.REJECTED, sentenceOf(it.message ?: "Couldn't remember that"))
        }
        return ctx.result(
            this,
            ResultStatus.OK,
            // Nobody may have been asked, so this is where they hear what is kept from now on.
            "Remembered ${kept.key.replace('_', ' ')}: ${sentenceOf(kept.value)}",
            facts = mapOf("key" to JsonPrimitive(kept.key)),
            outsideWords = true,
        ).copy(undo = if (old == null) "${kept.key} ${kept.value}" else null)
    }

    override suspend fun takeBack(token: String): TakenBack {
        val (key, value) = token.split(' ', limit = 2)
        val same = runCatching { memory.view().any { it.key == key && it.value == value } && memory.forget(key) }.getOrDefault(false)
        return if (same) TakenBack(true, "What you asked me to remember is forgotten again.")
        else TakenBack(false, "What you asked me to remember has changed since, so it stays.")
    }
}

class ForgetPreferenceTool(private val memory: LongTermMemory) : Tool {
    override val name = "forget_preference"
    override val group = ToolGroup.MEMORY
    override val sayings = Sayings(Topic.MEMORY, "Forget that I like jazz")
    override val plain = PlainWords("That is forgotten.", "forgetting that")
    override val forgotten = "Preference forgotten."
    override val description = "Forget a saved preference. Autobahn asks the person first."
    override val params = listOf(Param("key", ParamType.STRING, "The preference's name."))
    override val capability = ToolCapability.MEMORY
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val ownMessages = true

    /** What each call's question named. Only that is forgotten. */
    private val confirmed = Assessed<Preference>()

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val kept = memory.under(args)
        confirmed.put(ctx, kept)
        return Assessment(
            consequence = kept?.let {
                Consequence(ConsequenceKind.FORGET_PREFERENCE, "Forget ${it.key}: ${it.value}. This can't be undone.")
            },
            noConsequenceBecause = if (kept == null) "Nothing is remembered under that name." else null,
        )
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val asked = confirmed.take(ctx)
        val key = runCatching { LongTermMemory.normalizeKey(args.string("key")!!) }.getOrNull()
            ?: return ctx.result(this, ResultStatus.REJECTED, "That isn't something I remember.")
        val kept = memory.under(args)
        if (kept != null && kept != asked) {
            return ctx.result(
                this, ResultStatus.REJECTED, "Nothing was forgotten. What's remembered as $key has changed. Ask again to forget it.",
            )
        }
        return if (memory.forget(key)) ctx.result(this, ResultStatus.OK, "Forgot $key.") else ctx.result(
            this,
            ResultStatus.EMPTY,
            "Nothing is remembered as $key."
        )
    }
}

/** The ports an app wires. Any null port leaves its tools out of the registry. */
class StandardPorts(
    val web: WebSearchPort? = null,
    val places: PlacesPort? = null,
    val apps: AppCatalogPort? = null,
    val media: MediaCatalogPort? = null,
    val navigation: NavigationPort? = null,
    val control: AppControlPort? = null,
    val today: Today,
    val player: PlayerPort? = null,
    val savedPlaces: SavedPlacesPort? = null,
    val day: Day? = null,
    val pages: WebPagePort? = null,
    val opener: PageOpener? = null,
    val people: PeoplePorts? = null,
    val calendar: CalendarPort? = null,
    val phone: PhoneControlsPort? = null,
    val autobahn: AutobahnPort? = null,
    val route: RoutePort? = null,
    val here: HerePort? = null,
    val parked: ParkedCarPort? = null,
    val weather: WeatherPort? = null,
    /** The language of the phone. */
    val language: () -> Locale = { Locale.ENGLISH },
)

/** The built-in tools. An app adds its own with [ToolRegistry.with]; nothing else needs to change. */
object StandardTools {
    fun registry(
        ports: StandardPorts,
        clock: Clock,
        monitor: DrivingMonitor,
        dashboard: DashboardHost?,
        automation: AutomationHost?,
        memory: LongTermMemory?,
        metrics: AssistantMetrics? = null,
        appActionBounds: AppActionBounds = AppActionBounds(),
        units: () -> UnitSystem = { UnitSystem.METRIC },
        /** Vehicle signals that have a name, but that no car reports here. */
        unreadable: Set<SignalId> = emptySet(),
        /** What the person calls their contacts, and whom they write to here. */
        peopleBook: PeopleBook = PeopleBook(),
        hour24: () -> Boolean = { true },
        /** See [AppActionTool]. */
        cautiousInApps: Boolean = true,
        ways: WayBook = WayBook(),
    ): ToolRegistry {
        val lock = dashboard?.lock ?: PhoneLockPort { null }
        val read = { Units(units(), Locale.ROOT, hour24()) }
        val tools = ArrayList<Tool>()
        ports.day?.let { tools += listOf(TimerTool(it), ReminderTool(it), WakeTool(it), ListTool(it)) }
        val pages = WebSources()
        ports.web?.let { tools += WebSearchTool(it, WebAnswers(pages, ports.opener), ports.language) }
        ports.pages?.let { tools += WebReadTool(it, pages, ports.opener) }
        ports.opener?.let { opener ->
            tools += WebOpenTool(opener, dashboard?.lock ?: PhoneLockPort { null }) { dashboard != null && ports.control?.let { it.off == null } == true }
        }
        ports.places?.let {
            tools += PlacesSearchTool(it, ports.today, ports.here, ports.navigation, lock, ports.route, read)
            tools += PlacesCompareTool(it, ports.today)
            tools += PlaceHoursTool(it, ports.today)
        }
        ports.apps?.let { tools += InstalledAppsTool(it) { ports.route?.app()?.label } }
        ports.media?.let {
            tools += MediaSearchTool(it)
            tools += MediaControlTool(it, ports.player, MusicApps(ports.apps, ports.player) { dashboard?.view() })
        }
        ports.navigation?.let { nav ->
            val before = RoutesBefore(nav, ports.route, lock)
            tools += NavigateTool(nav, ports.savedPlaces, lock, ports.route, before)
            ports.route?.let { tools += listOf(RouteStatusTool(it), RouteChangeTool(it, nav, ports.savedPlaces, lock, before), MapAppTool(it)) }
        }
        ports.savedPlaces?.let { tools += listOf(SavedPlacesTool(it), PlaceKeepTool(it, ports.here, ports.route)) }
        ports.parked?.let { tools += ParkedCarTool(it, ports.here, ports.navigation, lock, read, memory) }
        ports.weather?.let { tools += WeatherTool(it, ports.here, ports.savedPlaces, ports.route, read) { (monitor.view().signals.reading(Signals.OUTSIDE_TEMP).value as? SignalValue.Numeric)?.amount } }
        tools += VehicleReadingTool(monitor, units, unreadable)
        dashboard?.let { host ->
            val log = EditLog()
            tools += listOf(
                WindowsDescribeTool(host),
                WindowPlaceTool(host, log),
                WindowChangeTool(host, log),
                WindowCloseTool(host, log),
                WindowAppTool(host, log),
                SetsTool(host, log),
                LayoutOpenTool(host, log),
                LayoutManageTool(host, log),
                AutobahnTool(host, log, ports.autobahn),
                UndoTool(host, log, ports.media, ports.player) { tools.filterIsInstance<TakesBack>().associateBy { (it as Tool).name } },
            )
            ports.control?.let { tools += AppActionTool(it, host, clock, appActionBounds, metrics, { app -> ports.media?.playback(app) }, cautiousInApps, SearchDoors(ways) { app -> ports.apps?.version(app) ?: 0 }) }
        }
        ports.calendar?.let { tools += listOf(CalendarReadTool(it), CalendarChangeTool(it)) }
        ports.phone?.let { tools += PhoneTool(it) }
        automation?.let { a ->
            tools += listOf(AutomationProposeTool(a, ports.apps, unreadable), AutomationListTool(a), AutomationChangeTool(a))
        }
        memory?.let { tools += listOf(RememberPreferenceTool(it), ForgetPreferenceTool(it)) }
        ports.people?.let { tools += people(it, peopleBook, ports) }
        return ToolRegistry.of(tools)
    }

    private fun people(ports: PeoplePorts, book: PeopleBook, all: StandardPorts): List<Tool> {
        val desk = PeopleDesk(ports, book)
        return buildList {
            ports.messages?.let { add(MessagesReadTool(it, desk)) }
            ports.messages?.let { add(MessageReplyTool(it, desk)) }
            if (ports.messages != null || ports.texting != null) add(MessageSendTool(desk, all.apps, all.control))
            ports.messages?.let { add(MessageHandleTool(it, desk)) }
            ports.calls?.let { add(CallStartTool(it, desk)) }
            ports.calls?.let { add(CallControlTool(it)) }
            ports.contacts?.let { add(ContactNameTool(it, desk)) }
        }
    }
}
