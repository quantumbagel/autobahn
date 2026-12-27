// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.usb

import dev.quantumbagel.autobahn.link.transport.StreamTransport
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** One `read(2)` on the accessory descriptor: bytes read (0 for a zero-length packet), or an IOException carrying the errno. */
fun interface DescriptorRead {
    @Throws(IOException::class)
    fun read(buffer: ByteArray, offset: Int, length: Int): Int
}

/** One `write(2)` on the accessory descriptor: bytes written, or an IOException carrying the errno. */
fun interface DescriptorWrite {
    @Throws(IOException::class)
    fun write(buffer: ByteArray, offset: Int, length: Int): Int
}

/**
 * The accessory descriptor's input. Android's `FileInputStream` turns a zero-byte `read(2)` into -1 (end of stream),
 * which `StreamTransport` reports as the car going away; on a USB accessory a zero-byte read is a zero-length packet,
 * not a detach (the earlier project skipped them on purpose). This stream retries such a read instead: at once for the
 * first few in a row, then pausing [pauseMillis] between tries so a descriptor that keeps returning nothing does not
 * spin (a session in that state is ended by its keepalive, a real detach by the broadcast or by the errno, EIO or
 * ENODEV, which passes through as the IOException `StreamTransport` classifies). Closing does not touch the descriptor:
 * the `ParcelFileDescriptor`'s close does, and that is what wakes a blocked read.
 */
class AccessoryInput(
    private val read: DescriptorRead,
    private val pause: () -> Unit = { Thread.sleep(PAUSE_MILLIS) },
) : InputStream() {
    @Volatile
    var zeroLengthReads: Long = 0
        private set

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        var inARow = 0
        while (true) {
            val n = read.read(b, off, len)
            if (n != 0) return n
            zeroLengthReads++
            if (++inARow > RETRIES_AT_ONCE) pause()
        }
    }

    companion object {
        const val RETRIES_AT_ONCE: Int = 8
        const val PAUSE_MILLIS: Long = 2
    }
}

/**
 * The accessory descriptor's output: a frame `StreamTransport` hands over in one call is one `write(2)`. Should the
 * descriptor ever write less, the rest is written at once after it (counted in [shortWrites]) rather than dropped.
 * Closing does not touch the descriptor.
 */
class AccessoryOutput(private val write: DescriptorWrite) : OutputStream() {
    @Volatile
    var shortWrites: Long = 0
        private set

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        var done = 0
        while (done < len) {
            val n = write.write(b, off + done, len - done)
            if (n <= 0) throw IOException("write wrote $n of ${len - done} bytes")
            if (done == 0 && n < len) shortWrites++
            done += n
        }
    }
}

/** The accessory as `:link`'s transport, over descriptor calls (tests pass fakes; [UsbAccessoryPort.wrap] the real fd). */
object AccessoryStreams {
    /** 16 KiB: a multiple of the USB packet size and never smaller than a frame (a short request would cut a transfer). */
    const val READ_SIZE: Int = 16 * 1024

    fun transport(read: DescriptorRead, write: DescriptorWrite, onClose: () -> Unit): StreamTransport =
        StreamTransport(AccessoryInput(read), AccessoryOutput(write), onClose = onClose, readSize = READ_SIZE)
}
