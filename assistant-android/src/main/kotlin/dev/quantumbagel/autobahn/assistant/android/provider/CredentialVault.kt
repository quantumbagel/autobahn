// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.provider

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

/** Encrypts and decrypts small secrets. The Android implementation is [KeystoreSecretCipher]. */
interface SecretCipher {
    fun encrypt(plain: ByteArray): ByteArray

    fun decrypt(sealed: ByteArray): ByteArray

    /** Deletes the wrapping key; anything sealed with it can no longer be opened. */
    fun destroyKey()

    /** Whether the wrapping key still exists; null when this cipher cannot tell (removal is then not verified). */
    fun keyExists(): Boolean? = null
}

/** Where the sealed bytes live. [FileSecretStorage] writes one app-private file atomically. */
interface SecretStorage {
    fun read(): ByteArray?

    fun write(bytes: ByteArray)

    fun delete()
}

class FileSecretStorage(private val file: File) : SecretStorage {
    override fun read(): ByteArray? = if (file.exists()) file.readBytes() else null

    /** Written to a temporary file, synced to disk, then moved over the old one atomically (or replaced). */
    override fun write(bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            try {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: IOException) {
            tmp.delete()
            throw IOException("could not store the sealed credential")
        }
    }

    override fun delete() {
        file.delete()
        File(file.parentFile, file.name + ".tmp").delete()
    }
}

/**
 * A secret held in memory for one use. [toString] never prints it; [reveal] is the only way out. [wipe] clears the
 * char buffer (a `String` made by [reveal] cannot be wiped on the JVM, so callers drop it as soon as the request is
 * built).
 */
class Secret internal constructor(private val chars: CharArray) {
    fun reveal(): String = String(chars)

    val length: Int get() = chars.size

    fun wipe() = chars.fill('\u0000')

    override fun toString(): String = "Secret(<redacted>)"

    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = System.identityHashCode(this)
}

/** What the settings screen may know about a stored secret. */
sealed interface VaultState {
    data object Empty : VaultState

    /** [masked] shows at most the last four characters, for example "....3f9a". */
    data class Configured(val masked: String) : VaultState

    /** Something is stored but cannot be opened (the Keystore key was lost, the file is damaged). */
    data object Unreadable : VaultState

    /**
     * The person removed the secret, but its file or its Keystore key could not be confirmed gone. The secret is not
     * used any more; removing again retries.
     */
    data class RemovalUnverified(val fileRemains: Boolean, val keyRemains: Boolean) : VaultState
}

/** What [CredentialVault.remove] verified. */
sealed interface RemoveResult {
    data object Removed : RemoveResult

    /** [keyRemains] is also true when the cipher cannot tell whether its key is gone. */
    data class Unverified(val fileRemains: Boolean, val keyRemains: Boolean) : RemoveResult
}

enum class SecretProblem {
    BLANK,
    CONTAINS_WHITESPACE,
    TOO_LONG,

    /** The key could not be stored: the Keystore or the file refused. Nothing was stored. */
    STORAGE,
}

/** Thrown when a secret cannot be stored or opened. Its message never contains the secret. */
class VaultException(message: String) : Exception(message)

/**
 * The right to open one stored secret later, for one destination. It holds no secret, and opens nothing once the vault
 * was set again or removed, whatever the new secret looks like.
 */
internal class BoundCredential(
    private val vault: CredentialVault,
    private val revision: Long,
    private val destination: String,
) {
    fun open(destination: String): Secret? = if (destination == this.destination) vault.openAt(revision) else null

    /** As [CredentialVault.use]; [block] runs outside the vault's lock. */
    inline fun <T> use(destination: String, block: (Secret) -> T): T? {
        val secret = open(destination) ?: return null
        try {
            return block(secret)
        } finally {
            secret.wipe()
        }
    }

    override fun toString(): String = "BoundCredential(<redacted>)"
}

/**
 * One user-entered credential (an AI provider key, or an optional search/places token), sealed with [cipher] in
 * [storage]. The secret is decrypted only inside [use], for one request. The masked tail is sealed separately so the
 * settings screen can show it without opening the key itself.
 *
 * File format: 1 version byte, 2-byte length of the sealed tail, sealed tail, sealed secret.
 */
class CredentialVault(private val storage: SecretStorage, private val cipher: SecretCipher) {
    private val mutable = MutableStateFlow(load())
    val state: StateFlow<VaultState> = mutable.asStateFlow()

    val isConfigured: Boolean get() = state.value is VaultState.Configured

    /** Counts what was stored and removed, so that a [BoundCredential] never opens a later secret. */
    private var revision = 0L

    /** Sets or replaces the secret. Returns the problem when the text cannot be a key; nothing is stored then. */
    @Synchronized
    fun set(text: CharSequence): SecretProblem? {
        val trimmed = text.toString().trim()
        problem(trimmed)?.let { return it }
        val bytes = trimmed.toByteArray(Charsets.UTF_8)
        val tail = maskOf(trimmed).toByteArray(Charsets.UTF_8)
        try {
            val sealedTail = cipher.encrypt(tail)
            val sealedKey = cipher.encrypt(bytes)
            val out = ByteBuffer.allocate(3 + sealedTail.size + sealedKey.size)
            out.put(FORMAT).putShort(sealedTail.size.toShort()).put(sealedTail).put(sealedKey)
            revision++ // Also if the write fails: what is stored then is not certain.
            storage.write(out.array())
        } catch (e: Exception) {
            throw VaultException("could not store the credential (${e.javaClass.simpleName})")
        } finally {
            bytes.fill(0)
        }
        removed = false
        mutable.value = VaultState.Configured(maskOf(trimmed))
        return null
    }

    /**
     * Removes the secret and **verifies** it ([erase]). Anything not confirmed gone is [RemoveResult.Unverified] and the
     * state says so; the secret is not used again in this process either way.
     */
    @Synchronized
    fun remove(): RemoveResult {
        revision++
        removed = true
        return erase(storage, cipher).also {
            mutable.value = when (it) {
                RemoveResult.Removed -> VaultState.Empty
                is RemoveResult.Unverified -> VaultState.RemovalUnverified(it.fileRemains, it.keyRemains)
            }
        }
    }

    /** Set by [remove]; cleared by [set]. A removed secret is never opened again, verified or not. */
    @Volatile
    private var removed = false

    /**
     * Opens the secret for [block] and wipes the decrypted buffer afterwards. Null when nothing usable is stored.
     */
    inline fun <T> use(block: (Secret) -> T): T? {
        val secret = open() ?: return null
        try {
            return block(secret)
        } finally {
            secret.wipe()
        }
    }

    /** Ties the secret stored now to [destination] without opening it. */
    @Synchronized
    internal fun bind(destination: String) = BoundCredential(this, revision, destination)

    /** Checks and opens under the lock of [set] and [remove], so the secret cannot be replaced in between. */
    @Synchronized
    internal fun openAt(bound: Long): Secret? = if (bound == revision) open() else null

    @PublishedApi
    @Synchronized
    internal fun open(): Secret? {
        if (removed) return null
        val raw = storage.read() ?: return null
        val parts = split(raw) ?: return unreadable()
        val plain = try {
            cipher.decrypt(parts.second)
        } catch (e: Exception) {
            return unreadable()
        }
        try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            val chars: CharBuffer = try {
                decoder.decode(ByteBuffer.wrap(plain))
            } catch (e: Exception) {
                return unreadable()
            }
            val out = CharArray(chars.remaining())
            chars.get(out)
            chars.clear()
            while (chars.hasRemaining()) chars.put('\u0000')
            return Secret(out)
        } finally {
            plain.fill(0)
        }
    }

    override fun toString(): String = "CredentialVault(state=${state.value.javaClass.simpleName})"

    private fun unreadable(): Secret? {
        mutable.value = VaultState.Unreadable
        return null
    }

    private fun load(): VaultState {
        val raw = storage.read() ?: return VaultState.Empty
        if (raw.size == 1 && raw[0] == TOMBSTONE) return VaultState.Empty
        val parts = split(raw) ?: return VaultState.Unreadable
        return try {
            VaultState.Configured(String(cipher.decrypt(parts.first), Charsets.UTF_8))
        } catch (e: Exception) {
            VaultState.Unreadable
        }
    }

    private fun split(raw: ByteArray): Pair<ByteArray, ByteArray>? {
        if (raw.size < 3 || raw[0] != FORMAT) return null
        val buf = ByteBuffer.wrap(raw)
        buf.get()
        val tailLen = buf.short.toInt() and 0xFFFF
        if (tailLen <= 0 || 3 + tailLen >= raw.size) return null
        val tail = ByteArray(tailLen).also { buf.get(it) }
        val key = ByteArray(buf.remaining()).also { buf.get(it) }
        return tail to key
    }

    companion object {
        const val MAX_LENGTH: Int = 512
        private const val FORMAT: Byte = 1

        /** What a removed vault's file holds if deleting it failed: no key material. */
        private const val TOMBSTONE: Byte = 0

        /**
         * Destroys the wrapping key, overwrites the file with a marker that holds no key material, deletes it, then checks
         * that the file is gone and the key no longer exists. Every step runs even if one fails, and none opens the secret.
         */
        internal fun erase(storage: SecretStorage, cipher: SecretCipher): RemoveResult {
            runCatching { cipher.destroyKey() }
            runCatching { storage.write(byteArrayOf(TOMBSTONE)) }
            runCatching { storage.delete() }
            val fileRemains = runCatching { storage.read() != null }.getOrDefault(true)
            val keyRemains = runCatching { cipher.keyExists() != false }.getOrDefault(true)
            return if (fileRemains || keyRemains) RemoveResult.Unverified(fileRemains, keyRemains) else RemoveResult.Removed
        }

        fun problem(text: String): SecretProblem? = when {
            text.isEmpty() -> SecretProblem.BLANK
            text.length > MAX_LENGTH -> SecretProblem.TOO_LONG
            text.any { it.isWhitespace() || it.isISOControl() } -> SecretProblem.CONTAINS_WHITESPACE
            else -> null
        }

        /** At most the last four characters, and never more than a quarter of the secret. */
        fun maskOf(secret: String): String {
            val shown = minOf(4, secret.length / 4)
            return "\u2022\u2022\u2022\u2022" + secret.takeLast(shown)
        }
    }
}
