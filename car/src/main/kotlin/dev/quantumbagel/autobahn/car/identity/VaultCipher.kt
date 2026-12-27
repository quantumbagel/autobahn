// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.identity

/** An AES-GCM nonce and the ciphertext with its tag. */
class Sealed(val iv: ByteArray, val ciphertext: ByteArray) {
    override fun toString(): String = "Sealed(iv=${iv.size} B, ciphertext=${ciphertext.size} B)"
}

class VaultCipherException(val kind: Kind, message: String, cause: Throwable? = null) : Exception(message, cause) {
    enum class Kind {
        /** No key exists (removed, or the vault came from another phone or install). */
        KEY_MISSING,

        /** The platform invalidated the key. */
        KEY_INVALIDATED,

        /** The data or its header was changed, or it was sealed by another key. */
        AUTHENTICATION_FAILED,

        /** The keystore could not be used right now. */
        UNAVAILABLE,
    }
}

/**
 * Authenticated encryption for the identity vault. Production: [KeystoreVaultCipher] (an AES-256-GCM key that never
 * leaves the Android Keystore); JVM tests: a fake. [aad] binds the vault header to the ciphertext.
 */
interface VaultCipher {
    /** Creates the key if it does not exist yet. */
    fun seal(plain: ByteArray, aad: ByteArray): Sealed

    /** Never creates a key. */
    fun open(sealed: Sealed, aad: ByteArray): ByteArray

    fun keyExists(): Boolean

    /** Deletes the key. Idempotent. */
    fun deleteKey()
}

/** Where the sealed vault lives. Replacement is atomic: a reader sees the old file or the new one, never a mix. */
interface VaultStorage {
    fun read(): ByteArray?

    fun writeAtomically(bytes: ByteArray)

    /** Deletes the vault file (and any leftover temporary file). Returns true when nothing is left. */
    fun delete(): Boolean

    fun exists(): Boolean
}
