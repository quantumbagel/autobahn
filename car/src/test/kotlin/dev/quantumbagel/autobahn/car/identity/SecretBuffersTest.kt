// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.identity

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.ByteBuffer

/**
 * Security review N6: the passphrase conversions use one pre-sized working buffer each (no grown copies), and a
 * damaged payload is refused with the vault's own error after the copies made from it are wiped.
 */
class SecretBuffersTest {
    @Test
    fun conversionsRoundTripEveryWidthOfCharacterAndTheEmptyPassphrase() {
        // ASCII, two-byte, three-byte and a surrogate pair (four bytes in UTF-8): the worst cases for buffer sizing.
        val pass = "pa\u00df \u20ac \uD83D\uDE97".toCharArray()
        val bytes = Secrets.utf8(pass)
        assertArrayEquals(String(pass).toByteArray(Charsets.UTF_8), bytes)
        assertArrayEquals(pass, Secrets.chars(bytes))
        assertEquals(0, Secrets.utf8(CharArray(0)).size)
        assertEquals(0, Secrets.chars(ByteArray(0)).size)
        val long = CharArray(10_000) { '\u20ac' }
        assertArrayEquals(long, Secrets.chars(Secrets.utf8(long)))
    }

    @Test
    fun aPassphraseThatIsNotUtf8IsRefusedAsDamaged() {
        val payload = payload(kind = 1, a = byteArrayOf(1, 2, 3), b = byteArrayOf(0xC3.toByte(), 0x28))
        expectDamaged { VaultFormat.material(payload) }
    }

    @Test
    fun aBadSecondLengthIsRefusedAsDamaged() {
        val good = payload(kind = 1, a = byteArrayOf(1, 2, 3), b = "x".toByteArray())
        val bad = good.copyOf().also { ByteBuffer.wrap(it).putInt(1 + 4 + 3, 9_999) }
        expectDamaged { VaultFormat.material(bad) }
        val pkcs12 = VaultFormat.material(good) as IdentityMaterial.Pkcs12
        assertArrayEquals(byteArrayOf(1, 2, 3), pkcs12.bytes)
        assertArrayEquals("x".toCharArray(), pkcs12.passphrase)
    }

    private fun payload(kind: Int, a: ByteArray, b: ByteArray): ByteArray =
        ByteBuffer.allocate(1 + 4 + a.size + 4 + b.size).put(kind.toByte()).putInt(a.size).put(a).putInt(b.size).put(b)
            .array()

    private fun expectDamaged(block: () -> Unit) {
        try {
            block()
            fail("accepted a damaged payload")
        } catch (e: VaultFormat.Damaged) {
            assertTrue(e.message!!.isNotBlank())
        }
    }
}
