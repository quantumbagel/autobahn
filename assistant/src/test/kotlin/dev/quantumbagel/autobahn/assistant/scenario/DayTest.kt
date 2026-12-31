// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.scenario

import dev.quantumbagel.autobahn.assistant.day.ClockAnswer
import dev.quantumbagel.autobahn.assistant.day.DayCall
import dev.quantumbagel.autobahn.assistant.day.DayEvent
import dev.quantumbagel.autobahn.assistant.day.SpokenTime
import dev.quantumbagel.autobahn.assistant.day.SpokenWhen
import dev.quantumbagel.autobahn.assistant.fake.AssistantRig
import dev.quantumbagel.autobahn.assistant.fake.MemoryFiles
import dev.quantumbagel.autobahn.assistant.provider.ScriptedProvider
import dev.quantumbagel.autobahn.assistant.session.TurnStatus
import dev.quantumbagel.autobahn.assistant.session.UserInput
import dev.quantumbagel.autobahn.assistant.support.call
import dev.quantumbagel.autobahn.assistant.support.corpus
import dev.quantumbagel.autobahn.assistant.support.exec
import dev.quantumbagel.autobahn.assistant.support.say
import dev.quantumbagel.autobahn.assistant.support.step
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/** Timers, reminders, alarms, lists and notes, mostly without a model, as they work where there is no network. */
class DayTest {
    private var started = LocalDateTime.parse("2026-12-30T14:00")
    private var passed = 0L

    /** A rig at [started] in Berlin. Time goes on with [wait]. */
    private fun TestScope.day(files: MemoryFiles = MemoryFiles(), provider: ScriptedProvider = ScriptedProvider()) = AssistantRig(
        now = { started.atZone(BERLIN).toInstant().toEpochMilli() + passed }, scope = backgroundScope, corpus = corpus(), provider = provider, dayFiles = files,
    ).also {
        it.session.localFirst = true
        it.phoneDay.zone = BERLIN
    }

    private fun wait(minutes: Double) {
        passed += (minutes * 60_000).toLong()
    }

    private suspend fun AssistantRig.hear(words: String) = session.submit(UserInput.Speech(words))

    /** What is told now, in words. */
    private fun AssistantRig.told() = day.book.due().map { (if (it.late) "late " else "") + day.words(it) }

    @Test
    fun severalTimersRunByNameWithoutAModelAndRingOnTime() = runTest {
        for (words in listOf("set a timer for 25 minutes", "start another timer for 25 minutes", "set my timer for 25 minutes", "new timer for 25 minutes")) {
            val plain = day()
            plain.hear(words)
            assertEquals(words, null, plain.day.book.view().timers.single().name)
        }
        val r = day()
        val first = r.hear("Timer for ten minutes.")
        assertEquals("Timer set for 10 minutes.", first.reply)
        val card = first.exec("timer").result.shown!!
        assertEquals("it counts down by itself", r.day.now().wallMs + 600_000, (card.shape as Card.Facts).large.single().endsAtMs)
        assertEquals("Pasta timer set for 8 minutes.", r.hear("Another one for the pasta, eight minutes").reply)
        wait(1.0)
        assertEquals("The pasta timer has 7 minutes left. The 10-minute timer has 9 minutes left.", r.hear("How long left?").reply)
        assertEquals("9 minutes left now on the pasta timer.", r.hear("add two minutes to the pasta timer").reply)

        val which = r.hear("stop the timer")
        assertEquals("two run, so it asks", TurnStatus.CLARIFICATION, which.status)
        assertEquals(listOf("10-minute timer", "Pasta timer"), which.clarification!!.candidates.map { it.label })
        assertEquals("the phone wakes for the first one", r.day.now().wallMs + 9 * 60_000, r.phoneDay.wakesAtMs)
        wait(9.0)
        assertEquals(setOf("Your 10-minute timer is done.", "Your pasta timer is done."), r.told().toSet())
        assertEquals("each only once", emptyList<String>(), r.told())
        r.day.book.stopTimers(setOf(1))
        assertEquals("the one that rings", "The pasta timer is stopped.", r.hear("stop").reply)
        assertEquals("No timer is running.", r.session.submit(UserInput.Pressed(card.action!!)).reply)
        assertEquals(null, r.phoneDay.wakesAtMs)
        assertEquals(0, (r.provider as ScriptedProvider).requests.size)
    }

    @Test
    fun remindersComeAtTheirTimeOrWithTheCarAndTakeAnAnswer() = runTest {
        val r = day()
        assertEquals("I'll remind you at 5:00 PM: Call Sam.", r.hear("Remind me at five to call Sam").reply)
        val bought = r.hear("remind me to buy milk when I park")
        assertEquals("I'll remind you when you park: Buy milk. Your car has to be connected for that.", bought.reply)
        assertEquals("the new one is in sight on its card", listOf("Buy milk", "Call Sam"), (bought.exec("reminder").result.shown!!.shape as Card.Rows).rows.map { it.title })
        assertEquals("I'll remind you every weekday at 8:00 AM: Take my pills.", r.hear("remind me every weekday at eight to take my pills").reply)
        assertEquals("3 reminders. Call Sam, at 5:00 PM. Take my pills, every weekday at 8:00 AM. Buy milk, when you park.", r.hear("What are my reminders?").reply)

        wait(180.0)
        assertEquals(listOf("Reminder: Call Sam."), r.told())
        assertEquals("I'll remind you again at 5:10 PM: Call Sam.", r.hear("Later, in ten minutes").reply)
        wait(10.0)
        assertEquals(listOf("Reminder: Call Sam."), r.told())
        assertEquals("Done: Call Sam.", r.hear("Done.").reply)

        val (milk, event) = r.day.book.waiting().entries.single()
        assertEquals(DayEvent.PARKED, event)
        assertEquals(listOf("Reminder: Buy milk."), r.day.book.came(setOf(milk)).map(r.day::words))
        assertEquals("once", 0, r.day.book.came(setOf(milk)).size)
        wait(170.0)
        assertEquals("eight in the evening isn't what every weekday at eight means", emptyList<String>(), r.told())
        wait(12 * 60.0)
        assertEquals(listOf("Reminder: Take my pills."), r.told())
        wait(24 * 60.0)
        assertEquals("and the next day", listOf("Reminder: Take my pills."), r.told())
        assertEquals("no automation, and nobody was asked", 0, r.engine.rules().size + r.confirmations.asked.size)
    }

    @Test
    fun whatWasMissedIsToldOnceAsLateAndClocksThatChangeDontMoveATimer() = runTest {
        val files = MemoryFiles()
        val before = day(files)
        before.hear("remind me at 3 pm to call Sam")
        before.hear("remind me every day at 4 pm to stretch")
        before.hear("timer for five hours")
        // Off for two days.
        wait(2 * 24 * 60.0)
        val r = day(files).also { it.phoneDay.boot = "boot-2" }
        assertEquals(
            listOf(
                "late You had a reminder on December 30, 2026 at 3:00 PM, while your phone was off: Call Sam.",
                "late Your 5-hour timer ended on December 30, 2026 at 7:00 PM, while your phone was off.",
                "late You had a reminder yesterday at 4:00 PM, while your phone was off: Stretch.",
            ),
            r.told(),
        )
        assertEquals(emptyList<String>(), r.told())

        r.hear("set a timer for one hour")
        r.hear("remind me at 6 pm to leave")
        assertNull("\"set a timer\" names none", r.day.book.view().timers.single().name)
        val real = r.now()
        r.phoneDay.clockOffMs = -30 * 60_000L
        r.told()
        assertEquals("an hour is an hour", r.day.now().wallMs + 3_600_000, r.day.book.view().timers.single().ends.wall(r.day.now()))
        r.phoneDay.clockOffMs = 0
        r.phoneDay.zone = ZoneId.of("America/New_York")
        assertEquals("the reminder is for six o'clock where the person is now", 18, r.day.now().local(r.day.book.view().reminders.last().nextAt(r.day.now())!!).hour)
        assertEquals(real, r.now())
    }

    @Test
    fun aRepeatingReminderKeepsItsTimeWhenTheClocksChangeAndComesOnceADay() = runTest {
        started = LocalDateTime.parse("2027-03-27T12:00")
        val r = day()
        r.hear("remind me every day at 2:30 am to check the oven")
        // The clocks skip from two to three on the 28th.
        assertEquals("2027-03-28T03:30", r.day.now().local(r.phoneDay.wakesAtMs!!).toString())
        val next = ArrayList<String>()
        repeat(2) {
            passed = r.phoneDay.wakesAtMs!! - started.atZone(BERLIN).toInstant().toEpochMilli()
            assertEquals(1, r.told().size)
            next += r.day.now().local(r.phoneDay.wakesAtMs!!).toString()
        }
        assertEquals(listOf("2027-03-29T02:30", "2027-03-30T02:30"), next)

        // Half past two comes twice on the last Sunday of October.
        started = LocalDateTime.parse("2027-10-31T00:30")
        passed = 0
        val autumn = day()
        autumn.hear("remind me every day at 2:30 am to check the oven")
        wait(120.0)
        assertEquals(1, autumn.told().size)
        wait(60.0)
        assertEquals("02:30", autumn.day.clock24())
        assertEquals("the second one is the same reminder", 0, autumn.told().size)
    }

    private fun dev.quantumbagel.autobahn.assistant.day.Day.clock24() = now().local.toLocalTime().toString()

    @Test
    fun anAlarmGoesToThePhonesClockAndNothingIsClaimedThatIsntKnown() = runTest {
        val r = day()
        assertEquals("Your phone's clock will wake you tomorrow at 7:00 AM.", r.hear("wake me at seven in the morning").reply)
        assertEquals(Triple(7, 0, emptyList<Int>()), r.phoneDay.alarms.single())
        assertEquals("the clock app has it now", "That can't be undone. It stays as it is.", r.hear("undo that").reply)
        r.phoneDay.clockAnswer = ClockAnswer.HandedOver
        val unseen = r.hear("set an alarm for 6:30 every weekday")
        assertTrue(unseen.reply, "I can't see whether it did" in unseen.reply)
        assertFalse(unseen.exec("wake_alarm").result.verified)

        r.phoneDay.clockAnswer = ClockAnswer.No("Unlock your phone first, so that its clock app can open.")
        val locked = r.hear("wake me at seven in the morning")
        assertEquals(ResultStatus.UNAVAILABLE, locked.exec("wake_alarm").result.status)
        assertTrue(locked.reply, "No alarm was set. Unlock your phone first" in locked.reply)
        val here = r.session.submit(UserInput.Pressed(locked.exec("wake_alarm").result.shown!!.action!!))
        assertEquals("I'll ring on this phone tomorrow at 7:00 AM, for up to 10 minutes.", here.reply)
        wait(17 * 60.0)
        val call = r.day.book.due().single() as DayCall.Remind
        assertTrue(call.reminder.rings)
        assertEquals("It's 7:00 AM. Time to get up.", r.day.words(call))
        r.hear("stop")
        assertEquals(0, r.day.book.view().reminders.size)
    }

    @Test
    fun listsAndNotesAreKeptCrossedOffAndBroughtBack() = runTest {
        val r = day().also { it.offline = true }
        assertTrue(r.hear("Add milk and eggs to the shopping list").reply.startsWith("Added milk and eggs to the shopping list."))
        assertEquals("On the shopping list: milk and eggs.", r.hear("What's on it?").reply)
        val crossed = r.hear("Cross off milk")
        assertEquals("Milk is crossed off. 1 left.", crossed.reply)
        assertEquals(listOf(true, false), (crossed.exec("list").result.shown!!.shape as Card.Rows).rows.map { it.done })
        assertEquals("The shopping list is empty now. Say undo to bring it back.", r.hear("Clear the list").reply)
        r.hear("add bread to the list")
        assertEquals("what came since stays", listOf("milk", "eggs", "bread"), r.day.lists.bringBack("shopping")!!.entries.map { it.text })
        r.hear("clear the shopping list")
        assertEquals("The shopping list is back as it was.", r.hear("undo that").reply)

        assertEquals("Noted: The garage code is under the mat.", r.hear("Note: the garage code is under the mat").reply)
        assertEquals("One note. The garage code is under the mat.", r.hear("Read my notes").reply)
        assertEquals("Choose on your phone where to send it.", r.hear("share the shopping list").reply)
        assertEquals("\u2713 milk\n- eggs\n- bread", r.phoneDay.shared.single())
        r.phoneDay.onCar = true
        assertEquals("the phone is away in the car", "You can share it on your phone later.", r.hear("share the shopping list").reply)
        assertEquals("I can't cross off what isn't there", 3, r.also { it.hear("cross off butter") }.day.lists.find("Shopping")!!.entries.size)
    }

    @Test
    fun aFullDiskOrADamagedFileLosesNothingAndIsNotPassedOver() = runTest {
        val files = MemoryFiles()
        val r = day(files)
        r.hear("add milk to the shopping list")
        r.hear("remind me at five to call Sam")
        val kept = files.all.mapValues { it.value.toList() }
        files.full = true
        for (words in listOf("add eggs to the shopping list", "remind me at six to leave", "timer for ten minutes", "clear the shopping list")) {
            assertEquals(words, "That couldn't be saved, so nothing changed. Your phone's storage may be full.", r.hear(words).reply)
        }
        assertEquals("the old files, whole, and nothing half written", kept, files.all.mapValues { it.value.toList() })
        assertEquals(listOf("milk"), r.day.lists.view().single().entries.map { it.text })
        assertEquals(1, r.day.book.view().let { it.reminders.size + it.timers.size })
        files.full = false
        assertEquals(listOf("milk"), day(files).day.lists.view().single().entries.map { it.text })

        files.all["day/time.json"] = "{\"format\":1,\"kept\":{\"timers\":[{\"id\":".toByteArray()
        val after = day(files)
        assertEquals(0, after.day.book.view().reminders.size)
        assertTrue(after.day.book.lost)
        assertTrue("it is still there to look at", "day/time.json.unreadable" in files.all)
        assertEquals("the lists have a file of their own", 1, after.day.lists.view().size)

        repeat(20) { after.day.book.startTimer(60_000, null) }
        assertEquals("20 timers are running, which is the most there can be. Stop one first.", after.hear("timer for ten minutes").reply)
        assertEquals("A timer can run for up to 24 hours. For longer, ask me to remind you.", day().hear("timer for 30 hours").reply)
    }

    @Test
    fun aModelsTimeIsCheckedAndUndoTakesBackAllOfARequest() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(call("reminder", "action" to "add", "text" to "Call Sam", "at" to "2026-12-30T09:00")), say("Done."),
                step(call("reminder", "action" to "add", "text" to "Call Sam", "at" to "17:00"), call("list", "action" to "add", "list" to "shopping", "items" to "mac and cheese\nmilk")), say("Both done."),
            ),
        )
        val r = day(provider = provider)
        val past = r.hear("make sure I ring Sam this morning")
        assertEquals("the model's word for it doesn't count", "That time has already passed.", past.exec("reminder").result.message)
        assertEquals(0, r.day.book.view().reminders.size)
        r.hear("don't let me forget Sam at five, and we need mac and cheese and milk")
        assertEquals("2026-12-30T17:00", r.day.now().local(r.day.book.view().reminders.single().nextAt(r.day.now())!!).toString())
        assertEquals(listOf("mac and cheese", "milk"), r.day.lists.view().single().entries.map { it.text })
        r.hear("undo that")
        assertEquals(0, r.day.book.view().reminders.size + r.day.lists.view().size)
    }

    @Test
    fun whatIsKeptOnThePhoneIsToldThereAndAnsweredByItsNumber() = runTest {
        val provider = ScriptedProvider(
            listOf(
                step(call("list", "action" to "read", "list" to "shopping", "completes_request" to true)),
                step(call("list", "action" to "check", "items" to "milk", "completes_request" to true)),
                step(call("list", "action" to "check", "items" to "the second one", "completes_request" to true)),
            ),
        )
        val r = day(provider = provider)
        r.kept = setOf(PrivateData.LISTS_AND_REMINDERS)
        r.day.lists.add("shopping", listOf("oat milk", "milk chocolate"))
        assertEquals("On the shopping list: oat milk and milk chocolate.", r.hear("tell me what we still need").reply)
        assertEquals(TurnStatus.CLARIFICATION, r.hear("I got the milk, by the way").status)
        assertEquals("Milk chocolate is crossed off. 1 left.", r.hear("the second one").reply)
        val sent = provider.requests.joinToString { it.messages.toString() + it.context }
        assertFalse(sent, "oat" in sent || "chocolate" in sent)
    }

    @Test
    fun timesAreReadAsPeopleSayThem() {
        // A Wednesday, two in the afternoon.
        val now = LocalDateTime.parse("2026-12-30T14:00")
        fun at(text: String) = (SpokenTime.moment(text, now) as? SpokenWhen.At)?.at?.toString()
        for ((words, minutes) in mapOf(
            "ten minutes" to 10.0, "an hour and a half" to 90.0, "half an hour" to 30.0, "1 hour 20 minutes" to 80.0, "ninety seconds" to 1.5, "two and a half minutes" to 2.5,
            "a quarter of an hour" to 15.0, "three quarters of an hour" to 45.0, "an hour twenty" to 80.0, "1.5 hours" to 90.0, "1 \u00bd hours" to 90.0, "a couple of minutes" to 2.0,
            "forty-five minutes" to 45.0, "1h 30min" to 90.0, "two hours" to 120.0,
        )) assertEquals(words, (minutes * 60_000).toLong(), SpokenTime.length(words))
        for (words in listOf("ten", "minutes", "ten minutes and an hour", "zero minutes", "ten green minutes", "")) assertEquals(words, null, SpokenTime.length(words))
        for ((words, expected) in mapOf(
            "at five" to "2026-12-30T17:00", "at one" to "2026-12-31T01:00", "at 5 a.m." to "2026-12-31T05:00", "at 5:30 PM" to "2026-12-30T17:30", "at 17:45" to "2026-12-30T17:45",
            "half past five" to "2026-12-30T17:30", "at quarter to six" to "2026-12-30T17:45", "at seven thirty" to "2026-12-30T19:30", "at seven oh five" to "2026-12-30T19:05",
            "tomorrow at 7:30" to "2026-12-31T07:30", "tomorrow at 7:30 in the evening" to "2026-12-31T19:30", "in the evening" to "2026-12-30T18:00", "tomorrow morning" to "2026-12-31T08:00",
            "tonight at eight" to "2026-12-30T20:00", "tonight at twelve" to "2026-12-31T00:00", "on friday at 8" to "2027-01-01T08:00", "wednesday at 9 am" to "2027-01-06T09:00",
            "at noon" to "2026-12-31T12:00", "eight o'clock tomorrow" to "2026-12-31T08:00", "the day after tomorrow at 7" to "2027-01-01T07:00",
        )) assertEquals(words, expected, at(words))
        // Nobody is woken at seven in the evening unless they say so, but from a nap at three.
        for ((words, expected) in mapOf(
            "at seven" to "2026-12-31T07:00", "at half past six" to "2026-12-31T06:30", "at seven this evening" to "2026-12-30T19:00", "at 19:00" to "2026-12-30T19:00", "at three" to "2026-12-30T15:00",
        )) assertEquals(words, expected, (SpokenTime.moment(words, now, waking = true) as SpokenWhen.At).at.toString())
        assertEquals(SpokenWhen.Every(LocalTime.of(5, 0), (1..5).toList()), SpokenTime.moment("every weekday at five", now, waking = true))
        assertEquals(SpokenWhen.Past, SpokenTime.moment("this morning at eight", now))
        assertEquals(SpokenWhen.Every(LocalTime.of(8, 0), (1..5).toList()), SpokenTime.moment("every weekday at eight", now))
        assertEquals(SpokenWhen.Every(LocalTime.of(17, 0), listOf(5)), SpokenTime.moment("every Friday at five", now))
        assertEquals(SpokenWhen.Every(LocalTime.of(9, 0), listOf(1, 4)), SpokenTime.moment("every Monday and Thursday at 9 am", now))
        assertEquals(SpokenWhen.On(DayEvent.GOT_IN, always = false), SpokenTime.moment("when I get in the car", now))
        assertEquals(SpokenWhen.On(DayEvent.PARKED, always = true), SpokenTime.moment("every time I park", now))
        for (words in listOf("five", "at 25", "at the office", "at 5 the office", "when I get home", "soon", "at 13 pm")) assertEquals(words, null, SpokenTime.moment(words, now))
    }

    @Test
    fun whatIsntCertainlyAboutTheseGoesToTheModel() = runTest {
        val sentences = listOf(
            "how much time is left", "how much fuel do I have left", "add salt and vinegar to the shopping list", "remind me to call Sam", "what's on the garden list",
            "make a note for next time: I like it warm", "cross off the holiday", "take Tunes off", "done", "timer", "add two minutes",
        )
        val r = day(provider = ScriptedProvider(sentences.map { say("All right.") }))
        assertEquals("not taken by the phone", emptyList<String>(), sentences.filter { r.hear(it).executions.isNotEmpty() })
    }

    private companion object {
        val BERLIN: ZoneId = ZoneId.of("Europe/Berlin")
    }
}
