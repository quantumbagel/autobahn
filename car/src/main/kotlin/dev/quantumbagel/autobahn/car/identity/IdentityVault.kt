// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.identity

import dev.quantumbagel.autobahn.link.WallClock
import dev.quantumbagel.autobahn.link.secure.IdentityImporter
import dev.quantumbagel.autobahn.link.secure.IdentityProblem
import dev.quantumbagel.autobahn.link.secure.IdentityResult
import dev.quantumbagel.autobahn.link.secure.IdentityWarning
import dev.quantumbagel.autobahn.link.secure.ProjectionIdentity
import dev.quantumbagel.autobahn.link.secure.SelfMadeIdentity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Duration
import java.time.Instant

/** Why a stored identity cannot be used. */
enum class UnreadableReason(val explanation: String) {
    KEY_MISSING("The key protecting your certificate is gone, for example after a restore to another phone. Import it again."),
    DAMAGED("The stored certificate is damaged. Import it again."),
    CANNOT_DECRYPT("The stored certificate couldn't be decrypted. Import it again."),
    NO_LONGER_VALID("The stored certificate no longer passes its checks. Import a new one."),
    STORAGE_ERROR("The stored certificate couldn't be read from this phone's storage."),
    REMOVAL_UNVERIFIED("Couldn't confirm the certificate was removed. Try Remove again."),
}

/** What the vault holds right now. Only non-secret metadata is ever exposed. */
sealed interface IdentityStatus {
    val explanation: String

    data object None : IdentityStatus {
        override val explanation: String get() = "No certificate yet. Import one you're allowed to use."
    }

    data class Ready(val metadata: VaultMetadata, val daysUntilExpiry: Long, val expiringSoon: Boolean) :
        IdentityStatus {
        override val explanation: String
            get() = if (expiringSoon) "Your certificate expires in $daysUntilExpiry days. Replace it soon." else "Certificate ready."
    }

    data class Expired(val metadata: VaultMetadata) : IdentityStatus {
        override val explanation: String get() = "Your certificate expired on ${metadata.notAfter}. Replace it to connect to a car."
    }

    data class NotYetValid(val metadata: VaultMetadata) : IdentityStatus {
        override val explanation: String get() = "Your certificate isn't valid until ${metadata.notBefore}. Check the phone's date."
    }

    data class Unreadable(val reason: UnreadableReason, val metadata: VaultMetadata? = null) : IdentityStatus {
        override val explanation: String get() = reason.explanation
    }
}

sealed interface ImportOutcome {
    /** The identity validated and is now the stored one; [replaced] is what it replaced, if anything. */
    data class Stored(val status: IdentityStatus.Ready, val replaced: VaultMetadata?) : ImportOutcome

    /** It did not validate. Whatever was stored before is untouched. */
    data class Rejected(val problem: IdentityProblem) : ImportOutcome {
        val explanation: String get() = problem.explanation
    }

    /** It validated but could not be stored. Whatever was stored before is untouched. */
    data class StorageFailed(val detail: String) : ImportOutcome
}

data class RemoveOutcome(val fileGone: Boolean, val keyGone: Boolean) {
    val verified: Boolean get() = fileGone && keyGone
}

/** What the link gets when a session starts. */
sealed interface IdentityLookup {
    data object None : IdentityLookup
    data class Expired(val metadata: VaultMetadata) : IdentityLookup
    data class NotYetValid(val metadata: VaultMetadata) : IdentityLookup
    data class Unreadable(val reason: UnreadableReason) : IdentityLookup

    /** Usable. The receiver owns [identity] and calls `destroy()` when the session is over. */
    class Ok(val identity: ProjectionIdentity, val metadata: VaultMetadata, val expiringSoon: Boolean) :
        IdentityLookup {
        override fun toString(): String = "Ok(${metadata.sha256Fingerprint}, expiringSoon=$expiringSoon)"
    }
}

/** Asked by the session owner for the identity each time a session starts. */
fun interface ProjectionIdentitySource {
    suspend fun identityForSession(): IdentityLookup
}

/** The vault as a [ProjectionIdentitySource]; decryption runs on [dispatcher]. */
class VaultIdentitySource(
    private val vault: IdentityVault,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ProjectionIdentitySource {
    override suspend fun identityForSession(): IdentityLookup = withContext(dispatcher) { vault.loadForSession() }
}

/**
 * The projection identity's storage and life cycle: import, validate, show, replace, expire, remove.
 *
 * - **Import / replace** validates with `:link`'s [IdentityImporter] first; only a valid identity is sealed and written,
 *   and the write is an atomic replace, so the old identity stays until the new one is stored.
 * - The vault stores the user's original material (PKCS#12 + passphrase, or PEM chain + PKCS#8 key) encrypted, because
 *   `:link` deliberately never hands out the private key; each session re-validates it.
 * - Every array handed in ([IdentityMaterial]) and every decrypted buffer is wiped after use.
 *
 * Blocking: call from a background thread (construction included, it reads the header once).
 */
class IdentityVault(
    private val storage: VaultStorage,
    private val cipher: VaultCipher,
    private val clock: WallClock = WallClock.SYSTEM,
    private val expiringSoon: Duration = Duration.ofDays(30),
) {
    private val importer = IdentityImporter(clock, expiringSoon)
    private val _status = MutableStateFlow<IdentityStatus>(IdentityStatus.None)
    val status: StateFlow<IdentityStatus> = _status.asStateFlow()

    init {
        refresh()
    }

    /** Re-reads the header and judges validity at the current time. Does not decrypt. */
    @Synchronized
    fun refresh(): IdentityStatus {
        val st = computeStatus()
        _status.value = st
        return st
    }

    /** Validates [material] and, if valid, stores it in place of any current identity. Wipes [material]. */
    fun import(material: IdentityMaterial): ImportOutcome = import(material, madeHere = false)

    /**
     * Makes a self-signed certificate ([SelfMadeIdentity]) and stores it like an imported one, in place of any current
     * identity. Its key exists outside the sealed file only while this runs.
     */
    fun create(): ImportOutcome {
        val made = try {
            SelfMadeIdentity.make(clock.now())
        } catch (e: java.security.GeneralSecurityException) {
            return ImportOutcome.StorageFailed(e.javaClass.simpleName)
        }
        return import(IdentityMaterial.Pem(made.certificatePem, made.privateKeyPem), madeHere = true)
    }

    /** The stored device certificate as PEM, without its key, to give to a receiver; null when none can be read. */
    fun publicCertificate(): ByteArray? = (loadForSession() as? IdentityLookup.Ok)?.identity?.let {
        try {
            it.certificatePem()
        } finally {
            it.destroy()
        }
    }

    @Synchronized
    private fun import(material: IdentityMaterial, madeHere: Boolean): ImportOutcome {
        try {
            val result = when (material) {
                is IdentityMaterial.Pkcs12 -> importer.fromPkcs12(material.bytes, material.passphrase)
                is IdentityMaterial.Pem -> importer.fromPem(material.certificates, material.privateKey)
            }
            val ok = when (result) {
                is IdentityResult.Rejected -> return ImportOutcome.Rejected(result.problem)
                is IdentityResult.Ok -> result
            }
            val meta = metadataOf(ok, material).copy(madeHere = madeHere)
            ok.identity.destroy()
            val replaced = when (val before = _status.value) {
                is IdentityStatus.Ready -> before.metadata
                is IdentityStatus.Expired -> before.metadata
                is IdentityStatus.NotYetValid -> before.metadata
                is IdentityStatus.Unreadable -> before.metadata
                IdentityStatus.None -> null
            }
            val payload = VaultFormat.payload(material)
            try {
                val aad = VaultFormat.aad(VaultFormat.header(meta))
                val sealed = cipher.seal(payload, aad)
                storage.writeAtomically(VaultFormat.encode(aad, sealed))
            } catch (e: Exception) {
                return ImportOutcome.StorageFailed(e.javaClass.simpleName)
            } finally {
                payload.fill(0)
            }
            val st = refresh()
            return if (st is IdentityStatus.Ready) ImportOutcome.Stored(st, replaced)
            else ImportOutcome.StorageFailed("stored, but reads back as ${st.javaClass.simpleName}")
        } finally {
            material.wipe()
        }
    }

    /** Same as [import]: atomic, and the current identity stays if the new one is rejected or cannot be stored. */
    fun replace(material: IdentityMaterial): ImportOutcome = import(material)

    /** Deletes the ciphertext and the Keystore key, then checks both are gone. */
    @Synchronized
    fun remove(): RemoveOutcome {
        val fileGone = runCatching { storage.delete() }.getOrDefault(false)
        runCatching { cipher.deleteKey() }
        val keyGone = runCatching { !cipher.keyExists() }.getOrDefault(false)
        val outcome = RemoveOutcome(fileGone, keyGone)
        _status.value =
            if (outcome.verified) IdentityStatus.None else IdentityStatus.Unreadable(UnreadableReason.REMOVAL_UNVERIFIED)
        return outcome
    }

    /** Decrypts and re-validates the stored identity for a session. */
    @Synchronized
    fun loadForSession(): IdentityLookup {
        val st = refresh()
        val meta = when (st) {
            IdentityStatus.None -> return IdentityLookup.None
            is IdentityStatus.Expired -> return IdentityLookup.Expired(st.metadata)
            is IdentityStatus.NotYetValid -> return IdentityLookup.NotYetValid(st.metadata)
            is IdentityStatus.Unreadable -> return IdentityLookup.Unreadable(st.reason)
            is IdentityStatus.Ready -> st.metadata
        }
        val file = try {
            storage.read()
        } catch (e: IOException) {
            return unreadable(UnreadableReason.STORAGE_ERROR, meta)
        } ?: return IdentityLookup.None
        val parsed = try {
            VaultFormat.parse(file)
        } catch (e: VaultFormat.Damaged) {
            return unreadable(UnreadableReason.DAMAGED, null)
        }
        val plain = try {
            cipher.open(parsed.sealed, parsed.aad)
        } catch (e: VaultCipherException) {
            val reason = when (e.kind) {
                VaultCipherException.Kind.KEY_MISSING, VaultCipherException.Kind.KEY_INVALIDATED -> UnreadableReason.KEY_MISSING
                VaultCipherException.Kind.AUTHENTICATION_FAILED -> UnreadableReason.CANNOT_DECRYPT
                VaultCipherException.Kind.UNAVAILABLE -> UnreadableReason.STORAGE_ERROR
            }
            return unreadable(reason, meta)
        }
        val material = try {
            VaultFormat.material(plain)
        } catch (e: VaultFormat.Damaged) {
            return unreadable(UnreadableReason.DAMAGED, meta)
        } finally {
            plain.fill(0)
        }
        val result = try {
            when (material) {
                is IdentityMaterial.Pkcs12 -> importer.fromPkcs12(material.bytes, material.passphrase)
                is IdentityMaterial.Pem -> importer.fromPem(material.certificates, material.privateKey)
            }
        } finally {
            material.wipe()
        }
        return when (result) {
            is IdentityResult.Ok -> IdentityLookup.Ok(
                result.identity,
                meta,
                result.warnings.any { it is IdentityWarning.ExpiringSoon })

            is IdentityResult.Rejected -> when (result.problem) {
                is IdentityProblem.Expired -> {
                    _status.value = IdentityStatus.Expired(meta)
                    IdentityLookup.Expired(meta)
                }

                is IdentityProblem.NotYetValid -> {
                    _status.value = IdentityStatus.NotYetValid(meta)
                    IdentityLookup.NotYetValid(meta)
                }

                else -> unreadable(UnreadableReason.NO_LONGER_VALID, meta)
            }
        }
    }

    private fun unreadable(reason: UnreadableReason, meta: VaultMetadata?): IdentityLookup {
        _status.value = IdentityStatus.Unreadable(reason, meta)
        return IdentityLookup.Unreadable(reason)
    }

    private fun computeStatus(): IdentityStatus {
        val bytes = try {
            storage.read()
        } catch (e: IOException) {
            return IdentityStatus.Unreadable(UnreadableReason.STORAGE_ERROR)
        } ?: return IdentityStatus.None
        val parsed = try {
            VaultFormat.parse(bytes)
        } catch (e: VaultFormat.Damaged) {
            return IdentityStatus.Unreadable(UnreadableReason.DAMAGED)
        }
        val meta = parsed.metadata
        val keyPresent = try {
            cipher.keyExists()
        } catch (e: Exception) {
            return IdentityStatus.Unreadable(UnreadableReason.STORAGE_ERROR, meta)
        }
        if (!keyPresent) return IdentityStatus.Unreadable(UnreadableReason.KEY_MISSING, meta)
        return judge(meta, clock.now())
    }

    private fun judge(meta: VaultMetadata, now: Instant): IdentityStatus {
        if (now.isBefore(meta.notBefore)) return IdentityStatus.NotYetValid(meta)
        if (now.isAfter(meta.notAfter)) return IdentityStatus.Expired(meta)
        val left = Duration.between(now, meta.notAfter)
        return IdentityStatus.Ready(meta, left.toDays(), left <= expiringSoon)
    }

    private fun metadataOf(ok: IdentityResult.Ok, material: IdentityMaterial): VaultMetadata {
        val m = ok.identity.metadata
        // The chain's earliest end, which the importer reports when it is near; otherwise the leaf's.
        val earliest = ok.warnings.filterIsInstance<IdentityWarning.ExpiringSoon>().minOfOrNull { it.notAfter }
        return VaultMetadata(
            subject = m.subject,
            issuer = m.issuer,
            serialHex = m.serialHex,
            notBefore = m.notBefore,
            notAfter = if (earliest != null && earliest.isBefore(m.notAfter)) earliest else m.notAfter,
            sha256Fingerprint = m.sha256Fingerprint,
            keyAlgorithm = m.keyAlgorithm,
            keyBits = m.keyBits,
            chainLength = m.chainLength,
            selfSigned = m.selfSigned,
            format = if (material is IdentityMaterial.Pkcs12) "PKCS#12" else "PEM",
            importedAt = clock.now(),
        )
    }
}
