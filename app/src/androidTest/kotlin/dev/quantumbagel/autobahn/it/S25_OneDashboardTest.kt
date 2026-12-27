// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.MainActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Test
import org.junit.runner.RunWith

/** A second start of the dashboard in the task it is in replaces it, and does not close Autobahn. Changes nothing. */
@RunWith(AndroidJUnit4::class)
class S25_OneDashboardTest {
    @Test
    fun startedAgainInItsOwnTaskOneDashboardStays() {
        Device.launch().use { scenario ->
            Device.await("Home ready") { Device.home.ready && Device.home.document != null }
            val first = Device.activity(scenario)
            val monitor = Device.instrumentation.addMonitor(MainActivity::class.java.name, null, false)
            try {
                Device.onMain { first.startActivity(Intent(first, MainActivity::class.java)) }
                val second = checkNotNull(Device.instrumentation.waitForMonitorWithTimeout(monitor, 5_000))
                try {
                    assertNotSame(first, second)
                    assertEquals("the same task", Device.onMain { first.taskId }, Device.onMain { second.taskId })
                    Device.await("the first one is gone") { Device.onMain { first.isDestroyed } }
                    Device.await("the second one is in front") {
                        Device.onMain { second.hasWindowFocus() && !second.isFinishing }
                    }
                } finally {
                    Device.onMain { second.finish() }
                }
            } finally {
                Device.instrumentation.removeMonitor(monitor)
            }
        }
    }
}
