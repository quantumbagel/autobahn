// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.workflow.Workflow
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStore
import dev.quantumbagel.autobahn.vehicle.automation.StoreFiles
import dev.quantumbagel.autobahn.vehicle.automation.UnreadableStoreException
import dev.quantumbagel.autobahn.vehicle.automation.replace
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.io.IOException
import java.nio.file.NoSuchFileException
import java.nio.file.Path

/** Where the saved workflows are: in the app's no-backup directory, so they stay on this phone. */
object WorkflowFiles {
    /** More than the largest book needs: 50 workflows of 12 steps with the longest references. */
    internal const val MAX_BYTES = 512 * 1024

    fun store(noBackupFilesDir: File): WorkflowStore = store(noBackupFilesDir, StoreFiles.SYSTEM)

    internal fun store(noBackupFilesDir: File, files: StoreFiles): WorkflowStore =
        WorkflowFile(File(noBackupFilesDir, "assistant/workflows.json").toPath(), files)
}

/**
 * `{"format":1,"workflows":[...]}`, replaced whole through [StoreFiles.replace]. Only a file that is not there is an empty
 * store. One that can't be read, is too large, has another format or holds anything unknown or twice is an [IOException]
 * and stays as it is: [save] refuses to write over it, except to empty the store, which is how the person starts again.
 *
 * What a workflow may contain is `WorkflowBook`'s to check. The messages here carry nothing from the file.
 */
private class WorkflowFile(private val file: Path, private val files: StoreFiles) : WorkflowStore {
    private val list = ListSerializer(Workflow.serializer())

    @Synchronized
    override fun load(): List<Workflow> {
        val bytes = try {
            // Asked first, so that a huge file is never read into memory.
            if (file.toFile().length() > WorkflowFiles.MAX_BYTES) throw UnreadableStoreException("The workflow file is too large")
            files.read(file)
        } catch (e: NoSuchFileException) {
            return emptyList()
        }
        val text = bytes.decodeToString(throwOnInvalidSequence = true)
        return try {
            val form = Json.parseToJsonElement(text).jsonObject
            require(form.keys == setOf(FORMAT_KEY, WORKFLOWS_KEY) && form[FORMAT_KEY] == JsonPrimitive(FORMAT))
            // Counted after decoding, which has established that the form is only a few levels deep.
            Json.decodeFromJsonElement(list, form.getValue(WORKFLOWS_KEY)).also { require(fields(form) == fields(text)) }
        } catch (e: IllegalArgumentException) {
            // Not passed on as the cause: the parser quotes the file in its messages.
            throw UnreadableStoreException("The workflow file is damaged or from another version")
        }
    }

    @Synchronized
    override fun save(entries: List<Workflow>) {
        if (entries.isNotEmpty()) load()
        val form = buildJsonObject {
            put(FORMAT_KEY, JsonPrimitive(FORMAT))
            put(WORKFLOWS_KEY, Json.encodeToJsonElement(list, entries))
        }
        val bytes = Json.encodeToString(form).encodeToByteArray()
        if (bytes.size > WorkflowFiles.MAX_BYTES) throw IOException("The workflows are too large to save")
        files.replace(file, bytes)
    }

    /** The parser silently keeps the last of two fields with the same name, so the form then has fewer than its text. */
    private fun fields(element: JsonElement): Int = when (element) {
        is JsonObject -> element.size + element.values.sumOf { fields(it) }
        is JsonArray -> element.sumOf { fields(it) }
        is JsonPrimitive -> 0
    }

    /** Fields in valid JSON: one colon each, outside the strings. */
    private fun fields(json: String): Int {
        var count = 0
        var quoted = false
        var i = 0
        while (i < json.length) {
            when (json[i]) {
                '"' -> quoted = !quoted
                '\\' -> i++
                ':' -> if (!quoted) count++
            }
            i++
        }
        return count
    }

    private companion object {
        const val FORMAT = 1
        const val FORMAT_KEY = "format"
        const val WORKFLOWS_KEY = "workflows"
    }
}
