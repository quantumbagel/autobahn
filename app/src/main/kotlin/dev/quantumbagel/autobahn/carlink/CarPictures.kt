// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import dev.quantumbagel.autobahn.car.service.CarPictureOffer
import dev.quantumbagel.autobahn.link.geometry.MarginSplit
import dev.quantumbagel.autobahn.link.geometry.PicturePlacement
import dev.quantumbagel.autobahn.link.geometry.Size
import dev.quantumbagel.autobahn.link.geometry.TouchCheck
import dev.quantumbagel.autobahn.link.geometry.TouchConvention
import dev.quantumbagel.autobahn.link.geometry.UiPoint
import dev.quantumbagel.autobahn.link.message.HeadUnitIdentity
import dev.quantumbagel.autobahn.link.message.ServiceDiscoveryResponse
import dev.quantumbagel.autobahn.link.session.PictureCorrection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * How the picture and touch of each car are corrected, kept until reset, and whether the four-corner check is on the
 * car display. The first read of a car touches the disk.
 */
class CarPictures(private val store: Store) {
    interface Store {
        fun read(key: String): String?

        fun write(key: String, value: String?)
    }

    private val _changes = MutableStateFlow(0)

    /** Moves with every change of a correction, so a reader knows when to read again. */
    val changes: StateFlow<Int> = _changes.asStateFlow()

    private val _checking = MutableStateFlow(false)

    /** The four-corner check should be on the car display. */
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    fun startCheck() {
        _checking.value = true
    }

    fun endCheck() {
        _checking.value = false
    }

    /** For `SessionConfig.correctionFor`: what is stored for the car that sent [services]. */
    fun forCar(services: ServiceDiscoveryResponse): PictureCorrection? =
        key(services.identity, CarPictureOffer.of(services))?.let(::get)

    fun get(key: String): PictureCorrection = store.read(key)?.let(::decode) ?: PictureCorrection()

    @Synchronized
    fun change(key: String, edit: (PictureCorrection) -> PictureCorrection) {
        store.write(key, edit(get(key)).takeUnless { it.isEmpty }?.let(::encode))
        _changes.update { it + 1 }
    }

    fun reset(key: String) = change(key) { PictureCorrection() }

    companion object {
        /**
         * The car's own key, else its screen: every picture it offers and its touchscreen. Not the picture in use, which
         * a correction may change. Null when the car said neither.
         */
        fun key(identity: HeadUnitIdentity?, offer: CarPictureOffer?): String? = CarKeysFor.of(identity)
            ?: offer?.takeIf { it.pictures.isNotEmpty() }?.let { o ->
                val pictures = o.pictures.joinToString(",") { "${it.frame}-${it.widthMargin}x${it.heightMargin}@${it.densityDpi}" }
                "screen:$pictures;${o.touchscreen ?: "none"}"
            }

        private fun encode(c: PictureCorrection): String =
            listOf(c.touchConvention?.name, c.marginSplit?.name, c.preferredFrame?.toString()).joinToString("|") { it.orEmpty() }

        /** A part this build does not know is left out. */
        private fun decode(value: String): PictureCorrection {
            val parts = value.split('|')
            return PictureCorrection(
                touchConvention = TouchConvention.entries.firstOrNull { it.name == parts.getOrNull(0) },
                marginSplit = MarginSplit.entries.firstOrNull { it.name == parts.getOrNull(1) },
                preferredFrame = parts.getOrNull(2)?.split('x')?.mapNotNull(String::toIntOrNull)
                    ?.takeIf { it.size == 2 }?.let { (w, h) -> Size(w, h) },
            )
        }
    }
}

/** One private preferences file, opened by the first read. */
class SharedPreferencesPictureStore(context: Context) : CarPictures.Store {
    private val prefs: SharedPreferences by lazy { context.getSharedPreferences(FILE, Context.MODE_PRIVATE) }

    override fun read(key: String): String? = prefs.getString(key, null)

    override fun write(key: String, value: String?) = prefs.edit {
        if (value == null) remove(key) else putString(key, value)
    }

    private companion object {
        const val FILE = "autobahn-car-pictures"
    }
}

/** What the four taps said: touch was right, it was off and one of the two readings fits, or neither does. */
enum class CheckOutcome { FITS, CORRECTED, OFF }

/**
 * One run of the four-corner check. Touch must be read as [TouchConvention.SHOWN_AREA] until it has its last tap
 * (see [TouchCheck]). [current] is the reading set for this car.
 */
data class CornerCheck(
    val placement: PicturePlacement,
    val densityDpi: Int,
    val current: TouchConvention,
    val taps: List<UiPoint> = emptyList(),
) {
    private val dp: Double get() = (if (densityDpi > 0) densityDpi else 160) / 160.0

    /** The marks' centres, clockwise from the top left corner. */
    val marks: List<UiPoint>
        get() {
            val right = placement.uiSize.width - 1.0
            val bottom = placement.uiSize.height - 1.0
            val inset = minOf(MARK_INSET_DP * dp, minOf(right, bottom) / 5)
            return listOf(
                UiPoint(inset, inset), UiPoint(right - inset, inset),
                UiPoint(right - inset, bottom - inset), UiPoint(inset, bottom - inset),
            )
        }

    /** The mark to tap now; null once all four are tapped. */
    val next: Int? get() = taps.size.takeIf { it < CORNERS }

    fun tapped(at: UiPoint): CornerCheck = if (next == null) this else copy(taps = taps + at)

    /** The reading that fits this car's touches. Null while taps are missing, and when none fits. */
    val fitting: TouchConvention?
        get() = if (next != null) null else TouchCheck.judge(placement, marks, taps, TOLERANCE_DP * dp, current)

    val outcome: CheckOutcome?
        get() = when {
            next != null -> null
            fitting == null -> CheckOutcome.OFF
            fitting == current -> CheckOutcome.FITS
            else -> CheckOutcome.CORRECTED
        }

    fun again(current: TouchConvention): CornerCheck = copy(current = current, taps = emptyList())

    companion object {
        const val CORNERS: Int = 4
        private const val MARK_INSET_DP = 44.0

        /** About a car-size control: a tap further off would miss what it was meant for. */
        private const val TOLERANCE_DP = 48.0
    }
}
