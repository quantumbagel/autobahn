// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.memory.JsonFilePreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.Preference
import dev.quantumbagel.autobahn.assistant.memory.PreferenceStore
import dev.quantumbagel.autobahn.vehicle.automation.StoreFiles
import dev.quantumbagel.autobahn.vehicle.automation.UnreadableStoreException
import dev.quantumbagel.autobahn.vehicle.automation.keepAside
import dev.quantumbagel.autobahn.vehicle.automation.replace
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/**
 * The long-term preferences file, in the format `:assistant`'s [JsonFilePreferenceStore] reads and writes
 * (`{"format":1,"preferences":[...]}`), so a file either one wrote loads in the other. Written through `:vehicle`'s
 * [StoreFiles.replace]: a temporary file forced to storage (fsync), then an atomic rename, so a power cut leaves the old
 * file or the new one. A file that is too large or cannot be read or decoded is moved aside to `<name>.unreadable`
 * (`-2`, `-3`, ...: never replaced, and deleted only by [deleteKeptAside]) and the memory starts empty; if it cannot be
 * moved aside, every save is refused ([UnreadableStoreException]) so nothing is written over it, except to empty the
 * memory.
 */
class LongTermMemoryFile(private val file: Path, private val files: StoreFiles = StoreFiles.SYSTEM) : PreferenceStore {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }
    private val list = ListSerializer(Preference.serializer())

    /** Set when an unreadable file could not be moved aside; cleared once it has been. */
    @Volatile
    private var stuck: String? = null

    @Synchronized
    override fun load(): List<Preference> {
        val bytes = try {
            if (!files.exists(file)) {
                stuck = null
                return emptyList()
            }
            // Asked first, so that a huge file is never read into memory.
            if (file.toFile().length() > JsonFilePreferenceStore.MAX_BYTES) return aside("is too large")
            files.read(file)
        } catch (e: IOException) {
            return aside("could not be read (${e.message})")
        }
        return try {
            val form = json.parseToJsonElement(bytes.decodeToString(throwOnInvalidSequence = true)).jsonObject
            json.decodeFromJsonElement(list, form.getValue("preferences")).also { stuck = null }
        } catch (e: CharacterCodingException) {
            aside("is damaged")
        } catch (e: SerializationException) {
            aside("is damaged")
        } catch (e: IllegalArgumentException) {
            aside("is damaged")
        } catch (e: NoSuchElementException) {
            aside("has no preferences")
        }
    }

    @Synchronized
    override fun save(preferences: List<Preference>) {
        // Only forgetting everything saves nothing while stuck: load() is empty then, so there is no last one to forget.
        if (preferences.isNotEmpty()) stuck?.let { throw UnreadableStoreException(it) }
        val form = buildJsonObject {
            put("format", JsonPrimitive(JsonFilePreferenceStore.FORMAT))
            put("preferences", json.encodeToJsonElement(list, preferences))
        }
        val bytes = json.encodeToString(form).toByteArray(Charsets.UTF_8)
        if (bytes.size > JsonFilePreferenceStore.MAX_BYTES) throw IOException("The preferences are too large to save")
        files.replace(file, bytes)
        stuck = null
    }

    /** An interrupted deletion can leave a gap. Match only this store's exact recovery filenames. */
    @Synchronized
    override fun deleteKeptAside() {
        val base = file.fileName.toString() + ".unreadable"
        Files.newDirectoryStream(file.toAbsolutePath().parent).use { entries ->
            for (entry in entries) {
                val name = entry.fileName.toString()
                if (name != base) {
                    val number = name.removePrefix("$base-").toIntOrNull() ?: continue
                    if (number < 2 || name != "$base-$number") continue
                }
                if (Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)) files.delete(entry)
            }
        }
    }

    private fun aside(problem: String): List<Preference> {
        try {
            files.keepAside(file)
            stuck = null
        } catch (e: IOException) {
            stuck = "${file.fileName} $problem and could not be moved aside (${e.message}); nothing is saved over it"
        }
        return emptyList()
    }
}
