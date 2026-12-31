// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import android.content.SharedPreferences
import androidx.core.content.edit
import dev.quantumbagel.autobahn.car.service.ProjectionState
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What a connected car is known again by. [id] is one number over everything that stays the same: the certificate whose key
 * the head unit proved to hold, the five names of [dev.quantumbagel.autobahn.link.message.HeadUnitIdentity.carKey] and the Bluetooth
 * address it states. If any of them changes it is another car. Null: it said nothing to know it by.
 */
data class CarMark(
    val id: String?,
    /** It showed a certificate. Names alone can be repeated by anybody. */
    val certified: Boolean,
    /** Wireless: the paired Bluetooth device, as a hash. */
    val paired: String? = null,
    /** The car on the Car display page ([CarKeysFor.of]), and its name there. */
    val key: String? = null,
    val name: String? = null,
) {
    override fun toString(): String = "CarMark(redacted)"

    companion object {
        /** Null until the car has said who it is. */
        fun of(state: ProjectionState): CarMark? {
            val marks = state.carMarks ?: return null
            val names = state.carIdentity?.carKey()
            val known = listOf("certificate" to marks.certificate, "names" to names, "bluetooth" to marks.bluetooth)
            return CarMark(
                id = if (known.all { it.second == null }) null else hash(known.joinToString("\n") { (what, value) -> "$what=${value.orEmpty()}" }),
                certified = marks.certificate != null,
                paired = marks.paired?.let { hash("paired=$it") },
                key = CarKeysFor.of(state.carIdentity),
                name = state.carIdentity?.describe(),
            )
        }

        private fun hash(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}

/** What a car may do while the phone is locked. */
enum class Leave {
    /** Everything, from the moment it is connected. */
    YES,

    /** The same, from the first time the phone is unlocked after it connected: nothing proves yet that it is this car. */
    EACH_TIME,

    /** Its apps stop with the lock. */
    NO,

    /** As [NO], until the person was asked. */
    ASK,
}

/** The person's answer for one car. */
data class CarRule(
    val id: String,
    val allowed: Boolean,
    val paired: String? = null,
    val key: String? = null,
    val name: String? = null,
    val lastUsedAt: Long = 0,
) {
    /** Cars that differ in nothing but their pairing have an answer each. */
    internal val entry: String get() = id + paired?.let { "+$it" }.orEmpty()

    override fun toString(): String = "CarRule(redacted)"
}

/**
 * Which cars may be used while the phone is locked, as with CarPlay: asked once for each car, kept per car, and only for a car
 * of which everything remembered matches. It stays on this phone and is in no log.
 */
class CarsWhileLocked(
    private val store: Store,
    private val now: () -> Long = System::currentTimeMillis,
    /** Something could not be read or kept. */
    private val failed: (Exception) -> Unit = {},
) {
    interface Store {
        fun read(): Map<String, String>
        fun write(changes: Map<String, String?>)
    }

    /** [rules] newest first. */
    data class Known(val rules: List<CarRule> = emptyList())

    private val known = MutableStateFlow<Known?>(null)

    /** Null until [load] has run. */
    val state: StateFlow<Known?> = known.asStateFlow()

    /**
     * Reads what is stored. Touches the disk: off the main thread. What can't be read is as if it had never been: each car is asked about
     * again, which is no worse than a car that nobody can open.
     */
    @Synchronized
    fun load() {
        if (known.value != null) return
        val all = try {
            store.read()
        } catch (e: Exception) {
            failed(e)
            emptyMap()
        }
        known.value = Known(all.mapNotNull { (entry, text) -> decode(entry, text) }.sortedByDescending { it.lastUsedAt })
    }

    /** The answers that can be about [mark]'s car. Over a cable nothing shows which of two cars that are alike but for their pairing it is. */
    private fun rulesFor(mark: CarMark): List<CarRule> {
        val alike = known.value?.rules.orEmpty().filter { it.id == mark.id }
        if (mark.paired == null) return alike
        return alike.filter { it.paired == mark.paired }.ifEmpty { alike.filter { it.paired == null } }
    }

    /** The answer for [mark]'s car. Of several that fit, the strictest. */
    fun ruleFor(mark: CarMark): CarRule? = rulesFor(mark).minByOrNull { it.allowed }

    /** What [mark]'s car may do now. Null while nothing is loaded. */
    fun leaveFor(mark: CarMark): Leave? {
        if (known.value == null) return null
        val rule = ruleFor(mark)
        return when {
            mark.id == null -> Leave.NO
            rule == null -> Leave.ASK
            !rule.allowed -> Leave.NO
            // The other half of what a wireless car is known by isn't remembered yet: see [phoneOpened].
            !mark.certified || (mark.paired != null && rule.paired == null) -> Leave.EACH_TIME
            else -> Leave.YES
        }
    }

    /** [mark]'s car is connected, also behind the lock. Only when it was here changes: a car in daily use is never the one that is dropped. */
    @Synchronized
    fun connected(mark: CarMark) {
        ruleFor(mark)?.let { put(it, was = it) }
    }

    /**
     * [mark]'s car is connected and the phone is unlocked. Only then is a car known from the cable also known by its Bluetooth
     * pairing. Behind the lock, anything could be connected.
     */
    @Synchronized
    fun phoneOpened(mark: CarMark) {
        val rule = ruleFor(mark) ?: return
        put(rule.copy(paired = rule.paired ?: mark.paired, key = mark.key, name = mark.name), was = rule)
    }

    /** The person's answer for [mark]'s car, which is connected. */
    @Synchronized
    fun answer(mark: CarMark, allowed: Boolean) {
        load()
        put(CarRule(mark.id ?: return, allowed, mark.paired, mark.key, mark.name))
    }

    /** A switch of a car that is on the list. */
    @Synchronized
    fun change(rule: CarRule) {
        if (known.value?.rules?.any { it.entry == rule.entry } == true) put(rule, at = rule.lastUsedAt)
    }

    /** The cars called [key] are asked about again. Null: all that gave no name, since nothing tells which of them it was. */
    @Synchronized
    fun forget(key: String?) {
        load()
        val (gone, rules) = known.value!!.rules.partition { it.key == key }
        if (gone.isNotEmpty()) write(gone.associate { it.entry to null }, Known(rules))
    }

    private fun put(rule: CarRule, was: CarRule? = null, at: Long = now()) {
        val new = rule.copy(lastUsedAt = at)
        val rules = (known.value!!.rules.filter { it.entry != rule.entry && it.entry != was?.entry } + new).sortedByDescending { it.lastUsedAt }
        val changes = HashMap<String, String?>()
        if (was != null) changes[was.entry] = null
        changes[new.entry] = encode(new)
        rules.drop(LIMIT).forEach { changes[it.entry] = null }
        write(changes, Known(rules.take(LIMIT)))
    }

    /** What can't be stored holds until Autobahn ends. */
    private fun write(changes: Map<String, String?>, then: Known) {
        try {
            store.write(changes)
        } catch (e: Exception) {
            failed(e)
        }
        known.value = then
    }

    private fun encode(r: CarRule) =
        listOf(r.lastUsedAt, r.allowed, r.paired.orEmpty(), r.name.orEmpty().replace(SPLIT, ' ').take(MAX_NAME), r.key.orEmpty()).joinToString("$SPLIT")

    private fun decode(entry: String, text: String): CarRule? {
        val p = text.split(SPLIT, limit = 5).takeIf { it.size == 5 } ?: return null
        return CarRule(
            entry.substringBefore('+'), allowed = p[1].toBooleanStrictOrNull() ?: return null,
            paired = p[2].ifEmpty { null }, key = p[4].ifEmpty { null }, name = p[3].ifEmpty { null }, lastUsedAt = p[0].toLongOrNull() ?: return null,
        )
    }

    /** One private preferences file, opened by the first read. */
    class Preferences(open: () -> SharedPreferences) : Store {
        private val prefs by lazy(open)

        override fun read(): Map<String, String> = prefs.all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()

        override fun write(changes: Map<String, String?>) = prefs.edit { for ((k, v) in changes) if (v == null) remove(k) else putString(k, v) }
    }

    class InMemory(private val map: MutableMap<String, String> = HashMap()) : Store {
        override fun read(): Map<String, String> = map.toMap()

        override fun write(changes: Map<String, String?>) {
            for ((k, v) in changes) if (v == null) map.remove(k) else map[k] = v
        }
    }

    companion object {
        const val FILE = "autobahn-cars-while-locked"
        const val LIMIT = 24
        private const val SPLIT = '|'
        private const val MAX_NAME = 80
    }
}
