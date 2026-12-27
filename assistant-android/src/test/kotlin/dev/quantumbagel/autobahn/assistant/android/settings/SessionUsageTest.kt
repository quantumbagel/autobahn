// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import dev.quantumbagel.autobahn.assistant.android.FakeCipher
import dev.quantumbagel.autobahn.assistant.android.MemoryStorage
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.memory.InMemoryPreferenceStore
import dev.quantumbagel.autobahn.assistant.memory.LongTermMemory
import dev.quantumbagel.autobahn.assistant.metrics.AssistantMetrics
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.metrics.Histogram
import dev.quantumbagel.autobahn.assistant.metrics.MetricsSnapshot
import dev.quantumbagel.autobahn.assistant.provider.ModelUsage
import dev.quantumbagel.autobahn.core.Clock
import kotlinx.coroutines.CoroutineScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.coroutines.EmptyCoroutineContext

class SessionUsageTest {
    private val metrics = AssistantMetrics()

    private fun usage() = metrics.snapshot().sessionUsage()

    private fun controller(read: () -> MetricsSnapshot?) = SettingsController(
        store = AssistantSettingsStore(InMemoryKeyValueStore()),
        vaults = CredentialField.entries.associateWith { CredentialVault(MemoryStorage(), FakeCipher()) },
        memory = LongTermMemory(InMemoryPreferenceStore(), Clock { 0 }),
        access = object : SpecialAccessControls {
            override fun mediaAccess() = SpecialAccessState()
            override fun setMediaAccessComponent(on: Boolean) = Unit
            override fun assistedControl() = SpecialAccessState()
            override fun setAssistedControlComponent(on: Boolean) = Unit
            override fun restrictedSettingsLikely() = false
        },
        screens = object : SystemScreens {
            override fun notificationAccess() = Unit
            override fun accessibility() = Unit
            override fun appInfo() = Unit
        },
        scope = CoroutineScope(EmptyCoroutineContext),
        tester = { error("Unexpected connection test") },
        apps = { emptyList() },
        permissions = { null },
        checkTools = { error("Unexpected tool test") },
        checkSearch = { error("Unexpected search") },
        metrics = read,
    )

    @Test
    fun `every count comes from its own counter`() {
        metrics.count(Counter.PROVIDER_REQUESTS, 7)
        metrics.count(Counter.PROVIDER_RATE_LIMITS, 2)
        metrics.count(Counter.LOCAL_TURNS, 5)
        metrics.count(Counter.WORKFLOW_RUNS, 3)
        metrics.count(Counter.GROUPED_CALLS_SKIPPED, 4)
        listOf(500L, 1_000L, 3_000L).forEach { metrics.record(Histogram.PROVIDER_ROUND_MS, it) }
        metrics.record(Histogram.PROVIDER_FIRST_EVENT_MS, 90_000)
        assertEquals(
            SessionUsage(
                requests = 7, rateLimits = 2, meanRoundMs = 1_500, localTurns = 5, workflowRuns = 3, skippedCalls = 4,
                usageReported = 0, promptTokens = null, completionTokens = null, cachedTokens = null,
            ),
            usage(),
        )
    }

    @Test
    fun `a count nobody reported is unknown and a reported zero is zero`() {
        metrics.count(Counter.PROVIDER_REQUESTS)
        metrics.usage(ModelUsage())
        assertNull(usage().promptTokens)
        assertNull(usage().meanRoundMs)
        assertEquals(0L, usage().usageReported)

        metrics.usage(ModelUsage(promptTokens = 120, completionTokens = 0))
        assertEquals(TokenCount(120, 1), usage().promptTokens)
        assertEquals(TokenCount(0, 1), usage().completionTokens)
        assertNull(usage().cachedTokens)
    }

    @Test
    fun `each total keeps the number of responses it covers`() {
        metrics.count(Counter.PROVIDER_REQUESTS, 4)
        metrics.usage(ModelUsage(promptTokens = 100, completionTokens = 10, cachedTokens = 60))
        metrics.usage(ModelUsage(promptTokens = 50, completionTokens = 5))
        metrics.usage(ModelUsage(completionTokens = 1))
        val u = usage()
        assertEquals(3L, u.usageReported)
        assertEquals(TokenCount(150, 2), u.promptTokens)
        assertEquals(TokenCount(16, 3), u.completionTokens)
        assertEquals(TokenCount(60, 1), u.cachedTokens)
    }

    @Test
    fun `coverage is complete only when every request reported`() {
        assertEquals(UsageCoverage.NO_REQUESTS, usageCoverage(0, 0))
        assertEquals(UsageCoverage.NONE, usageCoverage(0, 3))
        assertEquals(UsageCoverage.PARTIAL, usageCoverage(2, 3))
        assertEquals(UsageCoverage.ALL, usageCoverage(3, 3))
    }

    @Test
    fun `usage is read on a visit to the Provider page and on refresh, and nowhere else`() {
        var reads = 0
        val c = controller {
            reads++
            metrics.snapshot()
        }
        c.onIntent(SettingsIntent.Refresh)
        c.onIntent(SettingsIntent.Open(SettingsPage.MEMORY))
        assertEquals(0, reads)
        assertNull(c.state.value.usage)

        c.onIntent(SettingsIntent.Open(SettingsPage.PROVIDER))
        assertEquals(0L, c.state.value.usage?.requests)
        metrics.count(Counter.PROVIDER_REQUESTS)
        assertEquals("not by itself", 0L, c.state.value.usage?.requests)
        c.onIntent(SettingsIntent.Refresh)
        assertEquals(1L, c.state.value.usage?.requests)

        c.onIntent(SettingsIntent.Open(SettingsPage.MAIN))
        assertNull(c.state.value.usage)
        metrics.count(Counter.PROVIDER_REQUESTS)
        c.onIntent(SettingsIntent.Open(SettingsPage.PROVIDER))
        assertEquals(2L, c.state.value.usage?.requests)
    }

    @Test
    fun `without a session, or when it cannot be read, there is no usage rather than zeros`() {
        var session: AssistantMetrics? = metrics
        val c = controller { session?.snapshot() }
        c.onIntent(SettingsIntent.Open(SettingsPage.PROVIDER))
        assertEquals(0L, c.state.value.usage?.requests)
        session = null
        c.onIntent(SettingsIntent.Refresh)
        assertNull(c.state.value.usage)

        val broken = controller { error("no metrics") }
        broken.onIntent(SettingsIntent.Open(SettingsPage.PROVIDER))
        assertNull(broken.state.value.usage)
    }
}
