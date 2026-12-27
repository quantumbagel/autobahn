// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.app.Instrumentation
import android.content.Context
import android.os.Build
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** What an experiment found. Never a promise about other devices. */
@Serializable
enum class Outcome {
    /** An ordinary installed app could do it, with no opt-in from the target and no consent step. */
    SUPPORTED,

    /** The platform refused (exception or silent non-placement) and no consent step exists. */
    BLOCKED,

    /** Works only because the target app is ours / opted in. */
    COOPERATING_ONLY,

    /** Possible only after a user-consent step the experiment cannot and must not perform itself. */
    CONSENT_REQUIRED,

    /** The experiment could not decide (unexpected failure, nothing observable, harness limits). */
    INCONCLUSIVE,

    /** The target app is not installed here, so nothing was tried. */
    TARGET_NOT_INSTALLED,
}

/** One experiment's structured, serializable result. [children] holds per-target or per-route sub-results. */
@Serializable
data class ExperimentResult(
    val experimentId: String,
    val title: String,
    val targetPackage: String? = null,
    /** The exact platform API call(s) made. */
    val api: String,
    val outcome: Outcome,
    val exceptionClass: String? = null,
    val exceptionMessage: String? = null,
    val androidRelease: String,
    val sdkInt: Int,
    val buildType: String,
    val buildTags: String,
    val model: String,
    val hardware: String,
    val startedAtMs: Long,
    val finishedAtMs: Long,
    /** "instrumentation" (am instrument harness) or "ordinary" (normal launch of LabsRunnerActivity). */
    val runContext: String,
    val observations: Map<String, String> = emptyMap(),
    val records: List<Map<String, String>> = emptyList(),
    val children: List<ExperimentResult> = emptyList(),
)

/** A whole run: environment plus every top-level result. */
@Serializable
data class LabRun(
    val schema: Int = 1,
    val runContext: String,
    val androidRelease: String,
    val sdkInt: Int,
    val buildType: String,
    val buildTags: String,
    val model: String,
    val hardware: String,
    val fingerprint: String,
    /** True when the build looks like an emulator image. Emulator results are never hardware verification. */
    val looksLikeEmulator: Boolean,
    val startedAtMs: Long,
    val finishedAtMs: Long,
    val results: List<ExperimentResult>,
)

val LabJson = Json {
    prettyPrint = true
    encodeDefaults = true
}

fun LabRun.toJson(): String = LabJson.encodeToString(this)

/** Shell-identity observer, available only inside an instrumented run. It is used to read dumpsys, never to change outcomes. */
fun interface ShellObserver {
    fun capture(command: String): String
}

/** Process-wide switches set by whoever runs the suite (a test, or [LabsRunnerActivity]). */
object LabEnvironment {
    @Volatile
    var runContext: String = "unspecified"

    /** Set only by the instrumented harness; used to stand in for a finger and nothing else. */
    @Volatile
    var instrumentation: Instrumentation? = null

    /** Set only by the instrumented harness; read-only dumpsys capture. */
    @Volatile
    var shell: ShellObserver? = null
}

fun looksLikeEmulator(): Boolean =
    Build.HARDWARE.contains("ranchu") || Build.HARDWARE.contains("goldfish") ||
            Build.FINGERPRINT.startsWith("generic") || Build.FINGERPRINT.contains("emulator") ||
            Build.PRODUCT.contains("sdk") || Build.MODEL.contains("Android SDK built for")

/** Accumulates one result while an experiment runs. */
class ResultBuilder(private val id: String, private val title: String) {
    var targetPackage: String? = null
    var api: String = ""
    var outcome: Outcome = Outcome.INCONCLUSIVE
    var exceptionClass: String? = null
    var exceptionMessage: String? = null
    val records = mutableListOf<Map<String, String>>()
    val children = mutableListOf<ExperimentResult>()
    private val observations = linkedMapOf<String, String>()
    private val startedAt = System.currentTimeMillis()

    fun observe(key: String, value: Any?) {
        observations[key] = value?.toString() ?: "null"
    }

    fun exception(t: Throwable) {
        exceptionClass = t.javaClass.name
        exceptionMessage = t.message?.take(800)
    }

    fun build(): ExperimentResult = ExperimentResult(
        experimentId = id,
        title = title,
        targetPackage = targetPackage,
        api = api,
        outcome = outcome,
        exceptionClass = exceptionClass,
        exceptionMessage = exceptionMessage,
        androidRelease = Build.VERSION.RELEASE,
        sdkInt = Build.VERSION.SDK_INT,
        buildType = Build.TYPE,
        buildTags = Build.TAGS,
        model = Build.MODEL,
        hardware = Build.HARDWARE,
        startedAtMs = startedAt,
        finishedAtMs = System.currentTimeMillis(),
        runContext = LabEnvironment.runContext,
        observations = observations.toMap(),
        records = records.toList(),
        children = children.toList(),
    )
}

/** One experiment. Implementations are small and independent so the same class runs in tests and in a debug screen. */
interface Experiment {
    val id: String
    fun run(context: Context): ExperimentResult
}

abstract class BaseExperiment(final override val id: String, private val title: String) : Experiment {
    final override fun run(context: Context): ExperimentResult {
        val builder = ResultBuilder(id, title)
        try {
            execute(context.applicationContext ?: context, builder)
        } catch (t: Throwable) {
            builder.exception(t)
            if (builder.outcome == Outcome.INCONCLUSIVE) builder.observe(
                "unexpectedFailure",
                "experiment threw outside its own handling"
            )
        }
        return builder.build()
    }

    protected abstract fun execute(context: Context, b: ResultBuilder)
}
