// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File

const val LABS_TAG = "AutobahnLabs"

/** The experiments in the order they should run (default-display experiments that change the foreground go last). */
object ExperimentSuite {
    fun all(context: Context): List<Experiment> {
        val probeEmbeddable = Targets.probeEmbeddable(context)
        val probePlain = Targets.probePlain(context)
        val thirdParty = Targets.thirdParty(context)
        val experiments = mutableListOf<Experiment>()

        experiments += CensusExperiment()
        experiments += OwnUiExperiment()
        experiments += OwnDisplayPresenceExperiment()
        for (publicDisplay in listOf(false, true)) {
            experiments += VirtualDisplayLaunchExperiment(probeEmbeddable, publicDisplay)
            experiments += VirtualDisplayLaunchExperiment(probePlain, publicDisplay)
            thirdParty.forEach { experiments += VirtualDisplayLaunchExperiment(it, publicDisplay) }
        }
        experiments += VirtualDisplayLaunchExperiment(probeEmbeddable, publicDisplay = false, anchorFirst = false)
        experiments += ResizeExperiment()
        experiments += DisplayFlagsExperiment()
        experiments += InputRoutesExperiment()
        experiments += ScvhExperiment(ScvhExperiment.Mode.FORWARDED_ON_VIRTUAL_DISPLAY)
        experiments += KeyboardExperiment()
        experiments += AudioExperiment()
        experiments += StateRestorationExperiment()
        experiments += MediaBrowseExperiment(probeEmbeddable)
        experiments += MediaBrowseExperiment(Targets.amazonMusic(context))
        experiments += MediaBrowseExperiment(Targets.moonfin(context))
        experiments += ActiveSessionsExperiment()
        experiments += RolesExperiment()
        experiments += AppWidgetExperiment()
        // These two use the default display's foreground (a real touch, a split), so they run last.
        experiments += ScvhExperiment(ScvhExperiment.Mode.DIRECT_ON_DEFAULT_DISPLAY)
        experiments += AdjacentLaunchExperiment(probePlain)
        experiments += AdjacentLaunchExperiment(thirdParty.first())
        return experiments
    }
}

object SuiteRunner {
    /** Runs [experiments] one after another on the calling thread (never the main thread) and returns the whole run. */
    fun run(
        context: Context,
        runContext: String,
        experiments: List<Experiment> = ExperimentSuite.all(context),
        onProgress: (String) -> Unit = {},
    ): LabRun {
        LabEnvironment.runContext = runContext
        val started = System.currentTimeMillis()
        val results = experiments.map { experiment ->
            onProgress("running ${experiment.id}")
            val result = experiment.run(context)
            onProgress("${experiment.id} -> ${result.outcome}")
            Log.i(LABS_TAG, "${experiment.id} -> ${result.outcome} ${result.exceptionClass.orEmpty()}")
            result
        }
        return assemble(runContext, started, results)
    }

    /** Wraps already-collected [results] with the device description. */
    fun assemble(runContext: String, startedAtMs: Long, results: List<ExperimentResult>): LabRun = LabRun(
        runContext = runContext,
        androidRelease = Build.VERSION.RELEASE,
        sdkInt = Build.VERSION.SDK_INT,
        buildType = Build.TYPE,
        buildTags = Build.TAGS,
        model = Build.MODEL,
        hardware = Build.HARDWARE,
        fingerprint = Build.FINGERPRINT,
        looksLikeEmulator = looksLikeEmulator(),
        startedAtMs = startedAtMs,
        finishedAtMs = System.currentTimeMillis(),
        results = results,
    )

    /** Writes [run] as pretty JSON to the app's external files directory (`files/labs/`), falling back to internal files. */
    fun write(context: Context, run: LabRun, fileName: String): File {
        val dir = File(context.getExternalFilesDir(null) ?: context.filesDir, "labs").also { it.mkdirs() }
        return File(dir, fileName).also { it.writeText(run.toJson()) }
    }
}
