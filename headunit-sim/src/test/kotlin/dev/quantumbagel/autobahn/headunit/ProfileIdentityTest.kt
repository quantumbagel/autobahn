// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

import dev.quantumbagel.autobahn.link.message.HeadUnitIdentity
import dev.quantumbagel.autobahn.link.session.CarEvent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The simulator's profiles say synthetic things about themselves, and the phone's session hands them on. */
class ProfileIdentityTest {
    @Test
    fun everyPresetCarriesAFullSyntheticIdentityWithItsOwnKey() {
        val keys = HeadUnitProfile.PRESETS.map { it.identity.carKey() }
        assertTrue(keys.all { it != null })
        assertEquals("each preset is a different car: $keys", keys.size, keys.toSet().size)
        HeadUnitProfile.PRESETS.forEach { p ->
            val id = p.identity
            assertTrue(
                "${p.name} has every part",
                listOf(
                    id.make,
                    id.model,
                    id.year,
                    id.headUnitMake,
                    id.headUnitModel,
                    id.softwareBuild,
                    id.softwareVersion,
                    id.displayName
                ).all { !it.isNullOrBlank() })
            assertTrue("synthetic, not a real make: ${id.make}", id.make == "Testmark" && id.headUnitMake == "Simhead")
        }
    }

    @Test
    fun discoveryDeliversTheProfileIdentityToThePhoneSession() = runTest {
        for (p in HeadUnitProfile.PRESETS) {
            val rig = Rig(this, profile = p).start()
            val discovered = rig.log.await { it is CarEvent.ServicesDiscovered } as CarEvent.ServicesDiscovered
            assertEquals(p.name, p.identity, discovered.services.identity)
            rig.session.stop()
        }
    }

    @Test
    fun aProfileCanSayNothingAboutItself() = runTest {
        val rig = Rig(this, profile = HeadUnitProfile.COMPACT.copy(identity = HeadUnitIdentity())).start()
        val discovered = rig.log.await { it is CarEvent.ServicesDiscovered } as CarEvent.ServicesDiscovered
        assertTrue(discovered.services.identity.isEmpty)
        assertFalse(discovered.services.identity.carKey() != null)
        assertNotNull(discovered.services.display)
    }
}
