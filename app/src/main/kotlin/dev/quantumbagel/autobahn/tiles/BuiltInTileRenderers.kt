// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.tiles

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.clock.ClockReading
import dev.quantumbagel.autobahn.core.screen.PaneId
import dev.quantumbagel.autobahn.drive.CarConnection
import dev.quantumbagel.autobahn.drive.CarDataLine
import dev.quantumbagel.autobahn.drive.ReadingLine
import dev.quantumbagel.autobahn.drive.ShownValue
import dev.quantumbagel.autobahn.drive.TripTileModel
import dev.quantumbagel.autobahn.drive.VehicleFrame
import dev.quantumbagel.autobahn.drive.VehicleTileModel
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.display.UnitChoice
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.vehicle.policy.LinkState
import dev.quantumbagel.autobahn.vehicle.signals.SignalId
import dev.quantumbagel.autobahn.vehicle.signals.SignalValue
import dev.quantumbagel.autobahn.vehicle.signals.Signals
import dev.quantumbagel.autobahn.vehicle.signals.UnknownReason
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

/** Numerals that keep their width as they change, so a ticking value never moves its neighbours. */
internal val TABULAR = TextStyle(fontFeatureSettings = "tnum")

/** The room a tile leaves around its content. */
internal val TILE_PADDING = Dash.space6

/** [TILE_PADDING], or half of it in a window where that room is worth more to the content. */
private fun tilePadding(width: Dp, height: Dp): Dp = if (minOf(width, height) < 180.dp) Dash.space3 else TILE_PADDING

/** A size in the surface's dp as a font size that ignores text scale (for numerals sized to fill their window). */
@Composable
internal fun Dp.asFixedSp(): TextUnit = with(LocalDensity.current) { this@asFixedSp.toSp() }

/** The quiet name of a tile, with its icon: says what the numbers below are, and nothing more. */
@Composable
internal fun TileTitle(@StringRes title: Int, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null) =
    TileTitle(stringResource(title), modifier, icon)

@Composable
private fun TileTitle(title: String, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null) {
    val muted = LocalPalette.current.onSurfaceMuted.toColor()
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Icon(painterResource(icon), contentDescription = null, tint = muted, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(Dash.space2))
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * What a tile says when it has nothing to show: an icon, what is the case in a few words, and at most one more line.
 * One of these fills the tile; a tile never stacks several versions of "nothing here".
 */
@Composable
internal fun TileEmpty(
    @DrawableRes icon: Int,
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    warning: Boolean = false,
) {
    val palette = LocalPalette.current
    BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val scale = LocalDensity.current.fontScale
        val padding = tilePadding(maxWidth, maxHeight)
        val layout = emptyLayout((maxHeight - padding * 2).value, scale, detail != null)
        Column(
            Modifier.padding(padding),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(layout.gapDp.dp),
        ) {
            if (layout.icon) {
                Icon(
                    painterResource(icon), contentDescription = null,
                    tint = (if (warning) palette.warning else palette.onSurfaceMuted).toColor(),
                    modifier = Modifier.size(36.dp),
                )
            }
            Text(
                title,
                style = MaterialTheme.typography.run { if (layout.largeTitle) titleLarge else titleMedium },
                color = palette.onSurface.toColor(),
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.run { if (layout.largeTitle) bodyLarge else bodyMedium },
                    color = palette.onSurfaceMuted.toColor(),
                    textAlign = TextAlign.Center,
                    maxLines = layout.detailLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The clock: the time large and light, AM or PM when the locale uses a 12-hour clock, and the date. */
class ClockTileRenderer(private val reading: StateFlow<ClockReading>) : TileRenderer {
    override val title: Int get() = R.string.tile_clock

    @Composable
    override fun Content(context: TileContext) {
        val r by reading.collectAsStateWithLifecycle()
        val palette = LocalPalette.current
        val scale = LocalDensity.current.fontScale
        val padding = tilePadding(context.widthDp.dp, context.heightDp.dp)
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
            val trackWidth = if (maxWidth >= 280.dp && maxHeight >= 224.dp) minOf(maxWidth * 0.84f, 400.dp) else null
            val chars = r.time.length + if (r.dayPeriod != null) 1.6f else 0f
            val below = 28f * scale + if (trackWidth != null) 36f else 0f
            val size = minOf(
                maxHeight.value * 0.56f, (maxHeight.value - below) / NUMERAL_LINE, maxWidth.value / (chars * 0.56f),
            ).coerceIn(12f, 168f).dp
            // Time, AM or PM and the date are one thing to hear.
            Column(
                Modifier.semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(
                        text = r.time,
                        style = TABULAR,
                        fontSize = size.asFixedSp(),
                        fontWeight = FontWeight.Light,
                        color = palette.onSurface.toColor(),
                        maxLines = 1,
                    )
                    r.dayPeriod?.let {
                        Text(
                            text = it,
                            fontSize = (size * 0.28f).coerceAtLeast(16.dp).asFixedSp(),
                            color = palette.onSurfaceMuted.toColor(),
                            maxLines = 1,
                            modifier = Modifier.padding(start = 8.dp, bottom = size * 0.16f),
                        )
                    }
                }
                if (trackWidth != null) {
                    MinuteTrack(r.minute, Modifier.width(trackWidth).height(24.dp))
                    Spacer(Modifier.height(Dash.space3))
                }
                Text(
                    text = r.date,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Normal,
                    color = palette.onSurfaceMuted.toColor(),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** A minute scale that advances with the same reading as the digits, without a separate animation clock. */
@Composable
private fun MinuteTrack(minute: Int, modifier: Modifier) {
    val palette = LocalPalette.current
    val accent = palette.accent.toColor()
    val tick = palette.onSurfaceMuted.toColor()
    Canvas(modifier) {
        val inset = 2.dp.toPx()
        val step = (size.width - 2 * inset) / 59f
        repeat(60) { index ->
            val current = index == minute
            val major = index % 5 == 0
            val half = when {
                current -> 10.dp
                major -> 6.dp
                else -> 2.dp
            }.toPx()
            val x = inset + step * index
            drawLine(
                if (current) accent else tick.copy(alpha = if (major) 0.72f else 0.36f),
                Offset(x, center.y - half), Offset(x, center.y + half),
                strokeWidth = if (current) 4.dp.toPx() else 1.dp.toPx(), cap = StrokeCap.Round,
            )
        }
    }
}

/**
 * The test counter, for developers and the acceptance tests: the count, large. The whole window is the tap target;
 * the count lives in `:core`'s CounterState. It is not part of any starter layout.
 */
class CounterTileRenderer(private val counts: StateFlow<Map<PaneId, Long>>) : TileRenderer {
    override val title: Int get() = R.string.tile_counter

    @Composable
    override fun Content(context: TileContext) {
        val all by counts.collectAsState()
        val count = all[context.pane] ?: 0L
        val palette = LocalPalette.current
        BoxWithConstraints(Modifier.fillMaxSize().padding(TILE_PADDING)) {
            val text = String.format(LocalLocale.current.platformLocale, "%d", count)
            val size = minOf(maxHeight.value * 0.5f, maxWidth.value / (maxOf(2, text.length) * 0.62f), 168f)
                .coerceAtLeast(12f).dp
            TileTitle(R.string.tile_counter, Modifier.align(Alignment.TopStart), R.drawable.ic_counter)
            Text(
                text = text,
                style = TABULAR,
                fontSize = size.asFixedSp(),
                fontWeight = FontWeight.Light,
                color = palette.onSurface.toColor(),
                maxLines = 1,
                modifier = Modifier.align(Alignment.Center),
            )
            Text(
                text = stringResource(R.string.counter_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = palette.onSurfaceMuted.toColor(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

/**
 * Read-only vehicle data: one reading large with its unit, and the gear. Without a car it says so once, and shows no
 * rows of "Unknown". A reading without a fresh value is a dash with the reason under it, never a number, and never
 * "Park" unless the car says so.
 */
class VehicleTileRenderer(
    private val frames: StateFlow<VehicleFrame>,
    private val units: () -> StateFlow<UnitChoice> = { AUTOMATIC_UNITS },
) : TileRenderer {
    override val title: Int get() = R.string.tile_vehicle

    override val configurable: Boolean get() = true

    @Composable
    override fun settings(): List<TileSetting> {
        val frame by frames.collectAsStateWithLifecycle()
        val view = frame.view
        val connected = view.link is LinkState.Connected
        val absent = stringResource(R.string.tile_setting_reading_absent)
        val options = VehicleTileModel.readings(view.signals.registry).map { signal ->
            TileOption(
                signal.id.value, readingChoice(signal.id, signal.label),
                absent.takeIf { connected && view.signals.reading(signal.id).value is SignalValue.Unknown },
            )
        }
        return listOf(TileSetting(VehicleTileModel.READING, stringResource(R.string.tile_setting_reading), options))
    }

    @Composable
    override fun Content(context: TileContext) {
        val frame by frames.collectAsStateWithLifecycle()
        val primaryId = context.config[VehicleTileModel.READING]?.let { runCatching { SignalId(it) }.getOrNull() }
            ?: VehicleTileModel.DEFAULT_PRIMARY
        val locale = LocalLocale.current.platformLocale
        val choice by remember { units() }.collectAsStateWithLifecycle()
        val model = remember(frame, primaryId, locale, choice) {
            VehicleTileModel.from(frame.view, frame.simulated, primaryId, choice.units(locale))
        }
        if (model.connection == CarConnection.NONE) {
            TileEmpty(R.drawable.ic_car, stringResource(R.string.vehicle_no_car))
            return
        }
        if (model.connection == CarConnection.LOST) {
            TileEmpty(R.drawable.ic_car, stringResource(R.string.vehicle_link_lost), warning = true)
            return
        }
        val palette = LocalPalette.current
        val muted = palette.onSurfaceMuted.toColor()
        val scale = LocalDensity.current.fontScale
        val narrow = context.widthDp < 260f * scale
        val status = vehicleStatus(model)
        val lowFuelSaid = status == VehicleStatus.LOW_FUEL
        // The other two say something about every number here. This one does not say which reading the number is.
        val statusLine = lowFuelSaid && narrow
        val secondary = if (lowFuelSaid) model.secondary.filter { it.id != Signals.FUEL_LOW } else model.secondary
        val name = signalLabel(model.primary.id, model.primary.label)
        val reason = (model.primary.value as? ShownValue.Unknown)?.let { stringResource(unknownReason(it.reason)) }
        val spoken = stringResource(R.string.reading_spoken, name, reason ?: smallValue(model.primary.value))
        val layout = vehicleLayout(
            context.widthDp, context.heightDp, scale,
            unknown = reason != null, headline = status == VehicleStatus.DATA_STOPPED,
            secondaryCount = secondary.size, statusLine = statusLine,
        )
        val beside = secondary.take(if (layout.beside) 1 else 0)
        val rows = secondary.drop(beside.size)
            .take(layout.extraRows + if (layout.showSecondary && !layout.beside) 1 else 0)
        Column(
            Modifier.fillMaxSize().padding(horizontal = layout.paddingDp.dp, vertical = READINGS_EDGE_DP.dp),
        ) {
            TileHeader(
                name, R.drawable.ic_speed, status?.text.takeUnless { statusLine },
                warning = status?.warning == true, narrow = narrow, nameSpoken = false,
            )
            if (statusLine && status != null) StatusText(status.text, status.warning)
            Spacer(Modifier.weight(1f))
            Row(
                horizontalArrangement = Arrangement.spacedBy(READINGS_COLUMN_GAP_DP.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // The name is at the top of the window; heard, it belongs to the number.
                Column(
                    Modifier.width(layout.primaryWidthDp.dp)
                        .semantics(mergeDescendants = true) { contentDescription = spoken },
                ) {
                    FittedValue(
                        model.primary.value, layout.numeralDp, layout.primaryWidthDp, warning = model.warnsAt(model.primary),
                    )
                    if (reason != null && layout.showReason) {
                        Text(
                            reason, style = MaterialTheme.typography.bodyLarge,
                            color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                beside.forEach { line ->
                    Column(Modifier.width(layout.secondaryWidthDp.dp).semantics(mergeDescendants = true) {}) {
                        FittedValue(
                            line.value, layout.numeralDp * 0.6f, layout.secondaryWidthDp, warning = model.warnsAt(line),
                        )
                        ReadingLabel(signalLabel(line.id, line.label))
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            rows.forEach { line ->
                val low = model.warnsAt(line)
                Row(
                    Modifier.semantics(mergeDescendants = true) {},
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val label = if (low && !lowFuelSaid) stringResource(R.string.signal_fuel_low) else signalLabel(line.id, line.label)
                    ReadingLabel(label, Modifier.weight(1f))
                    Text(
                        smallValue(line.value),
                        style = MaterialTheme.typography.titleLarge,
                        color = when {
                            low -> palette.warning.toColor()
                            line.value is ShownValue.Unknown -> muted
                            else -> palette.onSurface.toColor()
                        },
                        maxLines = 1,
                    )
                }
            }
            // What to do about it. Why, and what it means for Park and automations, is on the Car page.
            if (layout.showHeadline) {
                Spacer(Modifier.height(Dash.space2))
                Text(
                    text = stringResource(R.string.vehicle_reconnect),
                    style = MaterialTheme.typography.bodyMedium,
                    color = muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The one thing the vehicle tile says about all it shows, the most important first. */
internal enum class VehicleStatus(@get:StringRes val text: Int, val warning: Boolean) {
    /** Everything below is old. */
    DATA_STOPPED(R.string.vehicle_sensors_lost, true),

    /** Not a real car, so none of its warnings is real either. */
    SIMULATED(R.string.vehicle_simulated, false),
    LOW_FUEL(R.string.signal_fuel_low, true),
}

internal fun vehicleStatus(model: VehicleTileModel): VehicleStatus? = when {
    model.gear?.carDataHeadline is CarDataLine.SensorsLost -> VehicleStatus.DATA_STOPPED
    model.simulatedSession -> VehicleStatus.SIMULATED
    model.lowFuel -> VehicleStatus.LOW_FUEL
    else -> null
}

/** Whether [line] is what the car's low-fuel warning is about, wherever in the tile it stands. */
internal fun VehicleTileModel.warnsAt(line: ReadingLine): Boolean =
    lowFuel && (line.id == Signals.FUEL_LEVEL || line.id == Signals.FUEL_LOW)

/** A reading in the list to choose from, where no number beside it says what a short name means. */
@Composable
private fun readingChoice(id: SignalId, given: String): String = when (id) {
    Signals.OUTSIDE_TEMP -> stringResource(R.string.car_offer_outside)
    Signals.FUEL_RANGE -> stringResource(R.string.reading_fuel_range)
    Signals.TRIP_DISTANCE -> stringResource(R.string.reading_trip_distance)
    else -> signalLabel(id, given)
}

/** For a host without the setting. */
private val AUTOMATIC_UNITS: StateFlow<UnitChoice> = MutableStateFlow(UnitChoice.AUTOMATIC)

/** A signal in the interface's words; one from an extension brings its own ([given]). */
@Composable
internal fun signalLabel(id: SignalId, given: String): String = when (id) {
    Signals.SPEED -> stringResource(R.string.signal_speed)
    Signals.GEAR -> stringResource(R.string.signal_gear)
    Signals.PARKING_BRAKE -> stringResource(R.string.signal_parking_brake)
    Signals.FUEL_LEVEL -> stringResource(R.string.signal_fuel_level)
    Signals.FUEL_LOW -> stringResource(R.string.signal_fuel_low)
    Signals.FUEL_RANGE -> stringResource(R.string.signal_fuel_range)
    Signals.BATTERY_LEVEL -> stringResource(R.string.signal_battery_level)
    Signals.OUTSIDE_TEMP -> stringResource(R.string.signal_outside_temp)
    Signals.ODOMETER -> stringResource(R.string.trip_odometer)
    Signals.TRIP_DISTANCE -> stringResource(R.string.trip_distance)
    else -> given
}

/**
 * The trip as one instrument: the car's trip distance, how long this connection has lasted and the odometer, as many
 * as fit. With no car it says so once and shows no numbers. There is no route or remaining distance here, because
 * neither the car nor the navigation app gives Autobahn one.
 */
class TripTileRenderer(
    private val frames: StateFlow<VehicleFrame>,
    private val units: () -> StateFlow<UnitChoice> = { AUTOMATIC_UNITS },
) : TileRenderer {
    override val title: Int get() = R.string.tile_trip

    private class Reading(@param:StringRes val label: Int, val value: ShownValue, val spoken: String? = null)

    @Composable
    override fun Content(context: TileContext) {
        val frame by frames.collectAsStateWithLifecycle()
        val locale = LocalLocale.current.platformLocale
        val choice by remember { units() }.collectAsStateWithLifecycle()
        val model = remember(frame, locale, choice) { TripTileModel.from(frame, choice.units(locale)) }
        if (model.connection == CarConnection.NONE) {
            TileEmpty(R.drawable.ic_trip, stringResource(R.string.vehicle_no_car))
            return
        }
        if (model.connection == CarConnection.LOST) {
            TileEmpty(R.drawable.ic_trip, stringResource(R.string.vehicle_link_lost), warning = true)
            return
        }
        val time = model.elapsedMs?.let { elapsed(it, locale) }
        // The same reason under both would fill the window with it.
        val noTrip = time != null && !model.simulatedSession && sendsNoTrip(model.distance.value, model.odometer.value)
        val readings = if (noTrip) listOfNotNull(time) else listOfNotNull(
            Reading(R.string.adaptive_trip_distance, model.distance.value),
            time,
            Reading(R.string.trip_odometer, model.odometer.value),
        )
        val scale = LocalDensity.current.fontScale
        val layout = readingsLayout(context.widthDp, context.heightDp, scale, readings.size)
        val shown = readings.take(layout.count)
        val outline = LocalPalette.current.outline.toColor()
        Column(
            Modifier.fillMaxSize().padding(horizontal = layout.paddingDp.dp, vertical = READINGS_EDGE_DP.dp),
            verticalArrangement = Arrangement.spacedBy(layout.gapDp.dp, Alignment.CenterVertically),
        ) {
            TileHeader(
                stringResource(R.string.trip_distance), R.drawable.ic_trip,
                status = when {
                    model.simulatedSession -> R.string.vehicle_simulated
                    noTrip -> R.string.trip_not_sent
                    else -> null
                },
                warning = false, narrow = context.widthDp < 260f * scale,
            )
            if (layout.list) {
                Column {
                    shown.forEachIndexed { index, reading ->
                        Row(
                            Modifier.fillMaxWidth().height(layout.rowDp.dp)
                                .drawBehind {
                                    if (index > 0) drawLine(outline, Offset.Zero, Offset(size.width, 0f), 1.dp.toPx())
                                }
                                .spoken(reading),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ReadingLabel(stringResource(reading.label), Modifier.weight(1f))
                            ValueOrReason(reading.value, layout, TextAlign.End)
                        }
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(READINGS_COLUMN_GAP_DP.dp)) {
                    shown.forEach { reading ->
                        Column(
                            Modifier.width(layout.valueWidthDp.dp).spoken(reading),
                            verticalArrangement = Arrangement.spacedBy(READINGS_LABEL_GAP_DP.dp),
                        ) {
                            Box(Modifier.height(layout.rowDp.dp), contentAlignment = Alignment.BottomStart) {
                                ValueOrReason(reading.value, layout, TextAlign.Start)
                            }
                            ReadingLabel(stringResource(reading.label))
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun elapsed(ms: Long, locale: Locale): Reading {
        val (h, m) = TripTileModel.hoursMinutes(ms)
        val value = if (h == 0L) {
            ShownValue.Number(String.format(locale, "%d", m), stringResource(R.string.adaptive_unit_minutes))
        } else {
            ShownValue.Number(String.format(locale, "%d:%02d", h, m), stringResource(R.string.adaptive_unit_hours))
        }
        val minutes = pluralStringResource(R.plurals.trip_minutes, m.toInt(), m.toInt())
        val hours = pluralStringResource(R.plurals.trip_hours, h.toInt(), h.toInt())
        val spoken = when {
            h == 0L -> minutes
            m == 0L -> hours
            else -> stringResource(R.string.trip_hours_minutes, hours, minutes)
        }
        return Reading(R.string.adaptive_trip_connected, value, stringResource(R.string.trip_connected_for, spoken))
    }

    private fun Modifier.spoken(reading: Reading): Modifier =
        if (reading.spoken == null) semantics(mergeDescendants = true) {}
        else clearAndSetSemantics { text = AnnotatedString(reading.spoken) }

    /** The number, or in its place why there is none: the same room, and no figure that could be misread. */
    @Composable
    private fun ValueOrReason(value: ShownValue, layout: ReadingsLayout, align: TextAlign) {
        if (value is ShownValue.Unknown) {
            Text(
                stringResource(unknownReason(value.reason)),
                Modifier.widthIn(max = layout.valueWidthDp.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = LocalPalette.current.onSurfaceMuted.toColor(),
                textAlign = align,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        } else {
            FittedValue(value, layout.numeralDp, layout.valueWidthDp)
        }
    }
}

/** The car says it has neither: not now or not yet is another matter. */
internal fun sendsNoTrip(distance: ShownValue, odometer: ShownValue): Boolean =
    ShownValue.Unknown(UnknownReason.NOT_REPORTED).let { distance == it && odometer == it }

/**
 * A tile's name, and at most one short status after it. In a narrow window the status takes the name's place.
 * [nameSpoken] false: a screen reader hears the name with the value.
 */
@Composable
private fun TileHeader(
    title: String,
    @DrawableRes icon: Int,
    @StringRes status: Int?,
    warning: Boolean,
    narrow: Boolean,
    nameSpoken: Boolean = true,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (status == null || !narrow) {
            TileTitle(title, Modifier.weight(1f).then(if (nameSpoken) Modifier else Modifier.clearAndSetSemantics {}), icon)
        }
        if (status != null) StatusText(status, warning)
    }
}

@Composable
private fun StatusText(@StringRes status: Int, warning: Boolean) {
    val palette = LocalPalette.current
    Text(
        stringResource(status),
        style = MaterialTheme.typography.titleSmall,
        color = (if (warning) palette.warning else palette.onSurfaceMuted).toColor(),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
private fun ReadingLabel(label: String, modifier: Modifier = Modifier) {
    Text(
        label,
        modifier,
        style = MaterialTheme.typography.bodyMedium,
        color = LocalPalette.current.onSurfaceMuted.toColor(),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** A reading to glance at, as large as [targetDp] and [widthDp] allow, with its unit; a dash without a fresh value. */
@Composable
private fun FittedValue(value: ShownValue, targetDp: Float, widthDp: Float, warning: Boolean = false) {
    val palette = LocalPalette.current
    val shown = when (value) {
        is ShownValue.Number -> value.text
        is ShownValue.Gear -> stringResource(gearName(value.position))
        is ShownValue.Flag -> stringResource(if (value.on) R.string.value_on else R.string.value_off)
        is ShownValue.Unknown -> stringResource(R.string.value_none)
    }
    val unit = (value as? ShownValue.Number)?.unit
    val size = numeralDp(targetDp, widthDp, shown, unit)
    Row {
        Text(
            shown,
            Modifier.alignByBaseline(),
            style = TABULAR,
            fontSize = size.dp.asFixedSp(),
            lineHeight = (size * NUMERAL_LINE).dp.asFixedSp(),
            fontWeight = FontWeight.Medium,
            color = when {
                value is ShownValue.Unknown -> palette.onSurfaceMuted
                warning -> palette.warning
                else -> palette.onSurface
            }.toColor(),
            maxLines = 1,
        )
        if (unit != null) {
            Text(
                unit,
                Modifier.alignByBaseline().padding(start = UNIT_GAP_DP.dp),
                fontSize = unitDp(size).dp.asFixedSp(),
                color = palette.onSurfaceMuted.toColor(),
                maxLines = 1,
            )
        }
    }
}

/** A secondary reading as short text: the value with its unit, a gear name, on or off, or a dash. */
@Composable
internal fun smallValue(value: ShownValue): String = when (value) {
    is ShownValue.Number -> value.unit?.let { stringResource(R.string.value_with_unit, value.text, it) } ?: value.text
    is ShownValue.Gear -> stringResource(gearName(value.position))
    is ShownValue.Flag -> stringResource(if (value.on) R.string.value_on else R.string.value_off)
    is ShownValue.Unknown -> stringResource(R.string.value_none)
}

internal fun gearName(position: GearPosition): Int = when (position) {
    GearPosition.PARK -> R.string.gear_park
    GearPosition.REVERSE -> R.string.gear_reverse
    GearPosition.NEUTRAL -> R.string.gear_neutral
    GearPosition.DRIVE -> R.string.gear_drive
}

internal fun unknownReason(reason: UnknownReason): Int = when (reason) {
    UnknownReason.MISSING -> R.string.unknown_missing
    UnknownReason.NOT_REPORTED -> R.string.unknown_not_reported
    // Why the car sends nothing usable now makes no difference to who reads this.
    UnknownReason.STALE, UnknownReason.NO_VALUE, UnknownReason.INVALID, UnknownReason.DISCONNECTED,
    UnknownReason.FROM_FUTURE -> R.string.unknown_now
}

/** For a tile id this build does not know (a layout from a newer build). */
object UnknownTileRenderer : TileRenderer {
    override val title: Int get() = R.string.tile_unknown
    override val ready: Boolean get() = false

    @Composable
    override fun Content(context: TileContext) {
        ExplainedPane(stringResource(R.string.tile_unknown), stringResource(R.string.tile_unknown_body))
    }
}

/** A name and one plain sentence, centred. Used by every window that cannot show its content. */
@Composable
fun ExplainedPane(
    title: String,
    body: String,
    @DrawableRes icon: Int = R.drawable.ic_info,
    modifier: Modifier = Modifier
) {
    TileEmpty(icon, title, modifier.fillMaxWidth(), detail = body)
}
