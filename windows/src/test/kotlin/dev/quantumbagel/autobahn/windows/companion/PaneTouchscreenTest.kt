// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The kernel takes whatever bytes it is given, so what they say is checked here. */
class PaneTouchscreenTest {
    private val log = ArrayList<String>()
    private val written = ArrayList<ByteArray>()
    private val screen = PaneTouchscreen("pane-1", object : PaneTouchscreen.Devices {
        private var made = 0

        override fun open(): PaneTouchscreen.Device {
            val number = ++made
            return object : PaneTouchscreen.Device {
                override fun write(message: ByteArray) {
                    written += message
                }

                override fun close() {
                    log += "device $number gone"
                }
            }
        }

        override fun tie(port: String, displayUniqueId: String?) {
            log += "$port to $displayUniqueId"
        }
    })

    private fun touch(action: Int, vararg fingers: Triple<Int, Float, Float>) = TouchIn(
        action, 0, 0, fingers.map { it.first }.toIntArray(), fingers.flatMap { listOf(it.second, it.third, 1f, 0f) }.toFloatArray(),
    )

    /** A report as "finger number: touching x y" and how many there are, x and y back in the display's pixels. */
    private fun last(): String {
        val b = ByteBuffer.wrap(written.last()).order(ByteOrder.nativeOrder())
        assertEquals("UHID_INPUT2", 12, b.int)
        assertEquals("all of the report", b.short.toInt(), b.remaining())
        b.order(ByteOrder.LITTLE_ENDIAN).get()
        val count = written.last().last().toInt()
        fun at(size: Int) = Math.round(b.short * (size - 1f) / PaneTouchscreen.RANGE)
        return (0 until count).joinToString(postfix = " ($count)") { "${if (b.get().toInt() == 1) "down" else "up"} ${b.get()} ${at(1000)} ${at(500)}" }
    }

    @Test
    fun fingersArriveWhereTheyAreAndLiftOneByOne() {
        assertFalse("not before it is a display's", screen.send(touch(0, Triple(0, 1f, 1f)), 1000, 500))
        screen.start("virtual:x")
        assertEquals("tied before Android sees it", listOf("pane-1 to virtual:x"), log)
        assertEquals("UHID_CREATE2", 11, ByteBuffer.wrap(written.single()).order(ByteOrder.nativeOrder()).int)

        val a = Triple(3, 0f, 499f)
        val b = Triple(4, 999f, 250f)
        assertTrue(screen.send(touch(0, a), 1000, 500))
        assertEquals("down 3 0 499 (1)", last())
        screen.send(touch(5 or (1 shl 8), a, b), 1000, 500)
        assertEquals("down 3 0 499, down 4 999 250 (2)", last())
        screen.send(touch(6, a, b), 1000, 500)
        assertEquals("up 3 0 499, down 4 999 250 (2)", last())
        screen.send(touch(1, b.copy(second = 5_000f)), 1000, 500)
        assertEquals("never outside its display", "up 4 999 250 (1)", last())
    }

    /** Lifting it would be a press the person didn't make: the gate closed, or the window changed under the finger. */
    @Test
    fun aCancelledFingerIsNotLifted() {
        screen.start("virtual:x")
        screen.send(touch(0, Triple(0, 10f, 10f)), 1000, 500)
        val before = written.size
        screen.send(touch(3, Triple(0, 10f, 10f)), 1000, 500)
        assertEquals("the device goes, and its fingers with it", "device 1 gone", log.last())
        assertEquals("a new one, and no report", before + 1, written.size)
        assertEquals(11, ByteBuffer.wrap(written.last()).order(ByteOrder.nativeOrder()).int)
        screen.close()
        assertEquals(listOf("device 2 gone", "pane-1 to null"), log.takeLast(2))
        assertFalse(screen.send(touch(0, Triple(0, 1f, 1f)), 1000, 500))
    }
}
