// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn

import dev.quantumbagel.autobahn.app.InternalProblems
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.home.HomeFixture
import dev.quantumbagel.autobahn.home.NoticeKind
import dev.quantumbagel.autobahn.home.SystemEdit
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** A failure nobody caught is recorded as a non-sensitive notice; the process, Home and its intent loop carry on. */
class InternalProblemsTest {
    @Test
    fun anUncaughtFailureInTheApplicationScopeBecomesANoticeWithoutItsMessage() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        val logged = mutableListOf<String>()
        val problems = InternalProblems { logged += it }
        problems.sink = f.controller::reportProblem
        val app = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler) + problems)
        app.launch { throw IllegalArgumentException("token=secret-value") }
        runCurrent()
        assertEquals(1, problems.count)
        val notice = f.state.notice!!
        assertEquals(NoticeKind.INTERNAL_PROBLEM, notice.kind)
        assertEquals("IllegalArgumentException", notice.detail)
        assertFalse(logged.single().contains("secret"))
        // The scope is still usable afterwards.
        var ran = false
        app.launch { ran = true }
        runCurrent()
        assertEquals(true, ran)
    }

    @Test
    fun aRuntimeFailureWhileHandlingAnIntentDoesNotEndHomesLoop() = runTest {
        val f = HomeFixture(this)
        f.controller.start()
        runCurrent()
        f.send(SystemEdit(EditIntent.SetTheme(f.state.document!!.theme.copy(mode = ThemeMode.NIGHT))) {
            throw UnsupportedOperationException(
                "x"
            )
        })
        runCurrent()
        assertEquals(NoticeKind.INTERNAL_PROBLEM, f.state.notice!!.kind)
        f.send(EditIntent.SetTheme(f.state.document!!.theme.copy(mode = ThemeMode.HIGH_CONTRAST)))
        runCurrent()
        assertEquals("the next intent is still handled", ThemeMode.HIGH_CONTRAST, f.state.document!!.theme.mode)
    }
}
