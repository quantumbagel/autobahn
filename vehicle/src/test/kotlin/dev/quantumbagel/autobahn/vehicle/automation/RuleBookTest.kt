// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The file of automations across versions of the app, and damaged. What is lost here, somebody has to make again. */
class RuleBookTest {
    private fun read(text: String): RuleBook = (RuleBookJson.decode(text) as Decoded.Ok).value

    private fun entries(text: String): JsonArray = (Json.parseToJsonElement(text) as JsonObject)["rules"] as JsonArray

    private fun file(vararg rules: String, top: String = "") = """{"schemaVersion":1,$top"rules":[${rules.joinToString(",")}]}"""

    /** As 0.1.0-rc1 wrote it. [APPROVED] is written out on purpose: if it changes, everybody's automations are off after the update. */
    private fun music(id: String = "music", more: String = "", trigger: String = """"dwellMs":1000""", approved: String = APPROVED) =
        """{"id":"$id","name":"Music when I park","trigger":{"type":"became_parked",$trigger},"conditions":[],""" +
                """"actions":[{"command":"open_app","parameters":{"package":"com.example.music","label":"Music"}}],"once":false,""" +
                """$more"revision":1,"paused":false,"approval":{"fingerprint":"$approved","approvedAtMs":5,"approvedBy":"user"}}"""

    @Test
    fun aFileOfALaterVersionKeepsWhatCanBeReadAndLosesNothing() {
        val newAction = """{"id":"wash","name":"Wash the car\u0007","trigger":{"type":"car_connected"},"actions":[{"command":"wash","with":{"wax":true}}]}"""
        val newTrigger = """{"id":"rain","name":"Roof when it rains","trigger":{"type":"rain_began"},"actions":[{"command":"open_app","parameters":{}}]}"""
        // It asks for something more, and was approved with it. Without that it would do what nobody wanted.
        val newCondition = music("unless", more = """"unless":"raining",""", approved = "a".repeat(64))
        val harmless = music("colored", more = """"color":"green",""")
        val text = file(music(), newAction, newTrigger, newCondition, harmless, top = """"groups":["a"],""")
        val book = read(text)
        assertEquals(listOf("music", "colored"), book.rules.map { it.id })
        assertTrue("the approvals hold", book.rules.all { it.isActive })
        assertEquals(listOf("Wash the car", "Roof when it rains", "Music when I park"), book.rest.unusable.map { it.name })

        // The person pauses one and changes what another does. The rest goes back into the file as it was.
        val changed = book.rules[1].copy(trigger = Trigger.CarConnected)
        val later = RuleBookJson.encode(listOf(book.rules[0].copy(paused = true), changed.approvedAs("user", 6)), book.rest)
        val before = entries(text)
        val after = entries(later)
        assertEquals(before.subList(1, 4), after.subList(2, 5))
        assertEquals("green", (after[1] as JsonObject)["color"].toString().trim('"'))
        assertTrue("groups" in (Json.parseToJsonElement(later) as JsonObject))
        assertEquals(listOf("music", "colored"), read(later).rules.map { it.id })
        assertEquals("a change that wasn't approved yet is still there", listOf(changed), read(RuleBookJson.encode(listOf(changed), book.rest)).rules)

        val less = book.rest.without(book.rest.unusable[1])
        assertEquals(listOf("wash", "unless"), entries(RuleBookJson.encode(emptyList(), less)).map { (it as JsonObject)["id"].toString().trim('"') })
    }

    @Test
    fun damagedEntriesCostOnlyThemselvesAndNoRuleHidesAnother() {
        val badDay = """{"id":"day","name":"Never","trigger":{"type":"time_of_day","minuteOfDay":480,"days":[9]},"actions":[]}"""
        val badReading = """{"id":"level","name":"Nothing","trigger":{"type":"signal_switched","signal":"../ no","on":true},"actions":[]}"""
        val book = read(file(music(), music(), "null", "7", "[]", """{"name":{"a":1}}""", badDay, badReading))
        assertEquals("two of one id are two rules", listOf("music", "music-2"), book.rules.map { it.id })
        assertTrue(book.rules.all { it.isActive })
        assertEquals(listOf(null, null, null, null, "Never", "Nothing"), book.rest.unusable.map { it.name })
        assertEquals(8, entries(RuleBookJson.encode(book.rules, book.rest)).size)

        for (broken in listOf("", "{", "[]", "{}", """{"schemaVersion":1}""", """{"schemaVersion":1,"rules":{}}""", """{"schemaVersion":2,"rules":[]}""")) {
            assertNull(broken, (RuleBookJson.decode(broken) as? Decoded.Ok)?.value)
        }
    }

    private companion object {
        const val APPROVED = "9f8f8f2f5f70e44c770410079f00f9af73d64246590bdde1bb2d09f28daf4e74"
    }
}
