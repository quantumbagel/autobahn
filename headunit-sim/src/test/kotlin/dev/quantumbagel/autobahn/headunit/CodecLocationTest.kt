// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.geometry.Rect
import dev.quantumbagel.autobahn.link.geometry.Size
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

/** A head unit that names the codec only on each video format, through the real session. */
class CodecLocationTest {
    private fun streamsAt1080(behavior: HeadUnitBehavior) = runTest {
        val rig = Rig(this, HeadUnitProfile.WIDE.copy(behavior = behavior))
        rig.start(react = DashboardPhone(rig.session, rig.timeline)::onEvent)
        val ready = withTimeoutOrNull(30_000) { rig.awaitStreaming() }
        assertNotNull("did not stream: ${rig.session.state.value}", ready)
        assertEquals(0, ready!!.format.configIndex)
        assertEquals(Size(1920, 1080), ready.format.frame)
        assertEquals(Rect(88, 180, 1744, 720), ready.format.picture)
        rig.session.stop()
    }

    @Test
    fun codecOnFormatsOnly() = streamsAt1080(HeadUnitBehavior.BENCH_LIKE.copy(codecOnFormatsOnly = true))

    @Test
    fun codecOnFormatsOnlyWithSeveralFormats() =
        streamsAt1080(HeadUnitBehavior.BENCH_LIKE.copy(codecOnFormatsOnly = true, smallerFormats = true))
}
