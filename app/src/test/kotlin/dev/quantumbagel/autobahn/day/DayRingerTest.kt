// SPDX-License-Identifier: GPL-3.0-or-later
@file:OptIn(ExperimentalCoroutinesApi::class)

package dev.quantumbagel.autobahn.day

import dev.quantumbagel.autobahn.assistant.day.Day
import dev.quantumbagel.autobahn.assistant.day.DayBook
import dev.quantumbagel.autobahn.assistant.day.DayEvent
import dev.quantumbagel.autobahn.assistant.day.DayState
import dev.quantumbagel.autobahn.assistant.day.Deadline
import dev.quantumbagel.autobahn.assistant.day.Due
import dev.quantumbagel.autobahn.assistant.day.KeptFile
import dev.quantumbagel.autobahn.assistant.day.ListBook
import dev.quantumbagel.autobahn.assistant.day.Moment
import dev.quantumbagel.autobahn.assistant.fake.MemoryFiles
import dev.quantumbagel.autobahn.banners.Spoken
import dev.quantumbagel.autobahn.banners.TalkActivity
import dev.quantumbagel.autobahn.vehicle.policy.DrivingMonitor
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.policy.inMemoryGearDelivery
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalRegistry
import dev.quantumbagel.autobahn.vehicle.signals.SignalSample
import dev.quantumbagel.autobahn.vehicle.signals.SignalSource
import dev.quantumbagel.autobahn.vehicle.signals.SignalStore
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.time.VehicleClock
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Path
import java.time.ZoneOffset

/** What is due, from the moment it is to somebody's answer, on the phone and in the car. */
class DayRingerTest {
    private class Rig(private val test: TestScope, var inCar: Boolean) {
        private val files = MemoryFiles()
        private val moment = { Moment(1_000_000 + test.currentTime, test.currentTime, "boot", ZoneOffset.UTC) }
        val day = Day(
            DayBook(KeptFile(Path.of("time"), DayState.serializer(), DayState(), files), moment, {}),
            ListBook(KeptFile(Path.of("lists"), kotlinx.serialization.builtins.ListSerializer(dev.quantumbagel.autobahn.assistant.day.DayList.serializer()), emptyList(), files)) { 0 },
            moment,
        )
        val said = ArrayList<String>()
        var end = Spoken.DONE
        val talk = MutableStateFlow(TalkActivity.NONE)
        val calls = MutableStateFlow(false)
        var tones = 0
        var toning = false
        var noted = emptyList<String>()
        var sounding = false
        val left = ArrayList<String>()
        val io = StandardTestDispatcher(test.testScheduler)
        val ringer = DayRinger(
            test.backgroundScope, io, day,
            say = { text, _ -> end.also { said += text } }, inCar = { inCar }, talk = talk, calls = calls,
            bell = object : Bell {
                override fun start() {
                    tones++
                    toning = true
                }

                override fun stop() {
                    toning = false
                }
            },
            notes = object : DueNotes {
                override fun show(due: List<DueNow>, sounding: Boolean) {
                    noted = due.map { it.words }
                    this@Rig.sounding = sounding
                }

                override fun leave(missed: DueNow) {
                    left += missed.words
                }
            },
            now = { test.currentTime },
        ).also { it.start() }

        fun after(ms: Long) {
            test.advanceTimeBy(ms)
            test.runCurrent()
        }

        /** As Android's alarm does at its time. */
        fun wake() {
            ringer.tell(day.book.due())
            test.runCurrent()
        }
    }

    @Test
    fun `a timer rings on the phone until it is stopped, wherever that is, or for two minutes`() = runTest {
        val r = Rig(this, inCar = false)
        val (pasta, _) = r.day.book.startTimer(60_000, "pasta")
        r.after(60_000)
        r.wake()
        assertTrue("the phone's tone first", r.toning && r.sounding)
        r.after(5_000)
        assertEquals(listOf("Your pasta timer is done."), r.said)
        r.after(12_000)
        assertEquals("and again", 2, r.said.size)
        // As the assistant does for "stop the timer".
        r.day.book.stopTimers(setOf(pasta.id))
        runCurrent()
        assertTrue(!r.toning && !r.sounding && r.ringer.due.value.isEmpty() && r.noted.isEmpty())
        r.after(60_000)
        assertEquals(2, r.said.size)

        r.day.book.startTimer(60_000, null)
        r.after(60_000)
        r.wake()
        r.after(DayRinger.TIMER_MS + 5_000)
        assertTrue("it stops by itself", r.said.size > 5 && !r.toning && r.ringer.due.value.isEmpty())
        assertEquals("and leaves word of it", listOf("Your 1-minute timer is done."), r.left)
        assertEquals(0, r.day.book.view().timers.size)
    }

    @Test
    fun `in the car it is heard there, a press of Talk hushes it, and the panel has both answers`() = runTest {
        val r = Rig(this, inCar = true)
        val (sam, _) = r.day.book.remind("Call Sam", Due.In(Deadline.after(60_000, r.day.now())))
        val (timer, _) = r.day.book.startTimer(60_000, null)
        r.after(60_000)
        r.wake()
        assertEquals("one after the other", 1, r.said.size)
        r.after(6_000)
        assertEquals(setOf("Reminder: Call Sam.", "Your 1-minute timer is done."), r.said.toSet())
        assertEquals("not from the phone in a pocket", 0, r.tones)
        assertEquals(setOf(sam.id, timer.id), r.ringer.due.value.map { it.id }.toSet())

        r.end = Spoken.STOPPED
        r.after(6_000)
        val heard = r.said.size
        r.after(30_000)
        assertEquals("whoever pressed Talk heard it", heard, r.said.size)
        assertEquals("it can still be answered", 2, r.ringer.due.value.size)
        r.ringer.later(timer.id)
        r.ringer.later(sam.id)
        runCurrent()
        assertTrue(r.ringer.due.value.isEmpty())
        r.end = Spoken.DONE
        r.after(DayRinger.MORE_MS)
        r.wake()
        assertEquals("Your 1-minute timer is done.", r.said.last())
        r.ringer.done(timer.id)
        r.after(DayRinger.LATER_MS - DayRinger.MORE_MS)
        r.wake()
        assertEquals("Reminder: Call Sam.", r.said.last())
        r.ringer.done(sam.id)
        r.after(1_000)
        assertEquals(DayState(nextId = 3), r.day.book.view())
    }

    @Test
    fun `it waits for a call and for Talk, and where nothing can speak the phone still has its tone`() = runTest {
        val r = Rig(this, inCar = false)
        r.calls.value = true
        r.day.book.startTimer(60_000, null)
        r.after(60_000)
        r.wake()
        r.after(60_000)
        assertEquals("not into a call", 0, r.tones)
        r.calls.value = false
        r.after(5_000)
        assertEquals(1, r.said.size)
        r.ringer.done(r.ringer.due.value.single().id)
        r.after(1_000)

        val car = Rig(this, inCar = true)
        car.end = Spoken.NO_VOICE
        car.day.book.startTimer(60_000, null)
        car.after(60_000)
        car.wake()
        assertTrue(car.toning)
    }

    @Test
    fun `a reminder comes when the car parks, or connects, and only if it wasn't so already`() = runTest {
        val r = Rig(this, inCar = true)
        val clock = VehicleClock { currentTime }
        val monitor = DrivingMonitor(SignalStore(SignalRegistry.standard(), clock), clock, gearDelivery = inMemoryGearDelivery())
        fun gear(gear: GearPosition, kmh: Double) {
            monitor.onSample(SignalSample(Signals.GEAR, SignalValue.Gear(gear), SignalSource.headUnit(), currentTime))
            monitor.onSample(SignalSample(Signals.SPEED, SignalValue.Numeric(kmh, SignalUnit.KM_PER_H), SignalSource.headUnit(), currentTime))
        }
        r.day.book.remind("Check the tires", Due.On(DayEvent.GOT_IN))
        val events = DayEvents(r.day.book, monitor, r.io, live = { true }) { r.ringer.tell(it) }
        backgroundScope.launch(r.io) { events.follow() }
        r.after(1_000)
        monitor.onLink(LinkEvent.LinkUp("car-1"))
        gear(GearPosition.PARK, 0.0)
        r.after(1_000)
        assertEquals(listOf("Reminder: Check the tires."), r.said)

        r.day.book.remind("Buy milk", Due.On(DayEvent.PARKED))
        r.day.book.remind("Turn the light off", Due.On(DayEvent.GOT_IN))
        repeat(4) { gear(GearPosition.PARK, 0.0); r.after(500) }
        assertEquals("it stands already", 1, r.said.size)
        repeat(4) { gear(GearPosition.DRIVE, 40.0); r.after(500) }
        repeat(6) { gear(GearPosition.PARK, 0.0); r.after(500) }
        assertEquals("Reminder: Buy milk.", r.said.last())
        r.after(20_000)
        assertEquals("each once", 2, r.said.size)
        monitor.onLink(LinkEvent.LinkUp("car-2"))
        r.after(1_000)
        assertEquals("Reminder: Turn the light off.", r.said.last())
    }
}
