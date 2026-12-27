// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.quantumbagel.autobahn.car.identity.FileVaultStorage
import dev.quantumbagel.autobahn.car.identity.IdentityLookup
import dev.quantumbagel.autobahn.car.identity.IdentityMaterial
import dev.quantumbagel.autobahn.car.identity.IdentityStatus
import dev.quantumbagel.autobahn.car.identity.IdentityVault
import dev.quantumbagel.autobahn.car.identity.ImportOutcome
import dev.quantumbagel.autobahn.car.identity.KeystoreVaultCipher
import dev.quantumbagel.autobahn.car.identity.UnreadableReason
import dev.quantumbagel.autobahn.link.secure.IdentityImporter
import dev.quantumbagel.autobahn.link.testing.TestingOnly
import dev.quantumbagel.autobahn.link.testing.ThrowawayIdentity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.KeyStore

/** The real Android Keystore and app-private storage, with throwaway identities generated in memory. */
@OptIn(TestingOnly::class)
@RunWith(AndroidJUnit4::class)
class IdentityVaultKeystoreTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val alias = "autobahn.car.test-vault"
    private val dir = File(ctx.noBackupFilesDir, "car-identity-test")
    private val cipher = KeystoreVaultCipher(alias)

    private fun keystoreHas(): Boolean =
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.containsAlias(alias)

    private fun vault() = IdentityVault(FileVaultStorage(dir), cipher)

    @After
    fun cleanUp() {
        cipher.deleteKey()
        dir.deleteRecursively()
    }

    private fun lookupFingerprint(v: IdentityVault): String {
        val l = v.loadForSession() as IdentityLookup.Ok
        return l.identity.metadata.sha256Fingerprint.also { l.identity.destroy() }
    }

    @Test
    fun importReplaceAndRemoveWithTheRealKeystore() {
        val a = ThrowawayIdentity.generate(commonName = "keystore test A")
        val b = ThrowawayIdentity.generate(commonName = "keystore test B", keyKind = ThrowawayIdentity.KeyKind.RSA_2048)
        val v = vault()
        assertEquals(IdentityStatus.None, v.status.value)

        assertTrue(v.import(IdentityMaterial.Pem(a.certificatePem(), a.privateKeyPem())) is ImportOutcome.Stored)
        assertTrue(keystoreHas())
        val file = File(dir, "identity.vault")
        assertTrue(file.isFile)
        val bytes = file.readBytes()
        assertFalse(
            "no key bytes at rest",
            String(bytes, Charsets.ISO_8859_1).contains(String(a.privateKey.encoded, Charsets.ISO_8859_1))
        )
        assertEquals(IdentityImporter.fingerprint(a.certificate), lookupFingerprint(v))
        // A fresh vault over the same files (as after a process restart) reads it back.
        assertEquals(IdentityImporter.fingerprint(a.certificate), lookupFingerprint(vault()))

        // A rejected replacement leaves A in place; a valid one (PKCS#12) replaces it.
        assertTrue(
            v.replace(
                IdentityMaterial.Pkcs12(
                    b.pkcs12("pw".toCharArray()),
                    "nope".toCharArray()
                )
            ) is ImportOutcome.Rejected
        )
        assertEquals(IdentityImporter.fingerprint(a.certificate), lookupFingerprint(v))
        val replaced =
            v.replace(IdentityMaterial.Pkcs12(b.pkcs12("pw".toCharArray()), "pw".toCharArray())) as ImportOutcome.Stored
        assertEquals(IdentityImporter.fingerprint(a.certificate), replaced.replaced?.sha256Fingerprint)
        assertEquals(IdentityImporter.fingerprint(b.certificate), lookupFingerprint(v))

        // The key disappearing (as after a restore elsewhere) is reported, not a crash.
        cipher.deleteKey()
        assertEquals(UnreadableReason.KEY_MISSING, (v.refresh() as IdentityStatus.Unreadable).reason)

        v.import(IdentityMaterial.Pem(a.certificatePem(), a.privateKeyPem()))
        val removed = v.remove()
        assertTrue(removed.verified)
        assertFalse(file.exists())
        assertFalse(keystoreHas())
        assertEquals(IdentityLookup.None, v.loadForSession())
    }
}
