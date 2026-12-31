// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn

import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.day.DayOnPhone
import dev.quantumbagel.autobahn.display.DisplayPreferences
import dev.quantumbagel.autobahn.display.SharedPreferencesCarDisplayStore
import dev.quantumbagel.autobahn.places.SharedPreferencesMapChoice
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Android copies nothing of Autobahn's to a cloud, and to a new phone only files without a key, a permission, a consent or an approval. */
class BackupRulesTest {
    private val everything = setOf("root", "file", "database", "sharedpref", "external").map { it to "." }.toSet()

    /** The domain and path of every [rule] in [file], by the section it is in. */
    private fun rules(file: String, rule: String): Map<String, Set<Pair<String, String>>> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/xml/$file")).getElementsByTagName(rule)
        return (0 until nodes.length).map { nodes.item(it) as Element }
            .groupBy({ (it.parentNode as Element).tagName }, { it.getAttribute("domain") to it.getAttribute("path") }).mapValues { it.value.toSet() }
    }

    @Test
    fun nothingIsBackedUpAndOnlyTheseFilesGoToANewPhone() {
        assertEquals(mapOf("cloud-backup" to everything), rules("data_extraction_rules.xml", "exclude"))
        assertEquals(mapOf("full-backup-content" to everything), rules("full_backup_content.xml", "exclude"))
        assertEquals(emptyMap<String, Any>(), rules("full_backup_content.xml", "include"))

        val moves = setOf(AppContainer.SCREENS_DIR, AppContainer.PLACES_FILE, DayOnPhone.DIR).map { "file" to it } +
            setOf(SharedPreferencesCarDisplayStore.FILE, DisplayPreferences.FILE, SharedPreferencesMapChoice.FILE).map { "sharedpref" to "$it.xml" }
        assertEquals(mapOf("device-transfer" to moves.toSet()), rules("data_extraction_rules.xml", "include"))
    }
}
