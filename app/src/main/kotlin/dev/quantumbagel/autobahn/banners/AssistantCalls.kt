// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import android.content.Context
import android.media.AudioManager
import dev.quantumbagel.autobahn.assistant.android.ports.AndroidTelecom
import dev.quantumbagel.autobahn.assistant.port.CallStep
import dev.quantumbagel.autobahn.assistant.port.CallsPort
import dev.quantumbagel.autobahn.assistant.port.LiveCall
import dev.quantumbagel.autobahn.assistant.port.MissedCall
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Calls for the assistant. The buttons of the call's own notification come first ([PhoneCalls], where the person shows calls in
 * Autobahn): they work for any calling app. Without them Android's telecom service does it, for the phone's own calls. What came of a
 * press is looked at before anything is said about it: at that notification, and at whether Android rings or has a call.
 */
internal class AssistantCalls(
    private val calls: PhoneCalls,
    private val telecom: AndroidTelecom,
    private val messages: ShadeMessages,
    /** The sound mode Android is in, which says of every calling app whether it rings or talks. */
    private val mode: () -> Int,
    /** Somebody can see the phone's own screen, and it shows Autobahn. */
    private val phoneInSight: () -> Boolean,
) : CallsPort {
    constructor(context: Context, calls: PhoneCalls, messages: ShadeMessages, phoneInSight: () -> Boolean) : this(
        calls, AndroidTelecom(context), messages, { context.getSystemService(AudioManager::class.java)?.mode ?: AudioManager.MODE_NORMAL }, phoneInSight,
    )

    override val placeOff: String? get() = telecom.off

    override val ringing: LiveCall?
        get() = calls.ringing.value?.let { LiveCall(it.caller, it.packageName) } ?: LiveCall(null, null).takeIf { mode() == AudioManager.MODE_RINGTONE }

    override val going: LiveCall?
        get() = calls.going.value?.let { LiveCall(it.who, it.packageName) } ?: LiveCall(null, null).takeIf { mode() == AudioManager.MODE_IN_CALL }

    override suspend fun missed(): List<MissedCall> = messages.missed()

    override fun emergency(number: String): Boolean = telecom.emergency(number)

    override val emergencyNumber: String get() = telecom.emergencyNumber

    override fun openDialer(number: String): Boolean = phoneInSight() && telecom.dial(number)

    override suspend fun place(number: String): CallStep = withContext(Dispatchers.Main.immediate) {
        // With a call on the line already, a second one could not be told from it.
        val before = going != null
        if (telecom.emergency(number) || !telecom.place(number)) CallStep.UNSUPPORTED
        else if (!before && seen(STARTS_MS) { going != null }) CallStep.DONE else CallStep.UNSEEN
    }

    override suspend fun answer(): CallStep = withContext(Dispatchers.Main.immediate) {
        val call = calls.ringing.value
        press(ringing != null, call?.answer, { call == null && telecom.answer() }) { ringing == null && going != null }
    }

    override suspend fun decline(): CallStep = withContext(Dispatchers.Main.immediate) {
        val call = calls.ringing.value
        press(ringing != null, call?.decline, { call == null && telecom.end() }) { ringing == null }
    }

    override suspend fun hangUp(): CallStep = withContext(Dispatchers.Main.immediate) {
        val call = calls.going.value
        press(going != null, call?.hangUp, { call == null && telecom.end() }) { going == null }
    }

    private suspend fun press(there: Boolean, button: (() -> Boolean)?, otherwise: () -> Boolean, done: () -> Boolean): CallStep = when {
        !there -> CallStep.NOTHING
        button?.invoke() != true && !otherwise() -> CallStep.UNSUPPORTED
        seen(PRESSED_MS, done) -> CallStep.DONE
        else -> CallStep.UNSEEN
    }

    private suspend fun seen(withinMs: Long, what: () -> Boolean): Boolean =
        withTimeoutOrNull(withinMs) { while (!what()) delay(LOOK_MS) } != null

    private companion object {
        const val LOOK_MS = 200L
        const val PRESSED_MS = 4_000L

        /** A phone can take a while to dial. */
        const val STARTS_MS = 8_000L
    }
}
