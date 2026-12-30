// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.tool

import kotlinx.serialization.json.JsonObject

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
 * @param about what it is about ("timer:3", "list:shopping"). A newer card about the same takes its place, so that an old one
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

    /** Things one below the other: search results, a shopping list, a day's events, the ways to reach a person. */
    data class Rows(val rows: List<Row>) : Shape

    /**
     * Values to read at a glance: the weather, an arrival, a timer. One of [large] stands by itself; several are lines of a name
     * and a large value, as the two sides of a game are. [small] is what else belongs to it.
     */
    data class Facts(val large: List<Fact>, val small: List<Fact> = emptyList()) : Shape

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

/**
 * A [value] and what it is. With [endsAtMs] the time until then counts down by itself in place of the value, which is what stands
 * there once it is over. The card's action goes with it.
 */
data class Fact(val value: String, val label: String? = null, val endsAtMs: Long? = null)

/**
 * A button. [label] says what it does in one or two words of Autobahn's own. A press runs [tool] with [args] through the same gate
 * as a model's call, and asks no model.
 */
data class CardAction(val label: String, val tool: String, val args: JsonObject = JsonObject(emptyMap()))
