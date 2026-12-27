// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.media

import dev.quantumbagel.autobahn.app.keepRunning
import dev.quantumbagel.autobahn.assistant.android.ports.BrowsedItem
import dev.quantumbagel.autobahn.assistant.android.ports.BrowserConnect
import dev.quantumbagel.autobahn.assistant.android.ports.BrowserSearch
import dev.quantumbagel.autobahn.assistant.android.ports.MediaBrowserGateway
import dev.quantumbagel.autobahn.assistant.android.ports.MediaBrowserHandle
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaControlResponse
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MusicResumeTest {
    /** A phone with players that start, or do not, when asked. */
    private class Phone(var consent: MediaConsent = MediaConsent.GRANTED, var sessions: List<MediaSession> = emptyList()) :
        MediaSessionsPort, MediaBrowserGateway {
        val calls = ArrayList<String>()
        var connect: BrowserConnect? = null
        var hangs = false

        /** What a request to play brings about, by who was asked. */
        var onPlay: (String) -> Unit = {}

        override fun read() = MediaSnapshot(consent, if (consent == MediaConsent.GRANTED) sessions else emptyList())

        override fun send(packageName: String, transport: Transport): Boolean {
            calls += "send $packageName $transport"
            onPlay("session")
            return true
        }

        override suspend fun connect(packageName: String): BrowserConnect {
            calls += "connect $packageName"
            if (hangs) awaitCancellation()
            return connect ?: BrowserConnect.Connected(Handle())
        }

        fun key() {
            calls += "key"
            onPlay("key")
        }

        inner class Handle : MediaBrowserHandle {
            override var connected = true
            override suspend fun search(query: String): BrowserSearch = error("nobody searches")
            override fun playback(): PlaybackState? = null
            override fun control(action: MediaAction, item: BrowsedItem?, itemId: String?): MediaControlResponse {
                calls += "browser $action"
                onPlay("browser")
                return MediaControlResponse.Sent
            }

            override fun disconnect() {
                calls += "disconnect"
                connected = false
            }
        }
    }

    private class Store(var kept: String?) : LastPlayerStore {
        override fun read(): String? = kept
        override fun write(packageName: String) {
            kept = packageName
        }
    }

    private fun session(pkg: String, playback: Playback = Playback.PLAYING) = MediaSession(pkg, pkg.uppercase(), "Song", null, playback)

    private fun TestScope.resume(phone: Phone, last: LastMusic) =
        MusicResume(phone, last, phone, phone::key, {}, { it.uppercase() }, backgroundScope, StandardTestDispatcher(testScheduler))

    @Test
    fun aPlayerThatIsNotRunningIsStartedThroughItsLibraryAndLetGoOnceItPlays() = runTest {
        val phone = Phone()
        phone.onPlay = { if (it == "browser") phone.sessions = listOf(session("radio")) }
        val last = LastMusic(Store("radio"))
        val result = async { resume(phone, last).resume() }
        runCurrent()
        assertEquals(ResumeStage.ASKING, last.stage)
        assertEquals(ResumeResult.Playing("RADIO"), result.await())
        assertEquals(ResumeStage.READY, last.stage)
        assertEquals("still held: a player stops with its last listener otherwise", listOf("connect radio", "browser PLAY"), phone.calls)
        advanceTimeBy(60_000)
        assertEquals("disconnect", phone.calls.last())
    }

    @Test
    fun anActivePlayerIsJustToldToPlayAndMusicThatPlaysIsLeftAlone() = runTest {
        val phone = Phone(sessions = listOf(session("books", Playback.PAUSED), session("radio", Playback.PAUSED)))
        phone.onPlay = { phone.sessions = listOf(session("radio")) }
        assertEquals(ResumeResult.Playing("RADIO"), resume(phone, LastMusic(Store("radio"))).resume())
        assertEquals(listOf("send radio PLAY"), phone.calls)
        assertEquals(ResumeResult.Playing("RADIO"), resume(phone, LastMusic(Store("books"))).resume())
        assertEquals("nothing more is sent", 1, phone.calls.size)
    }

    @Test
    fun aPlayerThatRefusesIsReachedByAndroidsMediaKeyAndSilenceIsSaid() = runTest {
        for (setup in listOf<(Phone) -> Unit>(
            { it.connect = BrowserConnect.Refused }, { it.connect = BrowserConnect.NoService }, { it.hangs = true }, { },
        )) {
            val phone = Phone().also(setup)
            phone.onPlay = { if (it == "key") phone.sessions = listOf(session("radio")) }
            assertEquals(ResumeResult.Playing("RADIO"), resume(phone, LastMusic(Store("radio"))).resume())
            assertTrue(phone.calls.toString(), phone.calls.count { it == "key" } == 1)
        }
        val deaf = Phone().apply { connect = BrowserConnect.Refused }
        val last = LastMusic(Store("radio"))
        val started = currentTime
        assertEquals(ResumeResult.Silent("RADIO", canSee = true), resume(deaf, last).resume())
        assertEquals(ResumeStage.FAILED, last.stage)
        assertTrue("${currentTime - started}", currentTime - started in 3_000..20_000)
    }

    @Test
    fun withoutAccessAndroidPicksThePlayerAndNobodyClaimsItPlays() = runTest {
        val phone = Phone(consent = MediaConsent.NOT_OPTED_IN)
        assertEquals(ResumeResult.Silent(null, canSee = false), resume(phone, LastMusic(Store(null))).resume())
        assertEquals(listOf("key"), phone.calls)
    }

    @Test
    fun twoPressesAreOneRequest() = runTest {
        val phone = Phone().apply { hangs = true }
        val resume = resume(phone, LastMusic(Store("radio")))
        val first = async { resume.resume() }
        runCurrent()
        assertNull(resume.resume())
        first.await()
        assertEquals(1, phone.calls.count { it == "connect radio" })
    }

    // ---- when the car connects

    private class Sound(var busy: Boolean = false, var away: Boolean = true) : PhoneSound {
        override fun busy() = busy
        override fun awayFromPhone() = away
    }

    private class Trip(scope: TestScope, val sound: Sound = Sound(), var on: Boolean = true, var answer: ResumeResult? = ResumeResult.Playing("Radio")) {
        val projecting = MutableStateFlow(false)
        val said = ArrayList<ConnectMusic>()
        var asked = 0
        private val music = MusicOnConnect({ on }, sound, { asked++; answer }, { said += it }, { scope.currentTime })

        init {
            scope.backgroundScope.launch { music.follow(projecting) }
        }
    }

    @Test
    fun theLastPlayerGoesOnOncePerConnectionAndOnlyWhenAsked() = runTest {
        val trip = Trip(this)
        runCurrent()
        assertEquals("not when the app starts", 0, trip.asked)
        trip.projecting.value = true
        advanceTimeBy(10_000)
        assertEquals(1, trip.asked)
        assertTrue("the music is the answer", trip.said.isEmpty())

        // A cable that slips: whoever paused meanwhile meant it.
        trip.projecting.value = false
        advanceTimeBy(5_000)
        trip.projecting.value = true
        advanceTimeBy(60_000)
        assertEquals(1, trip.asked)

        trip.projecting.value = false
        advanceTimeBy(3_600_000)
        trip.projecting.value = true
        advanceTimeBy(10_000)
        assertEquals("the next trip", 2, trip.asked)

        val off = Trip(this, on = false)
        off.projecting.value = true
        advanceTimeBy(60_000)
        assertEquals(0, off.asked)
        assertTrue(off.said.isEmpty())
    }

    @Test
    fun itWaitsForTheCarsSoundAndNeverPlaysFromThePhonesOwnSpeaker() = runTest {
        val late = Trip(this, Sound(away = false))
        late.projecting.value = true
        advanceTimeBy(12_000)
        assertEquals(0, late.asked)
        late.sound.away = true
        advanceTimeBy(2_000)
        assertEquals(1, late.asked)

        val never = Trip(this, Sound(away = false))
        never.projecting.value = true
        advanceTimeBy(120_000)
        assertEquals(0, never.asked)
        assertEquals(listOf(ConnectMusic.NO_SPEAKER), never.said)

        val unplugged = Trip(this, Sound(away = false))
        unplugged.projecting.value = true
        advanceTimeBy(3_000)
        unplugged.projecting.value = false
        advanceTimeBy(120_000)
        assertTrue("the car is gone, and so is the question", unplugged.asked == 0 && unplugged.said.isEmpty())
    }

    /** What runs for as long as the app is started again after a failure; that must not look like a new connection. */
    @Test
    fun aFailureIsReportedOnceAndNotTriedAgainOnTheSameConnection() = runTest {
        val failures = ArrayList<Throwable>()
        val projecting = MutableStateFlow(true)
        var asked = 0
        val music = MusicOnConnect({ true }, Sound(), { asked++; error("binder") }, { }, { currentTime })
        backgroundScope.launch(CoroutineExceptionHandler { _, e -> failures += e }) { keepRunning { music.follow(projecting) } }
        advanceTimeBy(300_000)
        assertEquals(1, asked)
        assertEquals(1, failures.size)
    }

    @Test
    fun aCallOrOtherSoundIsLeftAloneAndSilenceIsReported() = runTest {
        val busy = Trip(this, Sound(busy = true))
        busy.projecting.value = true
        advanceTimeBy(60_000)
        assertEquals(0, busy.asked)
        assertTrue(busy.said.isEmpty())

        for ((answer, said) in listOf(
            ResumeResult.Silent("Radio", canSee = true) to ConnectMusic.SILENT,
            // It may be playing: without access Autobahn cannot tell, so it says nothing it does not know.
            ResumeResult.Silent(null, canSee = false) to null,
        )) {
            val trip = Trip(this, answer = answer)
            trip.projecting.value = true
            advanceTimeBy(60_000)
            assertEquals(listOfNotNull(said), trip.said)
        }
        assertFalse(busy.said.contains(ConnectMusic.SILENT))
    }
}
