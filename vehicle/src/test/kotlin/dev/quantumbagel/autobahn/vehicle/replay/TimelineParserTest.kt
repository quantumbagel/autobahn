// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.replay

import dev.quantumbagel.autobahn.vehicle.CAR
import dev.quantumbagel.autobahn.vehicle.PHONE
import dev.quantumbagel.autobahn.vehicle.policy.LinkEvent
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.signals.SignalUnit
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.UnknownReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TimelineParserTest {
    private fun parsed(text: String): Timeline = (TimelineParser.parse(text) as TimelineParse.Parsed).timeline

    private fun errors(text: String): List<TimelineError> = (TimelineParser.parse(text) as TimelineParse.Failed).errors

    private val header = "@format autobahn-timeline 1\n"

    @Test
    fun everyKindOfLineParses() {
        val t = parsed(
            header + """
            @name demo   # a name
            @source dash trusted simulated
            0 link up s1
            0 gear park car
            0 speed 12.5 phone
            1000 parking_brake on car
            1500 gear unknown:not_reported car
            2000 link down s1
            3000 link released s1
            4000 mark here
            5000 restart
            """.trimIndent(),
        )
        assertEquals("demo", t.name)
        val e = t.events
        assertEquals(TimelineEvent.Link(0, LinkEvent.LinkUp("s1")), e[0])
        assertEquals(TimelineEvent.Sample(0, Signals.GEAR, SignalValue.Gear(GearPosition.PARK), CAR), e[1])
        assertEquals(
            TimelineEvent.Sample(0, Signals.SPEED, SignalValue.Numeric(12.5, SignalUnit.KM_PER_H), PHONE),
            e[2]
        )
        assertEquals(TimelineEvent.Sample(1000, Signals.PARKING_BRAKE, SignalValue.Flag(true), CAR), e[3])
        assertEquals(
            TimelineEvent.Sample(1500, Signals.GEAR, SignalValue.Unknown(UnknownReason.NOT_REPORTED), CAR),
            e[4]
        )
        assertEquals(TimelineEvent.Link(2000, LinkEvent.LinkDown("s1")), e[5])
        assertEquals(TimelineEvent.Link(3000, LinkEvent.SurfaceReleased("s1")), e[6])
        assertEquals(TimelineEvent.Mark(4000, "here"), e[7])
        assertEquals(TimelineEvent.Restart(5000), e[8])
        assertEquals(4000L, t.markTime("here"))
        assertEquals(5000L, t.durationMs)
    }

    @Test
    fun rangesExpandInclusiveAndEventsAreOrderedByTimeThenByLine() {
        val t = parsed(header + "0-2000/1000 gear drive car\n0-2000/1000 speed 5 car\n500 mark m")
        assertEquals(
            listOf(
                0L to "gear",
                0L to "speed",
                500L to "m",
                1000L to "gear",
                1000L to "speed",
                2000L to "gear",
                2000L to "speed"
            ),
            t.events.map {
                it.atMs to when (it) {
                    is TimelineEvent.Sample -> it.id.value
                    is TimelineEvent.Mark -> it.name
                    else -> "?"
                }
            },
        )
    }

    @Test
    fun customSourcesCarryTheirTrust() {
        val t = parsed(header + "@source obd untrusted\n0 speed 1 obd")
        val sample = t.events.single() as TimelineEvent.Sample
        assertEquals("obd", sample.source.provider)
        assertEquals(false, sample.source.trusted)
    }

    @Test
    fun mistakesAreReportedWithTheirLineNumbers() {
        val text = header + """
            0 speed fast car
            0 warp_factor 9 car
            0 gear drive truck
            0 gear sideways car
            0 speed on car
            -5 speed 1 car
            0
            0 link sideways s1
            0 mark
            9-1/1 speed 1 car
            """.trimIndent()
        val problems = errors(text)
        assertEquals(listOf(2, 3, 4, 5, 6, 7, 8, 9, 10, 11), problems.map { it.line })
        assertTrue(problems[1].message.contains("not a registered signal"))
        assertTrue(problems[2].message.contains("unknown source 'truck'"))
    }

    @Test
    fun theFormatLineIsRequiredAndFirst() {
        assertEquals(1, errors("0 speed 1 car").single().line)
        assertEquals(1, errors("@format other 1").single().line)
        assertEquals(1, errors("# only a comment").single().line)
    }

    @Test
    fun theShippedFixturesAllParse() {
        listOf(
            "acceptance-drive-light-gap-park",
            "gap-then-resume-driving",
            "connect-while-parked",
            "park-drive-park",
            "park-flapping-within-dwell",
            "restart-after-edge",
            "moving-between-trigger-and-execution",
            "disconnect-mid-drive",
        ).forEach { name ->
            val text = TimelineParserTest::class.java.getResource("/timelines/$name.timeline")!!.readText()
            assertTrue(name, TimelineParser.parse(text) is TimelineParse.Parsed)
        }
    }
}
