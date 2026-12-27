// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.geometry

data class Size(val width: Int, val height: Int) {
    override fun toString(): String = "${width}x$height"
}

/** A pixel rectangle; [x], [y] are the first column/row inside; it spans [width] × [height]. */
data class Rect(val x: Int, val y: Int, val width: Int, val height: Int) {
    val right: Int get() = x + width - 1
    val bottom: Int get() = y + height - 1
    val size: Size get() = Size(width, height)

    fun contains(px: Int, py: Int): Boolean = px in x..right && py in y..bottom

    override fun toString(): String = "${width}x$height+$x+$y"
}

/** How a head unit's touch coordinates relate to the video frame. */
enum class TouchConvention {
    /** The touchscreen spans the shown (visible) area of the frame. Google's DHU convention; the default. */
    SHOWN_AREA,

    /** The touchscreen spans the whole encoded frame, margins included. */
    FULL_FRAME,
}

/** Which side gets the extra row/column of an odd margin. */
enum class MarginSplit { FLOOR_FIRST, CEIL_FIRST }

object ProjectionGeometry {
    /** Smallest visible side accepted. */
    const val MIN_SPAN: Int = 2

    /**
     * The part of the frame the head unit shows: frame minus margins, offset by half of each margin. Null when the
     * margins leave less than [MIN_SPAN] on either axis.
     */
    fun visibleRect(
        frame: Size,
        widthMargin: Int,
        heightMargin: Int,
        split: MarginSplit = MarginSplit.FLOOR_FIRST
    ): Rect? {
        if (widthMargin < 0 || heightMargin < 0) return null
        val w = frame.width - widthMargin
        val h = frame.height - heightMargin
        if (w < MIN_SPAN || h < MIN_SPAN) return null
        val x = if (split == MarginSplit.CEIL_FIRST) (widthMargin + 1) / 2 else widthMargin / 2
        val y = if (split == MarginSplit.CEIL_FIRST) (heightMargin + 1) / 2 else heightMargin / 2
        return Rect(x, y, w, h)
    }

    /** [inner] scaled to fit [outer] keeping its aspect, centred (letterbox primitive). Null for an empty size. */
    fun fitCentred(inner: Size, outer: Size): Rect? {
        if (inner.width <= 0 || inner.height <= 0 || outer.width <= 0 || outer.height <= 0) return null
        val (w, h) = if (outer.width.toLong() * inner.height <= outer.height.toLong() * inner.width) {
            outer.width to (inner.height.toLong() * outer.width / inner.width).toInt()
        } else {
            (inner.width.toLong() * outer.height / inner.height).toInt() to outer.height
        }
        if (w <= 0 || h <= 0) return null
        return Rect((outer.width - w) / 2, (outer.height - h) / 2, w, h)
    }
}

/**
 * Where Autobahn's picture sits in the encoded frame. Under the Fill policy (Autobahn's) the UI is sized to the visible
 * rectangle, so the picture is the visible rectangle and UI pixel (u, v) is frame pixel (picture.x + u, picture.y + v).
 */
data class PicturePlacement(val frame: Size, val picture: Rect) {
    val uiSize: Size get() = picture.size

    fun uiToFrame(u: Int, v: Int): Pair<Int, Int> = (picture.x + u) to (picture.y + v)

    companion object {
        fun fill(
            frame: Size,
            widthMargin: Int,
            heightMargin: Int,
            split: MarginSplit = MarginSplit.FLOOR_FIRST
        ): PicturePlacement? =
            ProjectionGeometry.visibleRect(frame, widthMargin, heightMargin, split)?.let { PicturePlacement(frame, it) }
    }
}

/** A touch mapped to UI pixels. [outside] is true when the touch fell beyond the picture and was clamped to its edge. */
data class MappedTouch(val x: Int, val y: Int, val outside: Boolean)

/**
 * Maps touches in the head unit's touchscreen units to UI pixels. Per axis: touch → frame coordinate (by
 * [convention]), minus the picture's start, scaled from the picture's span to the content's span, rounded once (halves
 * up), clamped to the content, plus the content's start. [content] is where the UI actually lies in UI pixels; by
 * default the whole picture (Fill), which makes a same-size touchscreen an identity mapping.
 */
class TouchMapper(
    private val frame: Size,
    private val visible: Rect,
    private val picture: Rect,
    private val touch: Size,
    private val content: Rect = Rect(0, 0, picture.width, picture.height),
    private val convention: TouchConvention = TouchConvention.SHOWN_AREA,
) {
    init {
        require(touch.width >= ProjectionGeometry.MIN_SPAN && touch.height >= ProjectionGeometry.MIN_SPAN) { "touchscreen too small: $touch" }
        require(picture.width >= ProjectionGeometry.MIN_SPAN && picture.height >= ProjectionGeometry.MIN_SPAN) { "picture too small: $picture" }
    }

    fun map(x: Int, y: Int): MappedTouch {
        val (mx, cx) = axis(
            x,
            touch.width,
            visible.x,
            visible.width,
            frame.width,
            picture.x,
            picture.width,
            content.x,
            content.width
        )
        val (my, cy) = axis(
            y,
            touch.height,
            visible.y,
            visible.height,
            frame.height,
            picture.y,
            picture.height,
            content.y,
            content.height
        )
        return MappedTouch(mx, my, cx || cy)
    }

    private fun axis(
        p0: Int, touchLen: Int, visStart: Int, visLen: Int, frameLen: Int,
        picStart: Int, picLen: Int, conStart: Int, conLen: Int,
    ): Pair<Int, Boolean> {
        var clamped = false
        val p = when {
            p0 < 0 -> {
                clamped = true; 0L
            }

            p0 > touchLen - 1 -> {
                clamped = true; (touchLen - 1).toLong()
            }

            else -> p0.toLong()
        }
        val t = (touchLen - 1).toLong()
        // frame coordinate relative to the picture start = base + p * span / t, kept as one fraction
        val (base, span) = when (convention) {
            TouchConvention.SHOWN_AREA -> (visStart - picStart).toLong() to (visLen - 1).toLong()
            TouchConvention.FULL_FRAME -> (-picStart).toLong() to (frameLen - 1).toLong()
        }
        val num = (base * t + p * span) * (conLen - 1)
        val den = t * (picLen - 1)
        val rounded = Math.floorDiv(2 * num + den, 2 * den)
        val inRange = rounded.coerceIn(0L, (conLen - 1).toLong())
        if (inRange != rounded) clamped = true
        return (inRange + conStart).toInt() to clamped
    }

    companion object {
        /** Autobahn's case: Fill placement, content = picture. */
        fun forFill(
            placement: PicturePlacement,
            visible: Rect,
            touch: Size,
            convention: TouchConvention = TouchConvention.SHOWN_AREA
        ): TouchMapper =
            TouchMapper(placement.frame, visible, placement.picture, touch, convention = convention)
    }
}
