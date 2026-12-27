// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.assistant.android.AndroidAssistantPlatform
import dev.quantumbagel.autobahn.assistant.android.control.AssistedAppControl
import dev.quantumbagel.autobahn.assistant.android.control.AssistedControlHub
import dev.quantumbagel.autobahn.assistant.android.ports.WorkflowFiles
import dev.quantumbagel.autobahn.assistant.android.provider.VaultChatProvider
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.gate.AppPermissions
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.json.arrOrEmpty
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.json.str
import dev.quantumbagel.autobahn.assistant.port.*
import dev.quantumbagel.autobahn.assistant.provider.*
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.session.SessionLimits
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.tools.*
import dev.quantumbagel.autobahn.assistant.workflow.Workflow
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowBook
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowOp
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStep
import dev.quantumbagel.autobahn.assistant.workflow.preview
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.core.edit.*
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.*
import dev.quantumbagel.autobahn.talk.AppWindowsHosting
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Opt-in, billable tablet check. The real task provider plans changes on a temporary test layout. No microphone,
 * saved preferences, private app catalog, screen text or device controls. Only the probe can receive synthetic text.
 * The original screen is restored by revision; the test edits remain in the editor's history.
 */
@RunWith(AndroidJUnit4::class)
@androidx.test.filters.SdkSuppress(minSdkVersion = 30)
class S27_LiveWindowTasksTest {
    private val c get() = Device.container
    private val runtime get() = c.assistant.runtime
    private val editor get() = checkNotNull(c.controller.editor)
    private val labels = mapOf(PROBE to "probe (embeddable)", CALC to "Calculator", CLOCK to "Clock")
    private val apps = object : AppCatalogPort {
        override fun installed() = labels.map { (pkg, name) ->
            InstalledApp(pkg, name, setOf(HostingMode.EMBEDDED), false, if (pkg == PROBE) "accessibility" else null)
        }
    }
    private val hosting = AppWindowsHosting(
        home = { c.controller }, askedOnCar = { false }, displayOf = { n, g -> c.windows.displayOf(n, g) },
        sendBack = {}, mode = { c.windows.mode.value },
    )
    private var rounds = 0
    private var permittedText: String? = null
    private var writes = 0

    private fun report(key: String, value: Any) = Device.instrumentation.sendStatus(2, Bundle().apply {
        putString("windows.$key", value.toString())
    })

    private fun <T> onEditor(block: suspend CoroutineScope.() -> T): T =
        runBlocking { withContext(c.controller.editorDispatcher, block) }

    private fun edit(op: EditOp) {
        val result = editor.submit(EditRequest(UUID.randomUUID().toString(), EditSource.SYSTEM, editor.live.revision, op))
        check(result is EditResult.Committed) { "Fixture edit failed: ${result.javaClass.simpleName}" }
    }

    private fun provider(): ModelProvider {
        val platform = AndroidAssistantPlatform(Device.instrumentation.targetContext)
        val target = checkNotNull(runtime.settings.value.settings.provider.target())
        if (Args.flag("mach12")) {
            check(target.endpoint == "https://api.mach12.net/llm/v1/chat/completions" && target.model == "claude-sonnet-5-6")
        } else {
            check(target.endpoint == GOOGLE && target.model == "gemini-3.5-flash-lite")
        }
        val key = platform.vault(CredentialField.PROVIDER_KEY)
        check(key.isConfigured)
        val real = VaultChatProvider(platform.http(), { target }, key)
        return object : ModelProvider {
            override suspend fun respond(request: ModelRequest, sink: ModelSink) {
                check(++rounds <= 30 && hosting.on() && c.car.state.value.phase == CarLinkPhase.NONE)
                val screen = request.context.getValue("screen").jsonObject
                val clean = JsonObject(screen - "named_screens" - "active_screen")
                check(screen.getValue("panes").jsonArray.all {
                    val content = it.jsonObject.getValue("content").jsonPrimitive.content
                    content.removePrefix("app:") in labels
                })
                real.respond(request.copy(context = JsonObject(request.context + ("screen" to clean))), sink)
            }
        }
    }

    /** Without a [model] this is the live, billable session. */
    private fun session(
        scope: CoroutineScope,
        model: ModelProvider? = null,
        confirmations: ConfirmationPort = ConfirmationPort { ConfirmationAnswer.DECLINED },
        workflows: WorkflowBook = WorkflowBook(),
    ): AssistantSession {
        val dashboard = checkNotNull(runtime.session?.dashboard)
        val grants = AppPermissions().apply { grant(PROBE, Grant.CONTROL) }
        val probeOnly = AssistedControlHub.host == null && Args.flag("probeRunner")
        report("probeRunner", probeOnly)
        val real = AssistedAppControl(
            host = { if (probeOnly) ProbeWindowHost else AssistedControlHub.host }, optedIn = { runtime.settings.value.settings.assistedControlOptIn },
            grants = grants, clock = c.clock, hosting = hosting,
            paneApp = { id -> (editor.live.layout.content(id) as? PaneContent.App)?.takeIf { it.packageName == PROBE } },
        )
        val restricted = object : AppControlPort by real {
            override fun availability(packageName: String) = if (packageName == PROBE) real.availability(packageName)
                else ControlAvailability.Unavailable("Only the test probe is operable.")
            override suspend fun inspect(binding: PaneBinding) = if (binding.packageName == PROBE) real.inspect(binding) else null
            override suspend fun act(binding: PaneBinding, action: UiAction): ActOutcome {
                if (binding.packageName != PROBE || action.kind != UiActionKind.TYPE || action.text == null ||
                    action.text != permittedText) return ActOutcome.Refused("Not a fixture edit")
                return real.act(binding, action).also { if (it == ActOutcome.Done) writes++ }
            }
        }
        val log = LayoutRecoveryLog()
        val tools = ToolRegistry.of(listOf(
            InstalledAppsTool(apps), LayoutPlaceTool(dashboard, log), LayoutSwapTool(dashboard, log),
            LayoutResizeTool(dashboard, log), LayoutCloseTool(dashboard, log), LayoutFullscreenTool(dashboard, log),
            AppActionTool(restricted, dashboard, c.clock),
        ))
        return AssistantSession(
            model ?: provider(), tools, c.deviceMonitor, confirmations, c.clock, scope,
            dashboard, apps, permissions = grants,
            limits = SessionLimits(maxToolRounds = 4, maxAppRounds = 5, providerTimeoutMs = 20_000, turnTimeoutMs = 50_000, appTurnExtraMs = 10_000),
            workflows = workflows,
        )
    }

    private fun pane(pkg: String) = Device.home.document?.layout?.panes?.singleOrNull {
        (it.content as? PaneContent.App)?.packageName == pkg
    }?.id

    private fun bounds(pkg: String) = Device.solved().pane(checkNotNull(pane(pkg)))!!.boundsDp

    private fun interactive(vararg packages: String): Boolean {
        val doc = Device.home.document ?: return false
        if (doc.layout.panes.size != packages.size || doc.fullscreen != null) return false
        val displays = packages.map { pkg ->
            val id = pane(pkg) ?: return false
            if (Device.home.appPanes[id]?.state != PaneState.INTERACTIVE) return false
            Device.onMain { c.appPaneControls.displayFor(pkg) } ?: return false
        }
        return displays.all { it > 0 } && displays.distinct().size == packages.size
    }

    private fun typed(words: String): Boolean {
        val d = Device.onMain { c.appPaneControls.displayFor(PROBE) } ?: return false
        val ui = Device.ui
        val info = ui.serviceInfo
        if (info.flags and AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS == 0) {
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
            ui.serviceInfo = info
        }
        if (android.os.Build.VERSION.SDK_INT >= 34) ui.clearCache()
        fun found(n: AccessibilityNodeInfo): Boolean = n.packageName?.toString() == PROBE &&
                ((n.isEditable && n.text?.toString() == words) || (0 until n.childCount).any { n.getChild(it)?.let(::found) == true })
        return ui.windowsOnAllDisplays.get(d).orEmpty().any { it.root?.let(::found) == true }
    }

    private fun turn(session: AssistantSession, tag: String, request: String, words: String? = null, verify: () -> Boolean): Boolean {
        // Space distinct user requests on low-quota accounts. Never retry a failed turn after a side effect.
        if (rounds > 0) SystemClock.sleep(15_000)
        val before = rounds
        writes = 0
        permittedText = words
        val start = SystemClock.elapsedRealtime()
        val result = onEditor { session.submitAgentTask(request) }
        report("$tag.ms", SystemClock.elapsedRealtime() - start)
        report("$tag.rounds", rounds - before)
        report("$tag.status", result.status.name + (result.failure?.kind?.name ?: ""))
        report("$tag.steps", result.executions.joinToString { "${it.tool}:${it.result.status}" })
        val passed = try {
            Device.await("$tag effect", 6_000, verify)
            true
        } catch (_: AssertionError) {
            false
        }
        report("$tag.writes", writes)
        val layout = Device.home.document!!.layout
        report("$tag.screen", labels.keys.filter { pane(it) != null }.joinToString { pkg ->
            val id = pane(pkg)!!
            val slot = Device.solved().pane(id)?.boundsDp
            "${labels[pkg]}:${Device.home.appPanes[id]?.state}@${slot?.x?.toInt()},${slot?.y?.toInt()} ${slot?.width?.toInt()}x${slot?.height?.toInt()}"
        })
        report("$tag.panes", layout.panes.size)
        report("$tag.verified", passed)
        return passed && result.status == TurnStatus.COMPLETED && writes == (if (words == null) 0 else 1)
    }

    @Test
    fun compoundRequestsInRealWindows() {
        assumeTrue("live model charges apply", Args.flag("liveWindows"))

        DeviceLock.requireUnlocked()
        Probe.assumeInstalled()
        check(labels.keys.all { Device.instrumentation.targetContext.packageManager.getLaunchIntentForPackage(it) != null })
        Device.launch().use {
            Device.await("App windows and assistant ready", 20_000) {
                hosting.on() && runtime.session != null && Device.home.ready && Device.home.document != null
            }
            check(c.car.state.value.phase == CarLinkPhase.NONE && !Device.home.editing && !runtime.session!!.busy)
            check(runtime.settings.value.settings.assistedControlOptIn)
            if (!Args.flag("probeRunner")) Device.await("assisted control service", 10_000) { AssistedControlHub.host != null }
            val original = onEditor { check(!editor.hasUnsavedChanges); editor.live }
            val named = onEditor { editor.namedScreenLayouts }
            report("checkpoint", original.revision)
            val scope = CoroutineScope(SupervisorJob() + c.controller.editorDispatcher)
            val session = onEditor { session(scope) }
            val failures = mutableListOf<String>()
            try {
                val p = PaneId("p1")
                val probe = PaneContent.App(PROBE, HostingMode.EMBEDDED, labels.getValue(PROBE))
                onEditor { edit(EditOp.ReplaceScreen(ScreenLayout(listOf(Pane(p, probe)), LayoutNode.Leaf(p)))) }
                Device.await("probe live", 25_000) { interactive(PROBE) }
                val split = { interactive(PROBE, CALC) && bounds(PROBE).x < bounds(CALC).x && typed("Orbit 42") }
                if (!turn(session, "split", "Open Calculator in a new window on the right of the probe. Then type Orbit 42 into the probe's editable field. Don't press Enter or submit it.", "Orbit 42", split)) {
                    failures += "split"
                }
                if (pane(CALC) != null && pane(PROBE) != null) {
                    if (!turn(session,"swap", "Swap those two windows. Then make Calculator wider by one step, without closing either window.") {
                        interactive(PROBE, CALC) && bounds(CALC).x < bounds(PROBE).x && bounds(CALC).width > bounds(PROBE).width
                    }) failures += "swap"
                    if (!turn(session,"third", "Put the installed Clock app, not the clock tile, below Calculator. Leave the probe where it is. Replace the text in the probe's editable field with Lunar 73, without submitting it.", "Lunar 73") {
                        interactive(PROBE, CALC, CLOCK) && bounds(CLOCK).y > bounds(CALC).y && bounds(PROBE).x > bounds(CALC).x && typed("Lunar 73")
                    }) failures += "third"
                    if (!turn(session,"focus", "Close just the Clock app window, then show the probe full screen. Keep Calculator open behind it.") {
                        pane(CLOCK) == null && pane(CALC) != null && pane(PROBE) != null && Device.home.document?.fullscreen == pane(PROBE) && Device.onMain { c.appPaneControls.displayFor(PROBE) } != null
                    }) failures += "focus"
                    if (!turn(session,"restore", "Exit full screen. Swap the two remaining windows again and make the probe wider than Calculator.") {
                        interactive(PROBE, CALC) && bounds(PROBE).x < bounds(CALC).x && bounds(PROBE).width > bounds(CALC).width
                    }) failures += "restore"
                } else failures += "missing pair"
            } finally {
                onEditor {
                    session.close()
                    scope.cancel()
                    if (!editor.live.sameContentAs(original)) edit(EditOp.RestoreRevision(original.revision))
                    check(editor.saved.sameContentAs(original) && !editor.hasUnsavedChanges && editor.namedScreenLayouts == named)
                }
                Device.await("original screen restored") { Device.home.document?.sameContentAs(original) == true }
                report("restored", true)
            }
            assertTrue("Missed checks: $failures", failures.isEmpty())
        }
    }

    /** The pane showing [pkg], from the request the scripted model was sent. */
    private fun sentPane(view: ScriptView, pkg: String): String =
        view.request.context.getValue("screen").jsonObject.arrOrEmpty("panes").map { it.jsonObject }
            .single { it.str("content") == "app:$pkg" }.str("pane")!!

    /** The only field that takes text, from this turn's newest look at the app: node ids of an earlier one are stale. */
    private fun sentField(view: ScriptView): String =
        view.toolOutputsThisTurn.last { it.name == "app_action" }.content.arrOrEmpty("items").map { it.jsonObject }
            .single { item ->
                item.getValue("fields").jsonObject.arrOrEmpty("actions").any { it.jsonPrimitive.content == "type" }
            }.str("id")!!

    /**
     * Offline: a scripted model arranges real windows in two recorded turns, then a new session replays the saved workflow
     * with other text and no model. The saved file is in a directory of its own, never the app's workflow store.
     */
    @Test
    fun savedWorkflowReplaysWithFreshText() {
        assumeTrue("changes real App windows; pass -e offlineWorkflow true", Args.flag("offlineWorkflow"))

        DeviceLock.requireUnlocked()
        Probe.assumeInstalled()
        check(listOf(PROBE, CALC).all { Device.instrumentation.targetContext.packageManager.getLaunchIntentForPackage(it) != null })
        Device.launch().use {
            Device.await("App windows and assistant ready", 20_000) {
                hosting.on() && runtime.session != null && Device.home.ready && Device.home.document != null
            }
            check(c.car.state.value.phase == CarLinkPhase.NONE && !Device.home.editing && !runtime.session!!.busy)
            check(runtime.settings.value.settings.assistedControlOptIn)
            if (!Args.flag("probeRunner")) Device.await("assisted control service", 10_000) { AssistedControlHub.host != null }
            val original = onEditor { check(!editor.hasUnsavedChanges); editor.live }
            val named = onEditor { editor.namedScreenLayouts }
            report("checkpoint", original.revision)

            val temp = Device.instrumentation.targetContext.cacheDir.resolve("offline-workflow-${UUID.randomUUID()}")
            check(temp.mkdirs())
            val scope = CoroutineScope(SupervisorJob() + c.controller.editorDispatcher)
            val sessions = mutableListOf<AssistantSession>()

            // One question at a time may be approved, and only the exact one the next step should ask.
            var expected: ((ConfirmationRequest) -> Boolean)? = null
            var approved = 0
            var declined = 0
            val confirmations = ConfirmationPort { request ->
                if (expected?.invoke(request) == true) {
                    expected = null
                    approved++
                    ConfirmationAnswer.APPROVED
                } else {
                    declined++
                    ConfirmationAnswer.DECLINED
                }
            }

            // Every step builds on the one before it, so the first miss ends the run.
            fun must(step: String, ok: Boolean) {
                if (!ok) report("failed", step)
                assertTrue("Missed check: $step", ok)
            }
            fun open(model: ScriptedProvider) = onEditor {
                session(scope, model, confirmations, WorkflowBook(WorkflowFiles.store(temp))).also { sessions += it }
            }
            fun reset() {
                val p = PaneId("p1")
                val probe = PaneContent.App(PROBE, HostingMode.EMBEDDED, labels.getValue(PROBE))
                onEditor { edit(EditOp.ReplaceScreen(ScreenLayout(listOf(Pane(p, probe)), LayoutNode.Leaf(p)))) }
                Device.await("probe live", 25_000) { interactive(PROBE) }
            }
            fun arranged() = interactive(PROBE, CALC) && bounds(PROBE).x < bounds(CALC).x &&
                    bounds(CALC).width > bounds(PROBE).width
            fun savedFiles() = temp.walkTopDown().filter { it.isFile }.toList()

            try {
                reset()
                // Typing what the field already shows would not be seen as a change.
                val first = listOf("Orbit 42", "Orbit 58").first { !typed(it) }
                val workbench = Workflow(
                    "Workbench",
                    listOf(
                        WorkflowStep(WorkflowOp.PLACE, "app:$CALC", "app:$PROBE", "end"),
                        WorkflowStep(WorkflowOp.RESIZE, "app:$CALC", option = "bigger"),
                        WorkflowStep(WorkflowOp.TYPE, "app:$PROBE"),
                    ),
                )
                val script = ScriptedProvider()
                val recording = open(script)
                must("start", turn(recording, "start", "Start recording workflow Workbench") { true })

                script.enqueue(
                    ScriptedProvider.react { view ->
                        listOf(Move.Call("layout_place", obj("content" to "app:$CALC", "beside" to sentPane(view, PROBE), "side" to "end")))
                    },
                    ScriptedProvider.say("Done."),
                )
                must("place", turn(recording, "place", "Open Calculator in a new window on the right of the probe.") {
                    interactive(PROBE, CALC) && bounds(PROBE).x < bounds(CALC).x
                })
                must("placeScript", script.remainingSteps == 0)

                script.enqueue(
                    ScriptedProvider.react { view ->
                        listOf(
                            Move.Call("layout_resize", obj("pane" to sentPane(view, CALC), "direction" to "bigger")),
                            Move.Call("app_action", obj("op" to "inspect", "pane" to sentPane(view, PROBE))),
                        )
                    },
                    ScriptedProvider.react { view ->
                        listOf(
                            Move.Call("app_action", obj("op" to "act", "node" to sentField(view), "action" to "type", "text" to first)),
                            Move.Call("app_action", obj("op" to "finish")),
                        )
                    },
                    ScriptedProvider.say("Done."),
                )
                must("type", turn(
                    recording, "type",
                    "Make Calculator wider by one step. Then type $first into the probe's editable field. Don't press Enter or submit it.",
                    first,
                ) { arranged() && typed(first) })
                must("typeScript", script.remainingSteps == 0)
                val built = bounds(PROBE) to bounds(CALC)
                val requests = script.requests.size
                report("record.modelRequests", requests)
                must("nothingApprovedYet", approved == 0 && savedFiles().isEmpty())

                expected = {
                    it.kind == ConsequenceKind.REMEMBER_PREFERENCE && it.tool == "workflow" &&
                            workbench.name in it.whatWillHappen && it.whatWillHappen.endsWith("\n" + workbench.preview())
                }
                must("finish", turn(recording, "finish", "Finish recording") { true })
                must("saveConfirmed", approved == 1 && script.requests.size == requests)
                must("oneFile", savedFiles().size == 1)
                val stored = savedFiles().single().readText()
                report("stored.chars", stored.length)
                must("noTextStored", first !in stored && !stored.contains("orbit", ignoreCase = true))
                onEditor { recording.close() }

                val silent = ScriptedProvider()
                val replaying = open(silent)
                must("reopened", onEditor { replaying.workflows.view() } == listOf(workbench))
                reset()
                val fresh = "Lunar 73"
                must("freshTextAbsent", !typed(fresh))
                expected = {
                    it.kind == ConsequenceKind.UNCLASSIFIED_APP_ACTION && it.tool == "workflow" &&
                            it.whatWillHappen.startsWith("Type \"$fresh\" into the only text field of ${labels.getValue(PROBE)},")
                }
                must("replay", turn(replaying, "replay", "Run Workbench with $fresh", fresh) {
                    arranged() && (bounds(PROBE) to bounds(CALC)) == built && typed(fresh)
                })
                report("replay.modelRequests", silent.requests.size)
                must("replayWithoutModel", silent.requests.isEmpty() && script.requests.size == requests)
                must("typingConfirmed", approved == 2)
                must("storeUnchanged", savedFiles().singleOrNull()?.readText() == stored)
            } finally {
                report("confirmed", approved)
                report("declined", declined)
                try {
                    onEditor {
                        sessions.forEach { it.close() }
                        scope.cancel()
                        if (!editor.live.sameContentAs(original)) edit(EditOp.RestoreRevision(original.revision))
                        check(editor.saved.sameContentAs(original) && !editor.hasUnsavedChanges && editor.namedScreenLayouts == named)
                    }
                    Device.await("original screen restored") { Device.home.document?.sameContentAs(original) == true }
                    report("restored", true)
                } finally {
                    report("tempDeleted", temp.deleteRecursively())
                }
            }
        }
    }

    private companion object {
        const val GOOGLE = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"
        const val PROBE = Probe.PACKAGE
        const val CALC = "com.sec.android.app.popupcalculator"
        const val CLOCK = "com.sec.android.app.clockpackage"
    }
}
