// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.app

import dev.quantumbagel.autobahn.carlink.CarPreference
import dev.quantumbagel.autobahn.carlink.CarPreferences
import dev.quantumbagel.autobahn.carlink.InMemoryCarPreferenceStore
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.Executors

/** Building the car preferences (at app start, on Main) opens no file; the worker that first reads them does. */
class LazyCarPreferenceStoreTest {
    @Test
    fun theFileIsOpenedByTheFirstReaderNotByWhoeverBuildsIt() {
        val opens = ArrayList<String>()
        val prefs = CarPreferences(
            LazyCarPreferenceStore {
                opens += Thread.currentThread().name
                InMemoryCarPreferenceStore().apply { put("acme/roadster/2026", CarPreference("Weekend", null, null)) }
            },
        )
        assertEquals("opened while building", emptyList<String>(), opens)

        val worker = Executors.newSingleThreadExecutor { Thread(it, "car-worker") }
        try {
            val keys = worker.submit<Set<String>> { prefs.all().keys }.get()
            assertEquals(setOf("acme/roadster/2026"), keys)
        } finally {
            worker.shutdown()
        }
        prefs.all()
        assertEquals("opened once, by the first reader", listOf("car-worker"), opens)
    }
}
