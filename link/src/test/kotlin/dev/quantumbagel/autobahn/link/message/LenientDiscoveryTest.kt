// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.message

import dev.quantumbagel.autobahn.link.wire.ProtoWriter
import dev.quantumbagel.autobahn.link.wire.WireError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A service list is read field by field, as protobuf does: a field of an unexpected wire type is skipped like an
 * unknown one, a service that cannot be used is left out and counted, and only a list that is not protobuf at all is
 * refused. The head-unit info block (field 17) stands in for the top-level identity fields a unit leaves out.
 */
class LenientDiscoveryTest {
    private val display = ServiceDescriptor(
        1, mediaSink = MediaSinkService(CodecType.VIDEO_H264_BP, videoConfigs = listOf(VideoConfig(3)))
    )
    private val base: ByteArray = ServiceDiscoveryResponse(listOf(display), make = "Testmark").encode()

    @Test
    fun anOptionalFieldOfAnotherWireTypeIsSkipped() {
        // Display name (14) as a varint, model (3) as fixed32: both read as absent; nothing else changes.
        val body = base + ProtoWriter.encode { varint(14, 7); fixed32(3, 1) }
        val sdr = ServiceDiscoveryResponse.decode(body)
        assertNotNull(sdr.display)
        assertEquals("Testmark", sdr.make)
        assertNull(sdr.displayName)
        assertNull(sdr.model)
    }

    @Test
    fun aNumberSentAsBytesInsideAServiceIsSkipped() {
        val odd = ProtoWriter.encode {
            message(1) {
                int32(1, 2)
                message(3) { // a speaker whose codec field came as bytes
                    bytes(1, byteArrayOf(1))
                    int32(2, AudioStreamType.MEDIA)
                }
            }
        }
        val sdr = ServiceDiscoveryResponse.decode(base + odd)
        assertEquals(2, sdr.services.size)
        assertEquals(0, sdr.services[1].mediaSink!!.codecType)
        assertNotNull(sdr.display)
    }

    @Test
    fun aServiceWithoutAnIdIsLeftOutAndCounted() {
        val noId = ProtoWriter.encode { message(1) { message(2) { message(1) { int32(1, SensorType.GEAR) } } } }
        val sdr = ServiceDiscoveryResponse.decode(noId + base)
        assertEquals(listOf(1), sdr.services.map { it.id })
        assertEquals(1, sdr.skippedServices)
        assertNotNull(sdr.display)
    }

    @Test
    fun aServiceWhoseInsidesAreNotProtobufIsLeftOutAndCounted() {
        val broken = ProtoWriter.encode { message(1) { int32(1, 9); bytes(4, byteArrayOf(0x0A, 0x7F)) } }
        val sdr = ServiceDiscoveryResponse.decode(base + broken)
        assertEquals(listOf(1), sdr.services.map { it.id })
        assertEquals(1, sdr.skippedServices)
    }

    @Test(expected = WireError::class)
    fun aListThatIsNotProtobufIsRefused() {
        ServiceDiscoveryResponse.decode(byteArrayOf(0x0A, 0x7F, 0x01))
    }

    @Test
    fun theHeadUnitInfoBlockStandsInForMissingTopLevelIdentity() {
        // Only field 17, as an openauto-shaped unit sends it. 17/4 is a vehicle id: never part of the identity.
        val body = ProtoWriter.encode {
            message(1) { display.encode(this) }
            message(17) {
                string(1, "Testmark")
                string(2, "Info Only")
                string(3, "2025")
                string(4, "VEHICLE-ID-NOT-A-KEY")
                string(5, "Simhead")
                string(6, "SH-I")
                string(7, "build-7")
                string(8, "8.0")
            }
        }
        val sdr = ServiceDiscoveryResponse.decode(body)
        val id = sdr.identity
        assertEquals("Testmark", id.make)
        assertEquals("Info Only", id.model)
        assertEquals("2025", id.year)
        assertEquals("Simhead", id.headUnitMake)
        assertEquals("SH-I", id.headUnitModel)
        assertEquals("build-7", id.softwareBuild)
        assertEquals("8.0", id.softwareVersion)
        val key = id.carKey()
        assertNotNull(key)
        assertFalse(key!!, key.contains("vehicle", ignoreCase = true))
    }

    @Test
    fun topLevelIdentityWinsOverTheInfoBlockPartByPart() {
        val body = ServiceDiscoveryResponse(listOf(display), make = "Top", model = "").encode() + ProtoWriter.encode {
            message(17) { string(1, "Info"); string(2, "Info Model") }
        }
        val id = ServiceDiscoveryResponse.decode(body).identity
        assertEquals("Top", id.make)
        assertEquals("a blank top-level part is filled from the block", "Info Model", id.model)
    }
}

/** The car's own text never reaches a log line through `toString()` (as `HeadUnitIdentity` promises). */
class ServiceListToStringTest {
    @Test
    fun theListsTextIsNotInItsToString() {
        val sdr = ServiceDiscoveryResponse(
            emptyList(), make = "Testmark", model = "Secret Model", year = "2031", displayName = "Someone's Car",
            headUnitInfo = HeadUnitIdentity(make = "Infomark"),
        )
        val text = sdr.toString() + " " + dev.quantumbagel.autobahn.link.session.CarEvent.ServicesDiscovered(sdr)
        for (s in listOf("Testmark", "Secret Model", "2031", "Someone's Car", "Infomark")) {
            assertFalse(text, text.contains(s))
        }
        assertTrue(text, text.contains("make"))
    }
}
