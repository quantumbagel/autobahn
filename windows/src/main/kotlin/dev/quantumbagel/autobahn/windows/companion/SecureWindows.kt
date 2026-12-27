// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

/**
 * Whether the app on top of a pane's display forbids being shown there: it marked its window secure (`FLAG_SECURE`), and
 * Android then draws black in its place on every display that is not secure, as a pane's is not. Read from
 * `dumpsys window windows`; only read, and nothing is done about it. Pure text parsing, tolerant like
 * [TouchDiagnostics]: text it does not recognise gives null ("cannot tell"), never "secure".
 */
internal object SecureWindows {
    private const val FLAG_SECURE = 0x2000L
    private val WINDOW = Regex("(?m)^\\s*Window #\\d+ ")

    /** The window's own flags: by name, or as one number in older dumps. `pfl=` are other flags. */
    private val FLAGS = Regex("(?<![A-Za-z])fl=([^\\n\\r}]*?)(?=\\s+[A-Za-z]+=|[\\n\\r}]|$)")

    /**
     * The answer for the topmost window of [packageName] that is shown on [displayId]: the dump lists windows from the
     * top, and a plain dialog over a secure screen can be seen.
     */
    fun look(windowDump: String, displayId: Int, packageName: String): Boolean? {
        val starts = WINDOW.findAll(windowDump).map { it.range.first }.toList()
        for ((i, start) in starts.withIndex()) {
            val block = windowDump.substring(start, starts.getOrElse(i + 1) { windowDump.length })
            val title = block.lineSequence().first { it.isNotBlank() }
            if (!title.contains(" $packageName/") && !block.contains("package=$packageName ")) continue
            if (!Regex("mDisplayId=$displayId\\b").containsMatchIn(block)) continue
            if (block.contains("mHasSurface=false") || block.contains("ty=APPLICATION_STARTING")) continue
            return secure(FLAGS.find(block)?.groupValues?.get(1)?.trim() ?: return null)
        }
        return null
    }

    private fun secure(flags: String): Boolean? {
        val number = flags.removePrefix("#").removePrefix("0x")
        if (number != flags) return number.substringBefore(' ').toLongOrNull(16)?.let { it and FLAG_SECURE != 0L }
        return flags.split(' ', '|').any { it == "SECURE" }
    }
}
