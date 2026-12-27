// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import dev.quantumbagel.autobahn.windows.EnableGuide
import dev.quantumbagel.autobahn.windows.wire.Wire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class HelperStartTest {
    private val apk = "/data/app/~~qJooLvsG9F79Zgz30tYvPg==/dev.quantumbagel.autobahn-B6wkZ_F_ozxDqv2dbFi7JA==/base.apk"
    private val appUid = 10158

    @Test
    fun theDeviceCommandIsTheComputerCommandWithoutAdb() {
        val device = EnableGuide.deviceCommand(apk)
        assertEquals(apk, device.classPath)
        assertEquals("app_process", device.program)
        assertEquals(listOf("/", Wire.MAIN_CLASS), device.args)
        assertEquals("adb shell ${device.text}", EnableGuide.startCommand(apk))
        assertEquals("CLASSPATH=$apk app_process / ${Wire.MAIN_CLASS}", device.text)
    }

    @Test
    fun theDeviceCommandUsesTheAbsoluteProgramWhenThereIsOne() {
        val bin = Files.createTempDirectory("bin").toFile()
        try {
            val device = EnableGuide.deviceCommand(apk)
            assertEquals(listOf("app_process", "/", Wire.MAIN_CLASS), device.argv(bin))
            val program = File(bin, "app_process").apply { writeText("#!/bin/sh\n"); setExecutable(true) }
            assertEquals(listOf(program.path, "/", Wire.MAIN_CLASS), device.argv(bin))
        } finally {
            bin.deleteRecursively()
        }
    }

    @Test
    fun aPathWithSpacesStaysOneArgumentOnTheDevice() {
        // No shell on the phone side: the path is the CLASSPATH value as it is, never split or expanded.
        val odd = "/data/app/odd dir/\$HOME;rm -rf x/base.apk"
        val device = EnableGuide.deviceCommand(odd)
        assertEquals(odd, device.classPath)
        assertEquals(listOf("/", Wire.MAIN_CLASS), device.args)
    }

    @Test
    fun pathsAreValidatedTheSameWayOnBothRoutes() {
        val bad = listOf(
            null, "", "base.apk", "data/app/base.apk", "/data/local/tmp/x.jar", "/data/app/x'.apk", "/data/app/x\".apk",
            "/data/app/a.apk:/data/local/tmp/b.apk", "/data/app/x\n.apk", "/data/app/x\u0000.apk",
        )
        for (path in bad) {
            assertFalse("$path", EnableGuide.isInstalledApkPath(path))
            if (path != null) {
                assertThrows(path) { EnableGuide.deviceCommand(path) }
                assertThrows(path) { EnableGuide.startCommand(path) }
            }
        }
        assertTrue(EnableGuide.isInstalledApkPath(apk))
        assertTrue(EnableGuide.isInstalledApkPath("/data/app/odd dir/base.apk"))
    }

    private fun assertThrows(what: String, block: () -> Unit) {
        try {
            block()
        } catch (_: IllegalArgumentException) {
            return
        }
        throw AssertionError("accepted: $what")
    }

    @Test
    fun theStarterRunsOnlyForTheAppAsTheShellUserAndItsOwnApk() {
        fun check(caller: Int = appUid, me: Int = Wire.SHELL_UID, requested: String? = apk, own: String? = apk) =
            StarterRules.check(caller, appUid, me, requested, own)
        assertNull(check())
        assertEquals(StarterRefusal.NOT_THE_APP, check(caller = 10999))
        assertEquals(StarterRefusal.NOT_THE_APP, check(caller = Wire.SHELL_UID))
        assertEquals(StarterRefusal.NOT_THE_APP, StarterRules.check(appUid, -1, Wire.SHELL_UID, apk, apk))
        assertEquals("root never starts it", StarterRefusal.NOT_THE_SHELL_USER, check(me = 0))
        assertEquals(StarterRefusal.NOT_THE_SHELL_USER, check(me = 1000))
        assertEquals(StarterRefusal.NOT_AN_APK_PATH, check(requested = null))
        assertEquals(StarterRefusal.NOT_AN_APK_PATH, check(requested = "/data/local/tmp/evil.jar"))
        assertEquals(StarterRefusal.NOT_THIS_APK, check(requested = "/data/local/tmp/evil.apk"))
        assertEquals(StarterRefusal.NOT_THIS_APK, check(own = null))
    }

    @Test
    fun theRunnerCollectsLinesAndTheExitStatus() {
        val r = LaunchRunner.run(
            listOf("/bin/sh", "-c", "echo one; echo \"cp=\$CLASSPATH\"; echo err 1>&2; exit 3"),
            mapOf("CLASSPATH" to apk),
            timeoutMs = 10_000,
        )
        assertEquals(3, r.status)
        assertFalse(r.timedOut)
        assertEquals(listOf("one", "cp=$apk", "err"), r.lines)
    }

    @Test
    fun theRunnerCapsWhatItKeepsButReadsEverything() {
        val r = LaunchRunner.run(
            listOf("/bin/sh", "-c", "i=0; while [ \$i -lt 5000 ]; do echo line \$i; i=\$((i+1)); done; exit 0"),
            emptyMap(),
            timeoutMs = 20_000,
            maxLines = 5,
        )
        assertEquals(0, r.status)
        assertEquals(listOf("line 0", "line 1", "line 2", "line 3", "line 4"), r.lines)
        val long = LaunchRunner.run(listOf("/bin/sh", "-c", "printf '%0600d\\n' 0"), emptyMap(), 10_000)
        assertEquals(LaunchRunner.MAX_LINE_CHARS, long.lines.single().length)
    }

    @Test
    fun theRunnerStopsALauncherThatDoesNotEnd() {
        val r = LaunchRunner.run(listOf("/bin/sh", "-c", "echo waiting; exec sleep 30"), emptyMap(), timeoutMs = 500)
        assertTrue(r.timedOut)
        assertNull(r.status)
        assertEquals(listOf("waiting"), r.lines)
    }

    @Test
    fun aProgramThatCannotRunIsReportedNotThrown() {
        val r = LaunchRunner.run(listOf("/nonexistent/app_process", "/"), emptyMap(), 1_000)
        assertNull(r.status)
        assertFalse(r.timedOut)
        assertTrue(r.lines.single(), r.lines.single().startsWith("could not run /nonexistent/app_process"))
    }
}
