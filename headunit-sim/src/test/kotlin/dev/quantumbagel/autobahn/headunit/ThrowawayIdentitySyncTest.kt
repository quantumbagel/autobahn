// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * `ThrowawayIdentity` lives in this module's main source set (so a release build, which never contains `:headunit-sim`,
 * cannot contain it), and `:link`'s tests carry a copy. The copy must not drift.
 */
class ThrowawayIdentitySyncTest {
    private val path = "dev/quantumbagel/autobahn/link/testing/ThrowawayIdentity.kt"
    private val original = File("src/main/kotlin/$path")
    private val copy = File("../link/src/test/kotlin/$path")

    private fun code(f: File): String {
        val text = f.readText()
        val imports = text.lines().filter { it.startsWith("import ") }
        val body = text.substring(text.indexOf("@RequiresOptIn("))
        return imports.joinToString("\n") + "\n" + body
    }

    @Test
    fun linksTestCopyIsIdenticalToTheOriginalBelowTheHeaderComment() {
        assertTrue("original missing: ${original.absolutePath}", original.isFile)
        assertTrue("copy missing: ${copy.absolutePath}", copy.isFile)
        assertEquals(code(original), code(copy))
    }

    @Test
    fun linksMainSourceSetNoLongerHasIt() {
        val inMain = File("../link/src/main/kotlin/dev/quantumbagel/autobahn/link/testing")
        assertTrue("the generator must not be in :link's main source set", !inMain.exists())
    }
}
