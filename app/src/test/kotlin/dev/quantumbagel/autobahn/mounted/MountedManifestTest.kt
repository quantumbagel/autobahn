// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.mounted

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Installed, Autobahn is not a home app and asks for nothing to become one: the manifest says so. */
class MountedManifestTest {
    private val manifest = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(File("src/main/AndroidManifest.xml")).documentElement

    private fun all(tag: String): List<Element> =
        manifest.getElementsByTagName(tag).let { list -> (0 until list.length).map { list.item(it) as Element } }

    @Test
    fun theHomeEntryIsDisabledUntilThePersonTurnsItOn() {
        val alias = all("activity-alias").single()
        assertEquals(".HomeActivity", alias.getAttribute("android:name"))
        assertEquals("false", alias.getAttribute("android:enabled"))
        assertEquals(".MainActivity", alias.getAttribute("android:targetActivity"))
        val home = all("category").filter { it.getAttribute("android:name") == "android.intent.category.HOME" }
        assertEquals("only the alias is a home app", listOf(alias), home.map { it.parentNode.parentNode })
    }

    @Test
    fun openingWithThePowerAsksForNoPermissionAndNoBootReceiver() {
        assertEquals(
            "only Settings, Setup asks for one: Android's question about battery limits",
            listOf("android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS"),
            all("uses-permission").map { it.getAttribute("android:name") },
        )
        assertTrue(all("receiver").isEmpty())
        val job = all("service").single { it.getAttribute("android:name") == ".mounted.ChargeStartJob" }
        assertEquals("android.permission.BIND_JOB_SERVICE", job.getAttribute("android:permission"))
        assertFalse(job.getAttribute("android:exported").toBoolean())
    }
}
