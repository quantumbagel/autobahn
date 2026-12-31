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
import dev.quantumbagel.autobahn.assistant.android.provider.VaultChatProvider
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.gate.AppPermissions
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.gate.InMemoryGrantStore
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.assistant.port.*
import dev.quantumbagel.autobahn.assistant.provider.*
import dev.quantumbagel.autobahn.assistant.session.AssistantSession
import dev.quantumbagel.autobahn.assistant.session.SessionLimits
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.tools.*
import dev.quantumbagel.autobahn.assistant.ways.SearchDoors
import dev.quantumbagel.autobahn.assistant.ways.WayBook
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
            InstalledApp(pkg, name, true, false, if (pkg == PROBE) "accessibility" else null)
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
        check(target.endpoint == GOOGLE && target.model == "gemini-3.5-flash-lite")
        val key = platform.vault(CredentialField.PROVIDER_KEY)
        check(key.isConfigured)
        val real = VaultChatProvider(platform.http(), { target }, key)
        return object : ModelProvider {
            override suspend fun respond(request: ModelRequest, sink: ModelSink) {
                check(++rounds <= 30 && hosting.on() && c.car.state.value.phase == CarLinkPhase.NONE)
                val screen = request.context.getValue("screen").jsonObject
                val clean = JsonObject(screen - setOf("saved_layouts", "layout", "sets", "put_away"))
                check(screen.getValue("windows").jsonArray.all {
                    val content = it.jsonObject.getValue("shows").jsonPrimitive.content
                    content.removePrefix("app:") in labels
                })
                real.respond(request.copy(context = JsonObject(request.context + ("screen" to clean))), sink)
            }
        }
    }

    private fun session(scope: CoroutineScope): AssistantSession {
        val dashboard = checkNotNull(runtime.session?.dashboard)
        val grants = AppPermissions(InMemoryGrantStore()).apply { grant(PROBE, Grant.CONTROL) }
        val probeOnly = AssistedControlHub.host == null && Args.flag("probeRunner")
        report("probeRunner", probeOnly)
        val real = AssistedAppControl(
            host = { if (probeOnly) ProbeWindowHost else AssistedControlHub.host },
            grants = grants, clock = c.clock, hosting = hosting,
            paneApp = { id -> (editor.live.layout.content(id) as? PaneContent.App)?.takeIf { it.packageName == PROBE } },
        )
        val restricted = object : AppControlPort by real {
            override fun availability(packageName: String) = if (packageName == PROBE) real.availability(packageName)
                else ControlAvailability.Unavailable("Only the test probe is operable.")
            override suspend fun inspect(binding: PaneBinding, find: String?) = if (binding.packageName == PROBE) real.inspect(binding, find) else null
            override suspend fun act(binding: PaneBinding, action: UiAction): ActOutcome {
                if (binding.packageName != PROBE || action.kind != UiActionKind.TYPE || action.text == null ||
                    action.text != permittedText) return ActOutcome.Refused("Not a fixture edit")
                return real.act(binding, action).also { if (it == ActOutcome.Done) writes++ }
            }
        }
        val log = EditLog()
        val tools = ToolRegistry.of(listOf(
            InstalledAppsTool(apps), WindowPlaceTool(dashboard, log), WindowChangeTool(dashboard, log), WindowCloseTool(dashboard, log),
            AppActionTool(restricted, dashboard, c.clock, doors = SearchDoors(WayBook(InMemoryPreferenceStore())) { 0 }),
        ))
        return AssistantSession(
            provider(), tools, c.deviceMonitor, ConfirmationPort { ConfirmationAnswer.DECLINED }, c.clock, scope,
            dashboard, apps, permissions = grants, memory = LongTermMemory(InMemoryPreferenceStore(), c.clock),
            limits = SessionLimits(maxToolRounds = 4, maxAppRounds = 5, providerTimeoutMs = 20_000, turnTimeoutMs = 50_000, appTurnExtraMs = 10_000),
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
        val result = onEditor { session.submit(UserInput.Speech(request)) }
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
            check(c.car.state.value.phase == CarLinkPhase.NONE && !runtime.session!!.busy)
            if (!Args.flag("probeRunner")) Device.await("assisted control service", 10_000) { AssistedControlHub.host != null }
            val original = onEditor { editor.live }
            val named = onEditor { editor.namedScreenLayouts }
            report("checkpoint", original.revision)
            val scope = CoroutineScope(SupervisorJob() + c.controller.editorDispatcher)
            val session = onEditor { session(scope) }
            val failures = mutableListOf<String>()
            try {
                val p = PaneId("p1")
                val probe = PaneContent.App(PROBE, labels.getValue(PROBE))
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
                    if (!turn(session,"third", "Put the installed Clock app below Calculator. Leave the probe where it is. Replace the text in the probe's editable field with Lunar 73, without submitting it.", "Lunar 73") {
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
                    check(editor.live.sameContentAs(original) && editor.namedScreenLayouts == named)
                }
                Device.await("original screen restored") { Device.home.document?.sameContentAs(original) == true }
                report("restored", true)
            }
            assertTrue("Missed checks: $failures", failures.isEmpty())
        }
    }

    private companion object {
        const val GOOGLE = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions"
        const val PROBE = Probe.PACKAGE
        const val CALC = "com.sec.android.app.popupcalculator"
        const val CLOCK = "com.sec.android.app.clockpackage"
    }
}
