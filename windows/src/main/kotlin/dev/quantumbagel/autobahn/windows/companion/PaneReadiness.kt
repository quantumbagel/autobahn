// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

/**
 * Whether one pane's top window takes touches, as the companion's monitor judges it from `dumpsys input`
 * ([TouchDiagnostics.readiness]: touchable, no starting window, at rest). Re-armed by every size change and task move
 * ([resized]): the pane is then *settling* and reported not ready until the rule passes again on the new size.
 * Unknown text never blocks: [TouchDiagnostics.readiness] says `null` when no line of the display could be matched,
 * and only "no window of the app is listed" for [NO_WINDOW_FALLBACK_MS] is also taken as unknown (a format whose
 * window lines this parser does not match). Unknown falls back to the older rule (intended app on top and visible, a
 * frame seen). Thread-safe. Pure: JVM-tested.
 */
internal class PaneReadiness(private val now: () -> Long) {
    /** Bumped by [resized]: a look taken before is not reported. */
    @Volatile
    var epoch = 0
        private set

    /** Why the pane is settling, or null. Read by the pane's input lane for every touch-down. */
    @Volatile
    var settlingReason: String? = null
        private set

    private var readyKey: String? = null
    private var lastFrame: String? = null
    private var noWindowSince = -1L

    /** What a look decided. [unknown]: the text could not tell (the older rule applied). */
    data class Verdict(val ready: Boolean, val reason: String?, val settling: Boolean, val unknown: Boolean = false)

    @Synchronized
    fun resized(reason: String) {
        epoch++
        settlingReason = reason
        readyKey = null
        lastFrame = null
        noWindowSince = -1
    }

    /** Whether the top [key] (`component#task`) must be looked at: not yet seen ready, or settling. */
    @Synchronized
    fun needsLook(key: String): Boolean = settlingReason != null || readyKey != key

    @Synchronized
    fun previousFrame(): String? = lastFrame

    /** Records the look [r] at [key], taken at [epochAtLook]; null when a resize came since (the look is stale). */
    @Synchronized
    fun record(key: String, epochAtLook: Int, r: TouchDiagnostics.Readiness): Verdict? {
        if (epochAtLook != epoch) return null
        lastFrame = r.frame
        val noWindow = r.ready == false && r.reason.startsWith(TouchDiagnostics.NO_WINDOW)
        if (noWindow) {
            if (noWindowSince < 0) noWindowSince = now()
        } else {
            noWindowSince = -1
        }
        val unknown = r.ready == null || (noWindow && now() - noWindowSince >= NO_WINDOW_FALLBACK_MS)
        if (r.ready == true || unknown) {
            readyKey = key
            settlingReason = null
            return Verdict(true, r.reason, settling = false, unknown = unknown)
        }
        return Verdict(false, r.reason, settling = settlingReason != null)
    }

    companion object {
        const val NO_WINDOW_FALLBACK_MS = 3_000L
    }
}

/**
 * The `dumpsys input` text for the monitor, read at most once per [minIntervalMs] (each run holds the dispatcher's
 * lock while it prints, delaying every touch on the device) and by one caller at a time; [run] bounds the process
 * ([Platform.dumpsys]: killed after its timeout, null then). Callers: the monitor thread and the diagnostics threads,
 * never a binder thread and never a pane's input lane. Pure: JVM-tested with a fake [run] and clock.
 */
internal class DumpsysSource(
    private val run: () -> String?,
    private val now: () -> Long,
    private val minIntervalMs: Long = MIN_INTERVAL_MS,
) {
    private var last: String? = null
    private var lastAt = Long.MIN_VALUE / 2

    var runs = 0
        private set
    var failures = 0
        private set

    @Synchronized
    fun read(): String? {
        val t = now()
        if (t - lastAt < minIntervalMs) return last
        val text = run()
        lastAt = now()
        runs++
        if (text == null) failures++
        last = text
        return text
    }

    companion object {
        const val MIN_INTERVAL_MS = 100L
    }
}
