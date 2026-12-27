// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.ScriptedConfirmations
import dev.quantumbagel.autobahn.assistant.gate.Grant
import dev.quantumbagel.autobahn.assistant.port.ConfirmationAnswer
import dev.quantumbagel.autobahn.assistant.port.MediaAction
import dev.quantumbagel.autobahn.assistant.port.MediaCatalogPort
import dev.quantumbagel.autobahn.assistant.port.PlaybackState
import dev.quantumbagel.autobahn.assistant.port.PlaybackStatus
import dev.quantumbagel.autobahn.assistant.port.Player
import dev.quantumbagel.autobahn.assistant.port.PlayerAnswer
import dev.quantumbagel.autobahn.assistant.port.PlayerPort
import dev.quantumbagel.autobahn.assistant.port.SavedPlace
import dev.quantumbagel.autobahn.assistant.provider.Move
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.PlaybackWatch
import dev.quantumbagel.autobahn.assistant.session.TurnOutcome
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.fact
import dev.quantumbagel.autobahn.assistant.support.rig
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The tools on the owners the person's own taps go to: the player their playback keys press, and their kept places. */
class OwnPlayerAndPlacesTest {
    private val tunes = "com.example.tunes"
    private val bigMusic = "com.example.bigmusic"

    private fun TestScope.saying(
        vararg requests: List<Move.Call>,
        places: List<SavedPlace> = emptyList(),
        confirmations: ScriptedConfirmations = ScriptedConfirmations(),
    ) = rig(
        provider = ScriptedProvider(requests.flatMap { listOf(step(*it.toTypedArray()), say("Ok.")) }),
        savedPlaces = places, confirmations = confirmations,
    )

    private suspend fun AssistantRig.next(words: String): TurnOutcome = session.submit(UserInput.Speech(words))

    @Test
    fun playbackWithoutAnAppIsWhateverPlaysAndNeedsNoAppAllowed() = runTest {
        val r = saying(
            listOf(call("media_control", "action" to "pause")), listOf(call("layout_undo")),
            listOf(call("media_control", "action" to "queue")),
        )
        r.media.app(tunes)!!.playback = PlaybackState(PlaybackStatus.PLAYING)
        val paused = r.next("pause that")
        assertEquals("Paused.", paused.exec("media_control").result.message)
        assertTrue(paused.exec("media_control").result.verified)
        assertTrue(r.confirmations.asked.isEmpty())
        val undone = r.next("undo that").exec("layout_undo").result
        assertEquals("Playback is back.", undone.message)
        assertEquals(listOf(MediaAction.PAUSE, MediaAction.PLAY), r.player.presses)
        assertEquals(PlaybackStatus.PLAYING, r.media.app(tunes)!!.playback.status)
        assertEquals(ResultStatus.REJECTED, r.next("queue it").exec("media_control").result.status)
    }

    @Test
    fun whatThePlayerCannotDoIsSaidAndNothingIsClaimed() = runTest {
        val pause = listOf(call("media_control", "action" to "pause"))
        val play = listOf(call("media_control", "action" to "play"))
        val r = saying(pause, play, play)
        assertEquals("Nothing is playing.", r.next("pause").exec("media_control").result.message)
        assertEquals(ResultStatus.REJECTED, r.next("play").exec("media_control").result.status)
        r.player.access = false
        val denied = r.next("play").exec("media_control").result
        assertEquals(ResultStatus.NOT_PERMITTED, denied.status)
        assertTrue(denied.message, "Now playing" in denied.message)
        assertTrue(r.player.presses.isEmpty())
    }

    /** Media access is on for the music tile only: the assistant's own look at apps sees nothing. */
    @Test
    fun withoutPlayingIsKeptThroughThePlaybackKeysWhereNothingElseMaySeeTheApp() = runTest {
        val r = saying()
        var playing = false
        val presses = ArrayList<MediaAction>()
        val blind = object : MediaCatalogPort by r.media {
            override fun playback(packageName: String) = PlaybackState(PlaybackStatus.UNKNOWN)
        }
        val tile = object : PlayerPort {
            override suspend fun current() = Player(tunes, "Tunes", playing)
            override suspend fun perform(action: MediaAction): PlayerAnswer {
                presses += action
                playing = false
                return PlayerAnswer.Sent
            }
        }
        val watch = PlaybackWatch(blind, r.permissions, tile)
        watch.before(setOf(tunes))
        assertNull(watch.after(setOf(tunes), tunes))
        playing = true
        val note = watch.after(setOf(tunes), tunes)!!
        assertEquals("It started playing, so I paused it.", note.sentence)
        assertEquals(listOf(MediaAction.PAUSE), presses)
        assertTrue(r.media.controlCalls.isEmpty())
        assertEquals("another app is nobody's to press", "I can't see whether it's playing.", watch.after(setOf(bigMusic), bigMusic)!!.sentence)
    }

    @Test
    fun aPlayerThatShowsNothingIsNeverSaidToHaveFoundSomething() = runTest {
        val r = saying(
            listOf(call("media_search", "app" to "BigMusic", "query" to "Twenty One Pilots")),
            listOf(call("media_control", "app" to "BigMusic", "action" to "play", "item" to "it")),
        )
        r.media.app(bigMusic)!!.byName = true
        r.grant(bigMusic, Grant.CONTROL)
        val found = r.next("find Twenty One Pilots in BigMusic, but don't play it")
        val result = found.exec("media_search").result
        assertFalse(result.message, "Found" in result.message)
        assertTrue(result.message, result.message.startsWith("Nothing was found or checked"))
        assertFalse(result.verified)
        assertEquals("true", found.fact("media_search", "by_name_only"))
        assertTrue(r.media.controlCalls.isEmpty())

        r.next("then play it")
        assertEquals(listOf(Triple(bigMusic, MediaAction.PLAY, "by-name:Twenty One Pilots" as String?)), r.media.controlCalls)
    }

    @Test
    fun aKeptPlaceIsGoneToByWhatThePersonCallsItWithoutAQuestion() = runTest {
        val places = listOf(SavedPlace("Mum's, 4 Oak Lane", also = listOf("home")), SavedPlace("Gym North"), SavedPlace("Gym South"))
        fun go(place: String) = step(call("navigate", "place" to place))
        // "Which one?" ends a turn by itself.
        val r = rig(
            provider = ScriptedProvider(listOf(go("home"), say("Ok."), go("gym"), go("the office"), say("No."), go("Gym North"), say("Hm."))),
            savedPlaces = places,
        )
        assertEquals(ResultStatus.OK, r.next("take me home").exec("navigate").result.status)
        assertEquals("Mum's, 4 Oak Lane", r.navigation.requests.single().first.label)
        assertTrue(r.confirmations.asked.isEmpty())

        val which = r.next("go to the gym")
        assertEquals(listOf("Gym North", "Gym South"), which.clarification!!.candidates.map { it.label })
        val none = r.next("go to the office").exec("navigate").result
        assertEquals(ResultStatus.REJECTED, none.status)

        r.next("how is the gym")
        assertEquals("nobody asked to go there", ConsequenceKind.START_NAVIGATION, r.confirmations.asked.single().kind)
        assertEquals(1, r.navigation.requests.size)
    }

    @Test
    fun aRunningRouteIsEndedOnlyAfterAYes() = runTest {
        val go = listOf(call("navigate", "place" to "home"))
        val r = saying(
            go, go, places = listOf(SavedPlace("Home")),
            confirmations = ScriptedConfirmations(ConfirmationAnswer.DECLINED, ConfirmationAnswer.APPROVED),
        )
        r.navigation.routeRunning = true
        assertEquals(ResultStatus.DECLINED, r.next("take me home").exec("navigate").result.status)
        assertTrue(r.navigation.requests.isEmpty())
        assertEquals("End the current route and start navigation to home.", r.confirmations.asked.single().whatWillHappen)
        assertEquals(ResultStatus.OK, r.next("take me home").exec("navigate").result.status)
        assertEquals(1, r.navigation.requests.size)
    }
}
