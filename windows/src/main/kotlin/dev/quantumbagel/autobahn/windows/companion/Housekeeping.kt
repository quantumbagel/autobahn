// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

/**
 * Foreign tasks on the pane displays: which to remove now, and when to give up. A task id counts as evicted only once
 * its removal succeeded; a failed removal is tried again on the next polls, at most [maxAttempts] times, and reported
 * once (evicted, or could not be removed). Ids of tasks that no longer exist are forgotten ([retain]), so nothing grows
 * for the companion's life. Pure; monitor thread only.
 */
internal class Evictions(private val maxAttempts: Int = 3) {
    private val attempts = HashMap<Int, Int>()
    private val settled = HashSet<Int>()

    enum class Outcome { EVICTED, RETRY, GAVE_UP }

    /** Of [tasks] (task id, its app's package), those to remove now: not intended, not a denied surface, not given up. */
    fun candidates(
        tasks: List<Pair<Int, String?>>,
        intended: Set<String>,
        isDenied: (String) -> Boolean
    ): List<Pair<Int, String>> {
        if (intended.isEmpty()) return emptyList()
        return tasks.mapNotNull { (id, pkg) ->
            if (pkg == null || pkg in intended || isDenied(pkg) || id in settled) null else id to pkg
        }
    }

    /** The removal of [taskId] was tried and [removed] says how it went. EVICTED and GAVE_UP are reported. */
    fun result(taskId: Int, removed: Boolean): Outcome {
        if (removed) {
            attempts.remove(taskId)
            settled += taskId
            return Outcome.EVICTED
        }
        val n = (attempts[taskId] ?: 0) + 1
        attempts[taskId] = n
        if (n < maxAttempts) return Outcome.RETRY
        attempts.remove(taskId)
        settled += taskId
        return Outcome.GAVE_UP
    }

    /** Forgets every task id not in [alive]. */
    fun retain(alive: Set<Int>) {
        settled.retainAll(alive)
        attempts.keys.retainAll(alive)
    }

    val tracked: Int get() = settled.size + attempts.size
}

/**
 * Apps whose window was closed while they were starting. Closing it ends their task, but a start they have asked for already goes on, and
 * Android shows that one in front of Autobahn. Whoever goes somewhere else on the phone by themselves gets there. Pure.
 */
internal class LateStarts(private val own: String, private val watchMs: Long = 6_000) {
    private val until = HashMap<String, Long>()
    private var ownInFront = false

    val watches: Boolean get() = until.isNotEmpty()

    /** The window of [app] was closed. [front]: whose task the phone shows in front. */
    fun closed(app: String, front: String?, now: Long) {
        if (until.isEmpty()) ownInFront = front == own
        if (ownInFront) until[app] = now + watchMs
    }

    /** Whether Autobahn must come back to the front, which [front] has now. [wanted]: the apps that have a window again. */
    fun look(front: String?, wanted: Set<String>, now: Long): Boolean {
        until.entries.removeAll { it.value <= now || it.key in wanted }
        when {
            front == own -> ownInFront = true
            front in until.keys -> return ownInFront
            // The home screen, say: what is opened from there is meant.
            front != null -> until.clear()
        }
        return false
    }
}

/** Releasing a pane's display. */
internal object PaneRelease {
    /**
     * Removes [tasks] (each failure, thrown or reported, is logged and the rest go on), then always runs [release]:
     * a removal that throws (a platform call whose signature differs on this build, say) never keeps the display.
     */
    fun release(
        paneLabel: String,
        tasks: List<Int>,
        removeTask: (Int) -> Boolean,
        release: () -> Unit,
        log: (String) -> Unit
    ) {
        try {
            for (task in tasks) {
                val removed = try {
                    removeTask(task)
                } catch (e: Exception) {
                    log("$paneLabel: task $task not removed: $e")
                    continue
                } catch (e: LinkageError) {
                    log("$paneLabel: task $task not removed: $e")
                    continue
                }
                if (!removed) log("$paneLabel: task $task not removed")
            }
        } finally {
            release()
        }
    }
}
