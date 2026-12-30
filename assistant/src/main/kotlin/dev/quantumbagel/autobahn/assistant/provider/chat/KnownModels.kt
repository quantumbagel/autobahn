// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.provider.chat

/** What a service puts behind a model's name to pin a version: `-2026-09-22`, `-20260922` or `-001`. */
private val VERSION = Regex("-(\\d{4}-\\d{2}-\\d{2}|\\d{8}|\\d{3})$")

/**
 * [model] by its maker's plain name: without a path in front (`openai/`, `models/`), an OpenRouter `:variant` or a version
 * behind. For looking a model up in a list; the request always carries the ID as the person entered it.
 */
fun plainModelName(model: String): String =
    model.trim().lowercase().substringAfterLast('/').substringBefore(':').replace(VERSION, "")

/** From the makers' own pages, read on 30 December 2026. */
private val EFFORTS = mapOf(
    // Chat completions takes tools only with "none": https://developers.openai.com/api/docs/models/gpt-6-luna
    "gpt-6-luna" to "none",
    // Thinks at "high" unless told otherwise. Google's level for chat and tool calls that shouldn't keep anyone waiting:
    // https://aistudio.google.com/docs/thinking
    "gemini-helium" to "medium",
)

/**
 * The `reasoning_effort` that goes with every request to [model], or null to send none. Only models in this table get one:
 * some servers refuse a request with a field they don't know. Claude isn't in it, because Anthropic's endpoint ignores the
 * field, and neither is `gemini-3.5-flash-lite`, which already thinks as little as it can.
 */
fun reasoningEffort(model: String): String? = EFFORTS[plainModelName(model)]
