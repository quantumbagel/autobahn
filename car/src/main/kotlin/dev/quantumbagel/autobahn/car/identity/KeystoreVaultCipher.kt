// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.identity

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-256-GCM with a key generated inside the Android Keystore: non-exportable, random nonces enforced by the
 * platform.
 *
 * Deliberate tradeoff: the key does **not** require user authentication or an unlocked device. The car link has to come
 * up while the phone is locked in a pocket, and the brief forbids relying on a disabled or special lock-screen setup.
 * The cost is that anyone who can run code as this app on an unlocked-since-boot phone can use (not extract) the key.
 * The app's files are credential-encrypted storage, so before the first unlock after a reboot nothing can be read.
 */
class KeystoreVaultCipher(private val alias: String = DEFAULT_ALIAS) : VaultCipher {
    private fun store(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    private fun existingKey(): SecretKey? = try {
        store().getKey(alias, null) as? SecretKey
    } catch (e: Exception) {
        throw VaultCipherException(VaultCipherException.Kind.UNAVAILABLE, "keystore unavailable", e)
    }

    private fun createKey(): SecretKey {
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(false)
                .build(),
        )
        return gen.generateKey()
    }

    @Synchronized
    override fun seal(plain: ByteArray, aad: ByteArray): Sealed {
        val key = existingKey() ?: createKey()
        val c = Cipher.getInstance(TRANSFORMATION)
        c.init(Cipher.ENCRYPT_MODE, key)
        c.updateAAD(aad)
        val ct = c.doFinal(plain)
        return Sealed(c.iv, ct)
    }

    @Synchronized
    override fun open(sealed: Sealed, aad: ByteArray): ByteArray {
        val key = existingKey() ?: throw VaultCipherException(VaultCipherException.Kind.KEY_MISSING, "no key")
        try {
            val c = Cipher.getInstance(TRANSFORMATION)
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, sealed.iv))
            c.updateAAD(aad)
            return c.doFinal(sealed.ciphertext)
        } catch (e: KeyPermanentlyInvalidatedException) {
            throw VaultCipherException(VaultCipherException.Kind.KEY_INVALIDATED, "key invalidated", e)
        } catch (e: AEADBadTagException) {
            throw VaultCipherException(VaultCipherException.Kind.AUTHENTICATION_FAILED, "authentication failed", e)
        } catch (e: java.security.GeneralSecurityException) {
            throw VaultCipherException(VaultCipherException.Kind.AUTHENTICATION_FAILED, e.javaClass.simpleName, e)
        }
    }

    @Synchronized
    override fun keyExists(): Boolean = try {
        store().containsAlias(alias)
    } catch (e: Exception) {
        throw VaultCipherException(VaultCipherException.Kind.UNAVAILABLE, "keystore unavailable", e)
    }

    @Synchronized
    override fun deleteKey() {
        val ks = store()
        if (ks.containsAlias(alias)) ks.deleteEntry(alias)
    }

    companion object {
        const val DEFAULT_ALIAS: String = "dev.quantumbagel.autobahn.car.identity-vault.v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val TAG_BITS = 128
    }
}

/** The production vault: Keystore key + `noBackupFilesDir/car-identity/identity.vault`. Construct off the main thread. */
object AndroidIdentityVault {
    const val DIRECTORY: String = "car-identity"

    fun directory(context: Context): File = File(context.noBackupFilesDir, DIRECTORY)

    fun create(context: Context): IdentityVault =
        IdentityVault(FileVaultStorage(directory(context)), KeystoreVaultCipher())
}
