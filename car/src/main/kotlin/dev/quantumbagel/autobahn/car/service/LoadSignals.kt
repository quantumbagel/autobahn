// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import android.app.ActivityManager
import android.content.Context
import android.os.PowerManager
import dev.quantumbagel.autobahn.car.output.LoadChange
import dev.quantumbagel.autobahn.car.output.LoadGovernor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What Android says about the phone while it makes the car's picture. */
interface LoadSignals {
    /** `PowerManager.THERMAL_STATUS_*`, the present one first. */
    val thermal: Flow<Int>

    /** `ActivityManager.MemoryInfo.lowMemory`. May block a little. */
    fun lowMemory(): Boolean
}

/** Public APIs, no permission: `PowerManager`'s thermal status (Android 10) and the memory flag. */
class AndroidLoadSignals(context: Context) : LoadSignals {
    private val power = context.getSystemService(PowerManager::class.java)
    private val activities = context.getSystemService(ActivityManager::class.java)

    override val thermal: Flow<Int> = callbackFlow {
        val listener = PowerManager.OnThermalStatusChangedListener { trySend(it) }
        // Android calls a new listener with the present status at once.
        power.addThermalStatusListener(Runnable::run, listener)
        awaitClose { power.removeThermalStatusListener(listener) }
    }.conflate()

    override fun lowMemory(): Boolean = ActivityManager.MemoryInfo().also(activities::getMemoryInfo).lowMemory
}

/**
 * Asks [governor] whenever the thermal status changes and every [everyMs], because its waits end by themselves and Android
 * sends no word about memory to an app in front. Runs until cancelled; signals that fail count as nothing to report.
 */
internal suspend fun watchLoad(
    signals: LoadSignals,
    governor: LoadGovernor,
    io: CoroutineDispatcher = Dispatchers.IO,
    everyMs: Long = LOAD_LOOK_MILLIS,
    onChange: suspend (LoadChange) -> Unit,
): Unit = coroutineScope {
    var thermal = 0
    val heard = Channel<Unit>(Channel.CONFLATED)
    launch {
        try {
            signals.thermal.collect {
                thermal = it
                heard.trySend(Unit)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            // A phone that refuses the listener is treated as a cool one.
        }
    }
    launch {
        while (true) {
            heard.trySend(Unit)
            delay(everyMs)
        }
    }
    for (look in heard) {
        val low = withContext(io) { runCatching(signals::lowMemory).getOrDefault(false) }
        governor.update(thermal, low).forEach { onChange(it) }
    }
}

internal const val LOAD_LOOK_MILLIS: Long = 5_000
