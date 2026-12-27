// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.app

/**
 * The cold start's phases, on one uptime clock (`SystemClock.uptimeMillis`, the clock of
 * `Process.getStartUptimeMillis`), for one log line when the first Home frame is drawn: process start to
 * `Application.onCreate`, how long onCreate took and how much of it was building the [AppContainer], when the saved
 * Home was published, and the first frame drawn with it (when `reportFullyDrawn` is called). Thread-safe; each phase
 * keeps its first reading.
 */
class StartupTimings(private val processStartMs: Long, private val now: () -> Long) {
    @Volatile
    private var createStart: Long? = null
    @Volatile
    private var createEnd: Long? = null
    @Volatile
    private var container: Long? = null
    @Volatile
    private var published: Long? = null
    @Volatile
    private var reported = false

    fun applicationCreateStarted() {
        if (createStart == null) createStart = now()
    }

    /** The container was built between [startedAtMs] and now. */
    fun containerBuilt(startedAtMs: Long) {
        if (container == null) container = now() - startedAtMs
    }

    fun applicationCreateFinished() {
        if (createEnd == null) createEnd = now()
    }

    fun homePublished() {
        if (published == null) published = now()
    }

    /** The first frame with the saved Home is drawn: the log line, once; null afterwards. [route] is the first screen. */
    @Synchronized
    fun firstHomeFrame(route: String): String? {
        if (reported) return null
        reported = true
        val frame = now() - processStartMs
        val start = createStart
        val end = createEnd
        fun ms(v: Long?) = v?.let { "$it ms" } ?: "unknown"
        return "startup: process to application onCreate ${ms(start?.minus(processStartMs))}; " +
                "application onCreate ${ms(if (start != null && end != null) end - start else null)} " +
                "(container ${ms(container)}); saved Home published ${ms(published?.minus(processStartMs))}; " +
                "first Home frame $frame ms (from process start, route $route)"
    }
}
