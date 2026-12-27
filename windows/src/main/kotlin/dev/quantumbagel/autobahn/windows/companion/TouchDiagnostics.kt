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
        val keys: List<String>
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
        val windows =
            windowLines(lines).filter { it.displayId == displayId && !it.name.startsWith("PointerEventDispatcherOverlay") }
                .map { "${it.name} {${it.config ?: "?"} ${it.frame ?: ""}}".replace(" }", "}") }
        val app = packageName?.let { pkg ->
            windows.firstOrNull { it.startsWith("$pkg/") }?.substringAfter('{')?.removeSuffix("}")
        }
        return Input(focused, request, app, windows)
    }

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

    /** `[l,t][r,b]` of an [Input.appWindow] text, or null. */
    fun frameOf(appWindow: String?): String? = appWindow?.let { FRAME.find(it)?.value }

    /**
     * Readiness of [packageName] on [displayId] from `dumpsys input`: its window is listed for the display and is
     * neither `NOT_VISIBLE` nor `NOT_TOUCHABLE`, no starting window of it and nothing without an input channel above
     * it is listed there. When no line of the display can be read (another format), `ready = null`: a format change
     * never blocks a pane.
     *
     * The window must also be **at rest**: its frame is the whole display ([width] x [height]), or the same as at the
     * previous look ([previousFrame]); without a size this is not checked. While the opening animation still moves it, a
     * touch was observed to be lost on API 37 although the dispatcher listed the window as touchable and focused.
     */
    fun readiness(
        inputDump: String,
        displayId: Int,
        packageName: String,
        width: Int = -1,
        height: Int = -1,
        previousFrame: String? = null,
    ): Readiness {
        val mine = windowLines(inputDump.lines()).filter { it.displayId == displayId }
        if (mine.isEmpty()) return Readiness(null, "no window line of display $displayId could be read")
        if (mine.all { it.config == null }) return Readiness(
            null,
            "the window lines of display $displayId carry no input state this parser reads"
        )
        val i = parseInput(inputDump, displayId, packageName)
        val splash = i.windows.firstOrNull { it.startsWith("Splash Screen $packageName") }
        val app = i.appWindow
        val cover = coveringSink(i.windows, packageName)
        return when {
            splash != null -> Readiness(false, "a starting window is on the display ($splash)")

            cover != null -> Readiness(false, "${reduce(cover)} covers the display", frameOf(app))
            app == null -> Readiness(false, "$NO_WINDOW $packageName is listed for the display")
            app.contains("NOT_VISIBLE") || app.contains("NOT_TOUCHABLE") ->
                Readiness(false, "the app's window is not visible to input yet ($app)", frameOf(app))

            else -> {
                val frame = frameOf(app)
                val whole = frame == "[0,0][$width,$height]"
                if (width > 0 && height > 0 && frame != null && !whole && frame != previousFrame) {
                    Readiness(false, "the app's window is still moving ($frame)", frame)
                } else {
                    Readiness(
                        true,
                        "window $app, focus ${LogText.packageOf(i.focusedWindow) ?: "none"} (${i.focusRequest ?: "no request"})",
                        frame
                    )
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
                    w.keys.joinToString(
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

    private fun displayOf(line: String): Int? = DISPLAY_FIELD.find(line)?.groupValues?.get(1)?.toIntOrNull()

    private fun isWindowLine(line: String) = WINDOW_LINE.containsMatchIn(line)

    private fun keysOf(line: String) = KEY.findAll(line).map { it.groupValues[1] }.toList()

    /** The field [key]'s value: up to the next `, key=` field or the end. */
    private fun field(line: String, key: String): String? {
        val m = Regex("(?:^|[\\s,{(])${Regex.escape(key)}=").find(line) ?: return null
        val rest = line.substring(m.range.last + 1)
        val end = NEXT_FIELD.find(rest)?.range?.first ?: rest.length
        return rest.substring(0, end).trim()
    }

    private fun nameIn(line: String): String? {
        val m = Regex("(?:^|[\\s,{(])name=").find(line) ?: return null
        val rest = line.substring(m.range.last + 1)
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
        n = n.replaceFirst(Regex("^u\\d+ "), "")
        return n.trim()
    }

    private fun windowLines(lines: List<String>): List<WindowLine> = lines.mapNotNull { l ->
        if (!isWindowLine(l)) return@mapNotNull null
        val display = displayOf(l) ?: return@mapNotNull null
        val name = nameIn(l) ?: return@mapNotNull null
        WindowLine(name, display, configOf(l), FRAME.find(field(l, "frame") ?: "")?.value, keysOf(l))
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
