// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * A touchscreen of the companion's own for one pane's display, used while the phone sleeps: Android then drops every
 * injected touch, but passes on those of an input device that belongs to a display that is on. It is a multi-touch HID
 * device made through `/dev/uhid`, which the shell user may use, tied to that display by its [port]. Nothing of it stays:
 * the kernel removes it when it is closed or the companion ends.
 *
 * Thread-safe: the pane's input lane calls [send], the monitor the rest. What became of a touch can't be seen here, unlike with an injected one.
 */
internal class PaneTouchscreen(private val port: String, private val devices: Devices) : AutoCloseable {
    /** The kernel's side and Android's: [Platform]. */
    interface Devices {
        /** Opens `/dev/uhid`. Every write to it is one message. */
        fun open(): Device

        /** Ties the input device at [port] to the display with [displayUniqueId], or nothing any more. */
        fun tie(port: String, displayUniqueId: String?)
    }

    interface Device : AutoCloseable {
        fun write(message: ByteArray)
    }

    private var device: Device? = null
    private var serial = 0

    /** Begins to be a touchscreen of the display with [displayUniqueId]. Android needs a few tenths of a second to notice. */
    @Synchronized
    fun start(displayUniqueId: String) {
        devices.tie(port, displayUniqueId)
        device = made()
    }

    private fun made(): Device = devices.open().also { it.write(create("Autobahn window ${++serial}", port)) }

    /** [t] in a display of [width] x [height] pixels. False when there is no device for it. */
    @Synchronized
    fun send(t: TouchIn, width: Int, height: Int): Boolean {
        val to = device ?: return false
        if (t.masked == TouchIn.CANCEL) {
            // A finger can only be lifted here, which would be a press. A device that goes away cancels its fingers.
            to.close()
            device = made()
            return true
        }
        to.write(report(t, width, height))
        return true
    }

    @Synchronized
    override fun close() {
        device?.close()
        device = null
        devices.tie(port, null)
    }

    companion object {
        const val FINGERS = 10

        /** The range of both axes, whatever size the display has. */
        const val RANGE = 32_767
        private const val REPORT = 1
        private const val POINTER_UP = 6

        // linux/uhid.h
        private const val UHID_CREATE2 = 11
        private const val UHID_INPUT2 = 12

        /** On no bus of its own, so that touching it doesn't wake the phone as a plugged-in one would. */
        private const val BUS_VIRTUAL = 6

        internal fun create(name: String, port: String): ByteArray {
            val about = description()
            val b = ByteBuffer.allocate(4 + 128 + 64 + 64 + 2 + 2 + 4 * 4 + 4096).order(ByteOrder.nativeOrder())
            b.putInt(UHID_CREATE2)
            for ((text, room) in listOf(name to 128, port to 64, "" to 64)) b.put(text.toByteArray().copyOf(room - 1)).put(0)
            b.putShort(about.size.toShort()).putShort(BUS_VIRTUAL.toShort())
            repeat(4) { b.putInt(0) } // Vendor, product, version, country: none.
            return b.put(about).array()
        }

        /** Each finger that is or was on the display, with whether it still is; then how many those are. */
        internal fun report(t: TouchIn, width: Int, height: Int): ByteArray {
            val lifted = if (t.masked == TouchIn.UP) 0 else if (t.masked == POINTER_UP) t.action shr 8 and 0xff else -1
            val shown = minOf(t.ids.size, FINGERS)
            val data = ByteBuffer.allocate(1 + FINGERS * 6 + 1).order(ByteOrder.LITTLE_ENDIAN).put(REPORT.toByte())
            for (i in 0 until shown) {
                data.put(if (i == lifted) 0 else 1).put(t.ids[i].toByte())
                data.putShort(onAxis(t.coords[i * 4], width)).putShort(onAxis(t.coords[i * 4 + 1], height))
            }
            data.put(data.capacity() - 1, shown.toByte())
            return ByteBuffer.allocate(4 + 2 + data.capacity()).order(ByteOrder.nativeOrder())
                .putInt(UHID_INPUT2).putShort(data.capacity().toShort()).put(data.array()).array()
        }

        private fun onAxis(at: Float, size: Int): Short =
            (at.coerceIn(0f, size - 1f) * RANGE / (size - 1).coerceAtLeast(1)).toInt().toShort()

        /** The HID report descriptor: a touchscreen, for each finger whether it touches, its number, x and y, and the count of them. */
        private fun description(): ByteArray {
            val finger = intArrayOf(
                0x05, 0x0d, 0x09, 0x22, 0xa1, 0x02, // Digitizers, a finger
                0x09, 0x42, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x01, 0x81, 0x02, 0x95, 0x07, 0x81, 0x03, // touching: 1 bit, 7 unused
                0x09, 0x51, 0x25, 0x7f, 0x75, 0x08, 0x95, 0x01, 0x81, 0x02, // its number
                0x05, 0x01, 0x26, RANGE and 0xff, RANGE shr 8, 0x75, 0x10, 0x09, 0x30, 0x81, 0x02, 0x09, 0x31, 0x81, 0x02, // x, y
                0xc0,
            )
            val all = intArrayOf(0x05, 0x0d, 0x09, 0x04, 0xa1, 0x01, 0x85, REPORT) + // Digitizers, a touchscreen
                    (0 until FINGERS).flatMap { finger.asList() } +
                    intArrayOf(0x05, 0x0d, 0x09, 0x54, 0x25, 0x7f, 0x75, 0x08, 0x95, 0x01, 0x81, 0x02, 0xc0) // how many
            return ByteArray(all.size) { all[it].toByte() }
        }
    }
}
