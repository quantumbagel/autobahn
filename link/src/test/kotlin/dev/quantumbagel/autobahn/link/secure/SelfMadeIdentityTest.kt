// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.secure

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.interfaces.RSAPublicKey
import java.time.Duration
import java.time.Instant

class SelfMadeIdentityTest {
    private val now = Instant.parse("2026-12-24T10:00:00Z")
    private val made = SelfMadeIdentity.make(now)
    private val certificate = IdentityImporter.parseCertificate(Pem.decode(made.certificatePem).single().der)

    @Test
    fun itIsAnRsa2048V3CertificateThatSignsItselfAndIsNoAuthority() {
        assertEquals(3, certificate.version)
        assertEquals(2048, (certificate.publicKey as RSAPublicKey).modulus.bitLength())
        assertEquals("SHA256withRSA", certificate.sigAlgName)
        certificate.verify(certificate.publicKey)
        assertEquals("not a CA", -1, certificate.basicConstraints)
        assertEquals("digital signature and key encipherment", listOf(0, 2), certificate.keyUsage.indices.filter { certificate.keyUsage[it] })
        assertEquals(setOf("2.5.29.19", "2.5.29.15"), certificate.criticalExtensionOIDs)
        assertTrue(certificate.nonCriticalExtensionOIDs.isNullOrEmpty())
        assertEquals(now.minus(Duration.ofDays(1)), certificate.notBefore.toInstant())
        assertEquals(now.plus(SelfMadeIdentity.LIFETIME), certificate.notAfter.toInstant())
        assertTrue(certificate.serialNumber.signum() > 0)
    }

    @Test
    fun itClaimsToBeNobody() {
        assertEquals("CN=Self-made phone certificate", certificate.subjectX500Principal.name)
        assertEquals(certificate.subjectX500Principal, certificate.issuerX500Principal)
        assertEquals("no way to choose the subject", listOf(Instant::class.java),
            SelfMadeIdentity::class.java.declaredMethods.single { it.name == "make" }.parameterTypes.toList())
    }

    @Test
    fun theImporterTakesItAndEachOneIsNew() {
        val ok = IdentityImporter({ now }).fromPem(made.certificatePem, made.privateKeyPem) as IdentityResult.Ok
        assertTrue(ok.identity.metadata.selfSigned)
        val exported = String(ok.identity.certificatePem())
        assertArrayEquals(made.certificatePem, exported.toByteArray())
        assertFalse("PRIVATE" in exported)
        val other = IdentityImporter.parseCertificate(Pem.decode(SelfMadeIdentity.make(now).certificatePem).single().der)
        assertNotEquals(certificate.publicKey, other.publicKey)
        assertNotEquals(certificate.serialNumber, other.serialNumber)
        assertFalse("PRIVATE" in made.toString())
    }

    @Test
    fun keysWrittenAnotherWayAreToldApart() {
        fun file(label: String, headers: String = ""): KeyFile? {
            val body = String(Pem.encode(label, ByteArray(48) { 7 }))
            val key = body.replaceFirst("\n", "\n$headers").toByteArray()
            val problem = (IdentityImporter({ now }).fromPem(made.certificatePem, key) as IdentityResult.Rejected).problem
            return (problem as IdentityProblem.UnsupportedAlgorithm).file
        }
        assertEquals(KeyFile.RSA, file(Pem.LABEL_RSA_KEY))
        assertEquals(KeyFile.EC, file(Pem.LABEL_EC_KEY))
        assertEquals(KeyFile.ENCRYPTED, file(Pem.LABEL_ENCRYPTED_PKCS8_KEY))
        assertEquals(KeyFile.ENCRYPTED, file(Pem.LABEL_RSA_KEY, "Proc-Type: 4,ENCRYPTED\nDEK-Info: AES-256-CBC,00\n\n"))
        assertEquals(null, file("DSA PRIVATE KEY"))
    }
}
