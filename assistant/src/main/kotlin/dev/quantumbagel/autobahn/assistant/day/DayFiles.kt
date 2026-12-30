// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.day

import dev.quantumbagel.autobahn.vehicle.automation.StoreFiles
import dev.quantumbagel.autobahn.vehicle.automation.UnreadableStoreException
import dev.quantumbagel.autobahn.vehicle.automation.keepAside
import dev.quantumbagel.autobahn.vehicle.automation.replace
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import java.io.IOException
import java.nio.file.Path

/**
 * One value in one file, as safe as the automation rules are ([StoreFiles.replace]): a crash or a full disk leaves the old file or the new
 * one. A file that can't be read is moved aside under a new name, never deleted, and [lost] says so; if it can't even be moved, nothing
 * is written over it. Not thread-safe.
 */
class KeptFile<T>(
    private val path: Path,
    private val type: KSerializer<T>,
    private val empty: T,
    private val files: StoreFiles = StoreFiles.SYSTEM,
) {
    private var stuck = false

    /** What was kept could not be read when it was loaded. */
    var lost: Boolean = false
        private set

    fun load(): T {
        try {
            if (!files.exists(path)) return empty
            val form = JSON.parseToJsonElement(files.read(path).decodeToString(throwOnInvalidSequence = true)).jsonObject
            require(form[FORMAT_KEY] == JsonPrimitive(FORMAT))
            return JSON.decodeFromJsonElement(type, form.getValue(KEPT_KEY))
        } catch (e: IOException) {
            // Below, as for one that was read and makes no sense.
        } catch (e: IllegalArgumentException) {
            // Not told on: the parser quotes the file.
        } catch (e: NoSuchElementException) {
            // The same.
        }
        lost = true
        try {
            files.keepAside(path)
        } catch (e: IOException) {
            stuck = true
        }
        return empty
    }

    /** Throws [IOException], and then the file is what it was. */
    fun save(value: T) {
        if (stuck) throw UnreadableStoreException("${path.fileName} could not be read, and nothing is written over it")
        val form = buildJsonObject {
            put(FORMAT_KEY, JsonPrimitive(FORMAT))
            put(KEPT_KEY, JSON.encodeToJsonElement(type, value))
        }
        files.replace(path, JSON.encodeToString(form).encodeToByteArray())
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
        const val FORMAT = 1
        const val FORMAT_KEY = "format"
        const val KEPT_KEY = "kept"
    }
}

/** What isn't done, in a sentence for the person. */
class DayRefusal(override val message: String) : Exception(message)

/**
 * The last changes, so that each can be taken back for as long as nothing else has touched the same thing. In memory: who comes back
 * after a restart has long looked at what they did.
 */
internal class TakeBacks<K, V : Any> {
    /** What one change made of each thing it touched; null is not there. */
    class Step<K, V>(val key: K, val before: V?, val after: V?)

    private val steps = LinkedHashMap<String, List<Step<K, V>>>()
    private var number = 0

    fun note(change: List<Step<K, V>>): String = "${++number}".also {
        steps[it] = change
        if (steps.size > MOST) steps.remove(steps.keys.first())
    }

    fun take(token: String): List<Step<K, V>>? = steps.remove(token)

    /** The last change that fits. */
    fun last(fits: (Step<K, V>) -> Boolean): String? = steps.entries.lastOrNull { (_, change) -> change.any(fits) }?.key

    private companion object {
        const val MOST = 40
    }
}
