// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Saying something into a field on the car display. It only fills the field: what happens with it is the person's to press. */
class Dictation internal constructor(
    private val scope: CoroutineScope,
    /** One sentence from the microphone, or null when something else took it. */
    private val hear: suspend (speaking: () -> Unit) -> Heard?,
    private val done: () -> Unit,
) {
    /** [problem] or [silence] say why the last try gave nothing. */
    data class State(
        val listening: Boolean = false, val speaking: Boolean = false, val problem: HearingProblem? = null,
        val silence: Boolean = false,
    )

    private val current = MutableStateFlow(State())
    val state: StateFlow<State> = current.asStateFlow()
    private var job: Job? = null

    fun start(heard: (String) -> Unit) {
        cancel()
        val mine = State(listening = true)
        current.value = mine
        job = scope.launch {
            val answer = try {
                hear { if (current.value.listening) current.value = State(listening = true, speaking = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                Heard.Not(HearingProblem.FAILED)
            }
            current.value = when (answer) {
                null, is Heard.Words -> State()
                Heard.Silence -> State(silence = true)
                is Heard.Not -> State(problem = answer.why)
            }
            if (answer is Heard.Words) heard(answer.text)
        }
    }

    /** The person is done speaking. */
    fun finish() = done()

    fun cancel() {
        job?.cancel()
        current.value = State()
    }
}
