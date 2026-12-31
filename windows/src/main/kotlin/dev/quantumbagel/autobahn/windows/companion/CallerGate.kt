// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import dev.quantumbagel.autobahn.windows.wire.Wire
import java.util.concurrent.atomic.AtomicInteger

/** Decides, call by call, whether the caller may use the companion. */
interface CallerCheck {
    /** True if [callingUid] may make this call. A false answer is counted. */
    fun admit(callingUid: Int): Boolean

    /** How many calls were refused so far. */
    val refused: Int
}

/**
 * Admits exactly one uid: the Autobahn app's, fixed when the companion connected to it (and confirmed the package and
 * signing certificate). Before that, and for every other uid, calls are refused and counted.
 */
class SingleUidGate : CallerCheck {
    private val counter = AtomicInteger()

    @Volatile
    var allowedUid: Int = NOBODY
        private set

    fun allow(uid: Int) {
        require(uid >= 0) { "uid $uid" }
        allowedUid = uid
    }

    fun clear() {
        allowedUid = NOBODY
    }

    override fun admit(callingUid: Int): Boolean {
        val ok = allowedUid != NOBODY && callingUid == allowedUid
        if (!ok) counter.incrementAndGet()
        return ok
    }

    override val refused: Int get() = counter.get()

    private companion object {
        const val NOBODY = -1
    }
}

/** Validation of request fields, kept free of Android types so it is unit-tested on the JVM. */
object RequestRules {
    private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")
    private val CLASS = Regex("\\.?[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*")

    /** Null if fine, else what is wrong. */
    fun checkPane(paneId: Int, generation: Int): String? = when {
        paneId < 0 -> "pane id $paneId"
        generation < 0 -> "generation $generation"
        else -> null
    }

    fun checkSize(width: Int, height: Int, dpi: Int): String? = when {
        width !in Wire.MIN_SIZE_PX..Wire.MAX_SIZE_PX || height !in Wire.MIN_SIZE_PX..Wire.MAX_SIZE_PX -> "size ${width}x$height"
        dpi !in Wire.MIN_DPI..Wire.MAX_DPI -> "density $dpi"
        else -> null
    }

    fun checkTarget(packageName: String?, className: String?): String? = when {
        packageName == null || !PACKAGE.matches(packageName) -> "package name"
        className != null && (className.isEmpty() || !CLASS.matches(className)) -> "class name"
        else -> null
    }

    fun checkDisplayName(name: String): String? = if (DISPLAY_NAME.matches(name)) null else "display name"

    /** Only a link to a place or a route: this is no way to open anything else as the shell user. */
    fun checkLink(link: String?): String? = when {
        link.isNullOrEmpty() || link.length > MAX_LINK -> "link length"
        link.any { it.isISOControl() || it.isWhitespace() } -> "link characters"
        link.substringBefore(':', "") !in MAP_SCHEMES && !link.startsWith(GOOGLE_ROUTE) -> "link scheme"
        else -> null
    }

    /** Words to look up in an app, on one line. */
    fun checkWords(words: String?): String? = when {
        words.isNullOrBlank() || words.length > MAX_WORDS -> "words length"
        words.any { it.isISOControl() || it.category == CharCategory.LINE_SEPARATOR || it.category == CharCategory.PARAGRAPH_SEPARATOR } -> "words characters"
        else -> null
    }

    /** `.Foo` is relative to the package. */
    fun fullClassName(packageName: String, className: String): String =
        if (className.startsWith(".")) packageName + className else className

    /** Touch actions only (masked action; pointer index bits are allowed for POINTER_DOWN/UP). */
    fun checkTouch(action: Int, pointerCount: Int, coordCount: Int): String? {
        val masked = action and 0xff
        return when {
            masked !in TOUCH_ACTIONS -> "action $action"
            pointerCount !in 1..Wire.MAX_POINTERS -> "pointer count $pointerCount"
            coordCount != pointerCount * 4 -> "coordinates"
            (action shr 8) and 0xff >= pointerCount -> "pointer index"
            else -> null
        }
    }

    /**
     * Every coordinate, pressure and size must be a finite number: `NaN` passes `coerceIn` unchanged (security review
     * N3). It could not leave the pane's display, but it is refused rather than injected.
     */
    fun checkCoords(coords: FloatArray): String? =
        coords.indexOfFirst { !it.isFinite() }.takeIf { it >= 0 }?.let { "coordinate $it is not a finite number" }

    /** DOWN, UP, MOVE, CANCEL, POINTER_DOWN, POINTER_UP (MotionEvent values). */
    private val TOUCH_ACTIONS = setOf(0, 1, 2, 3, 5, 6)
    private val MAP_SCHEMES = setOf("geo", "google.navigation", "waze", "om", "osmand.api")

    /** Google Maps takes a route with stops only as this address. Which app gets it is the pane's, never a browser. */
    private const val GOOGLE_ROUTE = "https://www.google.com/maps/dir/?api=1&"
    private const val MAX_LINK = 2_000

    /** Longer than any title, and too short to carry a page away. */
    private const val MAX_WORDS = 200
    private val DISPLAY_NAME = Regex("[a-z][a-z0-9-]{0,39}")
}
