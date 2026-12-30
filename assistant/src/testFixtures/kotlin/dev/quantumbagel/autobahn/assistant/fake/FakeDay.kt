// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.fake

import dev.quantumbagel.autobahn.assistant.day.ClockAnswer
import dev.quantumbagel.autobahn.assistant.day.ClockApp
import dev.quantumbagel.autobahn.assistant.day.DayDevice
import dev.quantumbagel.autobahn.assistant.day.Wakeups
import dev.quantumbagel.autobahn.vehicle.automation.StoreFiles
import java.io.IOException
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.time.ZoneId
import java.time.ZoneOffset

/** Files in memory. With [full] the disk takes nothing more, at the step where a real one runs out. */
class MemoryFiles : StoreFiles {
    val all = LinkedHashMap<String, ByteArray>()
    var full = false

    override fun exists(path: Path) = path.toString() in all
    override fun read(path: Path) = all[path.toString()] ?: throw NoSuchFileException(path.toString())
    override fun createDirectories(dir: Path) = Unit
    override fun writeSynced(path: Path, bytes: ByteArray) {
        all[path.toString()] = if (full) bytes.copyOf(bytes.size / 2) else bytes
        if (full) throw IOException("No space left on device")
    }

    override fun rename(from: Path, to: Path) {
        all[to.toString()] = all.remove(from.toString()) ?: throw NoSuchFileException(from.toString())
    }

    override fun delete(path: Path) {
        all.remove(path.toString())
    }
}

/** The phone around the timers, reminders and lists: its alarm, its clock app, its clocks and its share sheet. */
class FakeDayPhone : DayDevice, Wakeups, ClockApp {
    /** When it would wake the app. */
    var wakesAtMs: Long? = null

    /** How far the wall clock was set away from the one that nobody can set. */
    var clockOffMs = 0L
    var zone: ZoneId = ZoneOffset.UTC
    var boot = "boot-1"
    var clockAnswer: ClockAnswer = ClockAnswer.Set
    val alarms = ArrayList<Triple<Int, Int, List<Int>>>()
    val shared = ArrayList<String>()
    var trouble: String? = null
    var canShare = true
    override var inCar = false
    override var onCar = false

    override fun set(atMs: Long?) {
        wakesAtMs = atMs
    }

    override fun trouble(): String? = trouble

    override suspend fun share(title: String, text: String): Boolean = canShare.also { if (it) shared += text }

    override suspend fun alarm(hour: Int, minute: Int, days: List<Int>): ClockAnswer {
        if (clockAnswer !is ClockAnswer.No) alarms += Triple(hour, minute, days)
        return clockAnswer
    }
}
