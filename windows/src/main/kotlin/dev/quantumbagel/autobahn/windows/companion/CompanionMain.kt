// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import dev.quantumbagel.autobahn.windows.wire.Wire
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess

/**
 * The App windows companion's entry point, started by the owner from a computer:
 *
 *     adb shell CLASSPATH=<Autobahn's installed APK> app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain
 *
 * Without arguments it starts the companion as a background process of the shell user (in its own session, so it
 * keeps running when the cable is unplugged), prints what happened, and returns. The companion then runs until the
 * phone restarts, the app asks it to stop, or `pkill autobahn-appwin` ends it. It never starts by itself.
 *
 * `--foreground` runs it attached to the terminal instead (for debugging; it ends with the adb session).
 */
object CompanionMain {
    private const val DAEMON = "--daemon"
    private const val FOREGROUND = "--foreground"
    private const val READY = "--ready--"
    private const val PREFIX = Wire.PROCESS_NAME + ": "

    @JvmStatic
    fun main(args: Array<String>) {
        val rc = when (args.firstOrNull()) {
            null -> launch()
            DAEMON -> Daemon(reportUntilReady = true).run()
            FOREGROUND -> Daemon(reportUntilReady = false).run()
            else -> {
                System.err.println("usage: app_process / ${Wire.MAIN_CLASS} [$FOREGROUND]")
                2
            }
        }
        exitProcess(rc)
    }

    /** Starts the daemon detached and relays its first lines. */
    private fun launch(): Int {
        val apk = classPath() ?: run {
            println(PREFIX + "CLASSPATH is not set; copy the whole command from Autobahn's App windows page (Settings, Setup, App windows)")
            return 2
        }
        val cmd = ArrayList<String>()
        if (File(SETSID).canExecute()) cmd += SETSID
        cmd += listOf(APP_PROCESS, "/", "--nice-name=${Wire.PROCESS_NAME}", Wire.MAIN_CLASS, DAEMON)
        val builder = ProcessBuilder(cmd)
            .redirectInput(File("/dev/null"))
            .redirectError(File("/dev/null"))
        builder.environment()["CLASSPATH"] = apk
        val process = try {
            builder.start()
        } catch (e: Exception) {
            println(PREFIX + "could not start: $e")
            return 1
        }
        var ready = false
        val relay = Thread {
            try {
                process.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (line == READY) {
                            ready = true
                            break
                        }
                        println(line)
                    }
                }
            } catch (_: Exception) {
                // The daemon closed its output.
            }
        }
        relay.isDaemon = true
        relay.start()
        relay.join(TimeUnit.SECONDS.toMillis(20))
        if (ready) return 0
        // A helper that gave up closes its output just before it ends. Without this wait it would count as started, only slowly.
        if (!relay.isAlive) process.waitFor(1, TimeUnit.SECONDS)
        return if (process.isAlive) {
            println(PREFIX + "started, but it did not report back in time; check Autobahn's App windows status")
            0
        } else {
            println(PREFIX + "ended with status ${process.exitValue()}")
            1
        }
    }

    private fun classPath(): String? = (System.getenv("CLASSPATH") ?: System.getProperty("java.class.path"))
        ?.takeIf { it.isNotBlank() && !it.contains(':') }

    private class Daemon(private val reportUntilReady: Boolean) {
        @Volatile
        private var reporting = true
        private lateinit var server: CompanionServer

        fun say(message: String) {
            Log.i(Platform.LOG_TAG, message)
            if (reporting) {
                println(PREFIX + message)
                System.out.flush()
            }
        }

        fun run(): Int {
            say("starting companion ${Wire.COMPANION_VERSION} (uid ${Process.myUid()}, pid ${Process.myPid()}, Android API ${android.os.Build.VERSION.SDK_INT})")
            if (Process.myUid() != Wire.SHELL_UID) {
                say("it must run as the adb shell user (uid ${Wire.SHELL_UID}); start it with plain adb shell, not as root")
                return 2
            }
            val apk = classPath() ?: run {
                say("CLASSPATH is not set")
                return 2
            }
            if (reportUntilReady && !Platform.nameProcess(Wire.PROCESS_NAME)) say("note: could not name the process; pkill ${Wire.PROCESS_NAME} will not find it")
            // Deprecated for apps, which get a main looper from the framework; a bare app_process has none.
            @Suppress("DEPRECATION")
            Looper.prepareMainLooper()
            val platform = try {
                Platform.create()
            } catch (e: Throwable) {
                say("cannot reach Android's services on this version: $e")
                return 1
            }
            for ((capability, reason) in platform.missing) say("not supported here yet: $capability ($reason)")
            for (note in platform.notes) say("note: $note")
            val (packageName, digests) = platform.archive(apk) ?: run {
                say("cannot read $apk")
                return 3
            }
            val installed = platform.installedApp(packageName) ?: run {
                say("$packageName is not installed")
                return 3
            }
            if (installed.sourceDir != apk) {
                say("this command names an older copy of $packageName; copy the current command from its App windows page")
                return 3
            }
            if (installed.signerDigests != digests || digests.isEmpty()) {
                say("the installed $packageName is not signed like $apk")
                return 3
            }
            endOtherCompanions()
            server = CompanionServer(
                platform, installed, apk, ::say,
                onExit = { reason -> stop(reason, 0) },
                diag = { Log.i(DIAG_TAG, it) },
            )
            if (platform.isRunning(packageName)) {
                connect(digests)
            } else {
                say("waiting for $packageName to start; open it and its App windows status turns on")
            }
            say("running until the phone restarts or App windows is turned off (serves only $packageName, uid ${installed.uid})")
            if (reportUntilReady) {
                println(READY)
                System.out.flush()
                reporting = false
                System.out.close()
            }
            val monitor = Thread({ monitor(platform, installed, digests) }, "windows-monitor")
            monitor.isDaemon = true
            monitor.start()
            Looper.loop()
            return 0
        }

        private var nextConnect = 0L

        private fun connect(digests: Set<String>) {
            when (val result = server.connect(digests)) {
                CompanionServer.ConnectResult.Connected -> say("connected")
                is CompanionServer.ConnectResult.Refused -> {
                    say("the app refused the companion: ${result.reason}")
                    if (result.exit) stop("refused: ${result.reason}", 4)
                    nextConnect = SystemClock.uptimeMillis() + RETRY_MS
                }

                is CompanionServer.ConnectResult.Failed -> {
                    say("could not connect yet: ${result.reason}")
                    nextConnect = SystemClock.uptimeMillis() + RETRY_MS
                }
            }
        }

        private fun monitor(platform: Platform, started: InstalledApp, digests: Set<String>) {
            val packageName = started.packageName
            var nextCheck = 0L
            while (true) {
                server.awaitPoll()
                try {
                    server.poll()
                    val now = SystemClock.uptimeMillis()
                    if (now < nextCheck) continue
                    nextCheck = now + CHECK_MS
                    if (!server.isConnected && now >= nextConnect && platform.isRunning(packageName)) connect(digests)
                    // Updated, reinstalled or removed: this companion runs code of an APK that is no longer installed.
                    InstallCheck.staleReason(started, platform.installedApp(packageName))?.let { stop(it, 0) }
                } catch (e: Exception) {
                    say("monitor: $e")
                } catch (e: LinkageError) {
                    // A platform call that differs on this build: reported, and the companion keeps serving.
                    say("monitor: $e")
                }
            }
        }

        private fun stop(reason: String, rc: Int) {
            say("stopping: $reason")
            try {
                server.shutdown(reason)
            } catch (e: Throwable) {
                say("could not release everything: $e")
            }
            say("stopped")
            exitProcess(rc)
        }

        /** Running the command again replaces a companion that is already running (for example an outdated one). */
        private fun endOtherCompanions() {
            val me = Process.myPid()
            val entries = File("/proc").listFiles() ?: return
            for (dir in entries) {
                val pid = dir.name.toIntOrNull() ?: continue
                if (pid == me) continue
                val name = try {
                    File(dir, "cmdline").readBytes().takeWhile { it != 0.toByte() }.toByteArray()
                        .toString(Charsets.UTF_8)
                } catch (_: Exception) {
                    continue
                }
                if (name == Wire.PROCESS_NAME) {
                    Process.killProcess(pid)
                    say("ended the companion that was already running (pid $pid)")
                }
            }
        }
    }

    private const val SETSID = "/system/bin/setsid"
    private const val APP_PROCESS = "/system/bin/app_process"

    /**
     * `adb logcat -s AutobahnWindowsDiag:I`: what the `dumpsys input` parser matched for each pane display (field
     * names, input states, frames; window names reduced to packages), once per pane and whenever it cannot tell.
     */
    const val DIAG_TAG = "AutobahnWindowsDiag"
    private const val CHECK_MS = 1000L
    private const val RETRY_MS = 5000L
}
