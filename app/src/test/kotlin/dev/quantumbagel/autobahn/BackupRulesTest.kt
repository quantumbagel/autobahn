// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn

import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Android takes one `dataExtractionRules` and one `fullBackupContent` file per app. The app's own files exclude
 * everything; this pins that they cover every exclusion `:car` (identity vault) and `:assistant-android` (credentials,
 * kept preferences, grants) ask the app to reference, so referencing the app's files loses none of them.
 */
class BackupRulesTest {
    private data class Exclusion(val section: String, val domain: String, val path: String)

    private fun exclusions(file: File): List<Exclusion> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val out = ArrayList<Exclusion>()
        val nodes = doc.getElementsByTagName("exclude")
        for (i in 0 until nodes.length) {
            val e = nodes.item(i) as Element
            val parent = (e.parentNode as Element).tagName
            out += Exclusion(parent, e.getAttribute("domain"), e.getAttribute("path"))
        }
        return out
    }

    /** `root .` covers everything; otherwise the same domain with a path that is a prefix. */
    private fun covers(app: List<Exclusion>, wanted: Exclusion): Boolean = app.any { a ->
        a.section == wanted.section && (
                (a.domain == "root" && a.path == ".") ||
                        (a.domain == wanted.domain && (a.path == "." || wanted.path.trimEnd('/')
                            .startsWith(a.path.trimEnd('/'))))
                )
    }

    private fun check(appFile: String, vararg libraryFiles: String) {
        val app = exclusions(File(appFile))
        for (lib in libraryFiles) {
            for (wanted in exclusions(File(lib))) {
                assertTrue("$appFile does not cover $wanted from $lib", covers(app, wanted))
            }
        }
    }

    @Test
    fun androidTwelveRulesCoverTheLibraries() = check(
        "src/main/res/xml/data_extraction_rules.xml",
        "../car/src/main/res/xml/car_data_extraction_rules.xml",
        "../assistant-android/src/main/res/xml/assistant_data_extraction_rules.xml",
    )

    @Test
    fun androidTenAndElevenRulesCoverTheLibraries() = check(
        "src/main/res/xml/full_backup_content.xml",
        "../car/src/main/res/xml/car_full_backup_content.xml",
        "../assistant-android/src/main/res/xml/assistant_full_backup_content.xml",
    )
}
