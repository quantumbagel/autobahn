// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.testing

import dev.quantumbagel.autobahn.link.secure.Der
import dev.quantumbagel.autobahn.link.secure.IdentityImporter
import dev.quantumbagel.autobahn.link.secure.Pem
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Marks APIs that create throwaway, self-signed identities. Using one needs an explicit `@OptIn(TestingOnly::class)`,
 * so production code cannot pick one by accident; no production path in Autobahn generates or falls back to one.
 *
 * This file lives in `:headunit-sim`, which the app only uses from debug builds, so a release build cannot contain it.
 * It keeps the package name it had in `:link` so existing tests keep their imports. `:link`'s own tests carry a copy
 * under `link/src/test` (a test in `:headunit-sim` fails when the two differ).
 */
@RequiresOptIn(
    message = "Throwaway identities are for tests and the simulator only. A car will never accept one.",
    level = RequiresOptIn.Level.ERROR,
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY)
annotation class TestingOnly

/**
 * Generates a throwaway identity at run time: a fresh key pair and a certificate built with a small DER encoder (no
 * public JDK or Android API builds certificates). Nothing is written to disk; the results live in memory only.
 */
@TestingOnly
object ThrowawayIdentity {
    const val DEFAULT_NAME: String = "Autobahn throwaway test identity (not for cars)"

    enum class KeyKind { EC_P256, RSA_2048, RSA_1024 }

    /** A certificate and its key, with helpers that produce the formats the real import path reads. */
    class Generated(val certificate: X509Certificate, val privateKey: PrivateKey) {
        fun certificatePem(): ByteArray = Pem.encode(Pem.LABEL_CERTIFICATE, certificate.encoded)

        fun privateKeyPem(): ByteArray = Pem.encode(Pem.LABEL_PKCS8_KEY, privateKey.encoded)

        /** A PKCS#12 file holding this key with [chain] (this certificate first by default). */
        fun pkcs12(passphrase: CharArray, chain: List<X509Certificate> = listOf(certificate)): ByteArray {
            val store = KeyStore.getInstance("PKCS12")
            store.load(null, null)
            store.setKeyEntry("identity", privateKey, passphrase, chain.toTypedArray())
            return ByteArrayOutputStream().also { store.store(it, passphrase) }.toByteArray()
        }

        override fun toString(): String =
            "ThrowawayIdentity.Generated(${certificate.subjectX500Principal.name}, key=<redacted>)"
    }

    /**
     * @param issuer signs the certificate when given (for chains); otherwise it is self-signed.
     * @param version 1 or 3. Version 1 is offered because our notes say real projection certificates are v1.
     */
    fun generate(
        commonName: String = DEFAULT_NAME,
        keyKind: KeyKind = KeyKind.EC_P256,
        notBefore: Instant = Instant.now().minus(1, ChronoUnit.HOURS),
        notAfter: Instant = Instant.now().plus(365, ChronoUnit.DAYS),
        version: Int = 3,
        issuer: Generated? = null,
    ): Generated {
        require(version == 1 || version == 3) { "version must be 1 or 3" }
        val pair = when (keyKind) {
            KeyKind.EC_P256 -> KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
            KeyKind.RSA_2048 -> KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
            KeyKind.RSA_1024 -> KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }
        }.generateKeyPair()
        val signerKey = issuer?.privateKey ?: pair.private
        val issuerName = issuer?.certificate?.subjectX500Principal?.encoded ?: name(commonName)
        val der = certificate(version, issuerName, name(commonName), notBefore, notAfter, pair.public, signerKey)
        return Generated(IdentityImporter.parseCertificate(der), pair.private)
    }

    private fun name(cn: String): ByteArray = Der.seq(
        Der.set(Der.seq(Der.oid(OID_ORGANIZATION), Der.utf8("Autobahn testing"))),
        Der.set(Der.seq(Der.oid(OID_COMMON_NAME), Der.utf8(cn))),
    )

    private fun certificate(
        version: Int,
        issuer: ByteArray,
        subject: ByteArray,
        notBefore: Instant,
        notAfter: Instant,
        publicKey: PublicKey,
        signer: PrivateKey,
    ): ByteArray {
        val (sigAlg, algId) = if (signer.algorithm == "EC") {
            "SHA256withECDSA" to Der.seq(Der.oid(OID_ECDSA_SHA256))
        } else {
            "SHA256withRSA" to Der.seq(Der.oid(OID_RSA_SHA256), Der.NULL)
        }
        val serial = BigInteger(63, SecureRandom()).add(BigInteger.ONE)
        val parts = ArrayList<ByteArray>()
        if (version == 3) parts += Der.explicit(0, Der.integer(BigInteger.valueOf(2)))
        parts += Der.integer(serial)
        parts += algId
        parts += issuer
        parts += Der.seq(Der.time(notBefore), Der.time(notAfter))
        parts += subject
        parts += publicKey.encoded // SubjectPublicKeyInfo, already DER
        val tbs = Der.seq(*parts.toTypedArray())
        val signature = Signature.getInstance(sigAlg).run {
            initSign(signer)
            update(tbs)
            sign()
        }
        return Der.seq(tbs, algId, Der.bitString(signature))
    }

    private const val OID_COMMON_NAME = "2.5.4.3"
    private const val OID_ORGANIZATION = "2.5.4.10"
    private const val OID_RSA_SHA256 = "1.2.840.113549.1.1.11"
    private const val OID_ECDSA_SHA256 = "1.2.840.10045.4.3.2"
}
