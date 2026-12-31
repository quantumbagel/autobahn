// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tool

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What a group of things to say is about, as a person reads it. [can] follows "I can". A tool that fits none of these brings its own; topics with the
 * same [id] are one.
 */
class Topic(val id: String, val title: String, val can: String) {
    companion object {
        val WINDOWS = Topic("windows", "Apps and windows", "arrange your apps")
        val MUSIC = Topic("music", "Music", "play music")
        val ROUTES = Topic("routes", "Places and routes", "find places")
        val MESSAGES = Topic("messages", "Messages and calls", "read your messages")
        val TIME = Topic("time", "Timers, reminders and lists", "set timers and reminders")
        val CALENDAR = Topic("calendar", "Calendar", "look after your calendar")
        val NEWS = Topic("news", "Weather and the web", "look things up")
        val CAR = Topic("car", "Your car", "tell you what your car reports")
        val PHONE = Topic("phone", "Phone and Autobahn", "change settings")
        val AUTOMATIONS = Topic("automations", "Automations", "do things by itself")
        val MEMORY = Topic("memory", "Memory", "remember what you like")

        /** The order they are shown in. Others come after them. */
        internal val ORDER = listOf(WINDOWS, MUSIC, ROUTES, MESSAGES, TIME, CALENDAR, NEWS, CAR, PHONE, AUTOMATIONS, MEMORY).map { it.id }
    }
}

/**
 * What people say for a tool: whole sentences that do what they say. People and names in them are made up. [last]: it only asks about something,
 * which is no way to begin a topic whose other sentences do something.
 */
class Sayings(val topic: Topic, vararg words: String, val last: Boolean = false) {
    val words: List<String> = words.toList()
}

/** One sentence that is of use right now, sent as it is when somebody presses it. [now]: it is about something that goes on. */
class Suggestion(val words: String, val now: Boolean = false)

/** What of [topic] can be said. [missing]: why a sentence doesn't work yet, and where that is set up. */
class TopicSayings(val topic: Topic, val sayings: List<Saying>) {
    class Saying(val words: String, val missing: Availability.Unavailable?)
}

/** Everything the tools say about themselves for "What can I say?", so that nobody keeps a second list. */
object WhatToSay {
    /** A tool that has to look something up can't hold up Talk. */
    private const val LOOKS_MS = 400L
    private const val MOST_NAMED = 4

    fun byTopic(tools: Collection<Tool>): List<TopicSayings> = tools.mapNotNull { t -> t.sayings?.let { it to t.lacks() } }
        .groupBy { (said, _) -> said.topic.id }.values.sortedBy { place(it.first().first.topic) }
        .map { all -> TopicSayings(all.first().first.topic, all.sortedBy { (said, _) -> said.last }.flatMap { (said, lacks) -> said.words.map { TopicSayings.Saying(it, lacks) } }) }

    /** At most [most] sentences for this moment, each about something else: first what goes on now. */
    suspend fun now(tools: Collection<Tool>, most: Int): List<String> {
        val all = tools.filter { it.lacks() == null }.mapNotNull { t ->
            val said = try {
                withTimeoutOrNull(LOOKS_MS) { t.suggestion() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null // One that can't tell has nothing to suggest.
            }
            said?.let { (t.sayings?.topic ?: return@let null) to it }
        }
        return all.sortedWith(compareBy({ !it.second.now }, { place(it.first) })).distinctBy { it.first.id }.take(most).map { it.second.words }
    }

    /** "I can arrange your apps, play music and set timers." Only what works now, going by the first sentence of a topic, which is what [Topic.can] is about. */
    fun inOneSentence(tools: Collection<Tool>): String {
        val can = byTopic(tools).filter { t -> t.sayings.first().missing == null }.take(MOST_NAMED).map { it.topic.can }
        return if (can.size < 2) "I can ${can.firstOrNull() ?: "answer questions"}." else "I can ${can.dropLast(1).joinToString(", ")} and ${can.last()}."
    }

    private fun place(topic: Topic) = Topic.ORDER.indexOf(topic.id).let { if (it < 0) Topic.ORDER.size else it }
}
