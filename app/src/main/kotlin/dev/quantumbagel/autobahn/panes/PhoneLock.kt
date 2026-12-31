// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import androidx.core.content.ContextCompat
import dev.quantumbagel.autobahn.app.collectKept
import dev.quantumbagel.autobahn.app.launchKept
import dev.quantumbagel.autobahn.home.AppPaneIntent
import dev.quantumbagel.autobahn.windows.wire.WhileLocked
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.onStart

/**
 * Whether the phone lets apps in windows run: they neither draw nor take touches while it is locked or asleep, except in the car's windows
 * where the person allowed that ([CarWhileLocked]).
 */
enum class PhoneLock { OPEN, LOCKED, ASLEEP }

/**
 * Follows the phone's lock. [changes] says when to [look]. The lock can follow or go a moment after such a change, so
 * while it is not open it is looked at a few more times; after that only the next change matters, and nothing polls in
 * a phone that stays locked.
 */
class PhoneLockWatch(
    private val look: () -> PhoneLock,
    private val changes: Flow<Unit>,
    private val pollMs: Long = 1_000,
    /** What `:windows` made of it: the car's windows go on whatever the phone's lock does. */
    private val carGoesOn: StateFlow<WhileLocked> = MutableStateFlow(WhileLocked.OFF),
) {
    private val current = MutableStateFlow(PhoneLock.OPEN)
    val state: StateFlow<PhoneLock> = current.asStateFlow()
    private val car = MutableStateFlow(PhoneLock.OPEN)

    /** [state] as the windows of one display feel it. */
    fun on(onCar: Boolean): StateFlow<PhoneLock> = if (onCar) car else state

    /** The lock at this moment, for something that just happened: its broadcast may still be on the way. */
    fun now(onCar: Boolean = false): PhoneLock = if (onCar && carGoesOn.value == WhileLocked.ON) PhoneLock.OPEN else look()

    fun hidesApps(onCar: Boolean = false): Boolean = now(onCar) != PhoneLock.OPEN

    fun start(scope: CoroutineScope) {
        scope.launchKept {
            combine(current, carGoesOn) { lock, goesOn -> if (goesOn == WhileLocked.ON) PhoneLock.OPEN else lock }.collectKept { car.value = it }
        }
        scope.launchKept {
            changes.onStart { emit(Unit) }.collectLatest {
                current.value = look()
                repeat(LOOKS_AFTER_A_CHANGE) {
                    if (current.value == PhoneLock.OPEN) return@collectLatest
                    delay(pollMs)
                    current.value = look()
                }
            }
        }
    }

    /**
     * Tries the windows again that the lock interrupted, each time the phone opens or the car's go on behind it: at once
     * where the app failed, and after [SETTLE_MS] where it was only out of sight and did not come back by itself.
     */
    suspend fun repairWindows(send: (AppPaneIntent) -> Unit) {
        combine(state, car, ::Pair).collectLatest { (phone, car) ->
            if (car != PhoneLock.OPEN) return@collectLatest
            val onCarOnly = phone != PhoneLock.OPEN
            send(AppPaneIntent.PhoneOpened(settled = false, onCarOnly))
            delay(SETTLE_MS)
            send(AppPaneIntent.PhoneOpened(settled = true, onCarOnly))
        }
    }

    companion object {
        const val SETTLE_MS = 3_000L
        const val LOOKS_AFTER_A_CHANGE = 10

        fun of(context: Context, carGoesOn: StateFlow<WhileLocked>): PhoneLockWatch {
            val guard by lazy { context.getSystemService(KeyguardManager::class.java) }
            val power by lazy { context.getSystemService(PowerManager::class.java) }
            return PhoneLockWatch(
                look = {
                    when {
                        guard?.isKeyguardLocked == true -> PhoneLock.LOCKED
                        power?.isInteractive == false -> PhoneLock.ASLEEP
                        else -> PhoneLock.OPEN
                    }
                },
                changes = callbackFlow {
                    val receiver = object : BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: Intent) {
                            trySend(Unit)
                        }
                    }
                    val filter = IntentFilter().apply {
                        addAction(Intent.ACTION_SCREEN_OFF)
                        addAction(Intent.ACTION_SCREEN_ON)
                        addAction(Intent.ACTION_USER_PRESENT)
                    }
                    // USER_PRESENT comes from SystemUI, which a receiver that isn't exported never hears. Only Android may send any of these.
                    ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
                    awaitClose { context.unregisterReceiver(receiver) }
                }.conflate(),
                carGoesOn = carGoesOn,
            )
        }
    }
}
