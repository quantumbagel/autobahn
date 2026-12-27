// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.tiles

import dev.quantumbagel.autobahn.media.TransportLayout
import dev.quantumbagel.autobahn.media.TransportStyle
import dev.quantumbagel.autobahn.media.transportLayout

/*
 * How the adaptive tiles divide their window. The breakpoints use display dp so they can be tested on the JVM.
 */

private const val MIN_COVER_DP = 48f

internal enum class ProgressStyle { NONE, BAR, TIMES }

/**
 * What the transport leaves room for: cover and credits side by side, or the cover on top in a tall, narrow window,
 * and the progress under them. Credits come before the cover and the progress when there is not room for all.
 *
 * @property leftDp the left edge of that room, which is [widthDp] by [heightDp] and starts at [topDp].
 */
internal data class MusicLayout(
    val transport: TransportLayout,
    val leftDp: Float,
    val topDp: Float,
    val widthDp: Float,
    val heightDp: Float,
    val stacked: Boolean,
    val coverDp: Float,
    val titleSp: Float,
    val detailSp: Float,
    val titleLines: Int,
    val showDetail: Boolean,
    val progress: ProgressStyle,
    val progressDp: Float,
    val barDp: Float,
    val timeSp: Float,
    val gapDp: Float,
)

/** Line height of the credits as a multiple of their font size. */
internal const val CREDIT_LINE = 1.25f

/** Between the credits and the progress under them. */
internal const val PROGRESS_GAP_DP = 8f

/** [infoBottomDp]: where the cover and credits end, when there is more than the transport under them. */
internal fun musicLayout(
    widthDp: Float, heightDp: Float, fontScale: Float, hasProgress: Boolean, infoBottomDp: Float? = null,
): MusicLayout {
    val transport = transportLayout(widthDp.toDouble(), heightDp.toDouble())
    val wide = widthDp >= 560f && heightDp >= 300f
    val tall = widthDp < 560f && heightDp >= 410f
    val padding = (widthDp * 0.06f).coerceIn(14f, 36f)
    val gap = (widthDp * 0.04f).coerceIn(12f, if (wide) 64f else 24f)
    val inline = transport.style == TransportStyle.INLINE
    val edge = if (transport.style == TransportStyle.BELOW) 4f else 8f
    val width = ((if (inline) transport.left.toFloat() - gap else widthDp - padding) - padding).coerceAtLeast(0f)
    val height = ((if (inline) heightDp else infoBottomDp ?: transport.top.toFloat()) - 2 * edge).coerceAtLeast(0f)
    val title = when {
        wide -> (widthDp * 0.046f).coerceIn(26f, 50f)
        tall -> (widthDp * 0.08f).coerceIn(26f, 38f)
        heightDp < 184f -> (widthDp * 0.056f).coerceIn(18f, 24f)
        else -> minOf(widthDp * 0.068f, heightDp * 0.1f).coerceIn(20f, 33f)
    }.coerceAtMost(height / (CREDIT_LINE * fontScale))
    val detail = when {
        wide -> (widthDp * 0.028f).coerceIn(18f, 26f)
        tall -> (widthDp * 0.052f).coerceIn(18f, 23f)
        else -> minOf(widthDp * 0.046f, heightDp * 0.09f).coerceIn(16f, 21f)
    }
    val titleLine = title * CREDIT_LINE * fontScale
    val detailLine = detail * CREDIT_LINE * fontScale

    val bar = (heightDp * 0.012f).coerceIn(4f, 6f)
    val time = (minOf(widthDp, heightDp) * 0.04f).coerceIn(16f, 19f)
    val timeLine = time * CREDIT_LINE * fontScale
    val spare = height - titleLine - detailLine - PROGRESS_GAP_DP
    val progress = when {
        !hasProgress || spare < bar -> ProgressStyle.NONE
        spare >= timeLine && width >= 200f * fontScale -> ProgressStyle.TIMES
        else -> ProgressStyle.BAR
    }
    val progressHeight = when (progress) {
        ProgressStyle.NONE -> 0f
        ProgressStyle.BAR -> bar
        ProgressStyle.TIMES -> timeLine
    }
    val room = if (progress == ProgressStyle.NONE) height else height - PROGRESS_GAP_DP - progressHeight
    val lines = if (room >= 2 * titleLine + detailLine) 2 else 1

    val stackedCover = minOf(width, widthDp * 0.76f, room - lines * titleLine - detailLine - gap)
    val stacked = tall && stackedCover >= 112f
    val sideCover = minOf(
        room,
        widthDp * (if (wide) 0.39f else 0.3f),
        // The title keeps a readable width; the cover is what gives way.
        width - gap - (if (wide) 240f else 128f) * fontScale,
    ).coerceAtMost(if (wide) 425f else 140f)
    return MusicLayout(
        transport = transport,
        leftDp = padding,
        topDp = edge,
        widthDp = width,
        heightDp = height,
        stacked = stacked,
        coverDp = when {
            stacked -> stackedCover.coerceAtMost(365f)
            sideCover >= MIN_COVER_DP -> sideCover
            else -> 0f
        },
        titleSp = title,
        detailSp = detail,
        titleLines = lines,
        showDetail = room >= titleLine + detailLine,
        progress = progress,
        progressDp = progressHeight,
        barDp = bar,
        timeSp = time,
        gapDp = gap,
    )
}

/**
 * Equal readings in one instrument: columns, or in a narrow or very tall window a list with the value at the end.
 *
 * @property count how many of the readings fit, most important first.
 * @property valueWidthDp the room for one value.
 */
internal data class ReadingsLayout(
    val list: Boolean,
    val count: Int,
    val valueWidthDp: Float,
    val numeralDp: Float,
    val rowDp: Float,
    val gapDp: Float,
    val paddingDp: Float,
)

internal const val READINGS_EDGE_DP = 12f
internal const val READINGS_COLUMN_GAP_DP = 12f
internal const val READINGS_LABEL_GAP_DP = 4f

/** Two lines of body text: what a missing value needs to say why it is missing. */
private const val REASON_DP = 44f
private const val TITLE_DP = 22f

/** The one line under a missing value that says why, and the least height of a number or its dash. */
private const val WHY_DP = 26f
private const val LEAST_VALUE_DP = 24f

/**
 * What a tile with nothing to show has room for. In a short window the title gets smaller and the detail keeps at least
 * its first line, because that is where the next step is.
 */
internal data class EmptyLayout(val icon: Boolean, val largeTitle: Boolean, val detailLines: Int, val gapDp: Float)

/** [roomDp]: the window's height without its padding. The title may take two lines. */
internal fun emptyLayout(roomDp: Float, fontScale: Float, detail: Boolean): EmptyLayout {
    val large = roomDp >= (if (detail) 8f + (56f + 2 * 26f) * fontScale else 56f * fontScale)
    val gap = if (large) 8f else 4f
    val left = roomDp - gap - (if (large) 56f else 48f) * fontScale
    return EmptyLayout(
        icon = roomDp >= 44f + (if (detail) 142f else 56f) * fontScale,
        largeTitle = large,
        detailLines = if (detail) (left / ((if (large) 26f else 22f) * fontScale)).toInt().coerceIn(1, 3) else 0,
        gapDp = gap,
    )
}

internal fun readingsLayout(widthDp: Float, heightDp: Float, fontScale: Float, available: Int): ReadingsLayout {
    val padding = (widthDp * 0.06f).coerceIn(16f, 72f)
    val width = (widthDp - 2 * padding).coerceAtLeast(0f)
    val gap = if (heightDp >= 280f) (heightDp * 0.05f).coerceIn(12f, 42f) else (heightDp * 0.07f).coerceIn(8f, 42f)
    val list = widthDp < 260f * fontScale || (widthDp < 520f && heightDp >= 550f)
    if (list) {
        val numeral = minOf(widthDp * 0.14f, heightDp * 0.09f, 64f).coerceAtLeast(30f) * fontScale
        val row = maxOf(numeral * NUMERAL_LINE, REASON_DP * fontScale)
        val room = heightDp - 2 * READINGS_EDGE_DP - TITLE_DP * fontScale - gap
        return ReadingsLayout(
            list = true,
            count = (room / row).toInt().coerceIn(minOf(1, available), available),
            valueWidthDp = width * 0.6f,
            numeralDp = numeral,
            rowDp = row,
            gapDp = gap,
            paddingDp = padding,
        )
    }
    val count = minOf(available, if (widthDp >= 520f) 3 else 2)
    val target = if (widthDp >= 520f) minOf(widthDp * 0.08f, heightDp * 0.24f).coerceIn(32f, 76f)
    else minOf(widthDp * 0.11f, heightDp * 0.26f).coerceIn(30f, 68f)
    // The tile's title and the label under each value keep their lines; the number takes what is left.
    val room = heightDp - 2 * READINGS_EDGE_DP - 2 * TITLE_DP * fontScale - gap - READINGS_LABEL_GAP_DP
    val numeral = minOf(target * fontScale, room / NUMERAL_LINE).coerceAtLeast(MIN_NUMERAL_DP)
    return ReadingsLayout(
        list = false,
        count = count,
        valueWidthDp = (width - READINGS_COLUMN_GAP_DP * (count - 1)) / count.coerceAtLeast(1),
        numeralDp = numeral,
        rowDp = maxOf(numeral * NUMERAL_LINE, REASON_DP * fontScale),
        gapDp = gap,
        paddingDp = padding,
    )
}

/**
 * One reading that matters most, with the next one (the gear) beside it where there is width and below it where there
 * is height. [extraRows] more follow in rows of their own, only in room the large number does not want.
 *
 * @property showReason why the value is missing, under its dash: the first thing to go beside a warning.
 */
internal data class VehicleLayout(
    val beside: Boolean,
    val showSecondary: Boolean,
    val showHeadline: Boolean,
    val showReason: Boolean,
    val extraRows: Int,
    val numeralDp: Float,
    val primaryWidthDp: Float,
    val secondaryWidthDp: Float,
    val paddingDp: Float,
)

/** [statusLine]: a warning has a line of its own under the name, where both do not fit beside each other. */
internal fun vehicleLayout(
    widthDp: Float,
    heightDp: Float,
    fontScale: Float,
    unknown: Boolean,
    headline: Boolean,
    secondaryCount: Int = 1,
    statusLine: Boolean = false,
): VehicleLayout {
    val hasSecondary = secondaryCount > 0
    val padding = (widthDp * 0.06f).coerceIn(16f, 72f)
    val width = (widthDp - 2 * padding).coerceAtLeast(0f)
    val beside = hasSecondary && widthDp >= 360f * fontScale
    val secondary = beside || (hasSecondary && heightDp >= 180f * fontScale)
    // Everything but the number has a fixed height; the number gets what is left, up to its share of the window.
    var left = heightDp - 2 * READINGS_EDGE_DP - TITLE_DP * fontScale
    if (statusLine) left -= TITLE_DP * fontScale
    val reason = unknown && left - WHY_DP * fontScale >= LEAST_VALUE_DP * NUMERAL_LINE
    if (reason) left -= WHY_DP * fontScale
    val row = VEHICLE_ROW_DP * fontScale
    if (secondary && !beside) left -= row
    val explained = headline && heightDp >= 220f && left - 8f - REASON_DP * fontScale >= 32f * NUMERAL_LINE
    if (explained) left -= 8f + REASON_DP * fontScale
    val target = minOf(widthDp * (if (beside) 0.2f else 0.34f), heightDp * 0.36f, 120f) * fontScale
    var extra = 0
    while (secondary && extra < secondaryCount - 1 && left - row >= target * NUMERAL_LINE) {
        left -= row
        extra++
    }
    val primary = if (beside) width * 0.6f else width
    return VehicleLayout(
        beside = beside,
        showSecondary = secondary,
        showHeadline = explained,
        showReason = reason,
        extraRows = extra,
        numeralDp = minOf(target, left / NUMERAL_LINE).coerceAtLeast(LEAST_VALUE_DP),
        primaryWidthDp = primary,
        secondaryWidthDp = (width - primary - READINGS_COLUMN_GAP_DP).coerceAtLeast(0f),
        paddingDp = padding,
    )
}

/** A reading as one line of a list. */
internal const val VEHICLE_ROW_DP = 28f

/** Height of a line of numerals as a multiple of their size. */
internal const val NUMERAL_LINE = 1.2f

internal const val UNIT_GAP_DP = 8f

/** A unit's size beside a numeral of [numeralDp]. */
internal fun unitDp(numeralDp: Float): Float = maxOf(numeralDp * 0.42f, 16f)

/** The largest size up to [targetDp] at which [text] and its [unit] fit on one line of [widthDp]. */
internal fun numeralDp(targetDp: Float, widthDp: Float, text: String, unit: String?): Float {
    val digits = text.length.coerceAtLeast(1) * GLYPH_EM
    if (unit.isNullOrEmpty()) return minOf(targetDp, widthDp / digits).coerceAtLeast(MIN_NUMERAL_DP)
    val letters = unit.length * GLYPH_EM
    val room = widthDp - UNIT_GAP_DP
    val scaled = room / (digits + letters * 0.42f)
    val fit = if (unitDp(scaled) > 16f) scaled else (room - letters * 16f) / digits
    return minOf(targetDp, fit).coerceAtLeast(MIN_NUMERAL_DP)
}

/** A generous average advance of the system font's digits and letters. */
private const val GLYPH_EM = 0.6f
private const val MIN_NUMERAL_DP = 14f
