// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.people.Meant
import dev.quantumbagel.autobahn.assistant.people.PeopleDesk
import dev.quantumbagel.autobahn.assistant.people.Reach
import dev.quantumbagel.autobahn.assistant.people.word
import dev.quantumbagel.autobahn.assistant.port.CallStep
import dev.quantumbagel.autobahn.assistant.port.CallsPort
import dev.quantumbagel.autobahn.assistant.port.Contact
import dev.quantumbagel.autobahn.assistant.port.ContactsPort
import dev.quantumbagel.autobahn.assistant.port.NumberKind
import dev.quantumbagel.autobahn.assistant.port.OwnPage
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.session.LocalCommands
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Sayings
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.Topic
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.saved
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import kotlinx.serialization.json.JsonObject

/** CallsPort can only act on the current call. A saved card can't identify it, so it has no live controls. */
private fun callCard(title: String, state: String, going: Boolean = false, on: Boolean = false) = Card(
    title, Card.Call(state, going, on), about = "call",
)

/** Calls somebody. Emergency numbers are the person's own to dial, in the phone's dialer. */
class CallStartTool internal constructor(private val port: CallsPort, private val desk: PeopleDesk) : Tool {
    private val found = Assessed<Reach>()

    override val name = "call_start"
    override val group = ToolGroup.CALLS
    override val sayings = Sayings(Topic.MESSAGES, "Call Sam", "Call back who I missed")
    override val plain = PlainWords("The call was started.", "starting the call")
    override val outsideText = OutsideText.NAMES
    override val holds = setOf(PrivateData.CALLS_AND_CONTACTS)
    override val description =
        "Call somebody by phone. Autobahn finds them in the contacts and asks which one if there are several. Pass an emergency number or service like any other: Autobahn says what to do."
    override val params = listOf(
        Param(
            "to", ParamType.STRING, "Who, as the person said it: a name, \"Mom\", a number they said, or \"missed\" to call back who they missed.",
            ref = RefKind.ITEM, orName = true,
        ),
        NUMBER_KIND,
    )
    override val capability = ToolCapability.CALLS
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val outsideFields = setOf("name", "how")

    /** Without the permission a call for help must still get its answer, so that is said by the call itself. */
    override fun availability(): Availability = Availability.Available

    override fun spoken(words: String, reachable: Boolean, after: Tool?): JsonObject? {
        val said = LocalCommands.command(words)
        val to = CALL.matchEntire(said)?.groupValues?.get(1) ?: return null
        if (emergency(to) != null) return obj("to" to to)
        if (reachable) return null
        if (BACK.matches(to)) return obj("to" to MISSED)
        val which = KIND.matchEntire(to)
        val kind = which?.groupValues?.get(2)?.let { if (it == "cell" || it == "cellphone" || it == "phone") "mobile" else it }
        return if (which == null) obj("to" to to) else obj("to" to which.groupValues[1], "number" to kind)
    }

    /** The number to dial for help, if [to] means one. */
    private fun emergency(to: String): String? {
        val digits = to.filter { it.isDigit() }
        return if (digits.isNotEmpty() && to.none(Char::isLetter)) to.trim().takeIf { port.emergency(digits) }
        else port.emergencyNumber.takeIf { HELP.matches(LocalCommands.command(to)) }
    }

    override suspend fun prepare(args: ToolArgs, ctx: ToolContext): ToolResult? {
        val to = args.string("to")!!
        emergency(to)?.let { number ->
            val words = if (port.openDialer(number)) "Your phone's dialer is open with $number. Press the call button there."
            else "Dial $number on your phone now, or with your car's own phone buttons."
            return ctx.result(this, ResultStatus.UNSUPPORTED, "I can't call emergency numbers. $words", outsideWords = false)
        }
        port.placeOff?.let { return ctx.result(this, ResultStatus.UNAVAILABLE, it, outsideWords = false) }
        return when (val meant = meant(args, to)) {
            is Meant.One -> null.also { found.put(ctx, meant.who) }
            is Meant.Which -> ctx.which(this, desk, meant)
            is Meant.Nobody -> ctx.result(this, ResultStatus.REJECTED, "${meant.why} Nobody was called.")
        }
    }

    private suspend fun meant(args: ToolArgs, to: String): Meant {
        val item = args.item("to")?.item
        val kind = kind(args)
        val offered = item?.let { desk.offered(it.id) }
        if (offered?.number != null && (kind == null || kind == offered.kind)) return Meant.One(offered)
        if (to.trim().lowercase() == MISSED) return desk.missed(port)
        // Whoever wrote a message is found in the contacts by the name it has, and so is somebody whose other number is wanted.
        val who = offered?.name ?: item?.takeIf { it.kind == "conversation" }?.let(ReferenceResolver::label) ?: to
        return desk.byPhone(who, kind, text = false)
    }

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val who = found.take(ctx)?.also { found.put(ctx, it) } ?: return Assessment(noConsequenceBecause = "There is nobody to call.")
        val to = args.string("to").orEmpty()
        // A name can also resolve to a message we just read. An ordinal, a partial label or an ID still needs a yes.
        val item = args.item("to")?.item
        val named = item == null || item.kind == "conversation" && ReferenceResolver.label(item).equals(to, ignoreCase = true)
        val theirs = named && requested(ctx.userText, to, args.string("number"))
        val words = when {
            who.number == who.name -> "Call ${who.number}."
            who.key == null -> "Call ${who.name}, ${who.number}."
            who.kind == null || who.kind == NumberKind.OTHER -> "Call ${who.name}."
            else -> "Call ${who.name}, ${who.kind.word}."
        }
        return Assessment(consequence = Consequence(ConsequenceKind.PLACE_CALL, words, always = !theirs || !who.sure))
    }

    /** A name or the last few digits inside a longer sentence can't authorize a call. */
    private fun requested(words: String, to: String, number: String?): Boolean {
        fun plain(text: String) = text.trim().lowercase().replace('’', '\'').replace(SPACES, " ")
        val command = plain(words).trimEnd('.', '!').removePrefix("please ")
        val target = CALL.matchEntire(command)?.groupValues?.get(1) ?: return false
        val proposed = plain(to)
        if (proposed == MISSED) return number == null && BACK.matches(target)
        if (desk.number(proposed) != null) {
            // Preserve the international prefix. A pause, service code or extension needs a question.
            return number == null && DIAL.matches(target) && DIAL.matches(proposed) &&
                    target.filter { it == '+' || it.isDigit() } == proposed.filter { it == '+' || it.isDigit() }
        }
        val which = KIND.matchEntire(target)
        val kind = when (val word = which?.groupValues?.get(2)) {
            "cell", "cellphone", "phone" -> "mobile"
            else -> word
        }
        return kind == number?.lowercase() && (which?.groupValues?.get(1) ?: target) == proposed
    }

    override fun told(result: ToolResult): String =
        if (result.status == ResultStatus.REJECTED && result.message.endsWith(" Nobody was called.")) {
            "I didn't make the call. " + result.message.removeSuffix(" Nobody was called.")
        } else result.message

    /** It is there without the permission, because it also says what to do in an emergency. */
    override fun lacks(): Availability.Unavailable? = port.placeOff?.let { Availability.Unavailable(it, where = OwnPage.SETUP) }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val who = found.take(ctx) ?: return ctx.result(this, ResultStatus.REJECTED, "Nobody was called.")
        desk.used(who)
        val facts = obj("name" to who.name, "how" to who.kind?.word.orEmpty())
        return when (port.place(who.number!!)) {
            CallStep.DONE -> ctx.result(this, ResultStatus.OK, "Calling ${who.name}.", facts = facts, card = callCard(who.name, "Calling", going = true))
            CallStep.UNSEEN -> ctx.result(
                this, ResultStatus.OK, "I asked your phone to call ${who.name}, but I don't see a call yet.", facts = facts,
                verified = false, unverifiedReason = "No call was seen to start.", card = callCard(who.name, "Not seen yet"),
            )

            CallStep.NOTHING, CallStep.UNSUPPORTED -> ctx.result(this, ResultStatus.ERROR, "Your phone didn't take the call to ${who.name}. Nobody was called.")
        }
    }

    private companion object {
        const val MISSED = "missed"
        val SPACES = Regex("\\s+")
        val DIAL = Regex("\\+?[0-9 ()-]+")
        val CALL = Regex("(?:call|dial|ring|phone)(?: up)? (.+)")
        val BACK = Regex("(?:back )?(?:who|whoever|the one|the person|the call) (?:that |who )?i(?:'ve| have)? (?:just )?missed|back(?: the missed call)?|(?:back )?(?:the|my) missed call")
        val KIND = Regex("(.+?)(?: on (?:his|her|their|the))?(?:'s)? (home|mobile|cell|cellphone|work)(?: (?:phone|number))?")
        val HELP = Regex(
            "(?:an |the )?(?:ambulance|police|cops|emergency(?: services?| number| line)?|fire (?:department|brigade|service)|sos|" +
                    "notruf|polizei|feuerwehr|(?:einen? )?(?:krankenwagen|notarzt)|pompiers|(?:la )?(?:police|policía|policia|polizia)|(?:una )?ambulancia|(?:un')?ambulanza|(?:une )?ambulance)",
        )
    }
}

/** Answers, declines or ends the call there is, with the buttons of its own notification where it has them. */
class CallControlTool internal constructor(private val port: CallsPort) : Tool {
    override val name = "call_control"
    override val group = ToolGroup.CALLS
    override val sayings = Sayings(Topic.MESSAGES, "Hang up")
    override val plain = PlainWords("The call was answered, declined or ended.", "handling the call")
    override val outsideText = OutsideText.NAMES
    override val holds = setOf(PrivateData.CALLS_AND_CONTACTS)
    override val description = "Answer or decline the call that is ringing, or hang up the one that goes on. Only when the person asks for it."
    override val params = listOf(Param("action", ParamType.STRING, "What to do.", allowed = listOf("answer", "decline", "hang_up")))
    override val capability = ToolCapability.CALLS
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val outsideFields = setOf("name")

    /** A ring lasts seconds, and no request to a service fits in it. */
    override fun spoken(words: String, reachable: Boolean, after: Tool?): JsonObject? {
        val said = LocalCommands.command(words)
        val action = when {
            port.ringing != null -> if (ANSWER.matches(said)) "answer" else if (DECLINE.matches(said) || HANG_UP.matches(said)) "decline" else null
            port.going != null || !reachable -> if (HANG_UP.matches(said)) "hang_up" else null
            else -> null
        }
        return action?.let { obj("action" to it) }
    }

    private fun who(action: String?) = (if (action == "hang_up") port.going else port.ringing)?.who

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val action = args.string("action")?.lowercase()
        if (ctx.read.isEmpty() || PeopleWords.asks(action, ctx.userText)) {
            return Assessment(noConsequenceBecause = "It is the call's own button, and nobody but the person can have wanted it.")
        }
        val whose = who(action)?.let { " from $it" }.orEmpty()
        val words = when (action) {
            "answer" -> "Answer the call$whose."
            "decline" -> "Decline the call$whose."
            else -> "End the call."
        }
        return Assessment(consequence = Consequence(ConsequenceKind.PLACE_CALL, words, always = true))
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val action = args.string("action")!!.lowercase()
        val who = who(action)
        val step = when (action) {
            "answer" -> port.answer()
            "decline" -> port.decline()
            else -> port.hangUp()
        }
        val facts = obj("name" to who)
        val (done, unseen) = when (action) {
            "answer" -> "Answered." to "I pressed Answer, but don't see the call yet."
            "decline" -> "Declined." to "I pressed Decline, but it still seems to ring."
            else -> "The call has ended." to "I asked your phone to hang up, but the call still seems to go on."
        }
        return when (step) {
            CallStep.DONE -> ctx.result(
                this, ResultStatus.OK, done, facts = facts, outsideWords = false,
                card = if (action == "answer") callCard(who ?: "Call", "On the line", going = true, on = true) else callCard(who ?: "Call", if (action == "decline") "Declined" else "Ended"),
            )

            CallStep.UNSEEN -> ctx.result(this, ResultStatus.OK, unseen, facts = facts, verified = false, unverifiedReason = unseen, outsideWords = false)
            CallStep.NOTHING -> ctx.result(this, ResultStatus.REJECTED, if (action == "hang_up") "I don't see a call to end." else "I don't see a call ringing.", outsideWords = false)
            CallStep.UNSUPPORTED -> ctx.result(
                this, ResultStatus.UNSUPPORTED, "I can't do that with this call. Use your car's own phone buttons, or your phone.", outsideWords = false,
            )
        }
    }

    private companion object {
        private const val IT = "(?: it| that| this| the (?:call|phone))?"
        val ANSWER = Regex("answer$IT|pick(?:$IT up| up$IT)|take (?:it|the call)|accept$IT")
        val DECLINE = Regex("decline$IT|reject$IT|ignore$IT|don't answer$IT|not now")
        val HANG_UP = Regex("hang up|hang (?:it|that) up|end (?:it|the call|this call)")
    }
}

/** Learns whom the person means by "Mom", or forgets it. Without this a nickname would have to be explained every time. */
class ContactNameTool internal constructor(private val port: ContactsPort, private val desk: PeopleDesk) : Tool {
    private class Naming(val called: String, val contact: Contact?, val before: String?)

    private val found = Assessed<Naming>()

    override val name = "contact_name"
    override val group = ToolGroup.CALLS
    override val sayings = Sayings(Topic.MESSAGES, "Mom is Ana Sample")
    override val plain = PlainWords("That name is remembered.", "remembering that name")
    override val outsideText = OutsideText.NAMES
    override val holds = setOf(PrivateData.CALLS_AND_CONTACTS)
    override val description =
        "Remember whom the person means by a name or a word such as \"Mom\", when they say who that is (\"Mom is Maria Example\"), or forget it. It stays on the phone. Afterwards go on with what they wanted."
    override val params = listOf(
        Param("called", ParamType.STRING, "What the person calls them."),
        Param("contact", ParamType.STRING, "Who it is in the contacts, as the person said it. Leave it out to forget the name.", required = false, ref = RefKind.ITEM, orName = true),
    )
    override val capability = ToolCapability.CALLS
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val outsideFields = setOf("name", "called")

    override fun availability(): Availability = off(port.off)

    override suspend fun prepare(args: ToolArgs, ctx: ToolContext): ToolResult? {
        val called = args.string("called")!!
        val before = desk.book.known(called)?.name
        val said = args.string("contact")
        if (said == null) {
            if (before == null) return ctx.result(this, ResultStatus.EMPTY, "I don't have anybody called $called.")
            found.put(ctx, Naming(called, null, before))
            return null
        }
        val chosen = args.item("contact")?.item?.let { desk.offered(it.id) }?.key
        val people = if (chosen != null) port.all().filter { it.key == chosen } else desk.contacts(said)?.second.orEmpty()
        when (people.size) {
            0 -> return ctx.result(this, ResultStatus.REJECTED, "There's no \"$said\" in your contacts, so I can't remember that.")
            1 -> found.put(ctx, Naming(called, people.single(), before?.takeIf { it != people.single().name }))
            else -> return ctx.which(
                this, desk,
                Meant.Which("Which ${said.replaceFirstChar { it.uppercase() }}?", people.take(PeopleDesk.MOST).map { desk.reach(it, null, text = false, sure = true) ?: Reach(it.name, key = it.key) }),
            )
        }
        return null
    }

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val n = found.take(ctx)?.also { found.put(ctx, it) } ?: return Assessment(noConsequenceBecause = "There is nothing to remember.")
        // Whoever can say who Mom is decides who gets the next message to her.
        val unsaid = ctx.read.isNotEmpty() && (!ctx.named(args.string("called")) || args.string("contact")?.let { !ctx.named(it) } == true)
        return Assessment(
            consequence = when {
                n.contact == null -> Consequence(ConsequenceKind.FORGET_PREFERENCE, "Forget that ${n.called} is ${n.before}.", always = unsaid)
                n.before != null -> Consequence(ConsequenceKind.REPLACE_PREFERENCE, "Remember that ${n.called} is ${n.contact.name}, not ${n.before}.", always = unsaid)
                else -> Consequence(ConsequenceKind.REMEMBER_PREFERENCE, "Remember that ${n.called} is ${n.contact.name}.", askedFor = !unsaid)
            },
        )
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val n = found.take(ctx) ?: return ctx.result(this, ResultStatus.REJECTED, "Nothing was remembered.")
        try {
            if (n.contact == null) desk.book.forget(n.called) else desk.book.learn(n.called, n.contact)
        } catch (e: java.io.IOException) {
            return ctx.result(this, ResultStatus.ERROR, "That couldn't be saved.")
        } catch (e: IllegalArgumentException) {
            return ctx.result(this, ResultStatus.REJECTED, sentenceOf(e.message ?: "I can't remember that"))
        }
        val facts = obj("called" to n.called, "name" to n.contact?.name)
        if (n.contact == null) return ctx.result(this, ResultStatus.OK, "I forgot who ${n.called} is.", facts = facts)
        val stored = desk.book.known(n.called) ?: return ctx.result(this, ResultStatus.ERROR, "That couldn't be saved.")
        return ctx.result(this, ResultStatus.OK, "${n.called} is ${n.contact.name}. I'll remember that.", facts = facts)
            .saved(stored.called.replaceFirstChar { it.uppercase() }, stored.name, "Remembered", about = "called:${stored.called}")
    }
}
