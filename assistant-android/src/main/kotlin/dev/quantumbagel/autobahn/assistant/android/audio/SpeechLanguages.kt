// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * The languages this phone's recognizers say they know, as language tags: the on-device one's, also those it has yet to
 * download, and the installed service's. Empty where neither says. Nothing listens for this.
 */
internal suspend fun recognizerLanguages(context: Context): List<String> = withContext(Dispatchers.Main) {
    val known = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) emptyList()
    else supported(context, RecognitionMode.ON_DEVICE) + supported(context, RecognitionMode.RECOGNIZER_SERVICE)
    known.ifEmpty { asked(context) }.map { it.replace('_', '-') }.filter { it.isNotBlank() }.distinct()
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private suspend fun supported(context: Context, mode: RecognitionMode): List<String> {
    val onDevice = mode == RecognitionMode.ON_DEVICE
    val there = if (onDevice) SpeechRecognizer.isOnDeviceRecognitionAvailable(context) else SpeechRecognizer.isRecognitionAvailable(context)
    if (!there) return emptyList()
    val recognizer =
        if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context)
    return try {
        answer { waiting ->
            recognizer.checkRecognitionSupport(
                recognizeIntent(context, SpeechPreferences.NONE, mode), context.mainExecutor,
                object : RecognitionSupportCallback {
                    override fun onSupportResult(support: RecognitionSupport) = waiting.first(
                        support.installedOnDeviceLanguages + support.supportedOnDeviceLanguages + support.onlineLanguages,
                    )

                    override fun onError(error: Int) = waiting.first(emptyList())
                },
            )
        }
    } finally {
        runCatching { recognizer.destroy() }
    }
}

/** Before Android 13, or where a recognizer can't answer that: the way voice typing has always been asked. */
private suspend fun asked(context: Context): List<String> {
    val details = RecognizerIntent.getVoiceDetailsIntent(context) ?: return emptyList()
    return answer { waiting ->
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) =
                waiting.first(getResultExtras(true).getStringArrayList(RecognizerIntent.EXTRA_SUPPORTED_LANGUAGES).orEmpty())
        }
        context.sendOrderedBroadcast(details, null, receiver, null, Activity.RESULT_OK, null, null)
    }
}

/** Another app answers, or doesn't. */
private suspend fun answer(ask: (CancellableContinuation<List<String>>) -> Unit): List<String> = try {
    withTimeoutOrNull(ANSWER_MS) { suspendCancellableCoroutine(ask) }.orEmpty()
} catch (_: RuntimeException) {
    emptyList()
}

private fun CancellableContinuation<List<String>>.first(languages: List<String>) {
    if (isActive) resume(languages)
}

private const val ANSWER_MS = 3_000L
