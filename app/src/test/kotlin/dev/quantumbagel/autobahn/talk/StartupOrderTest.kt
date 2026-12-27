// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.android.AssistantRuntime
import dev.quantumbagel.autobahn.core.Clock
import dev.quantumbagel.autobahn.core.screen.DefaultScreens
import dev.quantumbagel.autobahn.core.store.InMemoryScreenStore
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.OpenedStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.nio.file.Path

/**
 * The cold-start order at the level the JVM can see: building the assistant host reads no file and creates no
 * runtime; the saved screens are read first, and the automation stores and the assistant runtime only after Home has
 * published them, off the caller's thread (on the editor's worker).
 */
class StartupOrderTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val events = ArrayList<String>()

    private fun dataDir(): Path {
        val dir = temp.root.toPath()
        Files.createDirectories(dir.resolve("automations"))
        val fixture = checkNotNull(javaClass.getResourceAsStream("/automation/rules-v1.json")).use { it.readBytes() }
        Files.write(dir.resolve("automations/rules.json"), fixture)
        return dir
    }

    private inner class Startup(scope: TestScope, dir: Path) {
        val home = HomeFixture(scope, openStore = {
            events += "screens"
            OpenedStore(InMemoryScreenStore(DefaultScreens.builtIn(), Clock { 1_000L }), null)
        })
        private val platformScope = scope.backgroundScope
        val files = object : FaultyStoreFiles() {
            override fun read(path: Path): ByteArray = super.read(path).also { events += path.fileName.toString() }
        }
        val host = AssistantHost(
            editorScope = CoroutineScope(scope.backgroundScope.coroutineContext + StandardTestDispatcher(scope.testScheduler)),
            controller = home.controller,
            registry = home.registry,
            monitor = home.localMonitor,
            signals = SignalRegistry.standard(),
            vehicleClock = home.vehicleClock,
            clock = Clock { 0L },
            car = MutableStateFlow(CarStatus()),
            carAudio = { null },
            micPermission = { null },
            dataDir = { dir },
            create = { s, deps ->
                events += "runtime"
                AssistantRuntime(AssistantWiringTest.CountingPlatform(platformScope), s, deps)
            },
            tickMs = 60_000,
            files = files,
        )
    }

    @Test
    fun buildingTheHostReadsNothingAndTheSavedScreensComeFirst() = runTest {
        val dir = dataDir()
        val s = Startup(this, dir)
        assertEquals("building the host reads no file and starts no runtime", emptyList<String>(), events)

        s.home.controller.start()
        s.host.start()
        runCurrent()
        assertEquals("screens", events.first())
        assertTrue("$events", events.containsAll(listOf("rules.json", "runtime")))
        assertEquals("each store is read once", 1, events.count { it == "rules.json" })
        assertEquals(setOf("on-park", "fuel-low", "draft"), s.host.engine.rules().map { it.id }.toSet())
    }

    @Test
    fun aRuleApprovedWhileTheStoresAreStillUnreadApprovesTheStoredRuleAndKeepsTheOthers() = runTest {
        val dir = dataDir()
        val s = Startup(this, dir)
        val draft = dev.quantumbagel.autobahn.vehicle.automation.RuleBookJson.decode(
            String(Files.readAllBytes(dir.resolve("automations/rules.json"))),
        ).let { (it as dev.quantumbagel.autobahn.vehicle.automation.Decoded.Ok).value.single { r -> r.id == "draft" } }
        // Asked for before anything was read (a tap that raced the load).
        s.host.onAutomationIntent(AutomationIntent.Approve("draft", draft.fingerprint))
        s.home.controller.start()
        s.host.start()
        runCurrent()

        assertTrue(s.host.engine.rule("draft")!!.isApproved)
        val onDisk = RuleFile(dir.resolve("automations/rules.json")).load().rules
        assertEquals(setOf("on-park", "fuel-low", "draft"), onDisk.map { it.id }.toSet())
        assertTrue(onDisk.single { it.id == "draft" }.isApproved)
        assertTrue("the others keep their approvals", onDisk.single { it.id == "on-park" }.isApproved)
    }

    @Test
    fun thePageShowsLoadingUntilTheRulesAreRead() = runTest {
        val s = Startup(this, dataDir())
        assertTrue(s.host.automations.value.loading)
        s.home.controller.start()
        s.host.start()
        runCurrent()
        assertEquals(false, s.host.automations.value.loading)
        assertEquals(3, s.host.automations.value.rules.size)
    }
}
