// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.bench

/**
 * The Autobahn assistant benchmark task list format (`@format autobahn-bench 1`). Line oriented; `#` starts a comment
 * line. A file has a header (`@format`, `@name`, `@version`) and tasks:
 *
 * ```
 * task L01                                  # unique id
 * category layout                           # layout | automation | app_control | combined
 * support supported                         # or: support unsupported <reason on stock Android>
 * screen tile:clock app:com.example.tunes   # setup lines (any order, before the first user line)
 * user Put the trip next to the clock       # the person's words (a speech turn)
 * model layout_place {"content":"tile:trip"}   # one model response with one tool call
 * model+ media_search {"app":"Tunes"}       # another call in the same response
 * model say Done.                           # a response with text only (ends the turn)
 * expect beside tile:trip tile:clock        # observable outcomes, checked after the last turn
 * end
 * ```
 *
 * The full list of setup, action and expectation verbs is in `BenchmarkRunner` and the module README. Model lines
 * are scripted moves: they stand in for a language model, so a pass measures Autobahn's execution layer only.
 */
data class BenchTask(
    val id: String,
    val category: String,
    val supported: Boolean,
    val unsupportedReason: String?,
    val lines: List<BenchLine>,
)

data class BenchLine(val number: Int, val verb: String, val rest: String)

data class BenchFile(val name: String, val version: String, val tasks: List<BenchTask>)

class BenchFormatException(message: String) : IllegalArgumentException(message)

object BenchmarkFormat {
    const val FORMAT: String = "autobahn-bench 1"
    val CATEGORIES: List<String> = listOf("layout", "automation", "app_control", "combined")

    fun parse(text: String): BenchFile {
        var format: String? = null
        var name = ""
        var version = ""
        val tasks = ArrayList<BenchTask>()
        var id: String? = null
        var category: String? = null
        var supported = true
        var reason: String? = null
        val lines = ArrayList<BenchLine>()
        text.lines().forEachIndexed { i, raw ->
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) return@forEachIndexed
            val verb = line.substringBefore(' ')
            val rest = line.substringAfter(' ', "").trim()
            fun fail(why: String): Nothing = throw BenchFormatException("line ${i + 1}: $why")
            when {
                verb == "@format" -> format = rest
                verb == "@name" -> name = rest
                verb == "@version" -> version = rest
                verb == "task" -> {
                    if (id != null) fail("task $id has no end")
                    id = rest.ifEmpty { fail("a task needs an id") }
                    if (tasks.any { it.id == id }) fail("duplicate task id $id")
                    category = null
                    supported = true
                    reason = null
                    lines.clear()
                }

                id == null -> fail("'$verb' outside a task")
                verb == "category" -> category = rest.takeIf { it in CATEGORIES } ?: fail("unknown category '$rest'")
                verb == "support" -> when {
                    rest == "supported" -> supported = true
                    rest.startsWith("unsupported ") -> {
                        supported = false
                        reason = rest.removePrefix("unsupported ").trim()
                    }

                    else -> fail("support must be 'supported' or 'unsupported <reason>'")
                }

                verb == "end" -> {
                    tasks += BenchTask(
                        id,
                        category ?: fail("task $id has no category"),
                        supported,
                        reason,
                        lines.toList()
                    )
                    id = null
                }

                else -> lines += BenchLine(i + 1, verb, rest)
            }
        }
        if (format != FORMAT) throw BenchFormatException("expected '@format $FORMAT', found '$format'")
        if (id != null) throw BenchFormatException("task $id has no end")
        return BenchFile(name, version, tasks)
    }
}
