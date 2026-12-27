// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import dev.quantumbagel.autobahn.windows.EnableGuide
import dev.quantumbagel.autobahn.windows.wire.Wire
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.concurrent.TimeUnit

/** Why the Shizuku starter ran nothing. The name travels on the wire ([Wire.STARTER_KEY_REFUSED]). */
enum class StarterRefusal {
    /** The call did not come from the app's own uid. */
    NOT_THE_APP,

    /** The starter does not run as the shell user (Shizuku runs as root, for example); the companion would refuse. */
    NOT_THE_SHELL_USER,

    /** Not an absolute `.apk` path without quotes, `:` or control characters ([EnableGuide.isInstalledApkPath]). */
    NOT_AN_APK_PATH,

    /** Not the APK the starter itself was loaded from (the app's installed APK). */
    NOT_THIS_APK,
}

/** What the starter checks before it runs anything. Plain Kotlin, so the rules are tested on the JVM. */
object StarterRules {
    /**
     * Null when the starter may run the launcher: the caller is the app ([appUid]), the starter runs as the shell user,
     * and [requested] is an installed-APK path that names the starter's own APK ([ownApk], which Shizuku loaded it
     * from). The last rule means a caller cannot make the shell user run code from some other file.
     */
    fun check(callerUid: Int, appUid: Int, myUid: Int, requested: String?, ownApk: String?): StarterRefusal? = when {
        appUid < 0 || callerUid != appUid -> StarterRefusal.NOT_THE_APP
        myUid != Wire.SHELL_UID -> StarterRefusal.NOT_THE_SHELL_USER
        !EnableGuide.isInstalledApkPath(requested) -> StarterRefusal.NOT_AN_APK_PATH
        requested != ownApk -> StarterRefusal.NOT_THIS_APK
        else -> null
    }
}

/**
 * Runs the companion's launcher as a child process (no shell), with the environment given, and collects what it prints
 * (stdout and stderr together) and its exit status. The launcher starts the companion detached (`setsid`) and returns
 * once it reports ready, so the companion outlives the starter.
 */
object LaunchRunner {
    data class Report(
        /** The exit status, or null when it did not end within the timeout (it is then stopped) or did not run. */
        val status: Int?,
        val lines: List<String>,
        val timedOut: Boolean,
    )

    const val MAX_LINE_CHARS = 300

    fun run(
        argv: List<String>,
        env: Map<String, String>,
        timeoutMs: Long,
        maxLines: Int = Wire.STARTER_MAX_LINES
    ): Report {
        val builder = ProcessBuilder(argv)
            .redirectErrorStream(true)
            .redirectInput(File("/dev/null"))
        builder.environment().putAll(env)
        val process = try {
            builder.start()
        } catch (e: IOException) {
            return Report(null, listOf("could not run ${argv.firstOrNull()}: ${e.message}"), timedOut = false)
        }
        val lines = Collections.synchronizedList(ArrayList<String>())
        val reader = Thread({
            try {
                process.inputStream.bufferedReader().useLines { all ->
                    // Read to the end even past the cap, so the launcher never blocks on a full pipe.
                    for (line in all) if (lines.size < maxLines) lines += line.take(MAX_LINE_CHARS)
                }
            } catch (_: IOException) {
                // The process was stopped.
            }
        }, "windows-starter-output")
        reader.isDaemon = true
        reader.start()
        val ended = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
        if (!ended) process.destroyForcibly()
        reader.join(READER_GRACE_MS)
        return Report(
            if (ended) process.exitValue() else null,
            synchronized(lines) { lines.toList() },
            timedOut = !ended
        )
    }

    private const val READER_GRACE_MS = 1000L
}
