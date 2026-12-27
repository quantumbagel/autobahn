// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.it

import android.app.Activity
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ThemeMode
import dev.quantumbagel.autobahn.home.EditIntent

import dev.quantumbagel.autobahn.it.Device.observe
import dev.quantumbagel.autobahn.profiles.ProfileCodec
import dev.quantumbagel.autobahn.profiles.ProfileFiles
import dev.quantumbagel.autobahn.profiles.ProfileStage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest

/**
 * Scenario 7: backup export and import, and the refusal of an oversized file, through the Backup page's own code path:
 * the page's document helpers ([ProfileFiles], which its picker callbacks call) with `file://` URIs of files this test
 * wrote in the app's cache, then the page's controller, while the Backup page is on screen. The system document
 * picker is not automated. Synthetic data only.
 */
@RunWith(AndroidJUnit4::class)
class S7_ProfilesTest {
    private val name = "S7"
    private val ctx get() = Device.instrumentation.targetContext
    private val resolver get() = ctx.contentResolver

    private fun file(name: String): Pair<File, Uri> {
        val f = File(ctx.cacheDir, name)
        f.delete()
        return f to Uri.fromFile(f)
    }

    private fun stage(): ProfileStage = Device.container.profiles.state.value.stage

    private fun openProfilesPage(activity: Activity) {
        Device.openSettings()
        Device.openSettingsPage(activity, R.string.settings_page_backup)
        Device.awaitNode(Device.string(R.string.profiles_export))
    }

    private fun sha(b: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    @Test
    fun t1_aProfileExportedToADocumentImportsBackAndTheScreenReturns() {
        val scenario = Device.launch()
        val activity = Device.activity(scenario)
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        val c = Device.container.controller
        c.onIntent(EditIntent.Reset)
        c.onIntent(EditIntent.SaveAs("Round trip"))
        Device.await("saved as Round trip") { Device.home.document!!.activeScreen == "Round trip" }
        val exported = Device.home.document!!
        openProfilesPage(activity)

        // Export: the controller's bytes into the document, through the page's writer.
        val (f, uri) = file("s7-profile.json")
        val bytes = runBlocking { Device.container.profiles.export() }
        ProfileFiles.write(resolver, uri, bytes)
        observe(name, "exported bytes", f.length())
        assertTrue(f.length() > 0)

        // Change things, then import the document back.
        c.onIntent(EditIntent.ChooseContent(PaneId("p1"), PaneContent.Empty))
        c.onIntent(EditIntent.SetTheme(exported.theme.copy(mode = ThemeMode.HIGH_CONTRAST)))
        Device.await("changed") { Device.home.document!!.theme.mode == ThemeMode.HIGH_CONTRAST }
        assertNotEquals(exported.layout, Device.home.document!!.layout)
        val read = ProfileFiles.readCapped(resolver, uri, ProfileCodec.MAX_BYTES)!!
        assertEquals("read back exactly what was written", sha(bytes), sha(read))
        Device.container.profiles.openProfile(read)
        Device.await("profile previewed") { stage() is ProfileStage.ProfileReady }
        Device.scrollTo(activity, Device.string(R.string.profiles_preview_title))
        observe(name, "preview", (stage() as ProfileStage.ProfileReady).preview)
        Device.container.profiles.confirm(replaceExisting = true)
        Device.await("applied", 15_000) { stage() is ProfileStage.Applied }
        Device.scrollTo(activity, Device.string(R.string.profiles_applied_title))
        val after = Device.home.document!!
        observe(name, "applied", (stage() as ProfileStage.Applied).let { "done=${it.done} refused=${it.refused}" })
        assertEquals("the exported layout is back", exported.layout, after.layout)
        assertEquals("the exported theme is back", exported.theme.mode, after.theme.mode)
        assertTrue(Device.home.namedScreens.contains("Round trip"))
        Device.container.profiles.dismiss()
        scenario.close()
    }

    @Test
    fun t2_anOversizedFileIsReadOnlyUpToTheCapAndRefusedAndNothingChanges() {
        val scenario = Device.launch()
        val activity = Device.activity(scenario)
        Device.await("Home ready") { Device.home.ready && Device.home.document != null }
        Device.container.controller.onIntent(EditIntent.Reset)
        Device.await("default screen") { Device.home.document!!.activeScreen == null }
        openProfilesPage(activity)

        // The page's reader stops one byte past the cap, and the profile reader refuses what it got.
        val (big, bigUri) = file("s7-oversized.json")
        big.writeText(
            "{\"format\": \"autobahn-profile\", \"schema\": 1, \"pad\": \"" +
                "x".repeat(ProfileCodec.MAX_BYTES + 4_096) + "\"}"
        )
        val capped = ProfileFiles.readCapped(resolver, bigUri, ProfileCodec.MAX_BYTES)!!
        observe(name, "oversized file / bytes read", "${big.length()} / ${capped.size}")
        assertTrue("read stops one byte past the cap", capped.size <= ProfileCodec.MAX_BYTES + 16 * 1024)
        // Taken here, once the reset above has long landed (the page was opened and the file written since).
        val before = Device.home.document!!
        Device.container.profiles.openProfile(capped)
        Device.await("refused") { stage() is ProfileStage.Refused }
        val refused = stage() as ProfileStage.Refused
        observe(name, "oversized refusal", refused.reason)
        assertTrue(refused.reason, refused.reason.contains("too large"))
        Device.scrollTo(activity, Device.string(R.string.profiles_refused_title))
        assertEquals("nothing changed", before.layout, Device.home.document!!.layout)
        Device.container.profiles.dismiss()
        scenario.close()
    }
}
