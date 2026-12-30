// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.port

// Messages, calls and contacts, as the Android app has them. No class here has a generated toString: they hold what somebody
// wrote, or name a person. Each port has a deterministic fake that tests and the benchmark use.

// ---------------------------------------------------------------- messages

/** One message somebody wrote. [text] is theirs, whole. [who] only where it isn't the conversation's own name. */
class WaitingLine(val text: String, val atMs: Long, val who: String? = null, val media: Media? = null) {
    /** It is no text, or has something with it. */
    enum class Media { PICTURE, VIDEO, VOICE, FILE }
}

/**
 * What waits in one conversation of one app: its notification, as it stands at this moment.
 *
 * @param id opaque and Autobahn's own. It stands for this conversation in this notification, and for nothing else that the same
 *   notification may be about later.
 * @param who the person, or what the group is called.
 * @param lines what came since the person's own last message there, the oldest first.
 */
class WaitingConversation(
    val id: String,
    val packageName: String,
    val app: String,
    val who: String,
    val group: Boolean,
    val lines: List<WaitingLine>,
    val canReply: Boolean,
    val canMarkRead: Boolean,
) {
    val atMs: Long get() = lines.maxOfOrNull { it.atMs } ?: 0
}

/** What came of handing something to the app that posted a notification. */
enum class Handed {
    /** The app has it. Whether it sends it, and whether that arrives, Android doesn't tell. */
    DONE,

    /** The notification is gone, or about another conversation by now. Nothing was handed over. */
    MOVED,

    /** The app offers no such thing in its notification. */
    UNSUPPORTED,
    FAILED,
}

/** Messages in the phone's notifications. Looked at when the person asks, and never kept. */
interface MessagesPort {
    /** Why none can be read now, in a sentence of Autobahn's own that says where to allow it. Null: they can. */
    val off: String?

    /** The conversations of people, the newest first. */
    suspend fun waiting(): List<WaitingConversation>

    /** Hands exactly [text] to the app as the answer to [id], if that is still the same conversation. */
    suspend fun reply(id: String, text: String): Handed

    suspend fun markRead(id: String): Handed

    /** No banner for this conversation until the car is gone. False where nothing shows one. */
    suspend fun mute(id: String): Boolean = false

    /** The person has heard it: Autobahn's own notifications don't call it new any more. */
    suspend fun heard(id: String) = Unit
}

/** How a text message ended. */
sealed interface Texted {
    /** The network took all of it. */
    data object Sent : Texted

    /** Handed to Android, which hasn't said yet what became of it. */
    data object Unknown : Texted

    /** [reason] is a clause such as "there's no signal". [partly]: some of a long one went out. */
    class Failed(val reason: String, val partly: Boolean = false) : Texted
}

/** New text messages (SMS), sent by this phone. */
interface TextingPort {
    /** As [MessagesPort.off]. */
    val off: String?

    /** Sends [text] to [number], in parts if it is long. [handed] is called once it can't be taken back any more. */
    suspend fun send(number: String, text: String, handed: () -> Unit): Texted
}

// ---------------------------------------------------------------- calls

/** The phone as it rings, or with a call that goes on. [who] is null where nobody may say, or nobody knows. */
class LiveCall(val who: String?, val app: String?)

/** A call nobody answered, as the phone app's notification has it. [number] is null where that only names somebody. */
class MissedCall(val id: String, val who: String, val number: String?, val app: String, val atMs: Long)

enum class CallStep {
    /** It was seen to happen. */
    DONE,

    /** The press was taken, and nothing was seen to come of it. */
    UNSEEN,

    /** Nothing rings, or no call goes on. */
    NOTHING,

    /** Neither the notification nor Android lets Autobahn do that. */
    UNSUPPORTED,
}

/** Placing, answering and ending calls. The sound of a call belongs to the phone and the car, and nothing here touches it. */
interface CallsPort {
    /** Why no call can be placed, in a sentence of Autobahn's own that says where to allow it. Null: it can. */
    val placeOff: String?

    val ringing: LiveCall?
    val going: LiveCall?

    /** Calls the phone app says were missed, the newest first. */
    suspend fun missed(): List<MissedCall>

    /** [number] is one for emergencies, here or in the country the phone is in. Autobahn may never dial those. */
    fun emergency(number: String): Boolean

    /** The one that emergencies have here. */
    val emergencyNumber: String

    /** Shows the phone's own dialer with [number] in it. False when nobody could see it: the phone is locked or put away. */
    fun openDialer(number: String): Boolean

    suspend fun place(number: String): CallStep

    suspend fun answer(): CallStep

    suspend fun decline(): CallStep

    suspend fun hangUp(): CallStep
}

// ---------------------------------------------------------------- contacts

enum class NumberKind { HOME, MOBILE, WORK, OTHER }

/** [preferred]: the person made it the one to use for this contact. */
class ContactNumber(val number: String, val kind: NumberKind, val preferred: Boolean = false)

/**
 * Somebody in the phone's contacts.
 *
 * @param key stays the same for a contact, whatever it is renamed to.
 * @param also nicknames the contact itself has.
 */
class Contact(
    val key: String,
    val name: String,
    val numbers: List<ContactNumber>,
    val also: List<String> = emptyList(),
    val starred: Boolean = false,
)

/** The phone's contacts. They are compared with a name on the phone, and only what fits it goes any further. */
interface ContactsPort {
    /** As [MessagesPort.off]. */
    val off: String?

    suspend fun all(): List<Contact>
}

/** The ports about people. Any null one leaves out the tools that are for it alone. */
class PeoplePorts(
    val messages: MessagesPort? = null,
    val texting: TextingPort? = null,
    val calls: CallsPort? = null,
    val contacts: ContactsPort? = null,
)
