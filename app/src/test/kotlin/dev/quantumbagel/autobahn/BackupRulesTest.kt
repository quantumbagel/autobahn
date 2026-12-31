// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn

import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Android copies nothing of Autobahn's to a cloud or to another device: identity, credentials, memory and layouts stay here. */
class BackupRulesTest {
    private val everything = setOf("root", "file", "database", "sharedpref", "external")

    /** What is left out whole, by the section it is in. */
    private fun leftOut(file: String): Map<String, Set<String>> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(file)).getElementsByTagName("exclude")
        return (0 until nodes.length).map { nodes.item(it) as Element }.filter { it.getAttribute("path") == "." }
            .groupBy({ (it.parentNode as Element).tagName }, { it.getAttribute("domain") }).mapValues { it.value.toSet() }
    }

    @Test
    fun nothingIsBackedUpOrTransferred() {
        assertEquals(mapOf("cloud-backup" to everything, "device-transfer" to everything), leftOut("src/main/res/xml/data_extraction_rules.xml"))
        assertEquals(mapOf("full-backup-content" to everything), leftOut("src/main/res/xml/full_backup_content.xml"))
    }
}
