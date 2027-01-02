// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.identity

import dev.quantumbagel.autobahn.link.WallClock
import dev.quantumbagel.autobahn.link.secure.IdentityImporter
import dev.quantumbagel.autobahn.link.secure.IdentityProblem
import dev.quantumbagel.autobahn.link.testing.TestingOnly
import dev.quantumbagel.autobahn.link.testing.ThrowawayIdentity
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.SecureRandom
import java.security.Security
import java.time.Duration
import java.time.Instant
import java.time.temporal.ChronoUnit
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A JVM AES-GCM key held in memory, which a test can lose or refuse to delete. */
class FakeCipher : VaultCipher {
    var key: SecretKey? = null
    var refuseDelete = false

    override fun seal(plain: ByteArray, aad: ByteArray): Sealed {
        val k = key ?: KeyGenerator.getInstance("AES").apply { init(256) }.generateKey().also { key = it }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, k, GCMParameterSpec(128, iv))
        c.updateAAD(aad)
        return Sealed(iv, c.doFinal(plain))
    }

    override fun open(sealed: Sealed, aad: ByteArray): ByteArray {
        val k = key ?: throw VaultCipherException(VaultCipherException.Kind.KEY_MISSING, "no key")
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, k, GCMParameterSpec(128, sealed.iv))
        c.updateAAD(aad)
        return try {
            c.doFinal(sealed.ciphertext)
        } catch (e: AEADBadTagException) {
            throw VaultCipherException(VaultCipherException.Kind.AUTHENTICATION_FAILED, "tag", e)
        }
    }

    override fun keyExists(): Boolean = key != null

    override fun deleteKey() {
        if (!refuseDelete) key = null
    }
}

class MemoryStorage : VaultStorage {
    var bytes: ByteArray? = null
    var failWrites = false
    var refuseDelete = false

    override fun read(): ByteArray? = bytes?.copyOf()

    override fun writeAtomically(bytes: ByteArray) {
        if (failWrites) throw IOException("disk full")
        this.bytes = bytes.copyOf()
    }

    override fun delete(): Boolean {
        if (!refuseDelete) bytes = null
        return bytes == null
    }

    override fun exists(): Boolean = bytes != null
}

class TestClock(var now: Instant = Instant.parse("2026-12-17T12:00:00Z")) : WallClock {
    override fun now(): Instant = now
}

@OptIn(TestingOnly::class)
class IdentityVaultTest {
    private val clock = TestClock()
    private val storage = MemoryStorage()
    private val cipher = FakeCipher()
    private fun vault() = IdentityVault(storage, cipher, clock)

    private fun generate(days: Long = 365, name: String = "vault test") = ThrowawayIdentity.generate(
        commonName = name,
        notBefore = clock.now.minus(1, ChronoUnit.HOURS),
        notAfter = clock.now.plus(days, ChronoUnit.DAYS),
    )

    private fun pem(g: ThrowawayIdentity.Generated) = IdentityMaterial.Pem(g.certificatePem(), g.privateKeyPem())

    private fun fingerprint(g: ThrowawayIdentity.Generated) = IdentityImporter.fingerprint(g.certificate)

    private fun okFingerprint(v: IdentityVault): String {
        val l = v.loadForSession()
        assertTrue("expected Ok, got $l", l is IdentityLookup.Ok)
        l as IdentityLookup.Ok
        assertFalse(l.identity.isDestroyed)
        return l.identity.metadata.sha256Fingerprint.also { l.identity.destroy() }
    }

    @Test
    fun aCertificateMadeHereIsStoredLikeAnImportedOneAndSaysSo() {
        val v = vault()
        val imported = v.import(pem(generate())) as ImportOutcome.Stored
        assertFalse(imported.status.metadata.madeHere)
        val made = v.create() as ImportOutcome.Stored
        assertTrue(made.status.metadata.madeHere && made.status.metadata.selfSigned)
        assertEquals("what it took the place of", imported.status.metadata, made.replaced)
        assertEquals(2048, made.status.metadata.keyBits)
        assertEquals(made.status.metadata.sha256Fingerprint, okFingerprint(vault()))
        assertTrue("still known after a restart", (vault().status.value as IdentityStatus.Ready).metadata.madeHere)
        assertFalse("nothing readable in the file", "PRIVATE KEY" in String(storage.bytes!!, Charsets.ISO_8859_1))
        assertFalse((v.import(pem(generate())) as ImportOutcome.Stored).status.metadata.madeHere)
    }

    @Test
    fun aCertificateThatCannotBeStoredLeavesTheOldOne() {
        val v = vault()
        val g = generate()
        v.import(pem(g))
        storage.failWrites = true
        assertTrue(v.create() is ImportOutcome.StorageFailed)
        assertEquals(fingerprint(g), okFingerprint(v))
    }

    @Test
    fun aVaultWrittenBeforeThereWasAChoiceIsAnImportedOne() {
        val v = vault()
        v.import(pem(generate()))
        val header = VaultFormat.header((v.status.value as IdentityStatus.Ready).metadata)
        assertFalse("the old header is still what is written", "madeHere" in String(header))
        assertFalse((vault().status.value as IdentityStatus.Ready).metadata.madeHere)
    }

    @Test
    fun anEmptyVaultHasNoIdentity() {
        val v = vault()
        assertEquals(IdentityStatus.None, v.status.value)
        assertEquals(IdentityLookup.None, v.loadForSession())
    }

    @Test
    fun aValidPemIdentityIsStoredEncryptedAndShowsOnlyMetadata() {
        val g = generate()
        val v = vault()
        val out = v.import(pem(g))
        assertTrue(out is ImportOutcome.Stored)
        val st = v.status.value as IdentityStatus.Ready
        assertTrue(st.metadata.subject.contains("vault test"))
        assertEquals(fingerprint(g), st.metadata.sha256Fingerprint)
        assertEquals(365L, st.daysUntilExpiry)
        assertFalse(st.expiringSoon)
        assertEquals("PEM", st.metadata.format)
        // Neither the key's DER nor its PEM text is in the stored file.
        val file = storage.bytes!!
        assertFalse(contains(file, g.privateKey.encoded))
        assertFalse(contains(file, g.privateKeyPem()))
        assertEquals(fingerprint(g), okFingerprint(v))
    }

    @Test
    fun aPkcs12IdentityRoundTripsAndTheWrongPassphraseStoresNothing() {
        val g = generate()
        val v = vault()
        val bad = v.import(IdentityMaterial.Pkcs12(g.pkcs12("right".toCharArray()), "wrong".toCharArray()))
        assertEquals(IdentityProblem.WrongPassphrase, (bad as ImportOutcome.Rejected).problem)
        assertNull(storage.bytes)
        assertEquals(IdentityStatus.None, v.status.value)

        val good = v.import(IdentityMaterial.Pkcs12(g.pkcs12("right".toCharArray()), "right".toCharArray()))
        assertTrue(good is ImportOutcome.Stored)
        assertEquals("PKCS#12", (v.status.value as IdentityStatus.Ready).metadata.format)
        assertEquals(fingerprint(g), okFingerprint(v))
    }

    /** Android reads these files with Bouncy Castle, which refuses an empty password for AES. Java's own reader doesn't. */
    @Test
    fun aPkcs12FileWithoutAPasswordOpensWithAndroidsReader() {
        val g = generate()
        val blank = g.pkcs12(CharArray(0))
        val locked = g.pkcs12("right".toCharArray())
        val bouncyCastle = BouncyCastleProvider()
        Security.insertProviderAt(bouncyCastle, 1)
        try {
            val v = vault()
            val refused = v.import(IdentityMaterial.Pkcs12(locked, CharArray(0)))
            assertEquals(IdentityProblem.WrongPassphrase, (refused as ImportOutcome.Rejected).problem)
            val stored = v.import(IdentityMaterial.Pkcs12(blank, CharArray(0)))
            assertTrue("expected Stored, got $stored", stored is ImportOutcome.Stored)
            assertEquals(fingerprint(g), okFingerprint(v))
        } finally {
            Security.removeProvider(bouncyCastle.name)
        }
    }

    @Test
    fun importWipesWhatItWasGivenWhetherOrNotItValidates() {
        val g = generate()
        val ok = IdentityMaterial.Pkcs12(g.pkcs12("pw".toCharArray()), "pw".toCharArray())
        vault().import(ok)
        assertTrue(ok.bytes.all { it == 0.toByte() })
        assertTrue(ok.passphrase.all { it == '\u0000' })
        val bad = IdentityMaterial.Pem("not a certificate".toByteArray(), "nor a key".toByteArray())
        vault().import(bad)
        assertTrue(bad.certificates.all { it == 0.toByte() } && bad.privateKey.all { it == 0.toByte() })
        // A wrong passphrase is rejected, and the passphrase the caller handed over is wiped all the same.
        val wrong = IdentityMaterial.Pkcs12(g.pkcs12("pw".toCharArray()), "not it".toCharArray())
        assertTrue(vault().import(wrong) is ImportOutcome.Rejected)
        assertTrue(wrong.passphrase.all { it == '\u0000' })
        assertTrue(wrong.bytes.all { it == 0.toByte() })
    }

    @Test
    fun replaceKeepsTheOldIdentityUntilTheNewOneValidatesAndIsStored() {
        val a = generate(name = "first")
        val b = generate(name = "second")
        val v = vault()
        v.import(pem(a))

        val rejected = v.replace(IdentityMaterial.Pem("garbage".toByteArray(), "garbage".toByteArray()))
        assertTrue(rejected is ImportOutcome.Rejected)
        assertEquals(fingerprint(a), okFingerprint(v))

        storage.failWrites = true
        val failed = v.replace(pem(b))
        assertTrue(failed is ImportOutcome.StorageFailed)
        assertEquals(fingerprint(a), okFingerprint(v))

        storage.failWrites = false
        val stored = v.replace(pem(b)) as ImportOutcome.Stored
        assertEquals(fingerprint(a), stored.replaced?.sha256Fingerprint)
        assertEquals(fingerprint(b), okFingerprint(v))
    }

    @Test
    fun anIdentityCloseToExpiryWarnsAndAnExpiredOneIsUnusable() {
        val v = vault()
        v.import(pem(generate(days = 10)))
        val st = v.status.value as IdentityStatus.Ready
        assertTrue(st.expiringSoon)
        assertEquals(10L, st.daysUntilExpiry)
        assertTrue((v.loadForSession() as IdentityLookup.Ok).expiringSoon)

        clock.now = clock.now.plus(Duration.ofDays(11))
        assertTrue(v.refresh() is IdentityStatus.Expired)
        assertTrue(v.loadForSession() is IdentityLookup.Expired)
        assertTrue(v.status.value.explanation.contains("expired"))
    }

    @Test
    fun anExpiredIdentityIsRefusedAtImport() {
        val g = ThrowawayIdentity.generate(
            notBefore = clock.now.minus(30, ChronoUnit.DAYS),
            notAfter = clock.now.minus(1, ChronoUnit.DAYS),
        )
        val out = vault().import(pem(g))
        assertTrue((out as ImportOutcome.Rejected).problem is IdentityProblem.Expired)
        assertNull(storage.bytes)
    }

    @Test
    fun aLostKeyADamagedFileAndAnEditedHeaderAreUnreadable() {
        val v = vault()
        v.import(pem(generate()))
        val saved = storage.bytes!!.copyOf()

        val key = cipher.key
        cipher.key = null
        assertEquals(UnreadableReason.KEY_MISSING, (v.refresh() as IdentityStatus.Unreadable).reason)
        assertEquals(IdentityLookup.Unreadable(UnreadableReason.KEY_MISSING), v.loadForSession())
        cipher.key = key

        // Change one character of the subject in the (authenticated) header.
        val edited = saved.copyOf()
        val at = indexOf(edited, "vault test".toByteArray())
        assertTrue(at > 0)
        edited[at] = 'W'.code.toByte()
        storage.bytes = edited
        assertEquals(IdentityLookup.Unreadable(UnreadableReason.CANNOT_DECRYPT), v.loadForSession())

        storage.bytes = ByteArray(64) { 7 }
        assertEquals(UnreadableReason.DAMAGED, (v.refresh() as IdentityStatus.Unreadable).reason)

        storage.bytes = saved
        assertTrue(v.refresh() is IdentityStatus.Ready)
    }

    @Test
    fun removeDeletesTheCiphertextAndTheKeyAndChecksBoth() {
        val v = vault()
        v.import(pem(generate()))
        val out = v.remove()
        assertTrue(out.verified)
        assertNull(storage.bytes)
        assertNull(cipher.key)
        assertEquals(IdentityStatus.None, v.status.value)
        assertEquals(IdentityLookup.None, v.loadForSession())

        v.import(pem(generate()))
        cipher.refuseDelete = true
        val half = v.remove()
        assertFalse(half.verified)
        assertTrue(half.fileGone)
        assertEquals(UnreadableReason.REMOVAL_UNVERIFIED, (v.status.value as IdentityStatus.Unreadable).reason)
    }

    @Test
    fun anIdentityWhoseRemovalFailedIsNeverUsedAgain() {
        val v = vault()
        v.import(pem(generate()))
        cipher.refuseDelete = true
        storage.refuseDelete = true
        assertEquals(RemoveOutcome(fileGone = false, keyGone = false), v.remove())
        assertEquals(IdentityLookup.Unreadable(UnreadableReason.REMOVAL_UNVERIFIED), v.loadForSession())
        assertEquals("nor after a restart", IdentityLookup.None, vault().loadForSession())

        val g = generate(name = "second")
        assertTrue(v.import(pem(g)) is ImportOutcome.Stored)
        assertEquals("a new import counts", fingerprint(g), (v.loadForSession() as IdentityLookup.Ok).metadata.sha256Fingerprint)

        // Nothing can be written either: refused as long as this process knows, and removing again settles it.
        storage.failWrites = true
        assertFalse(v.remove().verified)
        assertTrue(v.import(pem(generate())) is ImportOutcome.StorageFailed)
        assertEquals(IdentityLookup.Unreadable(UnreadableReason.REMOVAL_UNVERIFIED), v.loadForSession())
        cipher.refuseDelete = false
        storage.refuseDelete = false
        assertTrue(v.remove().verified)
        assertEquals(IdentityLookup.None, v.loadForSession())
    }

    @Test
    fun theVaultHeaderRoundTripsAndAPassphraseNeverPassesThroughAString() {
        val pass = "s3cret pass".toCharArray()
        val utf8 = Secrets.utf8(pass)
        assertArrayEquals("s3cret pass".toByteArray(), utf8)
        assertArrayEquals(pass, Secrets.chars(utf8))
        val g = generate()
        val v = vault()
        v.import(pem(g))
        val parsed = VaultFormat.parse(storage.bytes!!)
        assertEquals((v.status.value as IdentityStatus.Ready).metadata, parsed.metadata)
        assertNotEquals(0, parsed.sealed.iv.size)
    }

    @Test
    fun documentsAreReadWithinABound() {
        val small = IdentityDocuments.readBounded(ByteArrayInputStream(ByteArray(100) { 1 }), 1000)
        assertEquals(100, small.size)
        val tooBig = runCatching { IdentityDocuments.readBounded(ByteArrayInputStream(ByteArray(2000)), 1000) }
        assertTrue(tooBig.exceptionOrNull() is IdentityDocuments.DocumentException)
        val empty = runCatching { IdentityDocuments.readBounded(ByteArrayInputStream(ByteArray(0)), 1000) }
        assertTrue(empty.exceptionOrNull() is IdentityDocuments.DocumentException)
    }

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }

    private fun contains(hay: ByteArray, needle: ByteArray) = indexOf(hay, needle) >= 0
}
