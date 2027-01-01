// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.vehicle.automation

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement

/** A rule in the file that this version can't read, such as one with an action of a later version. [name] is null where it has none. */
class UnusableRule internal constructor(val name: String?, internal val json: JsonElement)

/** What a file holds beyond what this version reads. [RuleBookJson.encode] writes it back as it was. */
class RuleBookRest internal constructor(
    val unusable: List<UnusableRule>,
    /** The rules with fields that mean nothing here, by their id. */
    internal val more: Map<String, JsonObject>,
    internal val top: Map<String, JsonElement>,
) {
    fun without(rule: UnusableRule): RuleBookRest = RuleBookRest(unusable.filter { it !== rule }, more, top)

    companion object {
        val NONE: RuleBookRest = RuleBookRest(emptyList(), emptyMap(), emptyMap())
    }
}

/** The rules of a file that can be used, and the [rest] of it. */
class RuleBook(val rules: List<AutomationRule>, val rest: RuleBookRest = RuleBookRest.NONE)

/**
 * Reads and writes the rules as JSON with a `schemaVersion`. Approvals are part of it, so a restart keeps them.
 *
 * Each rule is read by itself, so one that a later or an older version wrote never costs the others. A rule with fields
 * that are unknown here is used only if what is left of it is exactly what was approved. Otherwise it would do something
 * else than the person wanted ("unless it rains"), so it is an [UnusableRule]. Raise [SCHEMA_VERSION] only when a version
 * that reads the file this way would get it wrong.
 */
object RuleBookJson {
    const val SCHEMA_VERSION: Int = 1

    private const val VERSION = "schemaVersion"
    private const val RULES = "rules"
    private val DEFINITION = setOf("trigger", "conditions", "actions", "once")

    private val json = Json { encodeDefaults = true; prettyPrint = true }
    private val lenient = Json { ignoreUnknownKeys = true }

    fun encode(rules: List<AutomationRule>, rest: RuleBookRest = RuleBookRest.NONE): String {
        val written = rules.map { rule ->
            val now = json.encodeToJsonElement(rule) as JsonObject
            // Without an approval nobody could tell any more that the other fields don't matter, and it would be unusable.
            rest.more[rule.id]?.takeIf { rule.isApproved }?.let { withMore(rule, now, it) } ?: now
        } + rest.unusable.map { it.json }
        val file = JsonObject(mapOf(VERSION to JsonPrimitive(SCHEMA_VERSION), RULES to JsonArray(written)) + rest.top)
        return json.encodeToString(JsonElement.serializer(), file)
    }

    fun decode(text: String): Decoded<RuleBook> = decodeVersioned(text, SCHEMA_VERSION, json) {
        val file = json.parseToJsonElement(text) as JsonObject
        val rules = LinkedHashMap<String, AutomationRule>()
        val more = HashMap<String, JsonObject>()
        val unusable = ArrayList<UnusableRule>()
        for (entry in file[RULES] as? JsonArray ?: throw SerializationException("it has no list of rules")) {
            val known = entry.rule(json)
            val rule = known ?: entry.rule(lenient)?.takeIf { it.isApproved }
            if (rule == null) {
                unusable += UnusableRule(entry.name(), entry)
                continue
            }
            // A rule made here can have taken the id of one that couldn't be read until now. The id is no part of an approval.
            val own = if (rule.id in rules) rule.copy(id = RuleDraft.newId(rule.id, rules.keys)) else rule
            rules[own.id] = own
            if (known == null) more[own.id] = entry as JsonObject
        }
        RuleBook(rules.values.toList(), RuleBookRest(unusable, more, file - VERSION - RULES))
    }

    /** [now] with what [was] has beyond it. Inside the definition that is only kept for as long as the rule does the same. */
    private fun withMore(rule: AutomationRule, now: JsonObject, was: JsonObject): JsonObject =
        if (was.rule(lenient)?.fingerprint == rule.fingerprint) JsonObject(now + was.filterKeys { it !in now || it in DEFINITION })
        else JsonObject(now + was.filterKeys { it !in now })

    private fun JsonElement.rule(by: Json): AutomationRule? = try {
        by.decodeFromJsonElement<AutomationRule>(this).takeIf { it.canRun() }
    } catch (_: IllegalArgumentException) {
        // A SerializationException is one too.
        null
    }

    /** Days, minutes and readings that can't exist would fail at every look, and with it all the other rules. */
    private fun AutomationRule.canRun(): Boolean {
        val signals = listOfNotNull((trigger as? Trigger.SignalCrossed)?.signal, (trigger as? Trigger.SignalSwitched)?.signal) +
                conditions.filterIsInstance<Condition.Level>().map { it.signal }
        if (signals.any { RuleReadings.idOf(it) == null }) return false
        val at = (trigger as? Trigger.TimeOfDay)?.let { RuleValidator.isTime(it.minuteOfDay) && RuleValidator.areDays(it.days) } != false
        return at && conditions.filterIsInstance<Condition.Between>()
            .all { RuleValidator.isTime(it.fromMinute) && it.untilMinute in 1..Condition.Between.MIDNIGHT && RuleValidator.areDays(it.days) }
    }

    private fun JsonElement.name(): String? = ((this as? JsonObject)?.get("name") as? JsonPrimitive)?.takeIf { it.isString }
        ?.content?.filterNot(Char::isISOControl)?.trim()?.take(RuleValidator.MAX_NAME)?.ifEmpty { null }
}
