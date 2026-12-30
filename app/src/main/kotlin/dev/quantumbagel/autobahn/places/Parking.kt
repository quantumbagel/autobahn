// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.places

import android.content.SharedPreferences
import androidx.core.content.edit
import dev.quantumbagel.autobahn.assistant.port.Here
import dev.quantumbagel.autobahn.assistant.port.ParkedCarPort
import dev.quantumbagel.autobahn.assistant.port.ParkedSpot
import dev.quantumbagel.autobahn.vehicle.policy.DrivingDecision
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

/** At most one spot, on this phone, and never in a backup. */
internal interface ParkingStore {
    /** The person wants the spot noted. Off until they turn it on. */
    var on: Boolean
    var spot: ParkedSpot?
}

/** Reads its file on first use, so on a worker. */
internal class SharedPreferencesParking(open: () -> SharedPreferences) : ParkingStore {
    private val prefs by lazy(open)

    override var on: Boolean
        get() = prefs.getBoolean("on", false)
        set(value) = prefs.edit { putBoolean("on", value) }

    override var spot: ParkedSpot?
        get() = prefs.getString("spot", null)?.split(' ')?.let { p ->
            if (p.size != 6) return null
            val (lat, lon, accuracy) = p.take(3).map { it.toDoubleOrNull() ?: return null }
            ParkedSpot(lat, lon, accuracy, p[3].toLongOrNull() ?: return null, sure = p[4] == "true", movedOn = p[5] == "true")
        }
        set(value) = prefs.edit {
            if (value == null) remove("spot")
            else putString("spot", with(value) { "$latitude $longitude $accuracyM $atMs $sure $movedOn" })
        }

    companion object {
        const val FILE: String = "parking"
    }
}

/** Where the car was left: the last spot only. */
internal class Parking(private val store: ParkingStore, private val io: CoroutineDispatcher, private val connected: () -> Boolean) : ParkedCarPort {
    override val on: Boolean get() = store.on
    override val inCar: Boolean get() = connected()

    override suspend fun spot(): ParkedSpot? = withContext(io) { store.spot }

    override suspend fun keep(at: Here.At): Boolean = note(at, sure = true)

    suspend fun note(at: Here.At, sure: Boolean): Boolean = withContext(io) {
        val spot = ParkedSpot(at.latitude, at.longitude, at.accuracyM, at.atMs, sure)
        store.spot = spot
        store.spot == spot
    }

    /** The car is driven: where it stood is no longer where it is. */
    suspend fun drivenOn() = withContext(io) { store.spot?.takeIf { !it.movedOn }?.let { store.spot = it.copy(movedOn = true) } }

    override suspend fun forget() = withContext(io) { store.spot = null }

    /** Turned off, nothing of it stays. */
    suspend fun turn(on: Boolean) = withContext(io) {
        store.on = on
        if (!on) store.spot = null
    }
}

/**
 * Notes the spot when a car that was driven is in Park, by `:vehicle`'s own evidence, or when its session ends without that. A stop at a light is
 * neither, and connecting to a car that stands is no parking. If the phone can't tell where it is then, the earlier spot stays and says that the
 * car was driven since: a wrong spot is worse than none.
 */
internal class ParkingWatch(
    private val parking: Parking,
    /** A real car is connected. */
    private val car: Flow<Boolean>,
    private val decisions: Flow<DrivingDecision>,
    /** [ending]: the session is over, and in a moment nobody may look any more. */
    private val look: suspend (ending: Boolean) -> Here,
) {
    private var driven = false

    suspend fun follow() = combine(car, decisions, ::Pair).distinctUntilChanged().collectLatest { (here, decision) ->
        if (!parking.on) {
            driven = false
            return@collectLatest
        }
        when {
            here && decision is DrivingDecision.Driving -> if (!driven) {
                driven = true
                parking.drivenOn()
            }

            here && decision is DrivingDecision.VerifiedPark && driven -> {
                // Through Park on the way from R to D is no parking.
                delay(SETTLED_MS)
                note(ending = false)
            }

            !here && driven -> {
                note(ending = true)
                driven = false
            }
        }
    }

    private suspend fun note(ending: Boolean) {
        val at = look(ending) as? Here.At ?: return
        if (parking.note(at, sure = !ending)) driven = false
    }

    private companion object {
        const val SETTLED_MS = 1_500L
    }
}
