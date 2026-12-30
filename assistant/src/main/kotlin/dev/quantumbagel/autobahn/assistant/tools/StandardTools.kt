// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.vehicle.signals.UnitSystem
import dev.quantumbagel.autobahn.assistant.dashboard.DashboardHost
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.port.AppCatalogPort
import dev.quantumbagel.autobahn.assistant.port.AppControlPort
import dev.quantumbagel.autobahn.assistant.port.MediaCatalogPort
import dev.quantumbagel.autobahn.assistant.port.NavigationPort
import dev.quantumbagel.autobahn.assistant.port.PhoneLockPort
import dev.quantumbagel.autobahn.assistant.port.PlacesPort
import dev.quantumbagel.autobahn.assistant.port.PlayerPort
import dev.quantumbagel.autobahn.assistant.port.SavedPlacesPort
import dev.quantumbagel.autobahn.assistant.port.Today
import dev.quantumbagel.autobahn.assistant.port.WebSearchPort
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import kotlinx.serialization.json.JsonPrimitive

/** Keeps a preference for future conversations, only after the person confirms exactly what will be kept. */
class RememberPreferenceTool(private val memory: LongTermMemory) : Tool {
    override val name = "remember_preference"
    override val description =
        "Keep a preference for future conversations (only when the person asks to remember something). Autobahn asks them to confirm."
    override val params = listOf(
        Param("key", ParamType.STRING, "A short name, such as weekend_screen."),
        Param("value", ParamType.STRING, "What to remember."),
    )
    override val capability = ToolCapability.MEMORY
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val ownFields = setOf("key")
    override val ownMessages = true

    override fun assess(args: ToolArgs, ctx: ToolContext) = Assessment(
        consequence = Consequence(
            ConsequenceKind.REMEMBER_PREFERENCE,
            "Remember ${args.string("key")}: ${args.string("value")}."
        ),
    )

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val kept = runCatching { memory.remember(args.string("key")!!, args.string("value")!!) }.getOrElse {
            return ctx.result(this, ResultStatus.REJECTED, sentenceOf(it.message ?: "Couldn't remember that"))
        }
        return ctx.result(
            this,
            ResultStatus.OK,
            "Remembered ${kept.key}.",
            facts = mapOf("key" to JsonPrimitive(kept.key))
        )
    }
}

class ForgetPreferenceTool(private val memory: LongTermMemory) : Tool {
    override val name = "forget_preference"
    override val description = "Forget a kept preference."
    override val params = listOf(Param("key", ParamType.STRING, "The preference's name."))
    override val capability = ToolCapability.MEMORY
    override val sensitivity = Sensitivity.CHANGE
    override val ownMessages = true

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val key = runCatching { LongTermMemory.normalizeKey(args.string("key")!!) }.getOrNull()
            ?: return ctx.result(this, ResultStatus.REJECTED, "That isn't something I remember.")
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
    ): ToolRegistry {
        val tools = ArrayList<Tool>()
        ports.web?.let { tools += WebSearchTool(it) }
        ports.places?.let {
            tools += PlacesSearchTool(it, ports.today)
            tools += PlacesCompareTool(ports.today)
            tools += PlaceHoursTool(ports.today)
        }
        ports.apps?.let { tools += InstalledAppsTool(it) }
        ports.media?.let {
            tools += MediaSearchTool(it)
            tools += MediaControlTool(it, ports.player)
        }
        ports.navigation?.let { tools += NavigateTool(it, ports.savedPlaces, dashboard?.lock ?: PhoneLockPort { null }) }
        tools += VehicleReadingTool(monitor, units, unreadable)
        dashboard?.let { host ->
            val log = LayoutRecoveryLog()
            tools += listOf(
                LayoutDescribeTool(host),
                LayoutPlaceTool(host, log),
                LayoutResizeTool(host, log),
                LayoutSwapTool(host, log),
                LayoutCloseTool(host, log),
                LayoutFullscreenTool(host, log),
                ScreenSaveTool(host, log),
                ScreenSwitchTool(host, log),
                ScreenDeleteTool(host, log),
                ScreenRenameTool(host, log),
                LayoutDockTool(host, log),
                LayoutMinimizeTool(host, log),
                RailPinTool(host, log),
                RailPositionTool(host, log),
                ThemeTool(host, log),
                LayoutUndoTool(host, log, ports.media, ports.player),
                LayoutResetTool(host, log),
                LayoutRecoverTool(host, log),
            )
            ports.control?.let { tools += AppActionTool(it, host, clock, appActionBounds, metrics) }
        }
        automation?.let { a ->
            tools += listOf(
                AutomationProposeTool(a, ports.apps), AutomationListTool(a), AutomationExplainTool(a),
                AutomationPauseTool(a), AutomationDeleteTool(a), AutomationDryRunTool(a),
            )
        }
        memory?.let { tools += listOf(RememberPreferenceTool(it), ForgetPreferenceTool(it)) }
        return ToolRegistry.of(tools)
    }
}
