// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

/** A recognizer the test drives: it records calls and the test fires callbacks through [listener]. */
class FakeSpeechInput(override var mode: RecognitionMode = RecognitionMode.ON_DEVICE) : SpeechInput {
    var listener: SpeechInputListener? = null
    var starts = 0
    var finishes = 0
    var cancels = 0

    /** True between start and the end of that utterance (result, error or cancel): the microphone is open. */
    var open = false

    override fun start(listener: SpeechInputListener) {
        starts++
        open = true
        this.listener = listener
    }

    override fun finish() {
        finishes++
    }

    override fun cancel() {
        cancels++
        open = false
    }

    fun ready() = listener!!.onReady()

    fun begin() = listener!!.onSpeechBegin()

    fun result(text: String) {
        open = false
        listener!!.onResult(text)
    }

    fun error(e: SpeechError) {
        open = false
        listener!!.onError(e)
    }
}

class FakeSpeechOutput(override var available: Boolean = true) : SpeechOutput {
    val spoken = ArrayList<Pair<String, String?>>()
    var stops = 0
    var shutdowns = 0
    var pending: (() -> Unit)? = null
    val speaking: Boolean get() = pending != null

    override fun voices(): List<String> = listOf("voice-a", "voice-b")

    override fun speak(text: String, voice: String?, onHeard: (Int) -> Unit, onDone: () -> Unit) {
        spoken += text to voice
        pending = onDone
    }

    override fun stop() {
        stops++
        // The platform reports a stopped utterance as done; the port must ignore it.
        pending?.invoke()
        pending = null
    }

    override fun shutdown() {
        shutdowns++
    }

    fun finish() {
        val p = pending
        pending = null
        p?.invoke()
    }
}

class FakeFocus(var grant: Boolean = true) : AudioFocus {
    var held: FocusPurpose? = null
    var requests = 0
    var abandons = 0
    var onLoss: (() -> Unit)? = null

    override fun request(purpose: FocusPurpose, onLoss: () -> Unit): Boolean {
        requests++
        if (!grant) return false
        held = purpose
        this.onLoss = onLoss
        return true
    }

    override fun abandon() {
        abandons++
        held = null
    }

    fun lose() = onLoss?.invoke()
}

class FakePermission(var isGranted: Boolean = true, var answer: Boolean = true) : MicPermission {
    var prompts = 0

    override fun granted(): Boolean = isGranted

    override fun request(onResult: (Boolean) -> Unit) {
        prompts++
        if (answer) isGranted = true
        onResult(answer)
    }
}
