// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.memory

import dev.quantumbagel.autobahn.core.Clock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** One long-term preference the person chose to keep ("I prefer the wide layout on weekends"). */
@Serializable
data class Preference(val key: String, val value: String, val createdAtMs: Long, val updatedAtMs: Long)

/** Where preferences live. The app may back it with encrypted storage. */
interface PreferenceStore {
    fun load(): List<Preference>

    fun save(preferences: List<Preference>)

    /**
     * Deletes the unreadable files this store itself moved aside, which may still hold what was remembered. Only for
     * [LongTermMemory.forgetAll]. Throws when one could not be deleted; calling it again goes on with the rest.
     */
    fun deleteKeptAside() = Unit
}

class InMemoryPreferenceStore(initial: List<Preference> = emptyList()) : PreferenceStore {
    private var all = initial

    override fun load(): List<Preference> = all

    override fun save(preferences: List<Preference>) {
        all = preferences
    }
}

@Serializable
private class PreferenceFile(val format: Int, val preferences: List<Preference>)

/**
 * Preferences in one JSON file, written to a temporary file and renamed. An unreadable or too large file is moved aside
 * to `<name>.unreadable`, which only [deleteKeptAside] deletes, and the store starts empty.
 */
class JsonFilePreferenceStore(private val file: Path) : PreferenceStore {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val keptAside: Path get() = file.resolveSibling(file.fileName.toString() + ".unreadable")

    override fun load(): List<Preference> {
        if (!Files.exists(file)) return emptyList()
        return try {
            require(Files.size(file) <= MAX_BYTES)
            json.decodeFromString(
                PreferenceFile.serializer(),
                String(Files.readAllBytes(file), Charsets.UTF_8)
            ).preferences
        } catch (e: Exception) {
            Files.move(file, keptAside, StandardCopyOption.REPLACE_EXISTING)
            emptyList()
        }
    }

    override fun save(preferences: List<Preference>) {
        file.parent?.let { Files.createDirectories(it) }
        val tmp = file.resolveSibling(file.fileName.toString() + ".tmp")
        // Files.writeString is Java 11 and absent on Android API 29; bytes work everywhere.
        Files.write(
            tmp,
            json.encodeToString(PreferenceFile.serializer(), PreferenceFile(FORMAT, preferences))
                .toByteArray(Charsets.UTF_8)
        )
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    override fun deleteKeptAside() {
        Files.deleteIfExists(keptAside)
    }

    companion object {
        const val FORMAT: Int = 1

        /** Several times what [LongTermMemory.MAX_ENTRIES] of the longest preferences need, escapes included. */
        const val MAX_BYTES: Int = 256 * 1024
    }
}

/**
 * Long-term memory, separate from the conversation: End never clears it, and nothing is stored unless the person
 * chose it (a confirmed `remember` request, or the settings screen). View, edit and forget are plain calls for the
 * settings UI. Keys are short and case-insensitive. Changes run one at a time, so a concurrent [remember] cannot write
 * back what [forgetAll] just removed.
 */
class LongTermMemory(private val store: PreferenceStore, private val clock: Clock) {
    fun view(): List<Preference> = store.load().sortedBy { it.key }

    /** Stores a preference the person explicitly chose to keep. */
    @Synchronized
    fun remember(key: String, value: String): Preference {
        val k = normalizeKey(key)
        require(value.isNotBlank() && value.length <= MAX_VALUE) { "a preference needs 1 to $MAX_VALUE characters" }
        val now = clock.nowMillis()
        val all = store.load()
        val existing = all.firstOrNull { it.key == k }
        require(existing != null || all.size < MAX_ENTRIES) { "at most $MAX_ENTRIES preferences can be kept" }
        val updated = Preference(k, value.trim(), existing?.createdAtMs ?: now, now)
        store.save(all.filterNot { it.key == k } + updated)
        return updated
    }

    /** Changes an existing preference; false when there is none under [key]. */
    @Synchronized
    fun edit(key: String, value: String): Boolean {
        val k = normalizeKey(key)
        if (store.load().none { it.key == k }) return false
        remember(k, value)
        return true
    }

    @Synchronized
    fun forget(key: String): Boolean {
        val k = normalizeKey(key)
        val all = store.load()
        if (all.none { it.key == k }) return false
        store.save(all.filterNot { it.key == k })
        return true
    }

    /** Also deletes what the store kept aside. Returns only when all of it is gone; otherwise throws, and can be repeated. */
    @Synchronized
    fun forgetAll() {
        store.save(emptyList())
        store.deleteKeptAside()
    }

    companion object {
        const val MAX_ENTRIES: Int = 50
        const val MAX_VALUE: Int = 200

        fun normalizeKey(key: String): String {
            val k = key.trim().lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')
            require(k.isNotEmpty() && k.length <= 40) { "a preference key needs 1 to 40 letters or digits" }
            return k
        }
    }
}
