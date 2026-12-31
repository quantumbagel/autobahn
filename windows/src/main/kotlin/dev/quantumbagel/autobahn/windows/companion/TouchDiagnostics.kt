// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

/**
 * Reads, from `dumpsys input` and `dumpsys window windows` text, what decides whether a touch on a pane's display lands
 * in its app: the window the input dispatcher has focused on that display, the result of the last focus request, how the
 * dispatcher sees the app's own window (its input configuration and frame) and whether a starting window (splash) is
 * still on the display. Pure text parsing, unit-tested on the JVM with excerpts of real API 37 output and synthetic
 * variants (AOSP 14 quoted names, fields in another order or added, a Samsung-like dump); a format it does not
 * recognise gives nulls ("unknown"), never an exception and never "not ready".
 *
 * **Tolerant by design.** A window line is any line `N: name=…` (or starting with `name=`) that carries a
 * `displayId=N` field anywhere; the name may be quoted or not, prefixed by the window token's hash or wrapped as
 * `Window{… u0 …}`; `inputConfig=` is read up to the next `, key=` field; a dump without `inputConfig` (older AOSP
 * printed `visible=` and `flags=`) is translated. When no line of the pane's display can be read at all, the answer is
 * unknown (`ready = null`), and the companion falls back to the older rule.
 */
internal object TouchDiagnostics {
    data class Input(
        /** The dispatcher's focused window on the display (`package/Activity`), null if none. */
        val focusedWindow: String?,
        /** The last focus request's result on the display (`OK`, `NOT_VISIBLE`, …), null if none. */
        val focusRequest: String?,
        /** The app's own window as the dispatcher sees it: input configuration and frame, null if not listed. */
        val appWindow: String?,
        /** Every window the dispatcher lists on the display, top first (name {configuration frame}). */
        val windows: List<String>,
    )

    /** The start of [Readiness.reason] when the app's window is not in the list (see [PaneReadiness]). */
    const val NO_WINDOW = "no window of"

    /** One window line of the dispatcher's list, read tolerantly. */
    private class WindowLine(
        val name: String,
        val displayId: Int,
        val config: String?,
        val frame: String?,
        val line: String,
    )

    fun parseInput(dump: String, displayId: Int, packageName: String?): Input {
        val lines = dump.lines()
        fun section(title: String): List<String> {
            val i = lines.indexOfFirst { it.trim().startsWith(title) }
            if (i < 0) return emptyList()
            val rest = lines[i].trim().removePrefix(title).trim()
            if (rest.isNotEmpty()) return listOf(rest)
            val indent = lines[i].indexOfFirst { !it.isWhitespace() }
            return lines.drop(i + 1).takeWhile { l ->
                val d = l.indexOfFirst { !it.isWhitespace() }
                d > indent && l.trim().startsWith("displayId=")
            }.map { it.trim() }
        }

        fun ofDisplay(l: String) = displayOf(l) == displayId
        val focused = section("FocusedWindows:").firstOrNull(::ofDisplay)
            ?.let { nameIn(it) }?.takeIf { it.isNotEmpty() }
        val request = section("FocusRequests:").firstOrNull(::ofDisplay)
            ?.let { Regex("result='([^']*)'").find(it)?.groupValues?.get(1) }?.takeIf { it.isNotEmpty() }
        val windows = described(linesOf(dump, displayId))
        return Input(focused, request, packageName?.let { appIn(windows, it) }, windows)
    }

    /** Each of a display's window lines as name {configuration frame}. */
    private fun described(mine: List<WindowLine>): List<String> =
        mine.filter { !it.name.startsWith("PointerEventDispatcherOverlay") }
            .map { "${it.name} {${it.config ?: "?"} ${it.frame ?: ""}}".replace(" }", "}") }

    private fun appIn(windows: List<String>, packageName: String): String? =
        windows.firstOrNull { it.startsWith("$packageName/") }?.substringAfter('{')?.removeSuffix("}")

    /** The title of a starting window (`ty=APPLICATION_STARTING`) on [displayId], or null when there is none. */
    fun startingWindow(windowDump: String, displayId: Int): String? {
        for (block in windowDump.split("\n  Window #").drop(1)) {
            if (!block.contains("mDisplayId=$displayId ") || !block.contains("ty=APPLICATION_STARTING")) continue
            return block.lineSequence().first().substringAfter("u0 ", "").substringBefore("}")
                .ifEmpty { "starting window" }
        }
        return null
    }

    /**
     * Whether a touch on [displayId] would reach [packageName]'s own window now; [ready] null: could not tell. [frame] is
     * the window's frame as the dispatcher lists it (`[l,t][r,b]`), for telling a window that is still moving from one at
     * rest.
     */
    data class Readiness(val ready: Boolean?, val reason: String, val frame: String? = null)

    /**
     * A window above [packageName]'s own that takes touches but has no input channel, so a touch on it is dropped: on
     * API 37 the window manager's "transition snapshot" of a display that is being resized. Its name, or null.
     */
    fun coveringSink(windows: List<String>, packageName: String): String? {
        for (w in windows) {
            if (w.startsWith("$packageName/")) return null
            val config = w.substringAfter('{', "")
            if (config.contains("NO_INPUT_CHANNEL") && !config.contains("NOT_TOUCHABLE")) return w.substringBefore(" {")
        }
        return null
    }

    /** Whether Android's own black layer lies on [displayId], which it draws over a display whose power goes off. */
    fun isBlack(inputDump: String, displayId: Int): Boolean =
        windowLines(inputDump.lines()).any { it.displayId == displayId && it.name.startsWith("ColorFade") }

    /** `[l,t][r,b]` of an [Input.appWindow] text, or null. */
    fun frameOf(appWindow: String?): String? = appWindow?.let { FRAME.find(it)?.value }

    /**
     * Readiness of [packageName] on [displayId] from `dumpsys input`: its window is listed for the display and is
     * neither `NOT_VISIBLE` nor `NOT_TOUCHABLE`, no starting window of it and nothing without an input channel above
     * it is listed there. When no line of the display can be read (another format), `ready = null`: a format change
     * never blocks a pane.
     *
     * The window must also be **at rest**: its frame is the whole display ([width] x [height]), or the one it has kept
     * for a while ([restingFrame]); without a size this is not checked. While the opening animation still moves it, a
     * touch was observed to be lost on API 37 although the dispatcher listed the window as touchable and focused.
     *
     * A resize asks this many times in a row, so only the lines of the display are taken apart.
     */
    fun readiness(
        inputDump: String,
        displayId: Int,
        packageName: String,
        width: Int = -1,
        height: Int = -1,
        restingFrame: String? = null,
    ): Readiness {
        val mine = linesOf(inputDump, displayId)
        if (mine.isEmpty()) {
            // Android 13 lists nothing for a new display until its app has a window. The other displays' lines tell that from a text that can't be read.
            return if (windowLines(inputDump.lines()).any { it.config != null }) Readiness(false, "$NO_WINDOW $packageName is listed for the display")
            else Readiness(null, "no window line of display $displayId could be read")
        }
        if (mine.all { it.config == null }) return Readiness(
            null,
            "the window lines of display $displayId carry no input state this parser reads"
        )
        val windows = described(mine)
        val splash = windows.firstOrNull { it.startsWith("Splash Screen $packageName") }
        val app = appIn(windows, packageName)
        val cover = coveringSink(windows, packageName)
        return when {
            splash != null -> Readiness(false, "a starting window is on the display ($splash)")

            cover != null -> Readiness(false, "${reduce(cover)} covers the display", frameOf(app))
            app == null -> Readiness(false, "$NO_WINDOW $packageName is listed for the display")
            app.contains("NOT_VISIBLE") || app.contains("NOT_TOUCHABLE") ->
                Readiness(false, "the app's window is not visible to input yet ($app)", frameOf(app))

            else -> {
                val frame = frameOf(app)
                val whole = frame == "[0,0][$width,$height]"
                if (width > 0 && height > 0 && frame != null && !whole && frame != restingFrame) {
                    Readiness(false, "the app's window is still moving ($frame)", frame)
                } else {
                    Readiness(true, "window $app", frame)
                }
            }
        }
    }

    /**
     * Whether the dispatcher still lists a window of [packageName] on [displayId] (after its task moved away): null
     * when the text has no window line this parser reads at all.
     */
    fun listedOn(inputDump: String, displayId: Int, packageName: String): Boolean? {
        val all = windowLines(inputDump.lines())
        if (all.isEmpty()) return null
        return all.any { it.displayId == displayId && it.name.startsWith("$packageName/") }
    }

    /**
     * What the parser made of [inputDump] for [displayId], for collecting the format of a device in one run: which
     * sections it found, how many lines name the display, and per window line of that display its field names (in
     * order), its input state and frame, with every window name reduced to a package (`pkg/…`) or a kind (`transition
     * snapshot`, `<other window>`). Never an activity, never another app's window title.
     */
    fun capture(inputDump: String, displayId: Int, packageName: String?): String {
        val lines = inputDump.lines()
        val sections = SECTIONS.filter { s -> lines.any { it.trim().startsWith(s) } }
        val mentions = lines.count { displayOf(it) == displayId }
        val all = windowLines(lines)
        val mine = all.filter { it.displayId == displayId }
        val perDisplay = all.groupingBy { it.displayId }.eachCount().toSortedMap()
        val r = packageName?.let { readiness(inputDump, displayId, it) }
        return buildString {
            append("display $displayId: sections ${sections.joinToString(",")}; lines naming it $mentions; ")
            append("window lines per display $perDisplay; readiness ${r?.ready} (${r?.reason?.let(::reduceText)})")
            for (w in mine) append(
                "\n  ${reduce(w.name)} {${w.config ?: "?"}} ${w.frame ?: "no frame"} fields ${
                    keysOf(w.line).joinToString(
                        ","
                    )
                }"
            )
            val unmatched = lines.filter { displayOf(it) == displayId && !isWindowLine(it) }
            for (l in unmatched.take(8)) append("\n  other line fields ${keysOf(l).joinToString(",")}")
        }
    }

    // ------------------------------------------------------------------------------------------------ parsing

    private val SECTIONS = listOf(
        "FocusedApplications:",
        "FocusedWindows:",
        "FocusRequests:",
        "Windows:",
        "TouchStatesByDisplay:",
        "Display:"
    )
    private val FRAME = Regex("\\[-?\\d+,-?\\d+]\\[-?\\d+,-?\\d+]")
    private val DISPLAY_FIELD = Regex("(?:^|[\\s,{(])displayId=(-?\\d+)(?=[,\\s})]|$)")
    private val NEXT_FIELD = Regex(",\\s*[A-Za-z][A-Za-z0-9_.]*=")
    private val KEY = Regex("(?:^|[\\s,{(])([A-Za-z][A-Za-z0-9_.]*)=")
    private val WINDOW_LINE = Regex("^\\s*(?:\\d+:\\s*)?name=")

    /** The window token's hash in front of a window's name in `dumpsys input` ("14e2068 pkg/Activity"). */
    private val HASH = Regex("^[0-9a-f]{5,8} ")
    private val USER = Regex("^u\\d+ ")

    private fun displayOf(line: String): Int? = DISPLAY_FIELD.find(line)?.groupValues?.get(1)?.toIntOrNull()

    private fun isWindowLine(line: String) = WINDOW_LINE.containsMatchIn(line)

    private fun keysOf(line: String) = KEY.findAll(line).map { it.groupValues[1] }.toList()

    /** Where the value of [key] starts in [line], or -1. */
    private fun valueAt(line: String, key: String): Int {
        var i = line.indexOf("$key=")
        while (i > 0 && !line[i - 1].isWhitespace() && line[i - 1] !in ",{(") i = line.indexOf("$key=", i + 1)
        return if (i < 0) -1 else i + key.length + 1
    }

    /** The field [key]'s value: up to the next `, key=` field or the end. */
    private fun field(line: String, key: String): String? {
        val rest = line.substring(valueAt(line, key).also { if (it < 0) return null })
        val end = NEXT_FIELD.find(rest)?.range?.first ?: rest.length
        return rest.substring(0, end).trim()
    }

    private fun nameIn(line: String): String? {
        val rest = line.substring(valueAt(line, "name").also { if (it < 0) return null })
        val raw = if (rest.startsWith("'")) rest.drop(1).substringBefore('\'') else {
            val end = NEXT_FIELD.find(rest)?.range?.first ?: rest.length
            rest.substring(0, end)
        }
        return normalize(raw)
    }

    private fun normalize(raw: String): String {
        var n = raw.trim()
        if (n.startsWith("Window{") && n.endsWith("}")) n = n.removePrefix("Window{").removeSuffix("}")
        n = n.replaceFirst(HASH, "")
        n = n.replaceFirst(USER, "")
        return n.trim()
    }

    private fun windowLines(lines: List<String>): List<WindowLine> = lines.mapNotNull(::windowLine)

    private fun windowLine(l: String): WindowLine? {
        if (!isWindowLine(l)) return null
        val display = displayOf(l) ?: return null
        val name = nameIn(l) ?: return null
        return WindowLine(name, display, configOf(l), FRAME.find(field(l, "frame") ?: "")?.value, l)
    }

    /** The window lines of [displayId], found by its number: the text has thousands of lines, a pane's display ten. */
    private fun linesOf(dump: String, displayId: Int): List<WindowLine> {
        val out = ArrayList<WindowLine>()
        val mark = "displayId=$displayId"
        var at = dump.indexOf(mark)
        while (at >= 0) {
            val start = dump.lastIndexOf('\n', at) + 1
            val end = dump.indexOf('\n', at).let { if (it < 0) dump.length else it }
            windowLine(dump.substring(start, end))?.takeIf { it.displayId == displayId }?.let(out::add)
            at = dump.indexOf(mark, end)
        }
        return out
    }

    /** `inputConfig`, or the same facts from an older format (`visible=false`, `flags` with FLAG_NOT_TOUCHABLE). */
    private fun configOf(line: String): String? {
        field(line, "inputConfig")?.let { return it }
        val visible = field(line, "visible") ?: return null
        val flags = field(line, "flags")?.removePrefix("0x")?.toLongOrNull(16) ?: 0L
        val out = ArrayList<String>()
        if (visible == "false") out += "NOT_VISIBLE"
        if (flags and 0x10L != 0L) out += "NOT_TOUCHABLE"
        return out.joinToString(" | ").ifEmpty { "0x0" }
    }

    /** A window name reduced to its package or kind (never an activity or another app's title). */
    fun reduce(name: String): String = when {
        name.startsWith("transition snapshot") -> "transition snapshot"
        name.startsWith("PointerEventDispatcherOverlay") -> "PointerEventDispatcherOverlay"
        name.startsWith("Splash Screen ") -> "Splash Screen ${name.removePrefix("Splash Screen ").substringBefore(' ')}"
        name.startsWith("ActivityRecordInputSink ") -> "ActivityRecordInputSink ${
            name.removePrefix("ActivityRecordInputSink ").substringBefore('/')
        }"

        name.contains('/') -> name.substringBefore('/').substringAfterLast(' ') + "/…"
        else -> "<other window>"
    }

    /** [text] with every `pkg/Activity` reduced to `pkg/…`. */
    fun reduceText(text: String): String =
        Regex("([A-Za-z][\\w.]*)/[\\w.$]+").replace(text) { "${it.groupValues[1]}/…" }
}
