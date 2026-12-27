// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.secure

import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.time.Duration
import java.time.Instant

/**
 * Makes a self-signed certificate for receivers that accept the owner's own: a fresh RSA-2048 key and an X.509 v3
 * certificate over it, in the PEM form [IdentityImporter] reads. No production car is known to accept one.
 *
 * It says nothing about who made it and claims to be nobody: the subject is fixed ([SUBJECT]) and there is deliberately no
 * way to choose it, so this cannot be used to pose as Google, a car maker or anyone else.
 */
object SelfMadeIdentity {
    /** The certificate's common name, its subject and issuer. */
    const val SUBJECT: String = "Self-made phone certificate"

    val LIFETIME: Duration = Duration.ofDays(3_650)

    /** Both parts as PEM. The receiver owns [privateKeyPem] and wipes it once it is stored. */
    class Made(val certificatePem: ByteArray, val privateKeyPem: ByteArray) {
        override fun toString(): String = "SelfMadeIdentity.Made(key=<redacted>)"
    }

    /** Takes a moment (an RSA key is searched for): call off the main thread. [now] is when it becomes valid, less a day. */
    fun make(now: Instant): Made {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val algorithm = Der.seq(Der.oid("1.2.840.113549.1.1.11"), Der.NULL) // sha256WithRSAEncryption
        val name = Der.seq(Der.set(Der.seq(Der.oid("2.5.4.3"), Der.utf8(SUBJECT))))
        val tbs = Der.seq(
            Der.explicit(0, Der.integer(BigInteger.valueOf(2))), // v3
            Der.integer(BigInteger(127, SecureRandom()).add(BigInteger.ONE)),
            algorithm,
            name,
            // A receiver's clock may be behind this phone's.
            Der.seq(Der.time(now.minus(Duration.ofDays(1))), Der.time(now.plus(LIFETIME))),
            name,
            pair.public.encoded, // SubjectPublicKeyInfo, already DER
            Der.explicit(
                3,
                Der.seq(
                    extension("2.5.29.19", Der.seq()), // basic constraints: not a CA
                    // Key usage: digital signature and key encipherment, what a TLS 1.2 server with an RSA key does.
                    extension("2.5.29.15", Der.bitString(byteArrayOf(0xA0.toByte()), unused = 5)),
                ),
            ),
        )
        val signature = Signature.getInstance("SHA256withRSA").run {
            initSign(pair.private)
            update(tbs)
            sign()
        }
        val key = pair.private.encoded
        try {
            return Made(
                Pem.encode(Pem.LABEL_CERTIFICATE, Der.seq(tbs, algorithm, Der.bitString(signature))),
                Pem.encode(Pem.LABEL_PKCS8_KEY, key),
            )
        } finally {
            key.fill(0)
        }
    }

    private fun extension(oid: String, value: ByteArray): ByteArray = Der.seq(Der.oid(oid), Der.TRUE, Der.octetString(value))
}
