// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.content.Context
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.serialization.decodeFromString
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * Runs the window-hosting experiments and writes what happened to `labs-instrumented.json`.
 *
 * These tests assert only what must hold for the *conclusion* to be trustworthy: the environment is set up (the probe
 * is installed and reachable), every experiment returns a structured result, and a surprising success is always
 * flagged. They never force the expected outcome: if reality contradicts the desk research, the observation is
 * recorded as it is.
 *
 * Harness caveat, recorded in every result's `runContext`: this runs under `am instrument`, which gives the process
 * the shell's identity for a few things (injecting input events, background activity starts). The shell observer is
 * used only for read-only `dumpsys` captures and to wake the screen.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class WindowFeasibilityTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    /**
     * The experiments that start, bind to or browse the owner's real apps (Clock, Maps, Amazon Music, Moonfin) run only
     * with `-e allowLabsThirdParty true`. They are emulator-era research (`labs/src/main`), superseded on hardware by
     * the `:windows` compatibility matrix; with the default off, only Autobahn's own probe is used.
     */
    private val thirdPartyAllowed: Boolean
        get() = InstrumentationRegistry.getArguments().getString("allowLabsThirdParty").equals("true", true)

    private fun skippedThirdParty(what: String) =
        Log.i(LABS_TAG, "skipped (needs -e allowLabsThirdParty true): $what")

    @Test
    fun t00_environmentIsReady() {
        assertTrue(
            "install :probe first (adb install -r probe-debug.apk)",
            Targets.isInstalled(context, Targets.PROBE_PACKAGE)
        )
        val call = ProbeClient.call(context, "variants")
        assertEquals("probe provider must be reachable with the signature permission: ${call.error}", null, call.error)
    }

    @Test
    fun t01_embeddingCensus() {
        val result = record(CensusExperiment())
        assertTrue(
            "census saw no launcher activities; the <queries> declaration is not working",
            (result.observations["launchableActivities"]?.toInt() ?: 0) > 0
        )
        assertTrue("the probe must appear in the census", result.records.any { it["package"] == Targets.PROBE_PACKAGE })
    }

    @Test
    fun t02_launchOntoVirtualDisplays() {
        val probeEmbeddable = Targets.probeEmbeddable(context)
        val probePlain = Targets.probePlain(context)
        val thirdParty = Targets.thirdParty(context)
        record(OwnUiExperiment())
        record(OwnDisplayPresenceExperiment())
        for (publicDisplay in listOf(false, true)) {
            record(VirtualDisplayLaunchExperiment(probeEmbeddable, publicDisplay))
            record(VirtualDisplayLaunchExperiment(probePlain, publicDisplay))
            if (thirdPartyAllowed) thirdParty.forEach { record(VirtualDisplayLaunchExperiment(it, publicDisplay)) } else skippedThirdParty("launch of third-party apps onto virtual displays")
        }
        record(VirtualDisplayLaunchExperiment(probeEmbeddable, publicDisplay = false, anchorFirst = false))
    }

    @Test
    fun t03_resizeAndDisplayFlags() {
        record(ResizeExperiment())
        record(DisplayFlagsExperiment())
    }

    @Test
    fun t04_inputRoutes() {
        record(InputRoutesExperiment())
    }

    @Test
    fun t05_surfaceControlViewHostForwardedOnVirtualDisplay() {
        record(ScvhExperiment(ScvhExperiment.Mode.FORWARDED_ON_VIRTUAL_DISPLAY))
    }

    @Test
    fun t06_keyboardAudioAndStateRestoration() {
        record(KeyboardExperiment())
        record(AudioExperiment())
        record(StateRestorationExperiment())
    }

    @Test
    fun t07_mediaBrowsing() {
        val result = record(MediaBrowseExperiment(Targets.probeEmbeddable(context)))
        // Control case: if even our own cooperative service cannot be browsed, third-party results mean nothing.
        assertTrue(
            "control media service did not connect: ${result.observations}",
            result.observations["connected"] == "true"
        )
        if (thirdPartyAllowed) {
            record(MediaBrowseExperiment(Targets.amazonMusic(context)))
            record(MediaBrowseExperiment(Targets.moonfin(context)))
        } else {
            skippedThirdParty("media browsing of the music apps")
        }
    }

    @Test
    fun t08_appWidgetsSessionsAndRoles() {
        record(AppWidgetExperiment())
        record(ActiveSessionsExperiment())
        record(RolesExperiment())
    }

    @Test
    fun t09_surfaceControlViewHostDirectTouchOnDefaultDisplay() {
        record(ScvhExperiment(ScvhExperiment.Mode.DIRECT_ON_DEFAULT_DISPLAY))
    }

    @Test
    fun t10_adjacentLaunchOnDefaultDisplay() {
        record(AdjacentLaunchExperiment(Targets.probePlain(context)))
        if (thirdPartyAllowed) record(AdjacentLaunchExperiment(Targets.clock(context))) else skippedThirdParty("adjacent launch of the Clock app")
    }

    @Test
    fun t99_resultsRoundTripAsJson() {
        val run = SuiteRunner.assemble("instrumentation", startedAt, collected.toList())
        assertEquals(run, LabJson.decodeFromString<LabRun>(run.toJson()))
        assertFalse("no experiment may report a missing device description", run.androidRelease.isEmpty())
    }

    private fun record(experiment: Experiment): ExperimentResult {
        val result = experiment.run(context)
        collected += result
        Log.i(LABS_TAG, "${result.experimentId} -> ${result.outcome} ${result.exceptionClass.orEmpty()}")
        assertNotNull(result.outcome)
        assertTrue("every result must name the exact API called", result.api.isNotBlank())
        assertNoUnflaggedSurprise(result)
        return result
    }

    /**
     * A success that the desk research says should not happen must be flagged as a contradiction in the result,
     * so it cannot be overlooked in the summary. This does not make the test fail on the surprise itself.
     */
    private fun assertNoUnflaggedSurprise(result: ExperimentResult) {
        val mustBeFlagged = result.outcome == Outcome.SUPPORTED &&
                (result.experimentId.startsWith("E2/") || result.experimentId == "E2c" || result.experimentId == "E3b" || result.experimentId == "E5")
        if (mustBeFlagged) {
            assertTrue(
                "${result.experimentId} succeeded without a contradiction flag",
                "contradictsDeskResearch" in result.observations
            )
        }
    }

    companion object {
        private val collected = mutableListOf<ExperimentResult>()
        private var startedAt = 0L

        @BeforeClass
        @JvmStatic
        fun prepareHarness() {
            startedAt = System.currentTimeMillis()
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            LabEnvironment.runContext = "instrumentation"
            LabEnvironment.instrumentation = instrumentation
            val automation = instrumentation.uiAutomation
            LabEnvironment.shell = ShellObserver { command ->
                ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).bufferedReader()
                    .use { it.readText() }
            }
            // Environment preparation only: wake the screen and dismiss a non-secure keyguard. Neither changes any outcome under test.
            LabEnvironment.shell?.capture("input keyevent KEYCODE_WAKEUP")
            LabEnvironment.shell?.capture("wm dismiss-keyguard")
            val keyguard = instrumentation.targetContext.getSystemService(android.app.KeyguardManager::class.java)
            check(!keyguard.isDeviceLocked) {
                "The device is locked: unlock it by hand and start the run again (a test never enters a PIN or changes the lock)."
            }
        }

        @AfterClass
        @JvmStatic
        fun writeResults() {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val file = SuiteRunner.write(
                context,
                SuiteRunner.assemble("instrumentation", startedAt, collected.toList()),
                "labs-instrumented.json"
            )
            Log.i(LABS_TAG, "instrumented results written to ${file.absolutePath}")
            LabEnvironment.instrumentation = null
            LabEnvironment.shell = null
        }
    }
}
