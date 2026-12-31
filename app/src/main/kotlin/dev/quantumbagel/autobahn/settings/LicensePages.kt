// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.settings

import android.content.res.AssetManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.Page
import dev.quantumbagel.autobahn.ui.SectionTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One piece of software in the APK, as `assets/licenses/index.txt` has it. [texts] are files beside that one. */
internal class Notice(
    val name: String,
    val license: String,
    val copyright: List<String>,
    val texts: List<String>,
    val libraries: List<String>,
)

/** Reads the index, whose format `tools/release.py` reads too. */
internal fun parseNotices(index: String): List<Notice> =
    index.lines().filterNot { it.startsWith("#") }.joinToString("\n").split("\n[").drop(1).map { part ->
        val lines = part.lines()
        fun all(key: String) = lines.filter { it.startsWith("$key ") }.map { it.substringAfter(' ') }
        Notice(lines.first().removeSuffix("]"), all("license").single(), all("copyright"), all("text"), all("library"))
    }

/** From this length on, a line ended because the file's column did. A shorter one ended on purpose. */
private const val WRAPPED_FROM = 50

/** The paragraphs of a license, without the line breaks and the indents its file has for a fixed column. */
internal fun licenseParagraphs(text: String): List<String> = text.trim().split(Regex("\\n\\s*\\n")).map { paragraph ->
    val lines = paragraph.lines().map(String::trim)
    lines.dropLast(1).joinToString("") { if (it.length < WRAPPED_FROM) "$it\n" else "$it " } + lines.last()
}

private fun AssetManager.license(file: String): String = open("licenses/$file").bufferedReader().use { it.readText() }

@Composable
private fun notices(): List<Notice> {
    val assets = LocalContext.current.assets
    val all by produceState(emptyList()) {
        value = withContext(Dispatchers.IO) { parseNotices(assets.license("index.txt")) }
    }
    return all
}

/** Everything in the APK with its license; each opens [LicensePage]. */
@Composable
internal fun LicensesPage(onOpen: (String) -> Unit) = SettingsGroup {
    notices().forEach { notice -> SettingRow(notice.name, detail = notice.license) { onOpen(notice.name) } }
}

/** The notices and the whole license of the software called [name]. */
@Composable
internal fun LicensePage(name: String, onBack: (() -> Unit)?) = Page(name, onBack) {
    val notice = notices().firstOrNull { it.name == name } ?: return@Page
    val assets = LocalContext.current.assets
    val texts by produceState(emptyList(), notice.texts) {
        value = withContext(Dispatchers.IO) { notice.texts.map { licenseParagraphs(assets.license(it)) } }
    }
    SectionTitle(notice.license)
    notice.copyright.forEach { Body(it) }
    if (notice.libraries.isNotEmpty()) {
        DetailsStep(notice.libraries.joinToString("\n"), label = stringResource(R.string.licenses_libraries))
    }
    texts.forEach { text ->
        SectionTitle(text.first())
        text.drop(1).forEach { Body(it, muted = true) }
    }
}
