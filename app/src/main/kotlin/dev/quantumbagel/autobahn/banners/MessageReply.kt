// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import dev.quantumbagel.autobahn.assistant.journal.Journal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Hearing and answering messages by voice, for both displays, and what Autobahn says by itself. One voice at a time, Talk's
 * included ([turn]).
 */
internal class SpokenMessages(
    private val scope: CoroutineScope,
    private val slot: BannerSlot,
    private val turn: VoiceTurn,
    private val voice: MessageVoice,
    val ear: MessageEar,
    /** The phone rings, or a call goes on. */
    calls: Flow<Boolean>,
    now: () -> Long,
    journal: Journal = Journal(),
) {
    val reader = MessageReader(scope, slot, turn, voice)
    val announcer = Announcer(turn, voice, calls, journal, now)

    /** Stops reading and listening: the phone rings. */
    fun quiet() = turn.yield()

    /** The same for Talk, which listens next: returns once the microphone is closed. */
    suspend fun giveWay() = turn.giveWay()

    /** One sentence, with Talk and any reading quiet; null when one of them took the turn back. */
    private suspend fun hear(speaking: () -> Unit): Heard? =
        turn.take<Heard>(Heard.Not(HearingProblem.SOUND_BUSY)) { ear.listen(speaking) }

    fun reply(item: HomeBanner) = MessageReply(item, scope, slot, turn, voice, ::hear, ear::finish)
}

/**
 * One answer to [item] without a keyboard: say it or pick a short one, look at it or hear it, and only then [send].
 * Nothing is sent by itself. The conversation may go on meanwhile; the answer goes to it as long as it is still the same
 * one ([BannerSlot.latest]). Main thread.
 */
internal class MessageReply(
    private val item: HomeBanner,
    private val scope: CoroutineScope,
    private val slot: BannerSlot,
    private val turn: VoiceTurn,
    private val voice: MessageVoice,
    private val hear: suspend (speaking: () -> Unit) -> Heard?,
    private val doneSpeaking: () -> Unit,
) {
    sealed interface Step {
        /** Nothing said yet. [problem]: why the last try gave nothing; [silence]: it was quiet. */
        data class Choose(val problem: HearingProblem? = null, val silence: Boolean = false, val interrupted: Boolean = false) : Step

        data class Listening(val speaking: Boolean = false) : Step

        /** What would be sent. [reading] while it is read back; [unread] when that failed. */
        class Review(val text: String, val reading: Boolean = false, val unread: Spoken? = null) : Step

        data object NotSent : Step
    }

    private val current = MutableStateFlow<Step>(Step.Choose())
    val step: StateFlow<Step> = current.asStateFlow()
    private var job: Job? = null

    /** The dictation or read-back whose end still counts. */
    private var running: Any? = null
    private var opened = false

    private fun may() = slot.latest(item)?.let { it.canReply && slot.canAct(it) } == true

    /** Only the original press of Reply on the car can start listening without a second press. */
    fun openOnCar() {
        if (opened) return
        opened = true
        dictate()
    }

    /** Video focus left, e.g. for a reversing camera. Keep only a reviewed answer, never the microphone. */
    fun interrupt() {
        opened = true
        val previous = current.value
        cancel()
        if (previous is Step.Listening || previous is Step.Choose) current.value = Step.Choose(interrupted = true)
    }

    fun discard() {
        cancel()
        current.value = Step.Choose()
    }

    fun dictate() {
        if (!may()) return
        run(Step.Listening(), interrupted = Step.Choose()) {
            when (val heard = hear {
                if (current.value is Step.Listening) current.value = Step.Listening(speaking = true)
            }) {
                null -> Step.Choose()
                Heard.Silence -> Step.Choose(silence = true)
                is Heard.Not -> Step.Choose(heard.why)
                is Heard.Words -> review(heard.text) ?: Step.Choose(silence = true)
            }
        }
    }

    /** Done speaking. */
    fun finish() = doneSpeaking()

    fun choose(text: String) {
        val review = review(text) ?: return
        cancel()
        current.value = review
    }

    fun readBack() {
        val text = (current.value as? Step.Review)?.text ?: return
        run(Step.Review(text, reading = true), interrupted = Step.Review(text)) {
            val end = turn.take(Spoken.SOUND_BUSY) { voice.speak(text, still = ::may) }
            Step.Review(text, unread = end?.takeUnless { it == Spoken.DONE || it == Spoken.STOPPED })
        }
    }

    /** Ends the dictation or the read-back. */
    fun cancel() {
        running = null
        job?.cancel()
        current.value = when (val now = current.value) {
            is Step.Listening -> Step.Choose()
            is Step.Review -> Step.Review(now.text)
            else -> now
        }
    }

    fun again() {
        cancel()
        current.value = Step.Choose()
    }

    /** Only from the review the person is looking at. True once the posting app was handed it. */
    fun send(): Boolean {
        val text = (current.value as? Step.Review)?.text ?: return false
        cancel()
        val sent = may() && slot.latest(item)?.let { slot.reply(it, text) } == true
        if (!sent) current.value = Step.NotSent
        return sent
    }

    private fun review(text: String): Step.Review? =
        text.trim().take(BannerSlot.MAX_REPLY).trimEnd { it.isHighSurrogate() }.ifEmpty { null }?.let { Step.Review(it) }

    private fun run(during: Step, interrupted: Step, block: suspend () -> Step) {
        cancel()
        current.value = during
        val mine = Any()
        running = mine
        job = scope.launch {
            val next = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                interrupted
            }
            if (running === mine) current.value = next
        }
    }
}
