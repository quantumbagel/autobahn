// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.support

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.FakeAppCatalog
import dev.quantumbagel.autobahn.assistant.fake.RigCorpus
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.fake.Screens
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.PreferenceStore
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptStep
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.SessionLimits
import dev.quantumbagel.autobahn.assistant.session.ToolExecution
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tools.AppActionBounds
import dev.quantumbagel.autobahn.assistant.ways.WayBook
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.vehicle.replay.Timeline
import dev.quantumbagel.autobahn.vehicle.replay.TimelineParse
import dev.quantumbagel.autobahn.vehicle.replay.TimelineParser
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import kotlinx.coroutines.test.TestScope
import java.nio.file.Path
import java.time.DayOfWeek

fun resource(path: String): String =
    checkNotNull(object {}.javaClass.getResourceAsStream(path)) { "missing test resource $path" }.use {
        it.readBytes().toString(Charsets.UTF_8)
    }

fun corpus(): RigCorpus = RigCorpus(
    web = resource("/corpus/web.json"),
    places = resource("/corpus/places.json"),
    apps = resource("/corpus/apps.json"),
    media = resource("/corpus/media.json"),
    appUis = resource("/corpus/app-ui.json"),
)

fun timeline(name: String): Timeline = when (val p = TimelineParser.parse(resource("/timelines/$name.timeline"))) {
    is TimelineParse.Parsed -> p.timeline
    is TimelineParse.Failed -> throw AssertionError("timeline $name does not parse: ${p.errors}")
}

val TIMELINES: Map<String, Timeline> by lazy {
    listOf("drive-light-gap-park", "connect-parked", "two-parks").associateWith { timeline(it) }
}

/** A rig on the test's virtual clock. Background work dies with the test. */
fun TestScope.rig(
    screen: List<String> = listOf("tile:clock", "tile:media"),
    provider: dev.quantumbagel.autobahn.assistant.provider.ModelProvider = ScriptedProvider(),
    confirmations: ScriptedConfirmations = ScriptedConfirmations(),
    today: DayOfWeek = DayOfWeek.SATURDAY,
    storeDir: Path? = null,
    extraTools: List<Tool> = emptyList(),
    preferences: PreferenceStore = InMemoryPreferenceStore(),
    limits: SessionLimits = SessionLimits(),
    bounds: AppActionBounds = AppActionBounds(),
    initial: ((FakeAppCatalog) -> ScreenDocument)? = null,
    savedPlaces: List<SavedPlace> = emptyList(),
    corpus: RigCorpus = corpus(),
    cautiousInApps: Boolean = true,
    ways: WayBook? = null,
    signals: SignalRegistry = SignalRegistry.standard(),
): AssistantRig = AssistantRig(
    now = { 1_000_000L + testScheduler.currentTime },
    scope = backgroundScope,
    corpus = corpus,
    initialScreen = initial ?: { Screens.row(screen, it) },
    storeDir = storeDir,
    provider = provider,
    confirmations = confirmations,
    today = today,
    extraTools = extraTools,
    preferences = preferences,
    limits = limits,
    appActionBounds = bounds,
    savedPlaces = savedPlaces,
    cautiousInApps = cautiousInApps,
    ways = ways,
    signals = signals,
)

fun call(name: String, vararg args: Pair<String, Any?>): Move.Call = Move.Call(name, obj(*args))

/** Lets background work (voice turns started by the microphone) run, on virtual time. */
fun TestScope.settle(ms: Long = 10_000) {
    testScheduler.advanceTimeBy(ms)
    testScheduler.runCurrent()
}

fun step(vararg moves: Move): ScriptStep = ScriptStep.Moves(moves.toList())

fun say(text: String): ScriptStep = ScriptedProvider.say(text)

fun TurnOutcome.exec(tool: String): ToolExecution =
    executions.lastOrNull { it.tool == tool } ?: throw AssertionError("no $tool call in $executions")

fun TurnOutcome.fact(tool: String, key: String): String? =
    exec(tool).result.facts[key]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content ?: it.toString() }
