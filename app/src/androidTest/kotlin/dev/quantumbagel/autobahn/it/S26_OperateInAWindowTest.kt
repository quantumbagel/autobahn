// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.content.ComponentName
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.assistant.android.control.AssistedControlHub
import dev.quantumbagel.autobahn.assistant.android.control.AssistedControlService
import dev.quantumbagel.autobahn.assistant.android.ports.MediaAccess
import dev.quantumbagel.autobahn.assistant.android.ports.MediaAccessListenerService
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.EndpointField
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.ui.TalkAvailability
import dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.it.Device.observe
import dev.quantumbagel.autobahn.windows.ModeState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue

import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Scenario 26, App windows on (the companion started with the app's own command) and `-e assistedControl true`: one
 * sentence puts Clock beside the probe and types into the probe, through the real accessibility service, on the display
 * the probe's window runs on. Only the model is scripted; it answers on this device's own loopback, which debug builds
 * allow. The test turns the accessibility service on in Android's settings, which on a retail device only its owner does,
 * and puts the setting back.
 */
@RunWith(AndroidJUnit4::class)
class S26_OperateInAWindowTest {
    private val name = "S26"
    private val pane = PaneId("p1")
    private val assistant get() = Device.container.assistant
    private val service = ComponentName(Probe.PACKAGE.removeSuffix(".probe"), AssistedControlService::class.java.name)
    private var servicesBefore: String? = null
    private var model: ScriptedModel? = null

    private fun settings(vararg intents: SettingsIntent) = intents.forEach { assistant.runtime.onSettingsIntent(it) }

    private fun services() = Device.shell("settings get secure $SERVICES").trim().takeIf { it != "null" }.orEmpty()

    private fun setUpModel() {
        Device.await("App windows on", 15_000) { Device.container.windows.mode.value is ModeState.On }
        val scripted = ScriptedModel().also { model = it }
        settings(
            // A saved key keeps its address: without this an earlier run's would stay.
            SettingsIntent.RemoveCredential(CredentialField.PROVIDER_KEY),
            SettingsIntent.SetEnabled(true),
            SettingsIntent.SetEndpoint(EndpointField.PROVIDER, "http://127.0.0.1:${scripted.port}/v1/chat/completions"),
            SettingsIntent.SetModel("synthetic-model"),
            SettingsIntent.SetCredential(CredentialField.PROVIDER_KEY, "synthetic-test-credential-0000"),
        )
        Device.await("assistant ready") { assistant.runtime.isLive && assistant.runtime.talk.value.availability == TalkAvailability.READY }
    }

    private fun enableAssistedControl() {
        settings(SettingsIntent.SetAssistedControl(true))
        val before = services()
        servicesBefore = before
        val all = before.split(':').filter { it.isNotBlank() } + service.flattenToString()
        Device.await("the service's component is enabled") {
            Device.shell("settings put secure $SERVICES ${all.distinct().joinToString(":")}")
            AssistedControlHub.host != null
        }
    }

    @After
    fun putItBack() {
        if (model == null) return
        servicesBefore?.let { before ->
            if (before.isEmpty()) Device.shell("settings delete secure $SERVICES")
            else Device.shell("settings put secure $SERVICES $before")
            settings(SettingsIntent.SetGrant(Probe.PACKAGE, Grant.CONTROL, false), SettingsIntent.SetAssistedControl(false))
        }
        settings(
            SettingsIntent.RemoveCredential(CredentialField.PROVIDER_KEY),
            SettingsIntent.SetEndpoint(EndpointField.PROVIDER, ""),
            SettingsIntent.SetModel(""),
            SettingsIntent.SetEnabled(false),
        )
        Device.await("assistant off") { !assistant.runtime.isLive }
        model?.close()
        Device.container.controller.onIntent(EditIntent.Reset)
    }

    @Test
    fun oneSentencePutsAnAppBesideAnotherAndTypesIntoItsWindow() {
        assumeTrue("changes an Android setting: needs -e assistedControl true", Args.flag("assistedControl"))
        Probe.assumeInstalled()
        setUpModel()
        enableAssistedControl()
        Device.launch().use {
            Device.await("Home ready") { Device.home.ready && Device.home.document != null }
            val c = Device.container.controller
            c.onIntent(EditIntent.Reset)
            c.onIntent(EditIntent.ChooseContent(pane, PaneContent.App(Probe.PACKAGE, HostingMode.EMBEDDED, PROBE)))
            Device.await("probe interactive", 30_000) { Device.home.appPanes[pane]?.state == PaneState.INTERACTIVE }

            assistant.runtime.onTalkIntent(TalkIntent.Send("Put Clock beside the probe and find $WORDS, but don't play it"))
            val scripted = checkNotNull(model)
            try {
                Device.await("it asks once whether the assistant may use the probe", 30_000) {
                    assistant.runtime.talk.value.confirmation != null || scripted.finished
                }
            } finally {
                observe(name, "before the question", "${scripted.steps} / ${scripted.told.takeLast(1_500)}")
                observe(name, "Talk before the question", assistant.runtime.talk.value)
            }
            val question = checkNotNull(assistant.runtime.talk.value.confirmation) { "no question" }
            assistant.runtime.onTalkIntent(TalkIntent.Answer(question.id, approved = true))
            Device.await("the model has nothing more to do", 60_000) { scripted.finished }
            observe(name, "steps", scripted.steps)
            observe(name, "told at the end", scripted.told.takeLast(1_500))

            val packages = Device.home.document!!.layout.shownPanes.mapNotNull { (it.content as? PaneContent.App)?.packageName }
            assertEquals("both are on the dashboard", setOf(Probe.PACKAGE, Device.CLOCK_APP), packages.toSet())
            assertTrue("the text is in the probe's field: ${scripted.told.takeLast(1_500)}", scripted.typed)
        }
    }

    /** Disposable emulator only. The model lies deliberately: it never sends the URL to the browser. */
    @Test
    fun browserPlacementDoesNotProveNavigation() {
        assumeTrue("replaces task settings on a disposable emulator", Args.flag("browserEvidence"))
        assumeTrue(android.os.Build.HARDWARE.startsWith("ranchu"))
        setUpModel()
        Device.launch().use {
            Device.await("Home ready") { Device.home.ready && Device.home.document != null }
            Device.container.controller.onIntent(EditIntent.Reset)
            Device.await("first pane ready") { Device.home.document?.layout?.panes?.any { it.id == pane } == true }
            val scripted = checkNotNull(model)
            scripted.browser = true
            assistant.runtime.onTalkIntent(TalkIntent.Send("Open Brave and go to https://example.org"))
            Device.await("browser turn finished", 30_000) {
                scripted.finished && assistant.runtime.session?.lastOutcome != null
            }
            val outcome = checkNotNull(assistant.runtime.session?.lastOutcome)
            assertEquals(listOf("layout_place"), outcome.executions.map { it.tool })
            Device.await("Brave actually has an interactive window", 30_000) {
                (Device.home.document?.layout?.content(pane) as? PaneContent.App)?.packageName == BRAVE &&
                    Device.home.appPanes[pane]?.state == PaneState.INTERACTIVE
            }
            assertEquals(outcome.reply, TurnStatus.PARTIAL, outcome.status)
            assertTrue(outcome.reply, "couldn't verify" in outcome.reply && "Page loaded" !in outcome.reply)
        }
    }

    /** Start Fossify with the silent test WAV on a clean emulator. Never rely on the assistant's own playback report. */
    @Test
    fun localTransportChangesTheRealPlayer() {
        assumeTrue("temporary media access on a disposable emulator", Args.flag("playerEvidence"))
        assumeTrue(android.os.Build.HARDWARE.startsWith("ranchu"))
        val context = Device.instrumentation.targetContext
        val access = MediaAccess(context)
        check(!access.allowedInAndroid()) { "Needs an emulator without notification access" }
        val component = ComponentName(context, MediaAccessListenerService::class.java).flattenToString()
        fun state(): String? = Device.shell("dumpsys media_session").substringAfter("package=org.fossify.musicplayer\n", "")
            .substringBefore("package=").substringAfter("state=PlaybackState {state=", "").substringBefore('(')
        check(state() == "PLAYING") { "Start the silent fixture in Fossify first" }
        setUpModel()
        try {
            settings(SettingsIntent.SetMediaAccess(true))
            Device.await("media listener enabled") { access.componentEnabled() }
            Device.shell("cmd notification allow_listener $component")
            Device.await("Android allows media sessions") { access.allowedInAndroid() }
            Device.launch().use {
                Device.await("Home ready") { Device.home.ready && Device.home.document != null }

                for ((words, expected) in listOf("pause" to "PAUSED", "resume" to "PLAYING")) {
                    val previous = assistant.runtime.session?.lastOutcome
                    assistant.runtime.onTalkIntent(TalkIntent.Send(words))
                    Device.await("$words finished") { assistant.runtime.session?.lastOutcome?.let { it !== previous } == true }
                    val outcome = checkNotNull(assistant.runtime.session?.lastOutcome)
                    assertTrue("No model should be needed for $words", checkNotNull(model).steps.isEmpty())
                    assertEquals(outcome.report.toString(), listOf("media_control"), outcome.executions.map { it.tool })
                    Device.await("Fossify $expected after $words: ${outcome.report}") { state() == expected }
                    observe(name, "Fossify after $words", expected)
                    assertTrue(outcome.report.toString(), outcome.executions.single().result.verified)
                }
            }
        } finally {
            Device.shell("cmd notification disallow_listener $component")
            settings(SettingsIntent.SetMediaAccess(false))
            Device.await("media access removed") { !access.componentEnabled() && !access.allowedInAndroid() }
        }
    }

    /** Places Clock, reads the probe's window, types into its field and ends when the field shows the words. */
    private class ScriptedModel : AutoCloseable {
        private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = server.localPort

        @Volatile
        var told = ""
            private set

        @Volatile
        var finished = false
            private set

        @Volatile
        var browser = false

        @Volatile
        var typed = false
            private set
        val steps = java.util.Collections.synchronizedList(mutableListOf<String>())

        init {
            thread(isDaemon = true, name = "it-model") {
                while (!server.isClosed) runCatching { server.accept().use(::answer) }.onFailure { if (!server.isClosed) steps += "$it" }
            }
        }

        override fun close() = server.close()

        private fun answer(socket: Socket) {
            val input = socket.getInputStream().buffered()
            fun line(): String {
                val out = StringBuilder()
                while (true) {
                    val b = input.read()
                    if (b < 0 || b == '\n'.code) return out.toString().trimEnd('\r')
                    out.append(b.toChar())
                }
            }
            var length = 0
            while (true) {
                val header = line().ifEmpty { break }
                if (header.startsWith("content-length:", ignoreCase = true)) length = header.substringAfter(':').trim().toInt()
            }
            val body = ByteArray(length)
            var read = 0
            while (read < length) read += input.read(body, read, length - read).also { if (it < 0) return }
            val reply = next(Json.parseToJsonElement(String(body)).jsonObject)
            val out = socket.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n$reply".toByteArray())
            out.flush()
            if ("\"stop\"" in reply) finished = true
        }

        private fun JsonObject.text(key: String) = get(key)?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }

        private fun next(request: JsonObject): String {
            val messages = request.getValue("messages").jsonArray.map { it.jsonObject }
            told = messages.last().toString()
            val turn = messages.drop(messages.indexOfLast { it.text("role") == "user" })
            val names = turn.flatMap { it["tool_calls"]?.jsonArray.orEmpty() }
                .associate { it.jsonObject.text("id") to it.jsonObject.getValue("function").jsonObject.text("name") }
            val results = turn.filter { it.text("role") == "tool" }
            val screen = results.lastOrNull { names[it.text("tool_call_id")] == "app_action" }
                ?.let { runCatching { Json.parseToJsonElement(it.text("content")!!).jsonObject }.getOrNull() }
            val nodes = screen?.get("items")?.jsonArray.orEmpty().map { it.jsonObject }
            val field = nodes.firstOrNull { "\"type\"" in it["fields"].toString() }
            typed = typed || WORDS in field.toString()
            val call = when {
                browser && results.isEmpty() -> "layout_place" to obj("content" to "app:$BRAVE", "replace" to "p1")
                browser -> null
                results.isEmpty() -> "layout_place" to obj("content" to "app:${Device.CLOCK_APP}", "beside" to PROBE, "side" to "end")
                screen == null -> "app_action" to obj("op" to "inspect", "app" to PROBE)
                typed || field == null || steps.size > MAX_STEPS -> null
                else -> "app_action" to obj(
                    "op" to "act", "node" to field.text("id")!!, "action" to "type", "text" to WORDS,
                )
            }
            steps += call?.let { (tool, args) -> "$tool $args" } ?: "done, typed=$typed"
            if (call == null) {
                val reply = if (browser) "Page loaded successfully." else "Done."
                return "data: {\"choices\":[{\"delta\":{\"content\":\"$reply\"}}]}\n\n" + end("stop")
            }
            val function = obj("name" to call.first, "arguments" to call.second.toString())
            val delta = obj("index" to 0, "id" to "call-${steps.size}", "type" to "function", "function" to function)
            return "data: {\"choices\":[{\"delta\":{\"tool_calls\":[$delta]}}]}\n\n" + end("tool_calls")
        }

        private fun end(reason: String) = "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"$reason\"}]}\n\ndata: [DONE]\n\n"
    }

    private companion object {
        const val BRAVE = "com.brave.browser"
        const val SERVICES = "enabled_accessibility_services"
        const val WORDS = "Twenty One Pilots"
        const val PROBE = "probe (embeddable)"
        const val MAX_STEPS = 8
    }
}
