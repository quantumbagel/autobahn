// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.profiles

import dev.quantumbagel.autobahn.core.screen.LayoutNode
import dev.quantumbagel.autobahn.core.screen.Pane
import dev.quantumbagel.autobahn.core.screen.PaneContent
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.core.screen.ScreenLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A backup file is untrusted input: a size cap and a nesting cap, each refused with a sentence, synthetic input only. */
class ProfileCodecLimitsTest {
    private val valid: String = run {
        val id = PaneId("p1")
        val layout = ScreenLayout(listOf(Pane(id, PaneContent.Empty)), LayoutNode.Leaf(id))
        ProfileCodec.encode(ProfileFile(live = ProfileScreen(layout)))
    }

    private fun refusal(text: String): String =
        (ProfileCodec.decode(text.toByteArray()) as? ProfileRead.Refused)?.reason
            ?: throw AssertionError("accepted")

    private fun nested(depth: Int) = "[".repeat(depth) + "]".repeat(depth)

    /** [valid] with one more string field, grown to exactly [bytes] bytes. */
    private fun padded(bytes: Int, note: String = "x"): String {
        val base = valid.trimEnd().removeSuffix("}") + ",\"padding\":\""
        val tail = "\"}"
        val fill = bytes - base.toByteArray().size - tail.toByteArray().size
        require(fill >= 0)
        return base + note.repeat(fill) + tail
    }

    @Test
    fun theLimitsArePinned() {
        assertEquals(256 * 1024, ProfileCodec.MAX_BYTES)
        assertEquals(32, ProfileCodec.MAX_DEPTH)
    }

    @Test
    fun aNormalBackupStillImports() {
        assertTrue(ProfileCodec.decode(valid.toByteArray()) is ProfileRead.Ok)
    }

    @Test
    fun aBackupExactlyAtTheSizeLimitIsReadAndOneByteMoreIsRefused() {
        val atLimit = padded(ProfileCodec.MAX_BYTES)
        assertEquals(ProfileCodec.MAX_BYTES, atLimit.toByteArray().size)
        assertTrue(ProfileCodec.decode(atLimit.toByteArray()) is ProfileRead.Ok)
        assertTrue(refusal(padded(ProfileCodec.MAX_BYTES + 1)).contains("too large"))
    }

    @Test
    fun aHugeInputIsRefusedWithoutBeingParsed() {
        val huge = "[" + "0,".repeat(5_000_000) + "0]"
        assertTrue(refusal(huge).contains("too large"))
    }

    @Test
    fun nestingAtTheLimitIsReadAndOneLevelMoreIsRefused() {
        assertEquals(ProfileCodec.MAX_DEPTH, ProfileCodec.depthOf(nested(ProfileCodec.MAX_DEPTH)))
        // Within the cap it is read, and is then simply not a backup; one level deeper is refused for its depth.
        assertTrue(refusal(nested(ProfileCodec.MAX_DEPTH)).contains("isn't a backup"))
        assertTrue(refusal(nested(ProfileCodec.MAX_DEPTH + 1)).contains("nested too deeply"))
    }

    @Test
    fun hostileNestingDoesNotExhaustTheStack() {
        // Within the size cap but absurdly deep: refused for its depth, by a scan, never by recursing.
        for (depth in listOf(1_000, 40_000)) {
            assertTrue(refusal("{\"a\":".repeat(depth) + "1" + "}".repeat(depth)).contains("nested too deeply"))
        }
        for (depth in listOf(1_000, 100_000, 130_000)) {
            assertTrue(refusal(nested(depth)).contains("nested too deeply"))
        }
        // Over the size cap as well: refused (for its size) just as safely.
        assertTrue(refusal(nested(1_000_000)).contains("too large"))
    }

    @Test
    fun bracketsInsideStringsAreNotNesting() {
        val text = valid.trimEnd().removeSuffix("}") + ",\"note\":\"" + "[".repeat(500) + "{{{\\\"[[[" + "\"}"
        assertTrue(ProfileCodec.decode(text.toByteArray()) is ProfileRead.Ok)
        assertEquals(2, ProfileCodec.depthOf("\"[[[[\" [ { } ]"))
    }
}
