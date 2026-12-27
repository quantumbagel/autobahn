// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** What the simulated head unit says about itself reaches the projection state as soon as discovery completes. */
@RunWith(AndroidJUnit4::class)
class DiscoveryFactsTest {
    @Test
    fun identityAndAudioFormatsAreInTheStateBeforeAnythingIsOpened() = kotlinx.coroutines.runBlocking {
        Harness(HeadUnitProfile.WIDE).use { h ->
            val profile = h.bench.profile
            assertNull(h.host.state.value.carIdentity)
            assertNull(h.host.state.value.audioFormats)

            h.connectAndStream()

            val st = h.host.state.value
            assertEquals(profile.identity, st.carIdentity)
            assertEquals(profile.identity.carKey(), st.carIdentity!!.carKey())
            val formats = st.audioFormats
            assertNotNull(formats)
            assertEquals(profile.microphone, formats!!.microphone)
            val playback = formats.playback.flatMap { it.formats }
            if (HeadUnits.realShaped) {
                // The real-shaped unit also offers a guidance sink Autobahn does not use.
                assertTrue("$playback", playback.containsAll(profile.audioSinks.map { it.format }))
            } else {
                assertEquals(profile.audioSinks.map { it.format }, playback)
            }
            assertEquals(profile.audioSinks.first().format, formats.reply)
            assertEquals(formats.reply, h.host.replyFormat)

            // Nothing was opened to learn this.
            assertTrue(h.sim.record().microphoneRequests.isEmpty())
            assertTrue(!h.sim.record().audioStarted)
        }
    }

    @Test
    fun aNewAttemptForgetsTheLastCar() = kotlinx.coroutines.runBlocking {
        Harness(HeadUnitProfile.COMPACT).use { h ->
            h.connectAndStream()
            h.bench.stop()
            h.awaitEnded()
            assertEquals(
                "the ended session still says which car it was",
                h.bench.profile.identity,
                h.host.state.value.carIdentity
            )

            h.bench.profile = HeadUnits.of(HeadUnitProfile.WIDE)
            h.bench.connect()
            eventually(what = "the next car's identity") { h.host.state.value.carIdentity == h.bench.profile.identity }
            assertTrue(h.host.state.value.audioFormats != null)
        }
    }
}
