// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.fake

import dev.quantumbagel.autobahn.assistant.port.CallStep
import dev.quantumbagel.autobahn.assistant.port.CallsPort
import dev.quantumbagel.autobahn.assistant.port.Contact
import dev.quantumbagel.autobahn.assistant.port.ContactNumber
import dev.quantumbagel.autobahn.assistant.port.ContactsPort
import dev.quantumbagel.autobahn.assistant.port.Handed
import dev.quantumbagel.autobahn.assistant.port.LiveCall
import dev.quantumbagel.autobahn.assistant.port.MessagesPort
import dev.quantumbagel.autobahn.assistant.port.MissedCall
import dev.quantumbagel.autobahn.assistant.port.NumberKind
import dev.quantumbagel.autobahn.assistant.port.PeoplePorts
import dev.quantumbagel.autobahn.assistant.port.Texted
import dev.quantumbagel.autobahn.assistant.port.TextingPort
import dev.quantumbagel.autobahn.assistant.port.WaitingConversation
import dev.quantumbagel.autobahn.assistant.port.WaitingLine
import dev.quantumbagel.autobahn.core.Clock

/** The phone's messages, calls and contacts, all of them made up. What was sent and called stays in the lists to look at. */
class FakePeople(private val clock: Clock) {
    val waiting = ArrayList<WaitingConversation>()

    /** (conversation, text) of every reply an app was handed. */
    val replies = ArrayList<Pair<String, String>>()
    val texts = ArrayList<Pair<String, String>>()
    val read = ArrayList<String>()
    val muted = ArrayList<String>()
    val placed = ArrayList<String>()
    val pressed = ArrayList<String>()
    val dialed = ArrayList<String>()
    val contacts = ArrayList<Contact>()
    val missed = ArrayList<MissedCall>()
    var rings: LiveCall? = null
    var goes: LiveCall? = null

    /** Why each is off; null: it is allowed. */
    var messagesOff: String? = null
    var textingOff: String? = null
    var placeOff: String? = null
    var contactsOff: String? = null
    var texted: Texted = Texted.Sent

    /** The phone lies open in front of the person. */
    var phoneInSight = true

    /** One who wrote [texts] just now, the last one [minutesAgo]. */
    fun wrote(app: String, who: String, vararg texts: String, minutesAgo: Long = 0, group: Boolean = false, canReply: Boolean = true): WaitingConversation {
        val at = clock.nowMillis() - minutesAgo * 60_000
        val it = WaitingConversation(
            "msg-${waiting.size + 1}", "com.example.${app.lowercase()}", app, who, group, texts.map { t -> WaitingLine(t, at) }, canReply, canMarkRead = true,
        )
        waiting += it
        return it
    }

    fun knows(name: String, vararg numbers: Pair<String, NumberKind>, also: List<String> = emptyList()): Contact =
        Contact("key-${contacts.size + 1}", name, numbers.map { (n, kind) -> ContactNumber(n, kind) }, also).also { contacts += it }

    private val messages = object : MessagesPort {
        override val off get() = messagesOff
        override suspend fun waiting() = waiting.sortedByDescending { it.atMs }
        override suspend fun reply(id: String, text: String): Handed {
            val to = waiting.firstOrNull { it.id == id } ?: return Handed.MOVED
            replies += to.who to text
            waiting -= to
            return Handed.DONE
        }

        override suspend fun markRead(id: String): Handed {
            val it = waiting.firstOrNull { it.id == id } ?: return Handed.MOVED
            read += it.who
            waiting -= it
            return Handed.DONE
        }

        override suspend fun mute(id: String): Boolean = true.also { muted += waiting.first { it.id == id }.who }
    }

    private val texting = object : TextingPort {
        override val off get() = textingOff
        override suspend fun send(number: String, text: String, handed: () -> Unit): Texted {
            handed()
            if (texted !is Texted.Failed) texts += number to text
            return texted
        }
    }

    private val calls = object : CallsPort {
        override val placeOff get() = this@FakePeople.placeOff
        override val ringing get() = rings
        override val going get() = goes
        override suspend fun missed() = this@FakePeople.missed.sortedByDescending { it.atMs }
        override fun emergency(number: String) = number in setOf("911", "112")
        override val emergencyNumber = "911"
        override fun openDialer(number: String): Boolean = phoneInSight.also { if (it) dialed += number }
        override suspend fun place(number: String): CallStep {
            placed += number
            goes = LiveCall(null, null)
            return CallStep.DONE
        }

        private fun press(what: String, there: LiveCall?, after: LiveCall?): CallStep {
            if (there == null) return CallStep.NOTHING
            pressed += what
            rings = null
            goes = after
            return CallStep.DONE
        }

        override suspend fun answer() = press("answer", rings, rings)
        override suspend fun decline() = press("decline", rings, goes)
        override suspend fun hangUp() = press("hang_up", goes, null)
    }

    private val book = object : ContactsPort {
        override val off get() = contactsOff
        override suspend fun all(): List<Contact> = contacts.toList()
    }

    val ports = PeoplePorts(messages, texting, calls, book)
}
