// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.developer

import android.content.Context
import android.os.SystemClock
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.assistant.android.audio.CarAudioSeam
import dev.quantumbagel.autobahn.assistant.android.audio.SpokenSentence
import dev.quantumbagel.autobahn.assistant.android.control.A11yNode
import dev.quantumbagel.autobahn.assistant.android.control.AssistedControlHub
import dev.quantumbagel.autobahn.assistant.android.control.AssistedControlService
import dev.quantumbagel.autobahn.assistant.android.ports.MediaAccess
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.EndpointField
import dev.quantumbagel.autobahn.assistant.android.settings.SearchKind
import dev.quantumbagel.autobahn.assistant.android.settings.SearchMode
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.ui.TalkUiState
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.voice.MicState
import dev.quantumbagel.autobahn.car.service.CarAudioFormats
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.headunit.SimulatedHeadUnit
import dev.quantumbagel.autobahn.link.message.AudioConfig
import dev.quantumbagel.autobahn.link.message.KeyCode
import dev.quantumbagel.autobahn.talk.CarAudioBridge
import dev.quantumbagel.autobahn.talk.CarAudioLink
import dev.quantumbagel.autobahn.talk.TalkSurfaceKind
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Collections
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * One request by voice through everything a car's goes through, with nobody speaking: this device's speech engine says it,
 * the simulated head unit sends that as its microphone, and Talk does the rest, with the real recognizer, model and apps.
 * The reply is what arrives at the head unit's speaker; the device itself plays nothing. `tools/voice.py` drives it.
 *
 * What was said and heard is written to this app's cache ([REPORT], [SOUND]) and nowhere else, and never logged.
 */
internal class VoiceCheck(private val context: Context, private val app: AppContainer, private val bench: BenchControl) {
    private val link = object : CarAudioLink {
        private val host get() = bench.active?.host
        override val formats get() = host?.state?.value?.audioFormats ?: CarAudioFormats()
        override fun microphone(): Flow<ByteArray> = checkNotNull(host).openMicrophone().map { it.pcm }
        override fun canPlay(source: AudioConfig) = host?.canPlayReply(source) == true
        override suspend fun play(pcm: Flow<ByteArray>, source: AudioConfig) {
            host?.playReply(pcm, source)
        }
    }
    private val audio = CarAudioBridge(link, app.scope)
    private var job: Job? = null

    /** The desk session whose Talk uses the simulated car's microphone and speaker. Others keep the phone's. */
    private var session: DeskSession? = null
    val carAudio: CarAudioSeam? get() = if (session != null && session === bench.desk) audio.seam() else null

    private val folder get() = File(context.cacheDir, "voice-check")
    val busy: Boolean get() = job?.isActive == true

    /**
     * The assistant on, with what a test device needs, from a file that the computer wrote into this app's own folder: keys are on no
     * command line and in no log that way. The file is gone before anything is done with it. What it doesn't name stays as it is.
     */
    fun setUp(): Boolean {
        val file = File(context.filesDir, SETUP)
        val text = file.takeIf { it.isFile }?.readText() ?: return false
        file.delete()
        val given = Json.parseToJsonElement(text).jsonObject.mapValues { it.value.jsonPrimitive.content }
        // Recording changes nothing else, so that it can be turned on for somebody who tests with settings of their own.
        given["record"]?.let { app.assistant.runtime.onSettingsIntent(SettingsIntent.SetRecording(it == "on")) }
        if (given.keys == setOf("record")) return true
        val intents = listOfNotNull(
            given["endpoint"]?.let { SettingsIntent.SetEndpoint(EndpointField.PROVIDER, it) },
            given["model"]?.let { SettingsIntent.SetModel(it) },
            given["word"]?.let { SettingsIntent.SetCredential(CredentialField.PROVIDER_KEY, it) },
            // A pretend search on the computer, which wants to hear the same word.
            given["search"]?.let { SettingsIntent.SetEndpoint(EndpointField.SEARCH, it) },
            given["search"]?.let { SettingsIntent.SetCredential(CredentialField.SEARCH_TOKEN, given["word"].orEmpty()) },
            given["search"]?.let { SettingsIntent.SetSearchMode(SearchKind.WEB, if (it.isEmpty()) SearchMode.OFF else SearchMode.CUSTOM) },
            given["tavily"]?.let { SettingsIntent.SetCredential(CredentialField.TAVILY_KEY, it) },
            given["tavily"]?.let { SettingsIntent.SetSearchMode(SearchKind.WEB, SearchMode.DIRECT) },
            SettingsIntent.SetEnabled(true),
        )
        intents.forEach(app.assistant.runtime::onSettingsIntent)
        // The computer allows both in Android, which it can do only for what Android lists.
        MediaAccess(context).offer()
        AssistedControlService.offer(context)
        return true
    }

    fun forgetWord() {
        for (field in listOf(CredentialField.PROVIDER_KEY, CredentialField.SEARCH_TOKEN)) {
            app.assistant.runtime.onSettingsIntent(SettingsIntent.RemoveCredential(field))
        }
        folder.deleteRecursively()
    }

    /**
     * Everything the accessibility service reads on [displayId], for looking at what an app says about itself. It is written to
     * this app's cache like the rest, so it is for apps on a test device.
     */
    fun tree(displayId: Int): Int {
        var nodes = 0
        fun read(n: A11yNode, depth: Int): JsonObject {
            nodes++
            val all = listOf(
                "class" to n.className, "text" to n.text, "says" to n.contentDescription, "hint" to n.hint, "id" to n.viewId, "role" to n.roleDescription,
                "web" to n.webRole, "state" to n.state, "tooltip" to n.tooltip, "pane" to n.paneTitle, "expanded" to n.expanded, "span" to n.span?.toString(),
                "box" to n.box?.toString(), "input" to n.inputType.takeIf { it != 0 },
            ).filter { it.second != null }
            val flags = listOfNotNull(
                "click".takeIf { n.clickable }, "edit".takeIf { n.editable }, "enter".takeIf { n.submittable }, "on".takeIf { n.scrollsOn }, "back".takeIf { n.scrollsBack },
                "item".takeIf { n.item }, "checkable".takeIf { n.checkable }, "checked".takeIf { n.checked }, "selected".takeIf { n.selected }, "heading".takeIf { n.heading },
                "busy".takeIf { n.busy }, "disabled".takeIf { !n.enabled }, "hidden".takeIf { !n.visible }, "password".takeIf { n.isPassword },
            )
            val children = if (depth > 70 || nodes > 4_000) emptyList() else (0 until n.childCount).mapNotNull { n.child(it)?.let { c -> read(c, depth + 1) } }
            return obj(*(all + ("flags" to flags) + ("children" to children)).toTypedArray())
        }
        val windows = AssistedControlHub.host?.windows(displayId).orEmpty().map { w ->
            obj("app" to w.packageName, "system" to w.system, "focused" to w.focused, "root" to w.root?.let { read(it, 0) })
        }
        folder.mkdirs()
        File(folder, "tree.json").writeText(obj("windows" to windows).toString())
        return nodes
    }

    /** Presses Talk on [surface] and says [sentence] once the microphone is open; blank says nothing at all. */
    fun say(sentence: String, surface: TalkSurfaceKind, sim: SimulatedHeadUnit): Boolean {
        if (busy) return false
        session = bench.desk
        File(folder, REPORT).delete()
        job = app.scope.launch(Dispatchers.Default) {
            val report = try {
                turn(sentence, surface, sim)
            } catch (e: IllegalStateException) {
                obj("problem" to e.message)
            }
            folder.mkdirs()
            File(folder, REPORT).writeText(report.toString())
        }
        return true
    }

    private suspend fun turn(sentence: String, surface: TalkSurfaceKind, sim: SimulatedHeadUnit): JsonObject {
        val talk = app.assistant.runtime.talk
        val session = checkNotNull(app.assistant.runtime.session) { "the assistant is off" }
        val speech = if (sentence.isBlank()) ByteArray(0) else SpokenSentence.pcm(context, sentence)
        val events = Collections.synchronizedList(mutableListOf<Pair<Long, JsonObject>>())
        fun note(what: String, vararg more: Pair<String, Any?>) {
            events += SystemClock.elapsedRealtime() to obj("what" to what, *more)
        }
        val answered = session.pendingConfirmations > 0
        val listeners = listOf(
            session.addTranscriptListener { note("heard", "words" to it) },
            session.addToolListener {
                val changed = it.result.status.let { s -> s == ResultStatus.OK || s == ResultStatus.PARTIAL } &&
                        it.definition?.changed(it.result) != false
                note(
                    "tool", "name" to it.tool, "status" to it.result.status.name, "verified" to it.result.verified, "changed" to changed,
                    "asked" to it.arguments, "message" to it.result.message, "blocked" to it.blockedAt?.name,
                )
            },
            session.addTurnListener {
                note("turn", "status" to it.status.name, "reply" to it.reply, "question" to it.clarification?.question, "failure" to it.failure?.kind?.name)
            },
        )
        val sound = ByteArrayOutputStream()
        sim.onSound = { pcm ->
            if (talk.value.mic == MicState.SPEAKING) {
                if (sound.size() == 0) note("sound")
                sound.write(pcm)
            } else note("tone")
        }
        val watch = app.scope.launch(Dispatchers.Default) {
            var before: TalkUiState? = null
            talk.collect { now ->
                if (now.mic != before?.mic) note("mic", "state" to now.mic.name)
                if (now.confirmation != null && now.confirmation?.id != before?.confirmation?.id) {
                    note("asks", "kind" to now.confirmation?.kind?.name, "question" to now.confirmation?.whatWillHappen)
                }
                if (now.notice != null && now.notice != before?.notice) note("notice", "name" to now.notice?.name)
                if (now.micProblem != null && now.micProblem != before?.micProblem) note("problem", "name" to now.micProblem?.name)
                before = now
            }
        }
        try {
            note("press")
            if (surface == TalkSurfaceKind.CAR) sim.key(KeyCode.SEARCH) else app.assistant.openTalk(surface)
            val opened = withTimeoutOrNull(12_000) { sim.awaitRecord { it.microphoneOpen } } != null
            note(if (opened) "open" else "never open")
            var over = SystemClock.elapsedRealtime()
            if (opened) {
                sim.injectMicrophone(ByteArray(QUIET_BEFORE))
                val sent = sim.injectMicrophone(speech) * PIECE
                over = SystemClock.elapsedRealtime()
                note("said", "whole" to (sent >= speech.size))
                sim.injectMicrophone(ByteArray(QUIET_AFTER))
                note("closed")
                awaitRest(session::busy, talk::value)
            }
            return obj(
                "surface" to surface.name, "answered" to answered, "speechMs" to speech.size / 32,
                "events" to synchronized(events) { events.map { (at, e) -> JsonObject(obj("ms" to at - over) + e) } },
                "soundBytes" to sound.size(), "soundPeak" to peak(sound.toByteArray()),
                "soundFormat" to bench.active?.host?.replyFormat?.let { "${it.sampleRate}/${it.channels}/${it.bitsPerSample}" },
                "waiting" to (session.pendingConfirmations > 0),
                "car" to shown(app.controller.carState.value.document), "phone" to shown(app.controller.state.value.document),
            )
        } finally {
            sim.onSound = null
            watch.cancel()
            listeners.forEach { it.close() }
            folder.mkdirs()
            File(folder, SOUND).writeBytes(sound.toByteArray())
        }
    }

    /** Over once nothing is worked on and nothing is said, or a question waits for its answer. */
    private suspend fun awaitRest(busy: () -> Boolean, talk: () -> TalkUiState) {
        var since = SystemClock.elapsedRealtime()
        val end = since + LONGEST
        while (SystemClock.elapsedRealtime().let { it - since < SETTLED && it < end }) {
            val now = talk()
            val asks = now.confirmation != null && now.mic == MicState.THINKING
            val rests = !busy() && now.mic in setOf(MicState.OFF, MicState.ERROR, MicState.MUTED_BY_POLICY)
            if (!asks && !rests) since = SystemClock.elapsedRealtime()
            delay(50)
        }
    }

    private fun shown(document: ScreenDocument?): JsonObject? = document?.let { d ->
        obj(
            "revision" to d.revision, "layout" to d.activeScreen, "fullscreen" to d.fullscreen?.value,
            "windows" to d.layout.panes.map { "${it.id.value}=${it.content}" }, "tree" to d.layout.toString(),
        )
    }

    private fun peak(pcm: ByteArray): Int =
        (0 until pcm.size - 1 step 2).maxOfOrNull { abs((pcm[it + 1].toInt() shl 8) or (pcm[it].toInt() and 255)) } ?: 0

    private companion object {
        const val SETUP = "setup.json"
        const val REPORT = "turn.json"
        const val SOUND = "reply.pcm"
        const val PIECE = 640
        const val QUIET_BEFORE = 9_600
        const val QUIET_AFTER = 32_000 * 25
        const val SETTLED = 900L
        const val LONGEST = 280_000L
    }
}
