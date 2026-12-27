// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.android.ScriptedGemini
import dev.quantumbagel.autobahn.assistant.android.audio.CarAudioSeam
import dev.quantumbagel.autobahn.assistant.android.audio.LivePcm
import dev.quantumbagel.autobahn.assistant.android.audio.MicAnswer
import dev.quantumbagel.autobahn.assistant.android.audio.PcmChunk
import dev.quantumbagel.autobahn.assistant.android.audio.PcmFormat
import dev.quantumbagel.autobahn.assistant.android.audio.PcmSink
import dev.quantumbagel.autobahn.assistant.android.audio.PcmSynthesizer
import dev.quantumbagel.autobahn.assistant.android.control.A11yEvent
import dev.quantumbagel.autobahn.assistant.android.control.A11yHost
import dev.quantumbagel.autobahn.assistant.android.control.A11yNode
import dev.quantumbagel.autobahn.assistant.android.control.A11yWindow
import dev.quantumbagel.autobahn.assistant.android.control.NodeAction
import dev.quantumbagel.autobahn.assistant.android.control.TouchSignal
import dev.quantumbagel.autobahn.assistant.android.ports.ActiveSessions
import dev.quantumbagel.autobahn.assistant.android.ports.PackageEntry
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.assistant.android.ui.TalkIntent
import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaControlResponse
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpRequest
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpResponse
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.pane.PaneState
import dev.quantumbagel.autobahn.core.screen.Axis
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.home.AppPaneIntent
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.HomeUiState
import dev.quantumbagel.autobahn.home.OpenedStore
import dev.quantumbagel.autobahn.windows.pane.PaneEvent
import dev.quantumbagel.autobahn.windows.pane.PaneState as HostState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val SAID = "Put Maps beside Amazon Music and find Twenty One Pilots, but don't play it"
private const val MUSIC = "com.example.amazonmusic"
private const val MAPS = "com.example.maps"

/**
 * One sentence that rearranges the dashboard and operates an app, from the microphone to the spoken answer, on every way it
 * can take: Talk with the phone's recognizer or with Gemini Live, asked on the phone or on a car display. Everything between
 * the microphone, the provider and Android's accessibility service is the app's own; those three are played here.
 */
class PutBesideAndFindTest {
    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun talkOnThePhone() = runTest { Path(this, onCar = false, live = false).check() }

    /** The provider looks in the app's library first, which this player shows nobody. */
    @Test
    fun talkOnThePhoneThroughARefusedLibrary() = runTest { Path(this, onCar = false, live = false, library = true).check() }

    @Test
    fun talkWhileProjecting() = runTest { Path(this, onCar = true, live = false).check() }

    @Test
    fun geminiLiveOnThePhone() = runTest { Path(this, onCar = false, live = true).check() }

    @Test
    fun geminiLiveWhileProjecting() = runTest { Path(this, onCar = true, live = true).check() }

    /** The phone's window of an app the car's layout has too shows nothing meanwhile, so nothing is typed anywhere. */
    @Test
    fun askedOnThePhoneWhileTheAppIsOnTheCarNothingIsOperatedAndItSaysWhere() = runTest {
        val path = Path(this, onCar = true, live = false)
        path.start()
        path.talk(onCar = false)
        path.say(SAID)
        assertTrue(path.shows(path.home.state))
        assertTrue("the app was not touched", path.music.done.isEmpty())
        assertTrue(path.model.told, "open on your car display now" in path.model.told)
        assertFalse(path.shows(path.home.onCar))
    }

    private inner class Path(
        private val scope: TestScope, private val onCar: Boolean, private val live: Boolean, private val library: Boolean = false,
    ) {
        val music = MusicApp { rig.phoneEvents(it) }
        val model = FindingModel(library)
        private val gemini = if (live) ScriptedGemini() else null
        private val pcms = ArrayList<Pcm>()
        private val speaker = Speaker()
        private val sessions = Player()
        val home = HomeFixture(
            scope, { OpenedStore(InMemoryScreenStore(FIRST, Clock { 1_000L }), null) },
            installed = setOf(MUSIC, MAPS), appWindowsOn = true,
        )
        private val phone = RigPhone(
            packages = listOf(
                PackageEntry(MUSIC, "Amazon Music", launchable = true, mediaBrowserService = true),
                PackageEntry(MAPS, "Maps", launchable = true, mediaBrowserService = false),
            ),
            sessions = sessions, accessibility = Screens(), displayOf = { number, _ -> DISPLAYS + number }, model = model,
            gemini = gemini, livePcm = { car -> Pcm(car).also { pcms += it } }, carSpeaker = speaker, carSynthesizer = TextAsPcm,
        )
        private val rig: TalkRig = TalkRig(scope, temp.root.toPath(), home = home, phone = phone)

        private fun TalkRig.phoneEvents(event: A11yEvent) = phone.accessibilityEvents(event)

        /** The window of the music app that is on screen now, wherever that is. */
        private inner class Screens : A11yHost {
            override val seesOtherDisplays = true
            override fun windows(displayId: Int): List<A11yWindow> = when (displayId) {
                0 -> listOf(Window(1, "dev.quantumbagel.autobahn", Node()))
                music.displayId() -> listOf(Window(40, MUSIC, music.root()))
                else -> listOf(Window(displayId, MAPS, Node(text = "Map")))
            }

            override fun displayOf(windowId: Int): Int? = if (windowId == 40) music.displayId() else windowId.takeIf { it > DISPLAYS }
            override fun globalBack() = error("Back on the phone itself")
            override fun restrictEventsTo(packages: Set<String>) = Unit
        }

        private fun MusicApp.displayId(): Int? =
            home.controller.apps.value.keys.firstOrNull { n -> slots().any { it.number == n && it.content.packageName == MUSIC } }?.plus(DISPLAYS)

        private fun slots() = home.state.appPanes.values + home.onCar.appPanes.values

        fun start() {
            home.send(AppPaneIntent.Mode(on = true))
            rig.ready()
            rig.runtime.onSettingsIntent(SettingsIntent.SetAssistedControl(true))
            rig.runtime.onSettingsIntent(SettingsIntent.SetMediaAccess(true))
            if (live) {
                rig.runtime.onSettingsIntent(SettingsIntent.SetCredential(CredentialField.GEMINI_LIVE_KEY, "rig-voice-0000"))
                rig.runtime.onSettingsIntent(SettingsIntent.SetLiveModel("live-model"))
                rig.runtime.onSettingsIntent(SettingsIntent.SetLiveVoice("Puck"))
                rig.runtime.onSettingsIntent(SettingsIntent.SetGeminiLive(true))
            }
            if (onCar) {
                home.connectCar()
                rig.projectRealCar()
            }
            pass()
        }

        /** Time goes by: what was asked of the windows appears, and the rig's threads run. */
        fun pass(ms: Long = 1_000) {
            repeat((ms / 50).toInt()) {
                rig.step()
                slots().filter { it.state != PaneState.INTERACTIVE }.distinctBy { it.number }.forEach { slot ->
                    val app = "${slot.content.packageName}/.Main"
                    for (state in listOf(HostState.FrameSeen(3), HostState.AppConfirmed(3, app), HostState.Interactive(3, app))) {
                        home.send(AppPaneIntent.Event(PaneEvent.StateChanged(slot.number, slot.generation, state)))
                    }
                }
                rig.step()
                scope.advanceTimeBy(50)
            }
            rig.step()
        }

        fun talk(onCar: Boolean = this.onCar) {
            rig.host.openTalk(if (onCar) TalkSurfaceKind.CAR else TalkSurfaceKind.PHONE)
            rig.step()
        }

        /** Says [words] into the microphone that is open. */
        fun say(words: String) {
            if (live) {
                pcms.last().speech()
                pass(500)
                gemini!!.heard(words)
                pass(200)
                return
            }
            pass(200)
            if (onCar) rig.carRecognizer.run { ready(); result(words) } else rig.phoneRecognizer.run { ready(); result(words) }
            pass(12_000)
        }

        /** Maps and Amazon Music are the two halves of one split. */
        fun shows(ui: HomeUiState): Boolean {
            val layout = ui.document!!.layout
            val panes = layout.shownPanes.filter { (it.content as? PaneContent.App)?.packageName in setOf(MUSIC, MAPS) }.map { it.id }
            fun beside(node: LayoutNode): Boolean = node is LayoutNode.Split &&
                    (panes.size == 2 && node.children.filterIsInstance<LayoutNode.Leaf>().map { it.pane }.containsAll(panes) || node.children.any(::beside))
            return beside(layout.arrangementFor(ui.profile.shape))
        }

        private fun document() = (if (onCar) home.onCar else home.state).document!!
        private fun other() = (if (onCar) home.state else home.onCar).document

        fun check() {
            start()
            val before = document()
            val other = other()
            talk()
            if (live) {
                gemini!!.ready()
                pass(200)
                assertEquals("the route the person hears", onCar, pcms.last().car)
            }
            say(SAID)
            if (live) {
                gemini!!.calls("task", "delegate_task")
                pass(3_000)
            }

            // The app is allowed once, in place, by a spoken yes: to be used, or first to be searched and then to be used.
            repeat(if (library) 2 else 1) {
                val question = checkNotNull(rig.runtime.talk.value.confirmation) { "no question: ${model.told}" }
                assertEquals(ConsequenceKind.ALLOW_APP, question.kind)
                assertTrue("nothing is done in the app before that", music.done.isEmpty())
                talk()
                say("yes")
                pass(12_000)
            }
            assertNull(rig.runtime.talk.value.confirmation)

            assertTrue("${document().layout}", shows(if (onCar) home.onCar else home.state))
            assertEquals("the other display keeps its layout", other, other())
            assertEquals(listOf("click Search", "type Twenty One Pilots", "submit"), music.done)
            assertEquals("Twenty One Pilots", music.results)
            assertEquals(PlaybackStatus.PAUSED, sessions.status)
            assertTrue("${sessions.asked}", sessions.asked.isEmpty())
            assertFalse("a player that shows nothing has found nothing", "Found 1" in model.told)
            assertEquals(library, "Nothing was found or checked" in model.told)

            if (live) {
                val (id, answer) = gemini!!.sent.last()
                assertEquals("task", id)
                assertTrue(answer, "\"status\":\"completed\"" in answer)
                assertTrue(answer, "The window is on the layout." in answer && "3 of 3 steps in the app worked." in answer)
                for (name in listOf("Maps", "Amazon", "Pilots")) assertFalse(answer, name in gemini.sent.toString())
            } else if (onCar) {
                assertEquals(FindingModel.DONE, speaker.said.last())
                assertTrue("the phone stays silent", rig.voice.spoken.isEmpty())
            } else {
                assertEquals(FindingModel.DONE, rig.voice.spoken.last())
                rig.voice.completions.run { get(lastIndex) }()
            }
            if (onCar || live) assertEquals("the phone's own recognizer", 0, rig.phoneRecognizer.starts)

            // One "undo that" for the whole sentence. What happened in the app is named, not passed over.
            val beforeUndo = model.told
            rig.host.onTalkIntent(TalkIntent.Send("Undo that"))
            pass(3_000)
            assertEquals(before.layout, document().layout)
            assertEquals("undo is local", beforeUndo, model.told)
            val reply = rig.runtime.session!!.lastOutcome!!.reply
            assertTrue(reply, "Your layout is back as it was" in reply && "What was done in the app stays." in reply)
        }
    }

    /** What the person's provider does with this sentence: only from what the tools tell it, as any model would have to. */
    private class FindingModel(private val library: Boolean) : HttpPort {
        private var requests = 0

        /** Every message of the last request, as it was sent. */
        var told = ""
            private set

        override suspend fun post(request: HttpRequest): HttpResponse = error("streamed")

        override suspend fun postStreaming(request: HttpRequest, onLine: suspend (String) -> Unit): Int {
            told = request.body.replace("\\\"", "\"")
            val messages = Json.parseToJsonElement(request.body).jsonObject.getValue("messages").jsonArray.map { it.jsonObject }
            fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.content
            val turn = messages.drop(messages.indexOfLast { it.text("role") == "user" })
            val names = turn.flatMap { it["tool_calls"]?.jsonArray.orEmpty() }
                .associate { it.jsonObject.text("id") to it.jsonObject.getValue("function").jsonObject.text("name") }
            val results = turn.filter { it.text("role") == "tool" }
            val said = turn.first().text("content").orEmpty()
            val app = results.lastOrNull { names[it.text("tool_call_id")] == "app_action" }
                ?.let { Json.parseToJsonElement(it.text("content")!!).jsonObject }
            val next: List<Pair<String, JsonObject>> = when {
                "Undo" in said -> if (results.isEmpty()) listOf("layout_undo" to obj()) else emptyList()
                results.isEmpty() -> listOfNotNull(
                    "layout_place" to obj("content" to "Maps", "beside" to "Amazon Music", "side" to "end"),
                    ("media_search" to obj("app" to "Amazon Music", "query" to "Twenty One Pilots")).takeIf { library },
                )

                app == null -> listOf("app_action" to obj("op" to "inspect", "app" to "Amazon Music"))
                else -> step(app)
            }
            if (next.isEmpty()) onLine("""data: {"choices":[{"delta":{"content":"$DONE"}}]}""")
            next.forEachIndexed { i, (tool, args) ->
                val function = obj("name" to tool, "arguments" to args.toString())
                val call = obj("index" to i, "id" to "call-${++requests}", "type" to "function", "function" to function)
                onLine("""data: {"choices":[{"delta":{"tool_calls":[$call]}}]}""")
            }
            onLine("""data: {"choices":[{"delta":{},"finish_reason":"${if (next.isEmpty()) "stop" else "tool_calls"}"}]}""")
            onLine("data: [DONE]")
            return 200
        }

        private fun step(app: JsonObject): List<Pair<String, JsonObject>> {
            val nodes = app["items"]?.jsonArray.orEmpty().map { it.jsonObject }
            fun JsonObject.label() = get("data")?.jsonObject?.get("label")?.jsonPrimitive?.content
            fun JsonObject.can(action: String) = "\"$action\"" in get("fields").toString()
            fun act(node: JsonObject, action: String, text: String? = null) = listOf(
                "app_action" to JsonObject(
                    obj("op" to "act", "node" to node["id"]!!.jsonPrimitive.content, "action" to action) +
                            (text?.let { obj("text" to it) } ?: emptyMap()),
                ),
            )

            val field = nodes.firstOrNull { it.can("type") }
            return when {
                nodes.isEmpty() -> emptyList()
                field == null -> act(nodes.first { it.label() == "Search" }, "click")
                field.label() != "Twenty One Pilots" -> act(field, "type", "Twenty One Pilots")
                nodes.none { it.label().orEmpty().startsWith("Twenty One Pilots,") || "Artist" in it.label().orEmpty() } -> act(field, "submit")
                else -> listOf("app_action" to obj("op" to "finish"))
            }
        }

        companion object {
            const val DONE = "Maps is beside Amazon Music. Twenty One Pilots is on the screen and nothing is playing."
        }
    }

    /** An app with a Search tab, a field that takes Enter, and results with a Play button that must stay untouched. */
    private class MusicApp(private val event: (A11yEvent) -> Unit) {
        val done = ArrayList<String>()
        private var searching = false
        private var typed = ""
        var results: String? = null
            private set

        fun root(): Node = if (!searching) {
            Node(children = listOf(Node(text = "Home", clickable = true), Node(text = "Search", clickable = true, on = ::on)))
        } else {
            val field = Node(
                className = "android.widget.EditText", text = typed.ifEmpty { null }, hint = "Search",
                viewId = "$MUSIC:id/search_field", editable = true, submittable = true, on = ::on,
            )
            val rows = results?.let {
                Node(
                    scrollable = true,
                    children = listOf(
                        Node(
                            clickable = true, item = true, on = ::on, children = listOf(Node(text = it), Node(text = "Artist")),
                        ),
                        Node(text = "Play", clickable = true, on = ::on),
                    ),
                )
            }
            Node(children = listOfNotNull(field, rows))
        }

        private fun on(node: Node, action: NodeAction, text: String?) {
            when (action) {
                NodeAction.CLICK -> {
                    done += "click ${node.text}"
                    searching = true
                    event(A11yEvent(MUSIC, TouchSignal.CLICKED, 40))
                }

                NodeAction.SET_TEXT -> {
                    done += "type $text"
                    typed = text.orEmpty()
                    event(A11yEvent(MUSIC, TouchSignal.TEXT_CHANGED, 40))
                }

                NodeAction.SUBMIT -> {
                    done += "submit"
                    results = typed
                }

                else -> error("$action")
            }
            event(A11yEvent(MUSIC, null, 40))
        }
    }

    private class Node(
        override val className: String? = "android.view.View",
        override val text: String? = null,
        override val hint: String? = null,
        override val viewId: String? = null,
        override val clickable: Boolean = false,
        override val editable: Boolean = false,
        override val submittable: Boolean = false,
        override val scrollable: Boolean = false,
        override val item: Boolean = false,
        private val children: List<Node> = emptyList(),
        private val on: (Node, NodeAction, String?) -> Unit = { n, a, _ -> error("$a on ${n.text}") },
    ) : A11yNode {
        override val contentDescription: String? = null
        override val isPassword = false
        override val inputType = 0
        override val enabled = true
        override val visible = true
        override val childCount get() = children.size
        override fun child(index: Int): A11yNode? = children.getOrNull(index)
        override fun perform(action: NodeAction, text: String?): Boolean {
            on(this, action, text)
            return true
        }
    }

    private class Window(override val id: Int, override val packageName: String?, override val root: A11yNode?) : A11yWindow {
        override val system = false
        override val focused = true
    }

    /** The app's media session: paused, it says it plays by name, and nobody may ask it to. */
    private class Player : ActiveSessions {
        val asked = ArrayList<String>()
        val status = PlaybackStatus.PAUSED
        override fun accessGranted() = true
        override fun playback(packageName: String) = if (packageName == MUSIC) PlaybackState(status) else null
        override fun control(packageName: String, action: MediaAction, itemId: String?): MediaControlResponse? {
            asked += "$action"
            return MediaControlResponse.Sent
        }

        override fun playsFromSearch(packageName: String) = packageName == MUSIC
        override fun playFromSearch(packageName: String, query: String): MediaControlResponse? {
            asked += query
            return MediaControlResponse.Sent
        }
    }

    /** One Live route: the microphone gives what [speech] puts in, then quiet. */
    private class Pcm(seam: CarAudioSeam?) : LivePcm {
        val car = seam != null
        private var frames = ArrayDeque<ByteArray>()

        fun speech() {
            frames += ByteArray(960 * 2) { 8 }
            frames += ByteArray(14_400 * 2)
        }

        override suspend fun permission() = MicAnswer.GRANTED
        override fun capture(): Flow<ByteArray> = flow {
            emit(ByteArray(640))
            while (true) {
                val next = frames.removeFirstOrNull()
                if (next == null) kotlinx.coroutines.delay(20) else emit(next)
            }
        }

        override suspend fun play(pcm24: Flow<ByteArray>) = pcm24.collect {}
        override fun close() = Unit
    }

    /** The car's speakers, for text that is its own sound. */
    private class Speaker : PcmSink {
        val said = ArrayList<String>()
        private var now = ""
        override fun begin(format: PcmFormat) {
            now = ""
        }

        override suspend fun write(chunk: ByteArray) {
            now += String(chunk)
        }

        override fun end() {
            said += now
        }

        override fun abort() = Unit
    }

    private object TextAsPcm : PcmSynthesizer {
        override val available = true
        override fun synthesize(text: String, voice: String?): Flow<PcmChunk> = flow {
            emit(PcmChunk.Format(PcmFormat(24_000, 1)))
            emit(PcmChunk.Data(text.toByteArray()))
        }
    }

    private companion object {
        /** Virtual displays, one per running app. */
        const val DISPLAYS = 100

        val FIRST = ScreenDocument(
            revision = 1,
            layout = ScreenLayout(
                listOf(
                    Pane(PaneId("p1"), PaneContent.App(MUSIC, HostingMode.EMBEDDED, "Amazon Music")),
                    Pane(PaneId("p2"), PaneContent.Tile("clock")),
                ),
                LayoutNode.Split(Axis.ROW, listOf(LayoutNode.Leaf(PaneId("p1")), LayoutNode.Leaf(PaneId("p2")))),
            ),
        )
    }
}
