// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.secure

import dev.quantumbagel.autobahn.link.WallClock
import java.io.ByteArrayInputStream
import java.io.IOException
import java.security.KeyFactory
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.UnrecoverableKeyException
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.ECKey
import java.security.interfaces.RSAKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Duration
import java.time.Instant
import javax.security.auth.DestroyFailedException

/** Non-secret facts about an identity, safe to show and log. */
data class IdentityMetadata(
    val subject: String,
    val issuer: String,
    val serialHex: String,
    val notBefore: Instant,
    val notAfter: Instant,
    /** SHA-256 of the leaf certificate's DER encoding, upper-case hex pairs joined by ':'. */
    val sha256Fingerprint: String,
    val keyAlgorithm: String,
    val keyBits: Int,
    val chainLength: Int,
    val selfSigned: Boolean,
)

/** Why an identity could not be used. */
sealed interface IdentityProblem {
    val explanation: String

    data class Malformed(val detail: String) : IdentityProblem {
        override val explanation: String get() = "The file could not be read as a certificate and private key ($detail)."
    }

    data object WrongPassphrase : IdentityProblem {
        override val explanation: String get() = "The passphrase does not open this file."
    }

    data object KeyCertificateMismatch : IdentityProblem {
        override val explanation: String get() = "The private key does not belong to the certificate."
    }

    data class ChainOutOfOrder(val detail: String) : IdentityProblem {
        override val explanation: String get() = "The certificates are not in order from the device certificate up ($detail)."
    }

    data class NotYetValid(val notBefore: Instant) : IdentityProblem {
        override val explanation: String get() = "The certificate is not valid until $notBefore."
    }

    data class Expired(val notAfter: Instant) : IdentityProblem {
        override val explanation: String get() = "The certificate expired on $notAfter."
    }

    /** [file]: the key itself may be fine, only the way it is written in the file is not read; null for any other key. */
    data class UnsupportedAlgorithm(val detail: String, val file: KeyFile? = null) : IdentityProblem {
        override val explanation: String get() = "This kind of key is not supported ($detail)."
    }
}

/** Ways to write a private key in PEM that are not read here, each with its own way out. */
enum class KeyFile {
    /** `RSA PRIVATE KEY` (PKCS#1). */
    RSA,

    /** `EC PRIVATE KEY` (SEC 1). */
    EC,

    /** `ENCRYPTED PRIVATE KEY`, or an older key with its own encryption header. */
    ENCRYPTED,
}

/** A warning that does not stop the identity from being used. */
sealed interface IdentityWarning {
    data class ExpiringSoon(val notAfter: Instant, val remaining: Duration) : IdentityWarning
}

sealed interface IdentityResult {
    data class Ok(val identity: ProjectionIdentity, val warnings: List<IdentityWarning>) : IdentityResult
    data class Rejected(val problem: IdentityProblem) : IdentityResult
}

/**
 * The phone's projection identity: a certificate chain (leaf first) and its private key, supplied by the user at run
 * time. Only [metadata] is public. [toString] never shows key material; [destroy] drops the key and asks the platform
 * to erase it (most JCA key classes cannot be erased in place; the reference is dropped regardless).
 */
class ProjectionIdentity internal constructor(
    chain: List<X509Certificate>,
    privateKey: PrivateKey,
    val metadata: IdentityMetadata,
) {
    private val chainCopy: List<X509Certificate> = chain.toList()

    @Volatile
    private var key: PrivateKey? = privateKey

    val isDestroyed: Boolean get() = key == null

    internal fun chain(): List<X509Certificate> = chainCopy

    internal fun privateKey(): PrivateKey = key ?: throw IllegalStateException("this identity was destroyed")

    /** Drops the private key. Afterwards a session cannot start with this identity. Idempotent. */
    fun destroy() {
        val k = key ?: return
        key = null
        try {
            if (!k.isDestroyed) k.destroy()
        } catch (_: DestroyFailedException) {
            // Most providers' keys cannot be erased in place; the reference is gone either way.
        } catch (_: UnsupportedOperationException) {
        }
    }

    override fun toString(): String =
        "ProjectionIdentity(subject=${metadata.subject}, sha256=${metadata.sha256Fingerprint}, key=<redacted>${if (isDestroyed) ", destroyed" else ""})"
}

/** Reads and validates a user-supplied identity. Nothing here downloads or embeds an identity. */
class IdentityImporter(
    private val clock: WallClock = WallClock.SYSTEM,
    private val expiringSoon: Duration = Duration.ofDays(30),
) {
    /** A certificate chain (leaf first, PEM) and an unencrypted PKCS#8 private key (PEM). The inputs are not modified. */
    fun fromPem(certificatesPem: ByteArray, privateKeyPem: ByteArray): IdentityResult {
        val certBlocks: List<Pem.Block>
        val keyBlocks: List<Pem.Block>
        try {
            certBlocks = Pem.decode(certificatesPem).filter { it.label == Pem.LABEL_CERTIFICATE }
            keyBlocks = Pem.decode(privateKeyPem).filter { it.label.endsWith("PRIVATE KEY") }
        } catch (e: Pem.PemException) {
            return IdentityResult.Rejected(IdentityProblem.Malformed(e.message ?: "bad PEM"))
        }
        try {
            if (certBlocks.isEmpty()) return IdentityResult.Rejected(IdentityProblem.Malformed("no certificate block"))
            val keyBlock = keyBlocks.singleOrNull()
                ?: return IdentityResult.Rejected(IdentityProblem.Malformed("expected exactly one private key block, found ${keyBlocks.size}"))
            when (keyBlock.label) {
                Pem.LABEL_PKCS8_KEY -> Unit
                Pem.LABEL_ENCRYPTED_PKCS8_KEY -> return IdentityResult.Rejected(
                    IdentityProblem.UnsupportedAlgorithm(
                        "encrypted PEM key; import a PKCS#12 file with its passphrase instead", KeyFile.ENCRYPTED,
                    ),
                )

                else -> return IdentityResult.Rejected(
                    IdentityProblem.UnsupportedAlgorithm(
                        "'${keyBlock.label}' is not PKCS#8; convert the key to PKCS#8",
                        when {
                            Pem.saysEncrypted(privateKeyPem) -> KeyFile.ENCRYPTED
                            keyBlock.label == Pem.LABEL_RSA_KEY -> KeyFile.RSA
                            keyBlock.label == Pem.LABEL_EC_KEY -> KeyFile.EC
                            else -> null
                        },
                    ),
                )
            }
            val chain = try {
                certBlocks.map { parseCertificate(it.der) }
            } catch (e: CertificateException) {
                return IdentityResult.Rejected(IdentityProblem.Malformed("certificate: ${e.message}"))
            }
            val key = parsePkcs8(keyBlock.der, chain.first().publicKey.algorithm)
                ?: return IdentityResult.Rejected(IdentityProblem.UnsupportedAlgorithm("private key is neither RSA nor EC, or is damaged"))
            return validate(chain, key)
        } finally {
            certBlocks.forEach { it.zero() }
            keyBlocks.forEach { it.zero() }
        }
    }

    /**
     * A PKCS#12 file with its passphrase, empty for a file without one. The passphrase array is not modified; zero it
     * after the call.
     */
    fun fromPkcs12(bytes: ByteArray, passphrase: CharArray): IdentityResult {
        val result = readPkcs12(bytes, passphrase)
        val refused = (result as? IdentityResult.Rejected)?.problem == IdentityProblem.WrongPassphrase
        // Android's reader refuses an empty password for an AES file. One NUL gives the same keys: HMAC pads with zeros.
        return if (refused && passphrase.isEmpty()) readPkcs12(bytes, charArrayOf('\u0000')) else result
    }

    private fun readPkcs12(bytes: ByteArray, passphrase: CharArray): IdentityResult {
        val store = try {
            KeyStore.getInstance("PKCS12").apply { load(ByteArrayInputStream(bytes), passphrase) }
        } catch (e: IOException) {
            return IdentityResult.Rejected(
                if (looksLikeWrongPassword(e)) IdentityProblem.WrongPassphrase else IdentityProblem.Malformed(
                    "PKCS#12: ${e.message}"
                )
            )
        } catch (e: Exception) {
            return IdentityResult.Rejected(IdentityProblem.Malformed("PKCS#12: ${e.javaClass.simpleName}"))
        }
        val keyAliases = store.aliases().toList().filter { store.isKeyEntry(it) }
        val alias = keyAliases.singleOrNull()
            ?: return IdentityResult.Rejected(IdentityProblem.Malformed("expected exactly one key entry, found ${keyAliases.size}"))
        val key = try {
            store.getKey(alias, passphrase) as? PrivateKey
        } catch (e: UnrecoverableKeyException) {
            return IdentityResult.Rejected(IdentityProblem.WrongPassphrase)
        } catch (e: Exception) {
            return IdentityResult.Rejected(IdentityProblem.UnsupportedAlgorithm(e.javaClass.simpleName))
        } ?: return IdentityResult.Rejected(IdentityProblem.Malformed("the key entry holds no private key"))
        val chain = store.getCertificateChain(alias)?.map { it as? X509Certificate }
        if (chain.isNullOrEmpty() || chain.any { it == null }) {
            return IdentityResult.Rejected(IdentityProblem.Malformed("the key entry has no X.509 certificate chain"))
        }
        return validate(chain.filterNotNull(), key)
    }

    /** The checks both import paths share, in the order a user can act on them. */
    fun validate(chain: List<X509Certificate>, key: PrivateKey): IdentityResult {
        supportProblem(key)?.let { return IdentityResult.Rejected(it) }
        val matching = chain.indexOfFirst { keyMatches(key, it) }
        if (matching < 0) return IdentityResult.Rejected(IdentityProblem.KeyCertificateMismatch)
        if (matching > 0) return IdentityResult.Rejected(IdentityProblem.ChainOutOfOrder("the key's certificate is at position ${matching + 1}, not first"))
        for (i in 0 until chain.size - 1) {
            val child = chain[i]
            val parent = chain[i + 1]
            val signed =
                child.issuerX500Principal == parent.subjectX500Principal && runCatching { child.verify(parent.publicKey) }.isSuccess
            if (!signed) return IdentityResult.Rejected(IdentityProblem.ChainOutOfOrder("certificate ${i + 1} is not issued by certificate ${i + 2}"))
        }
        val now = clock.now()
        for (c in chain) {
            if (now.isBefore(c.notBefore.toInstant())) return IdentityResult.Rejected(IdentityProblem.NotYetValid(c.notBefore.toInstant()))
            if (now.isAfter(c.notAfter.toInstant())) return IdentityResult.Rejected(IdentityProblem.Expired(c.notAfter.toInstant()))
        }
        val earliestEnd = chain.minOf { it.notAfter.toInstant() }
        val remaining = Duration.between(now, earliestEnd)
        val warnings =
            if (remaining <= expiringSoon) listOf(IdentityWarning.ExpiringSoon(earliestEnd, remaining)) else emptyList()
        return IdentityResult.Ok(ProjectionIdentity(chain, key, metadataOf(chain, key)), warnings)
    }

    companion object {
        private val CERTS = CertificateFactory.getInstance("X.509")

        fun parseCertificate(der: ByteArray): X509Certificate =
            CERTS.generateCertificate(ByteArrayInputStream(der)) as X509Certificate

        fun fingerprint(cert: X509Certificate): String =
            MessageDigest.getInstance("SHA-256").digest(cert.encoded)
                .joinToString(":") { "%02X".format(it.toInt() and 0xFF) }

        private fun parsePkcs8(der: ByteArray, preferred: String): PrivateKey? {
            for (alg in listOf(preferred, "RSA", "EC").distinct()) {
                try {
                    return KeyFactory.getInstance(alg).generatePrivate(PKCS8EncodedKeySpec(der))
                } catch (_: Exception) {
                }
            }
            return null
        }

        private fun looksLikeWrongPassword(e: IOException): Boolean {
            val text =
                generateSequence<Throwable>(e) { it.cause }.joinToString(" ") { "${it.javaClass.simpleName} ${it.message}" }
                    .lowercase()
            return "unrecoverablekey" in text || "password" in text || "mac invalid" in text || "badpadding" in text
        }

        private fun supportProblem(key: PrivateKey): IdentityProblem? = when (key.algorithm) {
            "RSA" -> {
                val bits = (key as? RSAKey)?.modulus?.bitLength() ?: 0
                if (bits < 2048) IdentityProblem.UnsupportedAlgorithm("RSA key of $bits bits; at least 2048 needed") else null
            }

            "EC" -> {
                val bits = (key as? ECKey)?.params?.curve?.field?.fieldSize ?: 0
                if (bits !in setOf(
                        256,
                        384,
                        521
                    )
                ) IdentityProblem.UnsupportedAlgorithm("EC curve of $bits bits; P-256, P-384 or P-521 needed") else null
            }

            else -> IdentityProblem.UnsupportedAlgorithm(key.algorithm)
        }

        private fun signatureAlgorithm(key: PrivateKey): String =
            if (key.algorithm == "EC") "SHA256withECDSA" else "SHA256withRSA"

        /** Proves the key and the certificate belong together by signing a random challenge and verifying it. */
        private fun keyMatches(key: PrivateKey, cert: X509Certificate): Boolean {
            if (cert.publicKey.algorithm != key.algorithm) return false
            return try {
                val challenge = ByteArray(32).also { SecureRandom().nextBytes(it) }
                val alg = signatureAlgorithm(key)
                val sig = Signature.getInstance(alg).run {
                    initSign(key)
                    update(challenge)
                    sign()
                }
                Signature.getInstance(alg).run {
                    initVerify(cert.publicKey)
                    update(challenge)
                    verify(sig)
                }
            } catch (_: Exception) {
                false
            }
        }

        private fun metadataOf(chain: List<X509Certificate>, key: PrivateKey): IdentityMetadata {
            val leaf = chain.first()
            val bits = when (key) {
                is RSAKey -> key.modulus.bitLength()
                is ECKey -> key.params.curve.field.fieldSize
                else -> 0
            }
            return IdentityMetadata(
                subject = leaf.subjectX500Principal.name,
                issuer = leaf.issuerX500Principal.name,
                serialHex = leaf.serialNumber.toString(16),
                notBefore = leaf.notBefore.toInstant(),
                notAfter = leaf.notAfter.toInstant(),
                sha256Fingerprint = fingerprint(leaf),
                keyAlgorithm = key.algorithm,
                keyBits = bits,
                chainLength = chain.size,
                selfSigned = leaf.issuerX500Principal == leaf.subjectX500Principal,
            )
        }
    }
}
