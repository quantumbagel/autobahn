// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.ui

import dev.quantumbagel.autobahn.windows.shizuku.ShizukuState
import dev.quantumbagel.autobahn.windows.shizuku.StartFailure
import org.junit.Assert.assertEquals
import org.junit.Test

/** A green stop is a promise: only what Shizuku itself has confirmed is done. */
class HelperRoadTest {
    private fun stops(state: ShizukuState, again: Boolean = false) =
        HelperRoad.stops(state, again).joinToString("") { it.second.progress.name.take(1) }

    @Test
    fun aStopIsDoneOnlyOnceShizukuSaysSo() {
        assertEquals(
            listOf("LLL", "NLL", "NLL", "DNL", "DNL", "DDN", "DDN", "DDD", "DDD"),
            listOf(
                ShizukuState.Checking, ShizukuState.NotInstalled, ShizukuState.TooOld, ShizukuState.NotRunning, ShizukuState.RunsAsRoot,
                ShizukuState.NeedsPermission, ShizukuState.Denied(canAskAgain = false), ShizukuState.Ready, ShizukuState.Started,
            ).map { stops(it) },
        )
        assertEquals("it has to be started again", "DNL", stops(ShizukuState.Failed(StartFailure.ShizukuStopped)))
        assertEquals("whether it is allowed isn't known", "DNL", stops(ShizukuState.Failed(StartFailure.NoAnswer("gone"))))
        assertEquals("the helper failed, not Shizuku", "DDD", stops(ShizukuState.Failed(StartFailure.NotConnected)))
    }

    @Test
    fun afterARestartOnlyStartingIsLeftUnlessSomethingElseIsMissing() {
        assertEquals(listOf("NL", "DN", "DN"), listOf(ShizukuState.NotRunning, ShizukuState.Ready, ShizukuState.Starting).map { stops(it, again = true) })
        assertEquals("no longer allowed", "DDN", stops(ShizukuState.NeedsPermission, again = true))
        assertEquals("no longer installed", "NLL", stops(ShizukuState.NotInstalled, again = true))
    }
}
