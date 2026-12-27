// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.secure

import dev.quantumbagel.autobahn.link.WallClock
import dev.quantumbagel.autobahn.link.testing.TestingOnly
import dev.quantumbagel.autobahn.link.testing.ThrowawayIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

@OptIn(TestingOnly::class)
class ProjectionIdentityTest {
    private val now: Instant = Instant.parse("2026-12-17T12:00:00Z")
    private val importer = IdentityImporter(WallClock { now })

    private fun gen(
        kind: ThrowawayIdentity.KeyKind = ThrowawayIdentity.KeyKind.EC_P256,
        from: Instant = now.minus(Duration.ofDays(1)),
        to: Instant = now.plus(Duration.ofDays(365)),
        version: Int = 3,
        issuer: ThrowawayIdentity.Generated? = null,
        name: String = ThrowawayIdentity.DEFAULT_NAME,
    ) = ThrowawayIdentity.generate(name, kind, from, to, version, issuer)

    private fun ok(r: IdentityResult): IdentityResult.Ok =
        r as? IdentityResult.Ok ?: throw AssertionError("expected Ok, got $r")

    private fun problem(r: IdentityResult): IdentityProblem =
        (r as? IdentityResult.Rejected)?.problem ?: throw AssertionError("expected Rejected, got $r")

    @Test
    fun pemImportExposesOnlyMetadata() {
        val g = gen()
        val r = ok(importer.fromPem(g.certificatePem(), g.privateKeyPem()))
        val m = r.identity.metadata
        assertTrue(m.subject.contains("Autobahn throwaway"))
        assertEquals(m.subject, m.issuer)
        assertTrue(m.selfSigned)
        assertEquals("EC", m.keyAlgorithm)
        assertEquals(256, m.keyBits)
        assertEquals(3, m.certificateVersion)
        assertEquals(1, m.chainLength)
        assertEquals(IdentityImporter.fingerprint(g.certificate), m.sha256Fingerprint)
        assertEquals(32 * 3 - 1, m.sha256Fingerprint.length)
        assertTrue(r.warnings.isEmpty())
    }

    @Test
    fun toStringIsRedactedAndDestroyDropsTheKey() {
        val g = gen()
        val id = ok(importer.fromPem(g.certificatePem(), g.privateKeyPem())).identity
        val text = id.toString()
        assertTrue(text.contains("redacted"))
        val keyB64 = java.util.Base64.getEncoder().encodeToString(g.privateKey.encoded)
        assertFalse(text.contains(keyB64.take(16)))
        assertFalse(id.isDestroyed)
        id.destroy()
        id.destroy()
        assertTrue(id.isDestroyed)
        assertTrue(id.toString().contains("destroyed"))
    }

    @Test
    fun pkcs12WithPassphraseAndWrongPassphrase() {
        val g = gen(ThrowawayIdentity.KeyKind.RSA_2048)
        val pass = "correct horse".toCharArray()
        val p12 = g.pkcs12(pass)
        val r = ok(importer.fromPkcs12(p12, pass))
        assertEquals("RSA", r.identity.metadata.keyAlgorithm)
        assertEquals(2048, r.identity.metadata.keyBits)
        assertEquals(IdentityProblem.WrongPassphrase, problem(importer.fromPkcs12(p12, "wrong".toCharArray())))
        assertTrue(problem(importer.fromPkcs12(ByteArray(64) { 7 }, pass)) is IdentityProblem.Malformed)
    }

    @Test
    fun keyThatBelongsToAnotherCertificateIsAMismatch() {
        val a = gen()
        val b = gen()
        assertEquals(
            IdentityProblem.KeyCertificateMismatch,
            problem(importer.fromPem(a.certificatePem(), b.privateKeyPem()))
        )
        val rsa = gen(ThrowawayIdentity.KeyKind.RSA_2048)
        assertEquals(
            IdentityProblem.KeyCertificateMismatch,
            problem(importer.fromPem(a.certificatePem(), rsa.privateKeyPem()))
        )
    }

    @Test
    fun chainMustRunFromLeafUp() {
        val ca = gen(name = "Autobahn throwaway test CA")
        val leaf = gen(issuer = ca, name = "Autobahn throwaway leaf")
        val inOrder = leaf.certificatePem() + ca.certificatePem()
        val r = ok(importer.fromPem(inOrder, leaf.privateKeyPem()))
        assertEquals(2, r.identity.metadata.chainLength)
        assertFalse(r.identity.metadata.selfSigned)
        val reversed = ca.certificatePem() + leaf.certificatePem()
        assertTrue(problem(importer.fromPem(reversed, leaf.privateKeyPem())) is IdentityProblem.ChainOutOfOrder)
        val unrelated = leaf.certificatePem() + gen(name = "someone else").certificatePem()
        assertTrue(problem(importer.fromPem(unrelated, leaf.privateKeyPem())) is IdentityProblem.ChainOutOfOrder)
        // Through PKCS#12 too.
        val pass = "p".toCharArray()
        assertEquals(
            2,
            ok(
                importer.fromPkcs12(
                    leaf.pkcs12(pass, listOf(leaf.certificate, ca.certificate)),
                    pass
                )
            ).identity.metadata.chainLength
        )
    }

    @Test
    fun validityAgainstTheInjectedClock() {
        val expired = gen(from = now.minus(Duration.ofDays(400)), to = now.minus(Duration.ofDays(1)))
        assertTrue(
            problem(
                importer.fromPem(
                    expired.certificatePem(),
                    expired.privateKeyPem()
                )
            ) is IdentityProblem.Expired
        )
        val future = gen(from = now.plus(Duration.ofDays(2)), to = now.plus(Duration.ofDays(400)))
        assertTrue(
            problem(
                importer.fromPem(
                    future.certificatePem(),
                    future.privateKeyPem()
                )
            ) is IdentityProblem.NotYetValid
        )
        val soon = gen(to = now.plus(Duration.ofDays(10)))
        val r = ok(importer.fromPem(soon.certificatePem(), soon.privateKeyPem()))
        val w = r.warnings.single() as IdentityWarning.ExpiringSoon
        assertTrue(w.remaining <= Duration.ofDays(10))
        // Past 2049 the encoder switches to GeneralizedTime; still parsed and accepted.
        val long = gen(to = Instant.parse("2051-01-01T00:00:00Z"))
        assertEquals(
            Instant.parse("2051-01-01T00:00:00Z"),
            ok(importer.fromPem(long.certificatePem(), long.privateKeyPem())).identity.metadata.notAfter
        )
    }

    @Test
    fun unsupportedAndMalformedInputs() {
        val weak = gen(ThrowawayIdentity.KeyKind.RSA_1024)
        assertTrue(
            problem(
                importer.fromPem(
                    weak.certificatePem(),
                    weak.privateKeyPem()
                )
            ) is IdentityProblem.UnsupportedAlgorithm
        )
        val g = gen()
        // A PKCS#1 / SEC1 key label is refused with advice, not parsed.
        val sec1 = Pem.encode(Pem.LABEL_EC_KEY, ByteArray(16))
        assertTrue(problem(importer.fromPem(g.certificatePem(), sec1)) is IdentityProblem.UnsupportedAlgorithm)
        val encrypted = Pem.encode(Pem.LABEL_ENCRYPTED_PKCS8_KEY, ByteArray(16))
        assertTrue(problem(importer.fromPem(g.certificatePem(), encrypted)) is IdentityProblem.UnsupportedAlgorithm)
        assertTrue(problem(importer.fromPem("hello".toByteArray(), g.privateKeyPem())) is IdentityProblem.Malformed)
        assertTrue(problem(importer.fromPem(g.certificatePem(), "nothing".toByteArray())) is IdentityProblem.Malformed)
        val garbageCert = Pem.encode(Pem.LABEL_CERTIFICATE, ByteArray(40) { 3 })
        assertTrue(problem(importer.fromPem(garbageCert, g.privateKeyPem())) is IdentityProblem.Malformed)
        val badBase64 = (Pem.begin(Pem.LABEL_CERTIFICATE) + "\n!!!!\n" + Pem.end(Pem.LABEL_CERTIFICATE)).toByteArray()
        assertTrue(problem(importer.fromPem(badBase64, g.privateKeyPem())) is IdentityProblem.Malformed)
        val broken = (Pem.begin(Pem.LABEL_CERTIFICATE) + "\nAAAA\n").toByteArray()
        assertTrue(problem(importer.fromPem(broken, g.privateKeyPem())) is IdentityProblem.Malformed)
    }

    @Test
    fun version1CertificatesAreAccepted() {
        val v1 = gen(version = 1)
        assertEquals(
            1,
            ok(importer.fromPem(v1.certificatePem(), v1.privateKeyPem())).identity.metadata.certificateVersion
        )
    }

    @Test
    fun problemsExplainThemselvesInDistinctWords() {
        val problems = listOf(
            IdentityProblem.Malformed("x"), IdentityProblem.WrongPassphrase, IdentityProblem.KeyCertificateMismatch,
            IdentityProblem.ChainOutOfOrder("x"), IdentityProblem.NotYetValid(now), IdentityProblem.Expired(now),
            IdentityProblem.UnsupportedAlgorithm("x"),
        )
        assertEquals(problems.size, problems.map { it.explanation }.toSet().size)
    }
}
