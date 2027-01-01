// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tool

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * What a result looks like on the screen. The tool that has the result fills it in; the phone and the car draw it by its [shape]
 * and never look at which tool it came from.
 *
 * Every word is shown as it is, as plain text: nothing in it is read as markup or as a link, but for [sourceUrl]. None of it goes to a provider, which
 * gets only what [Tool.ownFields] and [Tool.outsideFields] name.
 *
 * @param title a few words over it, an article's headline, or a person's name.
 * @param source who says so, where Autobahn didn't find it out itself.
 * @param sourceUrl a page of theirs, for a service that wants to be linked to. Only ever an address of Autobahn's own code, never one that
 *   came with a result. The phone opens it in the browser at a press; the car, which has none, shows [source] alone.
 * @param asOfMs when that was so, where its age matters.
 * @param note one more line of Autobahn's own.
 * @param action the one thing to do with all of it.
 * @param about what it is about ("calendar", "score:7"). A newer card about the same takes its place, so that an old one
 *   doesn't go on saying what is no longer so.
 */
data class Card(
    val title: String,
    val shape: Shape,
    val source: String? = null,
    val sourceUrl: String? = null,
    val asOfMs: Long? = null,
    val note: String? = null,
    val action: CardAction? = null,
    val about: String? = null,
) {
    sealed interface Shape

    /** Things one below the other: search results, a day's events, the ways to reach a person. */
    data class Rows(val rows: List<Row>) : Shape

    /**
     * Values to read at a glance: the weather, an arrival. One of [large] stands by itself; several are lines of a name
     * and a large value, as the two sides of a game are. [small] is what else belongs to it.
     */
    data class Facts(val large: List<Fact>, val small: List<Fact> = emptyList()) : Shape

    /** A call with somebody, in a word. [going]: it is being made or goes on, and [on]: they can hear each other. */
    data class Call(val state: String, val going: Boolean = false, val on: Boolean = false) : Shape

    /** A short text to read: an article, an answer. All of it is shown. */
    data class Text(val text: String) : Shape
}

/**
 * @param id the [ResultItem] a press chooses, where the result is [ToolResult.selectable].
 * @param source where this one is from, if each has its own.
 * @param done it has been dealt with, and has a mark that says so.
 * @param action what a press does instead of choosing it.
 */
data class Row(
    val title: String,
    val detail: String? = null,
    val id: String? = null,
    val source: String? = null,
    val done: Boolean = false,
    val action: CardAction? = null,
)

/** A [value] and what it is. */
data class Fact(val value: String, val label: String? = null)

/**
 * A button. [label] says what it does in one or two words of Autobahn's own. A press runs [tool] with [args] through the same gate
 * as a model's call, and asks no model.
 */
data class CardAction(val label: String, val tool: String, val args: JsonObject = JsonObject(emptyMap()))

/**
 * With a card of what is kept from now on, so that nobody has to take a model's word for it: where the model only says that it saved
 * something, there is none. [title], [text] and [note] are what was read back, never what was asked for. Where the change has an
 * [undo][ToolResult.undo] the card has the button for it.
 */
fun ToolResult.saved(title: String, text: String, note: String, about: String): ToolResult = copy(card = Card(title, Card.Text(text), note = note, about = about)).undoable()

/** With Undo on its card, for this change alone. "Undo that" takes back all of the last request, which a card from before must not. */
fun ToolResult.undoable(): ToolResult =
    if (undo == null || card == null) this else copy(card = card.copy(action = CardAction("Undo", UNDO, JsonObject(mapOf(ONLY to JsonPrimitive(resultId))))))

internal const val UNDO = "undo"

/** The result whose change is meant. The model isn't told of it. */
internal const val ONLY = "only"
