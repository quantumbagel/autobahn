// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallCheckTest {
    private val started = InstalledApp("dev.quantumbagel.autobahn", 10_123, "/data/app/~~a/autobahn-1/base.apk", setOf("ab"))

    @Test
    fun theSameInstallationKeepsTheCompanion() {
        assertNull(InstallCheck.staleReason(started, started.copy()))
    }

    @Test
    fun anUpdateReinstallNewSignerOrUninstallStopsIt() {
        val moved = InstallCheck.staleReason(started, started.copy(sourceDir = "/data/app/~~b/autobahn-2/base.apk"))
        assertTrue(moved!!.contains("updated or reinstalled"))
        assertTrue(InstallCheck.staleReason(started, started.copy(uid = 10_124))!!.contains("new uid"))
        assertTrue(InstallCheck.staleReason(started, started.copy(signerDigests = setOf("cd")))!!.contains("certificate"))
        assertTrue(InstallCheck.staleReason(started, null)!!.contains("uninstalled"))
    }
}
