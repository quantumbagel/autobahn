// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.unit

import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.JsonFilePreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.assistant.memory.Preference
import dev.quantumbagel.autobahn.assistant.memory.PreferenceStore
import dev.quantumbagel.autobahn.core.Clock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

class LongTermMemoryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val clock = Clock { 1_000L }

    @Test
    fun onlyForgettingEverythingDeletesTheUnreadableFile() {
        val file = File(folder.root, "preferences.json")
        val aside = File(folder.root, "preferences.json.unreadable")
        val memory = LongTermMemory(JsonFilePreferenceStore(file.toPath()), clock)
        for (bytes in listOf(ByteArray(0), ByteArray(JsonFilePreferenceStore.MAX_BYTES + 1) { ' '.code.toByte() })) {
            file.writeBytes(bytes)
            assertTrue(memory.view().isEmpty())
            assertEquals(bytes.size.toLong(), aside.length())
            memory.remember("music", "jazz")
            memory.edit("music", "blues")
            memory.forget("music")
            assertTrue(aside.exists())

            memory.forgetAll()
            assertFalse(aside.exists())
            assertTrue(memory.view().isEmpty())
        }
    }

    @Test
    fun forgettingEverythingFailsWhenEitherPartDoes() {
        val kept = InMemoryPreferenceStore(listOf(Preference("music", "jazz", 0, 0)))
        var failing = "save"
        val memory = LongTermMemory(
            object : PreferenceStore by kept {
                override fun save(preferences: List<Preference>) =
                    if (failing == "save") throw IOException("injected") else kept.save(preferences)

                override fun deleteKeptAside() {
                    if (failing == "delete") throw IOException("injected")
                }
            },
            clock,
        )
        assertThrows(IOException::class.java) { memory.forgetAll() }
        assertEquals(1, memory.view().size)
        failing = "delete"
        assertThrows(IOException::class.java) { memory.forgetAll() }
        assertTrue(memory.view().isEmpty())
        failing = ""
        memory.forgetAll()
    }

    @Test
    fun rememberingAtTheSameTimeDoesNotBringBackWhatWasForgotten() {
        val kept = InMemoryPreferenceStore(listOf(Preference("music", "jazz", 0, 0)))
        lateinit var memory: LongTermMemory
        var forgetting: Thread? = null
        memory = LongTermMemory(
            object : PreferenceStore by kept {
                override fun load(): List<Preference> = kept.load().also {
                    // Without the lock it would finish here, between the load and the save of remember().
                    if (forgetting == null) forgetting = thread { memory.forgetAll() }.apply { join(200) }
                }
            },
            clock,
        )
        memory.remember("layout", "wide")
        forgetting!!.join()
        assertTrue(kept.load().isEmpty())
    }
}
