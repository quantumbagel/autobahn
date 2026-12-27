// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Hear it: one message at a time, for both displays, so either can stop it. The message being read keeps its banner up
 * ([BannerSlot.hold]), and one that is dismissed, muted or cleared falls silent. Main thread.
 */
internal class MessageReader(
    private val scope: CoroutineScope,
    private val slot: BannerSlot,
    private val turn: VoiceTurn,
    private val voice: MessageVoice,
) {
    /** The notification [key] is being read or, with a [problem], could not be. */
    class Reading(val key: String, val problem: Spoken? = null)

    private val current = MutableStateFlow<Reading?>(null)
    val state: StateFlow<Reading?> = current.asStateFlow()
    private var job: Job? = null

    fun read(item: HomeBanner, allowed: () -> Boolean = { true }) {
        val text = item.spoken ?: return
        val key = item.key ?: return
        if (!allowed() || !slot.mayHear(key)) return
        stop()
        val before = job
        val mine = Reading(key)
        current.value = mine
        slot.hold(item)
        job = scope.launch {
            before?.join()
            val end = try {
                whileListed(key) { turn.take(Spoken.SOUND_BUSY) { voice.speak(text) { allowed() && slot.mayHear(key) } } }
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                Spoken.FAILED
            }
            if (end == Spoken.DONE) slot.markRead(item)
            ended(mine, end)
        }
    }

    fun stop() {
        job?.cancel()
        current.value?.let { ended(it, null) }
    }

    private suspend fun <T> whileListed(key: String, block: suspend () -> T): T = coroutineScope {
        val watch = launch {
            slot.history.first { items -> items.none { it.key == key } }
            stop()
        }
        try {
            block()
        } finally {
            watch.cancel()
        }
    }

    private fun ended(reading: Reading, end: Spoken?) {
        if (current.value !== reading) return
        current.value = end?.takeUnless { it == Spoken.DONE || it == Spoken.STOPPED }?.let { Reading(reading.key, it) }
        slot.release(reading.key)
    }
}
