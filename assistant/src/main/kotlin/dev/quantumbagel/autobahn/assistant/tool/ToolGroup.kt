// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tool

/**
 * Tools that are wanted together. While there are few enough, a model is told of all of them with every request. With more it is told
 * of those in [CORE], and of another group's once something was found that they go on with, or it asks for them (`session/ToolScope`).
 *
 * A tool names its group in one line. One that fits none of these brings its own, and tools with the same [id] are one group:
 * `override val group = ToolGroup("timers", "timers and reminders")`.
 */
class ToolGroup(
    /** What the model asks for it by. `[a-z][a-z0-9_]*`. */
    val id: String,
    /** What its tools do, in a few words. The model chooses by them, in whatever language the person speaks. */
    val about: String,
    /** The kinds of results ([ResultItem.kind]) its tools go on with. While there are some to refer to, the group is there. */
    val results: Set<String> = emptySet(),
) {
    init {
        require(ID.matches(id)) { "group id must match ${ID.pattern}: $id" }
    }

    companion object {
        private val ID = Regex("[a-z][a-z0-9_]{0,31}")

        /** Part of every request. It is for what most turns need. */
        val CORE = ToolGroup("core", "what most requests need")

        val PLACES = ToolGroup("places", "opening hours of a place that was found, and which of several closes last", results = setOf("place"))

        val WEB = ToolGroup("web", "read a web page, or open it in a browser window", results = setOf("web_page"))

        val LAYOUTS = ToolGroup("layouts", "saved layouts: save what is on screen under a name, open, rename or delete one")

        val WINDOWS = ToolGroup("windows", "what is open and where; for the app in a window: go back in it, start it again after it failed")

        val AUTOBAHN = ToolGroup(
            "autobahn",
            "what the assistant can do, and Autobahn itself: its settings such as theme, text size, units and the side of the edge; whose messages come up; the car connection " +
                    "and how warm the phone is; its settings pages; closing the car display",
        )

        val PHONE = ToolGroup(
            "phone",
            "the phone's volume, Do Not Disturb, flashlight and brightness, and why Bluetooth, Wi-Fi and the hotspot can't be switched",
        )

        val CALENDAR = ToolGroup(
            "calendar",
            "the person's calendar: what comes next, a day's events, whether they are free, and adding, moving or cancelling an event",
            results = setOf("event"),
        )

        val AUTOMATIONS = ToolGroup(
            "automations",
            "do something by itself whenever something happens: set up, list, explain, pause or delete",
            results = setOf("automation"),
        )

        val TIME = ToolGroup("time", "timers, reminders by time or by what the car does, and alarms to wake up", results = setOf("timer", "reminder"))

        val LISTS = ToolGroup(
            "lists",
            "the person's lists, such as shopping, and their notes: add, read, cross off, clear, share",
            results = setOf("list_entry"),
        )

        val MESSAGES = ToolGroup("messages", "read new messages from any app, reply to them, write to somebody", results = setOf("conversation"))

        val CALLS = ToolGroup("calls", "call somebody, answer, decline or end a call, remember who \"Mom\" is", results = setOf("person"))

        val MEMORY = ToolGroup("memory", "remember something for later conversations, or forget it")
    }
}
