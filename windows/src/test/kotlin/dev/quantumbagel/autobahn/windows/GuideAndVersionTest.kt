// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import dev.quantumbagel.autobahn.windows.wire.Capability
import dev.quantumbagel.autobahn.windows.wire.Wire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GuideAndVersionTest {
    private val apk = "/data/app/~~qJooLvsG9F79Zgz30tYvPg==/dev.quantumbagel.autobahn-B6wkZ_F_ozxDqv2dbFi7JA==/base.apk"

    private val texts = GuideTexts(
        title = "App windows",
        enableDeveloperOptions = "developer options",
        enableUsbDebugging = "usb debugging",
        connectComputer = "connect",
        runCommandStep = "run:\n%1\$s",
        repeatAfterReboot = "repeat after every restart",
        turnOffReboot = "restart",
        turnOffCommand = "or %1\$s",
        turnOffUsbDebugging = "usb off",
    )

    @Test
    fun commandHasTheRealPathAndTheMainClass() {
        val g = EnableGuide.build(apk, texts)
        assertEquals(
            "adb shell CLASSPATH=$apk app_process / dev.quantumbagel.autobahn.windows.companion.CompanionMain",
            g.command
        )
        assertEquals(Wire.MAIN_CLASS, "dev.quantumbagel.autobahn.windows.companion.CompanionMain")
        assertEquals(apk, g.apkPath)
    }

    @Test
    fun stepsAreInOrderAndTheRunStepCarriesTheCommand() {
        val g = EnableGuide.build(apk, texts)
        assertEquals(
            listOf(
                "developer options",
                "usb debugging",
                "connect",
                "run:\n${g.command}",
                "repeat after every restart"
            ), g.steps
        )
        assertEquals(listOf("restart", "or adb shell pkill autobahn-appwin", "usb off"), g.turnOff)
        assertTrue("the stop command is on the page", g.turnOff.any { g.stopCommand in it })
        assertTrue("process names are at most 15 characters", Wire.PROCESS_NAME.length <= 15)
    }

    @Test
    fun unusualPathsAreQuoted() {
        val g = EnableGuide.startCommand("/data/app/odd dir/base.apk")
        assertEquals("adb shell \"CLASSPATH='/data/app/odd dir/base.apk' app_process / ${Wire.MAIN_CLASS}\"", g)
    }

    @Test(expected = IllegalArgumentException::class)
    fun notAnApkIsRejected() {
        EnableGuide.startCommand("/data/local/tmp/x.jar")
    }

    private fun hello(
        uid: Int = Wire.SHELL_UID,
        protocol: Int = Wire.PROTOCOL,
        path: String? = apk,
        caps: Set<Capability> = Capability.entries.toSet(),
        missing: Map<String, String> = emptyMap(),
        binder: Boolean = true,
    ) = CompanionHello(uid, protocol, "1.0.0", path, 37, caps, missing, binder)

    @Test
    fun aCompanionFromThisInstallIsAccepted() {
        val v = VersionCheck.evaluate(hello(), apk)
        assertEquals(HelloVerdict.Accept("1.0.0", Capability.entries.toSet()), v)
    }

    @Test
    fun aCompanionFromBeforeAnUpdateIsOutdated() {
        val v = VersionCheck.evaluate(hello(path = "/data/app/~~old==/pkg-old==/base.apk"), apk) as HelloVerdict.Refuse
        assertTrue(v.exit)
        val state = v.state as ModeState.Lost
        assertTrue(state.reason is LostReason.CompanionOutdated)
        assertEquals(ModeLabel.NEEDS_RESTART, state.label())
    }

    @Test
    fun anotherProtocolIsOutdated() {
        val v = VersionCheck.evaluate(hello(protocol = Wire.PROTOCOL + 1), apk) as HelloVerdict.Refuse
        assertTrue((v.state as ModeState.Lost).reason is LostReason.CompanionOutdated)
    }

    /** Two builds called different interfaces 5: with either, a call would reach another one's number. */
    @Test
    fun aCompanionFromEitherProtocolFiveIsOutdatedAlsoFromTheSamePath() {
        assertEquals(6, Wire.PROTOCOL)
        assertEquals("1.7.0", Wire.COMPANION_VERSION)
        val v = VersionCheck.evaluate(hello(protocol = 5), apk) as HelloVerdict.Refuse
        assertTrue("it makes room for the new one", v.exit)
        assertTrue((v.state as ModeState.Lost).reason is LostReason.CompanionOutdated)
        assertEquals(ModeLabel.NEEDS_RESTART, v.state.label())
    }

    @Test
    fun onlyTheShellUserIsAccepted() {
        for (uid in listOf(0, 1000, 10158)) {
            val v = VersionCheck.evaluate(hello(uid = uid), apk) as HelloVerdict.Refuse
            assertTrue((v.state as ModeState.Lost).reason is LostReason.HandshakeFailed)
        }
    }

    @Test
    fun missingEssentialCallsMeanUnsupportedWithTheReason() {
        val v = VersionCheck.evaluate(
            hello(
                caps = Capability.entries.toSet() - Capability.TOP_ACTIVITY,
                missing = mapOf("TOP_ACTIVITY" to "getAllRootTaskInfosOnDisplay: not found on API 30")
            ),
            apk,
        ) as HelloVerdict.Refuse
        val state = v.state as ModeState.Unsupported
        assertTrue(
            state.reason,
            state.reason.contains("API 37") && state.reason.contains("getAllRootTaskInfosOnDisplay")
        )
        assertEquals(ModeLabel.UNSUPPORTED, state.label())
    }

    @Test
    fun missingOptionalCallsAreAcceptedAndReported() {
        val v = VersionCheck.evaluate(
            hello(caps = Capability.entries.toSet() - Capability.KEYBOARD_IN_PANE),
            apk
        ) as HelloVerdict.Accept
        assertTrue(Capability.KEYBOARD_IN_PANE !in v.capabilities)
    }

    @Test
    fun anIncompleteHelloIsRefused() {
        assertTrue(VersionCheck.evaluate(hello(binder = false), apk) is HelloVerdict.Refuse)
    }

    @Test
    fun chipWords() {
        assertEquals(ModeLabel.OFF, ModeState.Off.label())
        assertEquals(ModeLabel.ON, ModeState.On("1", emptySet()).label())
        assertEquals(ModeLabel.NEEDS_RESTART, ModeState.Lost(LostReason.CompanionStopped("x")).label())
        assertEquals(ModeLabel.CONNECTING, ModeState.Connecting.label())
    }

    @Test
    fun capabilityNamesRoundTrip() {
        assertEquals(Capability.entries.toSet(), Capability.parse(Capability.entries.map { it.name } + "SOMETHING_NEW"))
    }
}
