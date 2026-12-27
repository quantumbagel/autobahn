// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.pane

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.Executors

/**
 * A pane's app identity (label and icon) is looked up in the package manager off the main thread, once per package,
 * in a bounded cache; what the view does on the main thread ([IdentityCache.cached]) never looks anything up.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AppIdentityCacheTest {
    @Test
    fun theMainThreadPathNeverLooksUpAndTheWorkerLooksUpOncePerPackage() {
        val lookups = ArrayList<String>()
        val pool = Executors.newSingleThreadExecutor { Thread(it, "identity-worker") }
        val worker = pool.asCoroutineDispatcher()
        try {
            val cache = IdentityCache<String>(capacity = 8) { pkg ->
                synchronized(lookups) { lookups += "$pkg on ${Thread.currentThread().name.substringBefore(" @")}" }
                "label of $pkg"
            }
            assertNull(cache.cached("com.example.maps"))
            assertEquals(emptyList<String>(), lookups)

            runBlocking {
                assertEquals("label of com.example.maps", cache.get("com.example.maps", worker))
                assertEquals("label of com.example.maps", cache.get("com.example.maps", worker))
            }
            assertEquals("label of com.example.maps", cache.cached("com.example.maps"))
            assertEquals(listOf("com.example.maps on identity-worker"), lookups)
        } finally {
            pool.shutdown()
        }
    }

    @Test
    fun theCacheIsBoundedAndForgetsTheLeastRecentlyUsedPackage() = runTest {
        var lookups = 0
        val io = StandardTestDispatcher(testScheduler)
        val cache = IdentityCache<String>(capacity = 2) { lookups++; it }
        cache.get("a", io)
        cache.get("b", io)
        cache.cached("a") // a is now the most recent
        cache.get("c", io)
        assertEquals("a", cache.cached("a"))
        assertNull("b was the least recently used", cache.cached("b"))
        assertEquals("c", cache.cached("c"))
        assertEquals(2, cache.size)
        assertEquals(3, lookups)
    }

    @Test
    fun anUpdatedAppIsLookedUpAgainAndTheOthersAreNot() = runTest {
        var version = 1
        val io = StandardTestDispatcher(testScheduler)
        val cache = IdentityCache<String>(capacity = 4) { "$it $version" }
        cache.get("a", io)
        cache.get("b", io)
        version = 2
        cache.forget("a")
        assertEquals("a 2", cache.get("a", io))
        assertEquals("b 1", cache.get("b", io))
        cache.forget(null)
        assertEquals("b 2", cache.get("b", io))
    }

    @Test
    fun anAppThatIsNotInstalledIsAskedAgainNextTime() = runTest {
        var lookups = 0
        val io = StandardTestDispatcher(testScheduler)
        val cache = IdentityCache<String>(capacity = 2) { lookups++; null }
        assertNull(cache.get("gone", io))
        assertNull(cache.get("gone", io))
        assertEquals(2, lookups)
        assertNull(cache.cached("gone"))
    }
}
