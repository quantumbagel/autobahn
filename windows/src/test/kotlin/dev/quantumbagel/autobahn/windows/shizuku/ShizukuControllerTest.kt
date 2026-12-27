// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.shizuku

import dev.quantumbagel.autobahn.windows.ModeLabel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ShizukuControllerTest {
    private val apk = "/data/app/~~qJooLvsG9F79Zgz30tYvPg==/dev.quantumbagel.autobahn-B6wkZ_F_ozxDqv2dbFi7JA==/base.apk"

    /** A Shizuku that runs as the shell user and has not been asked yet, unless a test changes it. */
    private class FakeShizuku : ShizukuGateway {
        var installed = true
        var alive = true
        var preV11 = false
        var version = 13
        var uid = 2000
        var granted = false
        var permanent = false
        var permissionRequests = 0
        var starterRuns = 0
        var lastApk: String? = null
        var opened = 0
        var downloads = 0
        var store = true
        var listens = 0
        var closes = 0
        var listener: ShizukuGateway.Listener? = null

        /** What Shizuku's dialog does when asked (the person's answer). */
        var onRequest: FakeShizuku.() -> Unit = {}
        var starter: FakeShizuku.(String) -> StarterOutcome = { StarterOutcome.Ran(0, listOf("started")) }

        private fun live() = check(alive) { "binder haven't been received" }
        override fun isInstalled() = installed
        override fun binderAlive() = alive
        override fun isPreV11(): Boolean = live().let { preV11 }
        override fun serverVersion(): Int = live().let { version }
        override fun uid(): Int = live().let { uid }
        override fun permissionGranted(): Boolean = live().let { granted }
        override fun permanentlyDenied(): Boolean = live().let { permanent }
        override fun requestPermission() {
            live()
            permissionRequests++
            onRequest()
        }

        override fun runStarter(apkPath: String): StarterOutcome {
            starterRuns++
            lastApk = apkPath
            return starter(apkPath)
        }

        override fun openShizuku(): Boolean {
            opened++
            return installed
        }

        override fun openDownload(): Boolean {
            downloads++
            return store
        }

        override fun listen(listener: ShizukuGateway.Listener): AutoCloseable {
            listens++
            this.listener = listener
            return AutoCloseable {
                closes++
                this.listener = null
            }
        }

        /** The person answers Shizuku's dialog. */
        fun answer(allow: Boolean) {
            granted = allow
            listener?.onPermissionResult(allow)
        }
    }

    /** The page's scope and the io dispatcher, both on the test's scheduler, so virtual time drives them. */
    private fun TestScope.pageScope() = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())

    private fun TestScope.controller(fake: FakeShizuku, path: String = apk): ShizukuController {
        val c = ShizukuController(fake, path, pageScope(), StandardTestDispatcher(testScheduler), connectWaitMs = 5_000)
        c.attach()
        advanceUntilIdle()
        return c
    }

    @Test
    fun eachStateOfShizuku() = runTest {
        fun look(setup: FakeShizuku.() -> Unit): ShizukuState {
            val fake = FakeShizuku().apply(setup)
            return controller(fake).state.value
        }
        assertEquals(ShizukuState.NotInstalled, look { installed = false; alive = false })
        assertEquals(ShizukuState.NotRunning, look { alive = false })
        assertEquals(ShizukuState.TooOld, look { preV11 = true })
        assertEquals(ShizukuState.TooOld, look { version = 12 })
        assertEquals(ShizukuState.NeedsPermission, look { })
        assertEquals(ShizukuState.Denied(canAskAgain = false), look { permanent = true })
        assertEquals(ShizukuState.RunsAsRoot, look { uid = 0 })
        assertEquals(ShizukuState.RunsAsRoot, look { uid = 0; granted = true })
        assertEquals(ShizukuState.OtherIdentity(1000), look { uid = 1000; granted = true })
        assertEquals(ShizukuState.Ready, look { granted = true })
        // A Shizuku service without the app (Sui, for example) still counts as running.
        assertEquals(ShizukuState.Ready, look { installed = false; granted = true })
    }

    @Test
    fun beforeTheFirstLookItIsChecking() = runTest {
        val c = ShizukuController(FakeShizuku(), apk, pageScope(), StandardTestDispatcher(testScheduler))
        assertEquals(ShizukuState.Checking, c.state.value)
    }

    @Test
    fun permissionGrantedAfterAskingMakesItReadyButStartsNothing() = runTest {
        val fake = FakeShizuku().apply { onRequest = { answer(allow = true) } }
        val c = controller(fake)
        assertEquals(ShizukuState.NeedsPermission, c.state.value)
        c.allow()
        advanceUntilIdle()
        assertEquals(1, fake.permissionRequests)
        assertEquals(ShizukuState.Ready, c.state.value)
        assertEquals("allowing is not turning on", 0, fake.starterRuns)
    }

    @Test
    fun deniedTwiceStopsAsking() = runTest {
        val fake = FakeShizuku().apply { onRequest = { answer(allow = false) } }
        val c = controller(fake)
        c.allow()
        advanceUntilIdle()
        assertEquals(ShizukuState.Denied(canAskAgain = true), c.state.value)
        // The second time the person also ticks "don't ask again".
        fake.onRequest = { permanent = true; answer(allow = false) }
        c.allow()
        advanceUntilIdle()
        assertEquals(ShizukuState.Denied(canAskAgain = false), c.state.value)
        c.allow()
        advanceUntilIdle()
        assertEquals("no third dialog", 2, fake.permissionRequests)
        // Its next step is to open Shizuku and allow the app there.
        assertTrue(c.openShizuku())
        assertEquals(1, fake.opened)
        assertEquals(0, fake.starterRuns)
    }

    @Test
    fun turnOnRunsTheStarterOnceWithThisInstallsApk() = runTest {
        val fake = FakeShizuku().apply { granted = true }
        val c = controller(fake)
        c.turnOn()
        c.turnOn() // a second tap while starting does nothing
        runCurrent()
        assertEquals(1, fake.starterRuns)
        assertEquals(apk, fake.lastApk)
        assertEquals(1, c.startsRequested)
        assertEquals(ShizukuState.Started, c.state.value)
    }

    @Test
    fun startedEndsWhenTheModeChanges() = runTest {
        val fake = FakeShizuku().apply { granted = true }
        val c = controller(fake)
        c.onMode(ModeLabel.OFF)
        c.turnOn()
        runCurrent()
        assertEquals(ShizukuState.Started, c.state.value)
        c.onMode(ModeLabel.CONNECTING)
        runCurrent()
        assertEquals(ShizukuState.Ready, c.state.value)
        advanceTimeBy(10_000)
        advanceUntilIdle()
        assertEquals("no late NotConnected", ShizukuState.Ready, c.state.value)
    }

    @Test
    fun aHelperThatConnectedBeforeTheLauncherReturnedIsNotWaitedFor() = runTest {
        val fake = FakeShizuku().apply { granted = true }
        lateinit var c: ShizukuController
        fake.starter = {
            c.onMode(ModeLabel.CONNECTING)
            StarterOutcome.Ran(0, emptyList())
        }
        c = controller(fake)
        c.turnOn()
        advanceUntilIdle()
        assertEquals(ShizukuState.Ready, c.state.value)
    }

    @Test
    fun aHelperThatNeverConnectsFails() = runTest {
        val fake = FakeShizuku().apply { granted = true }
        val c = controller(fake)
        c.turnOn()
        advanceUntilIdle()
        assertEquals(ShizukuState.Failed(StartFailure.NotConnected), c.state.value)
    }

    @Test
    fun binderDyingMidStartIsShizukuStopped() = runTest {
        val fake = FakeShizuku().apply { granted = true }
        fake.starter = {
            alive = false
            listener?.onBinderDead()
            StarterOutcome.ShizukuGone
        }
        val c = controller(fake)
        c.turnOn()
        advanceUntilIdle()
        assertEquals(ShizukuState.Failed(StartFailure.ShizukuStopped), c.state.value)
        // Try again looks first: Shizuku is not running, so that is what it says, and nothing runs.
        c.turnOn()
        advanceUntilIdle()
        assertEquals(ShizukuState.NotRunning, c.state.value)
        assertEquals(1, fake.starterRuns)
    }

    @Test
    fun aThrowingStarterAfterTheBinderDiedIsShizukuStoppedToo() = runTest {
        val fake = FakeShizuku().apply { granted = true }
        fake.starter = {
            alive = false
            throw IllegalStateException("binder haven't been received")
        }
        val c = controller(fake)
        c.turnOn()
        advanceUntilIdle()
        assertEquals(ShizukuState.Failed(StartFailure.ShizukuStopped), c.state.value)
    }

    @Test
    fun rootIsRefusedWithoutStartingOrAsking() = runTest {
        val fake = FakeShizuku().apply { uid = 0 }
        val c = controller(fake)
        assertEquals(ShizukuState.RunsAsRoot, c.state.value)
        c.allow()
        c.turnOn()
        advanceUntilIdle()
        assertEquals(ShizukuState.RunsAsRoot, c.state.value)
        assertEquals(0, fake.starterRuns)
        assertEquals(0, fake.permissionRequests)
        assertEquals(0, c.startsRequested)
    }

    @Test
    fun becomingRootBetweenTheLookAndTheTapStartsNothing() = runTest {
        val fake = FakeShizuku().apply { granted = true }
        val c = controller(fake)
        assertEquals(ShizukuState.Ready, c.state.value)
        fake.uid = 0
        c.turnOn()
        advanceUntilIdle()
        assertEquals(ShizukuState.RunsAsRoot, c.state.value)
        assertEquals(0, fake.starterRuns)
    }

    @Test
    fun aFailedStartKeepsTheLaunchersOutput() = runTest {
        val lines = listOf(
            "autobahn-appwin: starting companion 1.4.0 (uid 2000, pid 4242, Android API 37)",
            "autobahn-appwin: this command names an older copy of dev.quantumbagel.autobahn; copy the current command",
            "autobahn-appwin: ended with status 3",
        )
        val fake = FakeShizuku().apply { granted = true; starter = { StarterOutcome.Ran(1, lines) } }
        val c = controller(fake)
        c.turnOn()
        advanceUntilIdle()
        assertEquals(ShizukuState.Failed(StartFailure.HelperExited(1, lines)), c.state.value)
        // Looking again (the page came back) replaces it with what Shizuku says now.
        c.refresh()
        advanceUntilIdle()
        assertEquals(ShizukuState.Ready, c.state.value)
    }

    @Test
    fun everyOtherOutcomeIsATypedFailure() = runTest {
        fun outcome(o: StarterOutcome): ShizukuState {
            val fake = FakeShizuku().apply { granted = true; starter = { o } }
            val c = controller(fake)
            c.turnOn()
            advanceUntilIdle()
            return c.state.value
        }
        assertEquals(
            ShizukuState.Failed(StartFailure.TimedOut(listOf("a"))),
            outcome(StarterOutcome.TimedOut(listOf("a"))),
        )
        assertEquals(
            ShizukuState.Failed(StartFailure.Refused("NOT_THIS_APK")),
            outcome(StarterOutcome.Refused("NOT_THIS_APK")),
        )
        assertEquals(
            ShizukuState.Failed(StartFailure.CouldNotRun("bind: x")),
            outcome(StarterOutcome.Broken("bind: x")),
        )
    }

    @Test
    fun aGrantTakenBackShowsThePermissionStateAgain() = runTest {
        val fake = FakeShizuku().apply { granted = true }
        fake.starter = {
            granted = false
            StarterOutcome.NotAllowed
        }
        val c = controller(fake)
        c.turnOn()
        advanceUntilIdle()
        assertEquals(ShizukuState.NeedsPermission, c.state.value)
    }

    @Test
    fun aPathThatIsNotAnInstalledApkIsNeverStarted() = runTest {
        val fake = FakeShizuku().apply { granted = true }
        val c = controller(fake, path = "/data/local/tmp/other.jar")
        c.turnOn()
        advanceUntilIdle()
        assertTrue(c.state.value is ShizukuState.Failed)
        assertEquals(0, fake.starterRuns)
    }

    @Test
    fun itNeverStartsWithoutATap() = runTest {
        val fake = FakeShizuku().apply { alive = false; onRequest = { answer(allow = true) } }
        val c = controller(fake)
        assertEquals(ShizukuState.NotRunning, c.state.value)
        // Shizuku starts, the app is allowed, the page comes back, the mode changes, time passes.
        fake.alive = true
        fake.listener?.onBinderReceived()
        advanceUntilIdle()
        c.allow()
        advanceUntilIdle()
        assertEquals(ShizukuState.Ready, c.state.value)
        c.refresh()
        c.onMode(ModeLabel.NEEDS_RESTART)
        c.onMode(ModeLabel.OFF)
        fake.listener?.onBinderDead()
        fake.listener?.onBinderReceived()
        advanceTimeBy(60 * 60 * 1000L)
        advanceUntilIdle()
        assertEquals(ShizukuState.Ready, c.state.value)
        assertEquals(0, fake.starterRuns)
        // After a restart there is a new controller, with nothing remembered: still nothing until Turn on.
        c.detach()
        val again = controller(fake)
        advanceTimeBy(60 * 60 * 1000L)
        advanceUntilIdle()
        assertEquals(ShizukuState.Ready, again.state.value)
        assertEquals(0, fake.starterRuns)
        again.turnOn()
        advanceUntilIdle()
        assertEquals(1, fake.starterRuns)
    }

    @Test
    fun detachRemovesTheListeners() = runTest {
        val fake = FakeShizuku()
        val c = controller(fake)
        c.attach() // twice is once
        assertEquals(1, fake.listens)
        c.detach()
        assertEquals(1, fake.closes)
        assertNull(fake.listener)
        c.detach()
        assertEquals(1, fake.closes)
    }

    @Test
    fun thePageAndAWindowShareTheListenersUntilBothAreGone() = runTest {
        val fake = FakeShizuku()
        val c = controller(fake)
        val window = Any()
        c.attach(window)
        assertEquals(1, fake.listens)
        c.detach()
        assertEquals("the window still follows Shizuku", 0, fake.closes)
        fake.granted = true
        fake.listener!!.onBinderReceived()
        advanceUntilIdle()
        assertEquals(ShizukuState.Ready, c.state.value)
        c.detach(window)
        assertEquals(1, fake.closes)
    }

    @Test
    fun turnOnAndSettleWaitsForTheHelperToConnectAlsoAfterThePageLeft() = runTest {
        val fake = FakeShizuku().apply { granted = true }
        val c = controller(fake)
        var ended: ShizukuState? = null
        pageScope().launch { ended = c.turnOnAndSettle() }
        runCurrent()
        assertEquals(ShizukuState.Started, c.state.value)
        assertNull("still waiting", ended)
        c.detach()
        advanceTimeBy(6_000)
        assertEquals(ShizukuState.Failed(StartFailure.NotConnected), ended)

        fake.alive = false
        pageScope().launch { ended = c.turnOnAndSettle() }
        advanceUntilIdle()
        assertEquals("nothing to wait for", ShizukuState.NotRunning, ended)
    }

    @Test
    fun openingThePageKeepsWhyAStartFailedUntilThePersonComesBackToIt() = runTest {
        val fake = FakeShizuku().apply { granted = true; starter = { StarterOutcome.Ran(1, listOf("why")) } }
        val c = ShizukuController(fake, apk, pageScope(), StandardTestDispatcher(testScheduler))
        c.turnOn() // from a window
        advanceUntilIdle()
        c.attach() // the page opens
        advanceUntilIdle()
        assertEquals(ShizukuState.Failed(StartFailure.HelperExited(1, listOf("why"))), c.state.value)
        c.refresh()
        advanceUntilIdle()
        assertEquals(ShizukuState.Ready, c.state.value)
    }

    @Test
    fun gettingShizukuSaysWhetherAnythingCouldOpenIt() = runTest {
        val fake = FakeShizuku().apply { installed = false; alive = false }
        val c = controller(fake)
        assertTrue(c.getShizuku())
        fake.store = false
        assertEquals(false, c.getShizuku())
        assertEquals(2, fake.downloads)
        assertEquals("installing is not starting", 0, fake.starterRuns)
    }

    @Test
    fun aLookAskedForDuringAStartDoesNotHideItsResult() = runTest {
        val fake = FakeShizuku().apply { granted = true }
        lateinit var c: ShizukuController
        fake.starter = {
            c.refresh() // the page came back while starting
            StarterOutcome.Ran(2, listOf("autobahn-appwin: ended with status 2"))
        }
        c = controller(fake)
        c.turnOn()
        advanceUntilIdle()
        assertEquals(
            ShizukuState.Failed(StartFailure.HelperExited(2, listOf("autobahn-appwin: ended with status 2"))),
            c.state.value,
        )
    }
}
