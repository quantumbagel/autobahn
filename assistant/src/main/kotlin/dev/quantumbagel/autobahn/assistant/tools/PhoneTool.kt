// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.port.PhoneControl
import dev.quantumbagel.autobahn.assistant.port.PhoneControlsPort
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sayings
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.TakenBack
import dev.quantumbagel.autobahn.assistant.tool.TakesBack
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.Topic
import dev.quantumbagel.autobahn.assistant.tool.result
import kotlin.math.abs
import kotlinx.serialization.json.JsonPrimitive

/**
 * The phone's volume, Do Not Disturb, flashlight and brightness. Android can ignore a change without saying so, so each is read back
 * and only what is so is said. What no app may switch is answered with why.
 */
class PhoneTool(private val phone: PhoneControlsPort) : Tool, TakesBack {
    override val name = "phone_control"
    override val group = ToolGroup.PHONE
    override val sayings = Sayings(Topic.PHONE, "Louder", "Turn on the flashlight")
    override val plain = PlainWords("That is set on the phone.", "changing that on the phone")
    override val outsideText = OutsideText.NAMES
    override val description =
        "Change or read the phone's media volume, Do Not Disturb, flashlight or brightness. Also call it for Bluetooth, Wi-Fi, hotspot and airplane mode: it says why they can't be switched. " +
                "In the car your own voice and the car's radio follow only the car's volume knob."
    override val params = listOf(
        Param("what", ParamType.STRING, "What to change.", allowed = PhoneControl.entries.map { it.name.lowercase() } + LOCKED.keys),
        Param("to", ParamType.STRING, "on, off, up, down, mute, unmute, or a percentage such as 50. Without it, it is only read.", required = false),
    )
    override val capability = ToolCapability.PHONE_CONTROLS
    override val sensitivity = Sensitivity.CHANGE
    override val ownFields = setOf("what", "percent", "before", "sound_leaves_phone")
    override val ownMessages = true

    /** "Louder" twice is two steps. */
    override val repeatable = true

    /** How loud it was before it was muted. */
    private var loud: Int? = null

    override fun changed(result: ToolResult): Boolean = result.undo != null

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val what = args.string("what")!!.lowercase()
        LOCKED[what]?.let { return ctx.result(this, ResultStatus.UNSUPPORTED, locked(what, it)) }
        val control = PhoneControl.valueOf(what.uppercase())
        phone.obstacle(control)?.let { return ctx.result(this, ResultStatus.UNSUPPORTED, it) }
        val before = phone.read(control)
        val to = args.string("to")?.lowercase() ?: return if (before == null) ctx.result(this, ResultStatus.UNAVAILABLE, "I can't tell how that is set.")
        else ctx.result(this, ResultStatus.OK, says(control, before), facts = mapOf("what" to JsonPrimitive(what), "percent" to JsonPrimitive(before)))
        val target = target(control, to, before ?: 0)
            ?: return ctx.result(this, ResultStatus.REJECTED, "Say on, off, up, down, or how many percent.")
        if (before == target) return ctx.result(this, ResultStatus.EMPTY, says(control, target).replace(" is ", " is already "))
        if (control == PhoneControl.VOLUME && target == 0) loud = before
        phone.set(control, target)
        val after = phone.read(control)
        val facts = mapOf(
            "what" to JsonPrimitive(what), "percent" to JsonPrimitive(after), "before" to JsonPrimitive(before),
            "sound_leaves_phone" to JsonPrimitive(phone.surroundings().soundLeavesPhone),
        )
        if (!near(control, after, target)) return ctx.result(this, ResultStatus.UNSUPPORTED, ignored(control, on = target > 0), facts = facts)
        return ctx.result(this, ResultStatus.OK, says(control, after ?: target) + about(control), facts = facts)
            .copy(undo = "$what:${before ?: 0}")
    }

    private fun target(control: PhoneControl, to: String, now: Int): Int? {
        val switch = control == PhoneControl.DO_NOT_DISTURB || control == PhoneControl.FLASHLIGHT
        val percent = Regex("(\\d{1,3})\\s*(%|percent)?").matchEntire(to)?.groupValues?.get(1)?.toInt()?.coerceAtMost(100)
        return when {
            switch -> when (to) {
                "on", "up" -> 100
                "off", "down" -> 0
                else -> null
            }

            percent != null -> percent
            to == "up" -> (now + STEP).coerceAtMost(100)
            to == "down" -> (now - STEP).coerceAtLeast(if (control == PhoneControl.BRIGHTNESS) DIMMEST else 0)
            to == "half" -> 50
            control == PhoneControl.BRIGHTNESS -> null
            to == "mute" || to == "off" -> 0
            to == "unmute" || to == "on" -> if (now > 0) now else loud ?: UNKNOWN_BEFORE
            else -> null
        }
    }

    /** Android has steps of its own, so a number is met by the step nearest to it. */
    private fun near(control: PhoneControl, is_: Int?, wanted: Int): Boolean = when {
        is_ == null -> false
        control == PhoneControl.VOLUME && (wanted == 0) != (is_ == 0) -> false
        else -> abs(is_ - wanted) <= STEP / 2
    }

    private fun says(control: PhoneControl, percent: Int): String = when (control) {
        PhoneControl.VOLUME -> if (percent == 0) "The phone is muted." else "The phone's volume is at $percent percent."
        PhoneControl.DO_NOT_DISTURB -> "Do Not Disturb is ${if (percent > 0) "on" else "off"}."
        PhoneControl.FLASHLIGHT -> "The flashlight is ${if (percent > 0) "on" else "off"}."
        PhoneControl.BRIGHTNESS -> "The brightness is at $percent percent."
    }

    private fun about(control: PhoneControl): String {
        val now = phone.surroundings()
        return when {
            control == PhoneControl.VOLUME && now.onCar && !now.soundLeavesPhone ->
                " Its sound isn't going to your car, so for what you hear from the car, use the car's own volume."
            control == PhoneControl.BRIGHTNESS -> " That holds while Autobahn is on the screen."
            else -> ""
        }
    }

    /** It is not as it was asked to be, whatever Android answered. */
    private fun ignored(control: PhoneControl, on: Boolean): String = when (control) {
        PhoneControl.VOLUME -> "Android didn't let me change the volume from here. Use " +
                if (phone.surroundings().onCar) "your car's volume knob." else "the volume buttons."
        PhoneControl.DO_NOT_DISTURB ->
            if (on) "Do Not Disturb didn't turn on." else "Do Not Disturb is still on. Something else on your phone turned it on, so it can only be turned off there."
        PhoneControl.FLASHLIGHT -> "The flashlight didn't turn ${if (on) "on. Another app may be using the camera." else "off."}"
        PhoneControl.BRIGHTNESS -> "The brightness didn't change."
    }

    private fun locked(what: String, name: String): String = "Android doesn't let apps turn $name on or off." + when {
        what == "hotspot" -> ""
        phone.surroundings().carIsWireless -> " Your car display is connected without a cable, and turning it off would end that."
        else -> " If your car display ever connects without a cable, it needs Wi-Fi and Bluetooth."
    }

    /** [token]: the control and how it was. */
    override suspend fun takeBack(token: String): TakenBack {
        val control = PhoneControl.valueOf(token.substringBefore(':').uppercase())
        val before = token.substringAfter(':').toInt()
        phone.set(control, before)
        return if (near(control, phone.read(control), before)) TakenBack(true, says(control, before)) else TakenBack(false, ignored(control, on = before > 0))
    }

    private companion object {
        /** Two of the fifteen steps most phones have: one can hardly be heard over a road. */
        const val STEP = 14
        const val DIMMEST = 5
        const val UNKNOWN_BEFORE = 40

        /** What only the person can switch, and Android calls it. */
        val LOCKED = mapOf("bluetooth" to "Bluetooth", "wifi" to "Wi-Fi", "hotspot" to "the hotspot", "airplane_mode" to "airplane mode")
    }
}
