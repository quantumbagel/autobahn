// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tools

import dev.quantumbagel.autobahn.assistant.json.obj
import dev.quantumbagel.autobahn.assistant.metrics.CancelCause
import dev.quantumbagel.autobahn.assistant.people.Meant
import dev.quantumbagel.autobahn.assistant.people.Names
import dev.quantumbagel.autobahn.assistant.people.PeopleDesk
import dev.quantumbagel.autobahn.assistant.people.Reach
import dev.quantumbagel.autobahn.assistant.people.word
import dev.quantumbagel.autobahn.assistant.port.AppCatalogPort
import dev.quantumbagel.autobahn.assistant.port.AppControlPort
import dev.quantumbagel.autobahn.assistant.port.ControlAvailability
import dev.quantumbagel.autobahn.assistant.port.Handed
import dev.quantumbagel.autobahn.assistant.port.MessagesPort
import dev.quantumbagel.autobahn.assistant.port.NumberKind
import dev.quantumbagel.autobahn.assistant.port.OwnPage
import dev.quantumbagel.autobahn.assistant.port.Texted
import dev.quantumbagel.autobahn.assistant.port.TextingPort
import dev.quantumbagel.autobahn.assistant.port.WaitingConversation
import dev.quantumbagel.autobahn.assistant.port.WaitingLine
import dev.quantumbagel.autobahn.assistant.select.ReferenceResolver
import dev.quantumbagel.autobahn.assistant.session.LifecycleAware
import dev.quantumbagel.autobahn.assistant.session.LocalCommands
import dev.quantumbagel.autobahn.assistant.tool.Assessment
import dev.quantumbagel.autobahn.assistant.tool.Availability
import dev.quantumbagel.autobahn.assistant.tool.Candidate
import dev.quantumbagel.autobahn.assistant.tool.Card
import dev.quantumbagel.autobahn.assistant.tool.Consequence
import dev.quantumbagel.autobahn.assistant.tool.ConsequenceKind
import dev.quantumbagel.autobahn.assistant.tool.Draft
import dev.quantumbagel.autobahn.assistant.tool.OutsideText
import dev.quantumbagel.autobahn.assistant.tool.Param
import dev.quantumbagel.autobahn.assistant.tool.ParamType
import dev.quantumbagel.autobahn.assistant.tool.PlainWords
import dev.quantumbagel.autobahn.assistant.tool.PrivateData
import dev.quantumbagel.autobahn.assistant.tool.RefKind
import dev.quantumbagel.autobahn.assistant.tool.ResultItem
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Row
import dev.quantumbagel.autobahn.assistant.tool.Sayings
import dev.quantumbagel.autobahn.assistant.tool.Sensitivity
import dev.quantumbagel.autobahn.assistant.tool.Suggestion
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolCapability
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolGroup
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.Topic
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.assistant.tool.sentenceOf
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

private const val CONVERSATION = "conversation"

internal fun off(reason: String?): Availability = reason?.let { Availability.Unavailable(it, where = OwnPage.SETUP) } ?: Availability.Available

/** "Which Sam?": the choices, which "the second one" finds afterwards. */
internal fun ToolContext.which(tool: Tool, desk: PeopleDesk, which: Meant.Which): ToolResult = desk.offer(which.among).let { items ->
    result(
        tool, ResultStatus.NEEDS_CLARIFICATION, which.question, items = items, selectable = true, outsideWords = true,
        clarification = items.zip(which.among) { item, who -> Candidate(item.id, ReferenceResolver.label(item), who.detail.ifEmpty { null }) },
    )
}

/** "5 minutes ago", as somebody says it. */
internal fun ago(atMs: Long, nowMs: Long): String {
    val minutes = ((nowMs - atMs) / 60_000).coerceAtLeast(0)
    return when {
        atMs <= 0 -> "earlier"
        minutes < 1 -> "just now"
        minutes == 1L -> "a minute ago"
        minutes < 60 -> "$minutes minutes ago"
        minutes < 120 -> "an hour ago"
        minutes < 24 * 60 -> "${minutes / 60} hours ago"
        minutes < 48 * 60 -> "yesterday"
        else -> "${minutes / (24 * 60)} days ago"
    }
}

/** What came in [c] in words, up to [most] characters, and whether that is all of it. */
private fun said(c: WaitingConversation, most: Int): Pair<String, Boolean> {
    var last: String? = null
    val all = c.lines.joinToString(" ") { line ->
        val media = when (line.media) {
            WaitingLine.Media.PICTURE -> "a picture"
            WaitingLine.Media.VIDEO -> "a video"
            WaitingLine.Media.VOICE -> "a voice message, which I can't play"
            WaitingLine.Media.FILE -> "a file"
            null -> null
        }
        // Their words stay as they are. Only where one ends is made clear.
        val text = line.text.trim()
        val words = listOfNotNull(media, text.ifEmpty { null }).joinToString(": ").let { if (it.lastOrNull()?.isLetterOrDigit() == true) "$it." else it }
        // In a group each writer is named when it becomes another one.
        (if (c.group && line.who != null && line.who != last) "${line.who}: " else "").also { last = line.who } + words
    }
    if (all.length <= most) return all to true
    val end = all.lastIndexOf(' ', most).takeIf { it > most / 2 } ?: most
    return all.take(end).trimEnd { it == ' ' || it.isHighSurrogate() } + "…" to false
}

/** The generic list resolver accepts fragments such as "Ann" for "Anna". A name must go
 * through the people matcher. Keep an actual choice by ID, position or the selected item. */
private fun ToolArgs.messageItem(phone: Boolean = false): ResultItem? {
    val item = item("to")?.item ?: return null
    val raw = string("to") ?: return null
    val query = ReferenceResolver.normalize(raw)
    if (raw == item.id || query in PeopleWords.PRONOUNS || ReferenceResolver.ordinal(query) != null) return item
    val label = ReferenceResolver.normalize(ReferenceResolver.label(item))
    return item.takeUnless { query in label && (query != label || phone && item.kind == CONVERSATION) }
}

/** The conversation a call is about, found out before anything is asked. */
private suspend fun MessagesPort.find(desk: PeopleDesk, args: ToolArgs): Found {
    val all = waiting()
    val to = args.string("to")
    val chosen = args.messageItem()?.takeIf { it.kind == CONVERSATION }?.id ?: desk.reading?.takeIf { to == null }
    if (chosen != null) {
        val one = all.firstOrNull { it.id == chosen } ?: return Found.None("That conversation isn't in your notifications any more.")
        return Found.One(one, sure = true)
    }
    if (to == null) {
        val one = all.singleOrNull()
        return when {
            one != null -> Found.One(one, sure = true)
            all.isEmpty() -> Found.None("There's no new message in your notifications to answer.")
            else -> Found.Several(all)
        }
    }
    val (fit, those) = desk.among(all, to) ?: return Found.None("There's no new message from \"$to\" in your notifications.")
    return if (those.size == 1) Found.One(those.single(), fit.sure) else Found.Several(those)
}

private sealed interface Found {
    class One(val it: WaitingConversation, val sure: Boolean) : Found
    class Several(val all: List<WaitingConversation>) : Found
    class None(val why: String) : Found
}

/** Which chat was meant, where several fit. */
private fun ToolContext.which(tool: Tool, all: List<WaitingConversation>): ToolResult {
    val items = all.take(PeopleDesk.MOST).map { it.item(nowMs, null) }
    return result(
        tool, ResultStatus.NEEDS_CLARIFICATION, "Which one?", items = items, selectable = true, outsideWords = true,
        clarification = all.take(PeopleDesk.MOST).map { Candidate(it.id, it.who, "${it.app}, ${ago(it.atMs, nowMs)}") },
    )
}

private fun WaitingConversation.item(nowMs: Long, text: String?) = ResultItem(
    id, CONVERSATION,
    listOfNotNull(
        "name" to JsonPrimitive(who), "app" to JsonPrimitive(app), text?.let { "text" to JsonPrimitive(it) },
        "minutes_ago" to JsonPrimitive(((nowMs - atMs) / 60_000).coerceAtLeast(0)), "messages" to JsonPrimitive(lines.size),
        "group" to JsonPrimitive(group), "can_reply" to JsonPrimitive(canReply),
    ).toMap(),
)

/**
 * Whether the person themselves chose [c] for this request, not the model: they named it, or it is the one they heard last and they
 * named nobody.
 */
private fun ToolContext.chose(desk: PeopleDesk, args: ToolArgs, c: WaitingConversation): Boolean {
    val to = args.string("to")
    return if (to == null || args.item("to") != null && !said(to)) c.id == desk.reading && !PeopleWords.namesAnother(userText, c.who) else said(to)
}

// A phrase inside a longer message can mean the opposite. Only a complete instruction and
// the whole dictated body qualify for a countdown. Other wording still gets a question.
private val ADDRESS = Regex("^(?:please )?(?:text|message|tell|write(?: to)?|send (?:an? )?(?:text message|text|message|sms) to|(?:reply|respond|answer) to) ")
private val REPLY_TO_LAST = Regex("(?:please )?(?:reply|answer|respond|tell (?:him|her|them)|say|write back)")
private val SPACES = Regex("\\s+")

private fun plainMessage(s: String) = s.trim().removeSuffix(".").replace('’', '\'').lowercase().replace(SPACES, " ")

private fun ToolContext.messageLead(text: String): String? {
    val request = plainMessage(userText)
    val body = plainMessage(text)
    if (body.isBlank() || !request.endsWith(" $body")) return null
    val lead = request.dropLast(body.length + 1).trimEnd(',', ':')
    return lead.removeSuffix(" that").removeSuffix(" saying").removeSuffix(" to say")
}

private fun ToolContext.dictatedMessage(args: ToolArgs, text: String): Boolean {
    val command = messageLead(text) ?: return false
    val to = args.string("to")?.let(::plainMessage) ?: return REPLY_TO_LAST.matches(command)
    val address = ADDRESS.find(command) ?: return false
    return command.removePrefix(address.value) == to
}

/** An app can show a longer contact name than the one spoken. Match it only in the address,
 * so words dropped from either end of the message can't be mistaken for instructions. */
internal fun ToolContext.dictatedInApp(text: String?, title: String?, app: String): Boolean {
    if (text == null || title == null) return false
    val command = messageLead(text) ?: return false
    val address = ADDRESS.find(command) ?: return false
    val to = command.removePrefix(address.value).removeSuffix(" in ${plainMessage(app)}")
    return Names.fit(to, title)?.sure == true
}

/** Reads what waits in the phone's notifications, one conversation at a time. */
class MessagesReadTool internal constructor(private val port: MessagesPort, private val desk: PeopleDesk) : Tool, LifecycleAware {
    /** What the person is being read, the newest first, by id. */
    private var list = emptyList<String>()

    override val name = "messages_read"
    override val group = ToolGroup.MESSAGES
    override val sayings = Sayings(Topic.MESSAGES, "Read my messages")
    override val plain = PlainWords("I looked at the messages.", "reading the messages") { r ->
        if (r.status == ResultStatus.EMPTY) "There are no new messages." else null
    }
    override val outsideText = OutsideText.MESSAGE
    override val description =
        "New messages in the phone's notifications, from any app, newest first. Say who wrote, in which app, how long ago and what, briefly and one conversation at a time: the one in \"reading\" now. While \"left\" isn't 0, end with: next, reply or stop?"
    override val params = listOf(
        Param("from", ParamType.STRING, "Only from this person, group or app, as the person said it.", required = false),
        Param(
            "which", ParamType.STRING, "new (default): from the start. next: the one after the last read. again: that one again. whole: all of a long one. stop: they've heard enough.",
            required = false, allowed = listOf("new", "next", "again", "whole", "stop"),
        ),
    )
    override val capability = ToolCapability.MESSAGES
    override val sensitivity = Sensitivity.READ
    override val ownFields = setOf("minutes_ago", "messages", "group", "can_reply", "reading", "left", "complete")
    override val outsideFields = setOf("name", "app", "text")

    /** "Next" twice is two messages. */
    override val repeatable = true
    override val latestOnly = true

    override fun availability(): Availability = off(port.off)

    /** All of it is in the message: who, when and what. */
    override fun told(result: ToolResult): String = listOfNotNull(result.message, result.question).joinToString(" ")

    override fun onCancelled(cause: CancelCause) {
        if (cause != CancelCause.END) return
        list = emptyList()
        desk.clear()
    }

    override fun spoken(words: String, reachable: Boolean, after: Tool?): JsonObject? {
        val said = LocalCommands.command(words)
        val step = STEPS.entries.firstOrNull { it.value.matches(said) }?.key
        // After anything else "next" is about a song.
        if (step != null && after?.group?.id == group.id && desk.reading != null && list.isNotEmpty()) return obj("which" to step)
        if (reachable) return null
        if (ALL.matches(said)) return obj()
        val from = FROM.matchEntire(said)?.groupValues?.drop(1)?.first { it.isNotEmpty() } ?: return null
        return if (from in PeopleWords.PRONOUNS) obj("which" to "again") else obj("from" to from)
    }

    override suspend fun suggestion(): Suggestion = Suggestion("Read my messages")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val which = args.string("which")?.lowercase() ?: "new"
        val from = args.string("from")
        if (which == "stop") {
            list = emptyList()
            return ctx.result(this, ResultStatus.OK, "All right.", outsideWords = false)
        }
        val waiting = port.waiting()
        val asked = if (from == null) waiting else waiting.filter { app(it, from) }.ifEmpty { desk.among(waiting, from)?.second.orEmpty() }
        val here = asked.associateBy { it.id }
        val before = list.indexOf(desk.reading)
        val all = if (which == "new" || from != null || list.isEmpty()) asked else list.mapNotNull(here::get)
        val now = when (which) {
            "next" -> list.drop(before + 1).firstNotNullOfOrNull(here::get)
            "again", "whole" -> here[desk.reading] ?: all.firstOrNull()
            else -> all.firstOrNull()
        }
        if (now == null) {
            if (all.isEmpty()) list = emptyList()
            return ctx.result(
                this, ResultStatus.EMPTY,
                if (which == "next") "That was the last one." else if (from == null) "You have no new messages." else "There's nothing new from $from.",
                outsideWords = from != null,
            )
        }
        list = all.map { it.id }
        desk.reading = now.id
        port.heard(now.id)
        val left = all.size - 1 - all.indexOf(now)
        val (text, complete) = said(now, if (which == "whole") MOST_WHOLE else MOST)
        val others = if (which != "new" || all.size == 1) "" else "New from ${names(all)}. "
        val more = if (complete) "" else if (which == "whole") " The rest is too long to read out." else " There's more of it. Say \"all of it\" to hear it."
        return ctx.result(
            this, ResultStatus.OK, "$others${now.who}, in ${now.app}, ${ago(now.atMs, ctx.nowMs)}: $text$more",
            question = if (left == 0) null else if (now.canReply) "Next, reply or stop?" else "Next or stop?",
            items = all.take(MOST_LISTED).map { it.item(ctx.nowMs, if (it === now) text else said(it, MOST).first) },
            facts = mapOf("reading" to JsonPrimitive(now.id), "left" to JsonPrimitive(left), "complete" to JsonPrimitive(complete)),
            selectable = true, select = now.id,
            card = Card(
                "Messages", about = "messages",
                shape = Card.Rows(all.take(MOST_LISTED).map { Row(it.who, "${it.app}, ${ago(it.atMs, ctx.nowMs)}: ${said(it, ON_CARD).first}", id = it.id) }),
            ),
        )
    }

    private fun app(c: WaitingConversation, said: String) = ReferenceResolver.normalize(c.app) == ReferenceResolver.normalize(said)

    private fun names(all: List<WaitingConversation>): String {
        val who = all.map { it.who }.distinct()
        return ReferenceResolver.said(if (who.size <= 3) who else who.take(2) + "${who.size - 2} more")
    }

    private companion object {
        /** About twenty seconds of speech. */
        const val MOST = 300
        const val MOST_WHOLE = 1_500
        const val MOST_LISTED = 10
        const val ON_CARD = 120

        /** While messages are being read, each of these is about them. */
        val STEPS = mapOf(
            "next" to Regex("next(?: one| message)?|go on|(?:and )?(?:the )?next one|skip(?: it| this(?: one)?)?"),
            "again" to Regex("(?:read (?:it|that) )?again|repeat(?: it| that)?|(?:say|read) (?:it|that) again"),
            "whole" to Regex("(?:read )?(?:me )?(?:all of it|the whole (?:thing|message)|the rest(?: of it)?)"),
            "stop" to Regex("stop|stop reading|that's (?:all|enough)|enough|no more"),
        )
        const val MESSAGES = "(?:(?:new|unread) )?(?:messages?|texts?|text messages?)"
        val ALL = Regex(
            "(?:read|check)(?: me| out)? (?:my |the )?$MESSAGES(?: out| aloud)?|(?:do i have|have i got|are there|any)(?: any)? $MESSAGES|" +
                    "(?:any|what's|what are my) $MESSAGES",
        )
        val FROM = Regex(
            "(?:(?:do i have|is there|have i got) )?anything(?: new)? from (.+)|what did (.+) (?:say|write|want)|" +
                    "(?:read|check)(?: me)? (?:the |my )?$MESSAGES from (.+)|(?:any )?$MESSAGES from (.+)",
        )
    }
}

/** Answers a conversation through its own notification, with exactly the text the person last saw. */
class MessageReplyTool internal constructor(private val port: MessagesPort, private val desk: PeopleDesk) : Tool {
    private val found = Assessed<Found.One>()

    override val name = "message_reply"
    override val group = ToolGroup.MESSAGES
    override val sayings = Sayings(Topic.MESSAGES, "Reply that I’m ten minutes late")
    override val plain = PlainWords("The reply was handed to the app.", "sending the reply")
    override val outsideText = OutsideText.MESSAGE
    override val description =
        "Reply to a new message. If the person doesn't say to whom, don't ask: Autobahn knows whose message is new. It shows them who gets it and the text, and they can change it. Write the text as the person would, in their words and language: \"tell her I'm late\" is \"I'm late\"."
    override val params = listOf(
        Param("text", ParamType.STRING, "The reply."),
        Param(
            "to", ParamType.STRING, "Whose conversation. Leave it out if the person named nobody (\"tell her\").", required = false,
            ref = RefKind.ITEM, orName = true,
        ),
    )
    override val capability = ToolCapability.MESSAGES
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val outsideFields = setOf("name", "app", "text")

    override fun availability(): Availability = off(port.off)

    override fun spoken(words: String, reachable: Boolean, after: Tool?): JsonObject? {
        if (reachable || desk.reading == null) return null
        return REPLY.matchEntire(words.trim())?.let { obj("text" to it.groupValues[1].replaceFirstChar(Char::uppercase)) }
    }

    override suspend fun prepare(args: ToolArgs, ctx: ToolContext): ToolResult? {
        val one = when (val f = port.find(desk, args)) {
            is Found.None -> return ctx.result(this, ResultStatus.REJECTED, "${f.why} Nothing was sent.")
            is Found.Several -> return ctx.which(this, f.all)
            is Found.One -> f
        }
        if (!one.it.canReply) return ctx.result(this, ResultStatus.UNSUPPORTED, "${one.it.app} doesn't let Autobahn reply to this one. Nothing was sent.")
        found.put(ctx, one)
        return null
    }

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val one = found.take(ctx)?.also { found.put(ctx, it) } ?: return Assessment(noConsequenceBecause = "There is no conversation to reply to.")
        val text = args.string("text").orEmpty()
        return Assessment(
            consequence = Consequence(
                ConsequenceKind.SEND_MESSAGE, "Send this reply?", draft = Draft(one.it.who, one.it.app, text),
                always = !one.sure || !ctx.chose(desk, args, one.it) || !ctx.dictatedMessage(args, text),
            ),
        )
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val one = found.take(ctx) ?: return ctx.result(this, ResultStatus.REJECTED, "Nothing was sent.")
        return ctx.answered(this, port, one.it, args.string("text")!!)
    }

    private companion object {
        val REPLY = Regex("(?:please )?(?:reply|answer|tell (?:him|her|them)|say|write back)(?: that|:|,)? (.{2,})", RegexOption.IGNORE_CASE)
    }
}

/** Hands [text] over as the answer to [c]. "Sent" would claim more than Android tells. */
private suspend fun ToolContext.answered(tool: Tool, port: MessagesPort, c: WaitingConversation, text: String): ToolResult = when (port.reply(c.id, text)) {
    Handed.DONE -> result(
        tool, ResultStatus.OK, "${c.app} accepted your reply to ${c.who}.",
        verified = false, unverifiedReason = "I can't check whether the app delivered it.",
        facts = obj("name" to c.who, "app" to c.app, "text" to text),
    )

    Handed.MOVED -> result(tool, ResultStatus.REJECTED, "Nothing was sent: the conversation with ${c.who} isn't in your notifications any more.")
    Handed.UNSUPPORTED -> result(tool, ResultStatus.UNSUPPORTED, "${c.app} doesn't let Autobahn reply to this one. Nothing was sent.")
    Handed.FAILED -> result(tool, ResultStatus.ERROR, "${c.app} didn't take the reply. Nothing was sent.")
}

/**
 * A new message. Where the person has a new one from them, in the app that is named or in any, it is a reply there: that is the only way
 * into another app that needs no screen. Otherwise it is a text message (SMS). Other apps take a new message only in their own window.
 */
class MessageSendTool internal constructor(
    private val desk: PeopleDesk,
    private val apps: AppCatalogPort?,
    private val control: AppControlPort?,
) : Tool {
    private val messages: MessagesPort? = desk.ports.messages
    private val texting: TextingPort? = desk.ports.texting
    private val found = Assessed<Reach>()

    override val name = "message_send"
    override val group = ToolGroup.MESSAGES
    override val sayings = Sayings(Topic.MESSAGES, "Text Sam that I’m outside")
    override val plain = PlainWords("The message was sent.", "sending the message")
    override val outsideText = OutsideText.MESSAGE
    override val holds = setOf(PrivateData.MESSAGES, PrivateData.CALLS_AND_CONTACTS)
    override val description =
        "Send a new message to somebody: a text message, or in the app they last wrote in. Autobahn finds the person in the contacts, shows who gets it and the text, and they can change it. Write the text as the person would, in their words and language."
    override val params = listOf(
        Param("to", ParamType.STRING, "Who gets it, as the person said it: a name, \"Mom\", or a number they said.", ref = RefKind.ITEM, orName = true),
        Param("text", ParamType.STRING, "The message."),
        Param("app", ParamType.STRING, "Only if the person named one, or said text message or SMS (then \"sms\").", required = false),
        NUMBER_KIND,
    )
    override val capability = ToolCapability.MESSAGES
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val outsideFields = setOf("name", "how", "app", "text")

    override fun availability(): Availability =
        if (messages != null && messages.off == null) Availability.Available else off(texting?.off ?: if (texting == null) messages?.off else null)

    override fun spoken(words: String, reachable: Boolean, after: Tool?): JsonObject? {
        if (reachable) return null
        return TEXT.matchEntire(words.trim())?.destructured?.let { (channel, to, text) ->
            val body = text.replaceFirstChar(Char::uppercase)
            if (channel.isNotEmpty()) obj("app" to "sms", "to" to to, "text" to body)
            else obj("to" to to, "text" to body)
        }
    }

    override suspend fun prepare(args: ToolArgs, ctx: ToolContext): ToolResult? = when (val meant = meant(args)) {
        is Meant.One -> null.also { found.put(ctx, meant.who) }
        is Meant.Which -> ctx.which(this, desk, meant)
        is Meant.Nobody -> ctx.result(this, ResultStatus.REJECTED, "${meant.why} Nothing was sent.")
        null -> elsewhere(args, ctx)
    }

    /** Null: only the app's own window takes it. */
    private suspend fun meant(args: ToolArgs): Meant? {
        val to = args.string("to")!!
        val app = args.string("app")
        val sms = app != null && SMS.matches(app.trim())
        val kind = kind(args)
        val item = args.messageItem(phone = sms || kind != null)
        val offered = item?.let { desk.offered(it.id) }
        if (offered?.number != null && (kind == null || kind == offered.kind)) {
            if (app != null && !sms) return Meant.Nobody("That choice is a phone number. Choose a chat in $app.")
            return Meant.One(offered)
        }
        val who = offered?.name ?: to
        val waiting = if (sms || kind != null || messages == null || messages.off != null) emptyList() else messages.waiting()
        val there = waiting.filter { it.canReply && !it.group && (app == null || ReferenceResolver.normalize(it.app) == ReferenceResolver.normalize(app)) }
        val chosen = offered?.conversation?.id ?: item?.takeIf { it.kind == CONVERSATION }?.id
        if (chosen != null) {
            // An explicit choice names one chat. Never substitute another chat or a phone number.
            val selected = there.firstOrNull { it.id == chosen } ?: return Meant.Nobody("That conversation isn't available for this message.")
            return Meant.One(Reach(selected.who, sure = offered?.sure != false, conversation = selected))
        }
        val chats = desk.among(there, who)
        val contacts = if (desk.number(who) != null) null else desk.contacts(who)
        if (chats != null && (app != null || contacts == null || chats.first <= contacts.first)) {
            val sure = chats.first.sure
            val last = chats.second.first()
            // Two chats can show the same name even in the same app. Only the conversation ID identifies a destination.
            val writers = chats.second.distinctBy { it.id }
            // A reply can stand in for a phone number only if the name identifies a single contact.
            val tied = contacts?.takeIf { it.first == chats.first }?.second.orEmpty()
            val matched = writers.mapNotNull { writer -> tied.singleOrNull { same(writer.who, it.name) }?.key }.toSet()
            val phones = if (app != null) emptyList() else tied.filterNot { it.key in matched }.mapNotNull { desk.reach(it, kind, text = true, sure) }
            if (writers.size == 1 && phones.isEmpty()) {
                return Meant.One(Reach(last.who, key = matched.singleOrNull(), sure = sure, conversation = last))
            }
            return Meant.Which("Which one?", (writers.map { Reach(it.who, sure = sure, conversation = it) } + phones).take(PeopleDesk.MOST))
        }
        if (app != null && !sms) return null
        val off = texting?.off
        return if (texting == null || off != null) Meant.Nobody(off ?: "This device can't send text messages.") else desk.byPhone(who, kind, text = true)
    }

    private fun same(a: String, b: String) = Names.fit(a, b)?.sure == true || Names.fit(b, a)?.sure == true

    /** No app lets another one start a message without its own screen. There the model can write it, and the person sees it before it goes. */
    private fun elsewhere(args: ToolArgs, ctx: ToolContext): ToolResult {
        val said = args.string("app")!!
        val app = apps?.installed()?.firstOrNull { ReferenceResolver.normalize(it.label).contains(ReferenceResolver.normalize(said)) }
            ?: return ctx.result(this, ResultStatus.REJECTED, "$said isn't on this phone. Nothing was sent.")
        val why = "There's no new message from them in ${app.label} to answer, and it takes a new one only in its own window."
        return if (control?.off == null && control?.availability(app.packageName) is ControlAvailability.Available) {
            ctx.result(this, ResultStatus.REJECTED, "$why Nothing was sent yet. To write it there, open ${app.label} in a window and use it.")
        } else ctx.result(this, ResultStatus.UNSUPPORTED, "$why Nothing was sent. I can send a text message instead.")
    }

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val who = found.take(ctx)?.also { found.put(ctx, it) } ?: return Assessment(noConsequenceBecause = "There is nobody to send it to.")
        val text = args.string("text").orEmpty()
        val how = who.conversation?.app ?: if (who.key == null) "Text message to ${who.number}" else listOfNotNull("Text message", who.kind?.word).joinToString(", ")
        return Assessment(
            consequence = Consequence(
                ConsequenceKind.SEND_MESSAGE, "Send this message?", draft = Draft(who.name, how, text),
                always = !who.sure || !ctx.named(args.string("to")) || !ctx.dictatedMessage(args, text),
            ),
        )
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val who = found.take(ctx) ?: return ctx.result(this, ResultStatus.REJECTED, "Nothing was sent.")
        val text = args.string("text")!!
        desk.used(who)
        who.conversation?.let { return ctx.answered(this, messages!!, it, text) }
        val facts = obj("name" to who.name, "how" to "text message", "text" to text)
        val texted = texting!!.send(who.number!!, text) {
            ctx.committed("The text message to ${who.name} was handed to the phone.", facts)
        }
        return when (texted) {
            Texted.Sent -> ctx.result(this, ResultStatus.OK, "Your text message to ${who.name} was sent.", facts = facts)
            Texted.Unknown -> ctx.result(
                this, ResultStatus.OK, "Your phone has the text message to ${who.name}, but hasn't said yet that it went out.", facts = facts,
                verified = false, unverifiedReason = "The phone hasn't said that the message went out.",
            )

            is Texted.Failed -> if (texted.partly) ctx.result(
                this, ResultStatus.PARTIAL, "Only part of your text message to ${who.name} went out. ${sentenceOf(texted.reason)}", facts = facts,
            ) else ctx.result(this, ResultStatus.ERROR, "Your text message to ${who.name} wasn't sent. ${sentenceOf(texted.reason)}")
        }
    }

    private companion object {
        val SMS = Regex("(?:plain )?(?:sms|text|text message|texts?|imessage|messages?)", RegexOption.IGNORE_CASE)
        val TEXT = Regex(
            "(?:please )?(?:text|message|write to|send (?:a |an )?(?:(sms|text message)|text|message) to|tell) (.{2,40}?)(?: that|: ?| saying| to say) (.{2,})", RegexOption.IGNORE_CASE,
        )
    }
}

/** Which of somebody's numbers. */
internal val NUMBER_KIND = Param(
    "number", ParamType.STRING, "Only if the person said which one.", required = false, allowed = listOf("home", "mobile", "work"),
)

internal fun kind(args: ToolArgs): NumberKind? = args.string("number")?.let { n -> NumberKind.entries.firstOrNull { it.word == n.lowercase() } }

/** The person said whom, by name, by number, or with "the second one" for a choice they were given. */
internal fun ToolContext.named(to: String?): Boolean {
    if (to == null) return false
    val digits = to.filter(Char::isDigit)
    return said(to) || digits.length >= 3 && to.none(Char::isLetter) && digits in userText.filter(Char::isDigit)
}

/** What else a conversation's notification offers: marking it as read, and quiet for the rest of the drive. */
class MessageHandleTool internal constructor(private val port: MessagesPort, private val desk: PeopleDesk) : Tool {
    private val found = Assessed<Found.One>()

    override val name = "message_handle"
    override val group = ToolGroup.MESSAGES
    override val sayings = Sayings(Topic.MESSAGES, "Mark it as read")
    override val plain = PlainWords("The conversation was marked as read or muted.", "marking the conversation")
    override val outsideText = OutsideText.MESSAGE
    override val description = "Mark a conversation with a new message as read, or show no banners for it until the end of the drive."
    override val params = listOf(
        Param("action", ParamType.STRING, "What to do.", allowed = listOf("mark_read", "mute")),
        Param("to", ParamType.STRING, "Whose conversation. Leave it out for the message that was read out last.", required = false, ref = RefKind.ITEM, orName = true),
    )
    override val capability = ToolCapability.MESSAGES
    override val sensitivity = Sensitivity.CONSEQUENTIAL
    override val outsideFields = setOf("name", "app")

    override fun availability(): Availability = off(port.off)

    override fun spoken(words: String, reachable: Boolean, after: Tool?): JsonObject? =
        if (!reachable && desk.reading != null && MARK.matches(LocalCommands.command(words))) obj("action" to "mark_read") else null

    override suspend fun prepare(args: ToolArgs, ctx: ToolContext): ToolResult? = when (val f = port.find(desk, args)) {
        is Found.None -> ctx.result(this, ResultStatus.REJECTED, f.why)
        is Found.Several -> ctx.which(this, f.all)
        is Found.One -> null.also { found.put(ctx, f) }
    }

    override fun assess(args: ToolArgs, ctx: ToolContext): Assessment {
        val one = found.take(ctx)?.also { found.put(ctx, it) }
            ?: return Assessment(noConsequenceBecause = "There is no conversation to change.")
        val c = one.it
        val action = args.string("action")
        // A partial match may be a different person even if the action was clear.
        if (one.sure && (ctx.read.isEmpty() || PeopleWords.handles(action, ctx.userText))) {
            return Assessment(noConsequenceBecause = "It sends nothing, and nobody but the person can have wanted it.")
        }
        val words = if (action == "mute") "Mute ${c.who} in ${c.app} for this drive." else "Mark what ${c.who} wrote in ${c.app} as read."
        return Assessment(consequence = Consequence(ConsequenceKind.SUBMIT_IN_APP, words, c.packageName, always = true))
    }

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val c = found.take(ctx)?.it ?: return ctx.result(this, ResultStatus.REJECTED, "Nothing was changed.")
        val facts = obj("name" to c.who, "app" to c.app)
        if (args.string("action") == "mute") {
            return if (port.mute(c.id)) ctx.result(this, ResultStatus.OK, "No more banners from ${c.who} in ${c.app} on this drive.", facts = facts)
            else ctx.result(this, ResultStatus.UNSUPPORTED, "Autobahn shows no banners for this conversation, so there's nothing to mute. Your phone's own alerts stay as they are.")
        }
        return when (port.markRead(c.id)) {
            Handed.DONE -> ctx.result(this, ResultStatus.OK, "${c.app} was told that you've read it.", facts = facts)
            Handed.UNSUPPORTED -> ctx.result(this, ResultStatus.UNSUPPORTED, "${c.app} doesn't let Autobahn mark it as read.")
            Handed.MOVED -> ctx.result(this, ResultStatus.REJECTED, "That message isn't in your notifications any more.")
            Handed.FAILED -> ctx.result(this, ResultStatus.ERROR, "${c.app} didn't take that.")
        }
    }

    private companion object {
        val MARK = Regex("mark (?:it|this|that|them)(?: as)? read")
    }
}
