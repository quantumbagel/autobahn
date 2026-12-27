// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.core.compat

import dev.quantumbagel.autobahn.core.Parsed
import dev.quantumbagel.autobahn.core.geometry.RectDp
import dev.quantumbagel.autobahn.core.geometry.SurfaceAdjustment
import dev.quantumbagel.autobahn.core.geometry.SurfaceQuirks
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/** An inclusive range of dp lengths; [contains] allows a hundredth of a dp for float arithmetic. */
@Serializable
data class DpRange(val min: Double, val max: Double) {
    fun contains(value: Double): Boolean = value >= min - EPSILON && value <= max + EPSILON

    private companion object {
        const val EPSILON: Double = 0.01
    }
}

/** Which pane sizes a rule applies to; a null range matches any length. */
@Serializable
data class SizeMatch(val widthDp: DpRange? = null, val heightDp: DpRange? = null) {
    fun matches(rect: RectDp): Boolean =
        (widthDp?.contains(rect.width) ?: true) && (heightDp?.contains(rect.height) ?: true)
}

/** Shrinks the app's surface inside its pane on each edge when [whenSize] matches the pane. */
@Serializable
data class InsetRule(
    val whenSize: SizeMatch,
    val start: Double = 0.0,
    val top: Double = 0.0,
    val end: Double = 0.0,
    val bottom: Double = 0.0,
    val why: String,
)

/**
 * How wide the app wants to be when it shares its area with a companion pane: `min(maxWidthDp, height ×
 * heightFactor)`, only if that is at least [minWidthDp] and the companion keeps [minCompanionWidthDp].
 */
@Serializable
data class PairingRule(
    val heightFactor: Double,
    val maxWidthDp: Double,
    val minWidthDp: Double,
    val minCompanionWidthDp: Double,
)

/**
 * The known quirks of one app, as data. Applied only through [CompatProfiles] by the layout solver (surface insets,
 * density, aspect) and the edit planner (pairing width), never at call sites.
 *
 * @param maxAspect widest width ÷ height the app lays out well at; wider surfaces are narrowed and centred.
 */
@Serializable
data class CompatProfile(
    val packageName: String,
    val insets: List<InsetRule> = emptyList(),
    val densityDpi: Int? = null,
    val maxAspect: Double? = null,
    val pairing: PairingRule? = null,
    val notes: String? = null,
) {
    /** Where the app's surface goes inside a pane of [bounds]. */
    fun surface(bounds: RectDp): RectDp {
        var r = bounds
        insets.firstOrNull { it.whenSize.matches(bounds) }?.let { r = r.inset(it.start, it.top, it.end, it.bottom) }
        maxAspect?.let { max ->
            if (r.height > 0 && r.width / r.height > max + 1e-9) r = r.centred(r.height * max, r.height)
        }
        return r
    }

    /** The app's width beside a companion in an area of [width] × [height], or null when the two would not both fit. */
    fun pairedWidth(width: Double, height: Double): Double? {
        val p = pairing ?: return null
        val w = minOf(p.maxWidthDp, height * p.heightFactor)
        return w.takeIf { it >= p.minWidthDp - 1e-9 && width - it >= p.minCompanionWidthDp - 1e-9 }
    }
}

/** The compatibility table, keyed by package. Only apps actually drawn into a pane (not shortcuts) are adjusted. */
class CompatProfiles(profiles: List<CompatProfile>) : SurfaceQuirks {
    private val byPackage: Map<String, CompatProfile> = profiles.associateBy { it.packageName }

    init {
        require(byPackage.size == profiles.size) { "each package may have one compatibility profile" }
    }

    operator fun get(packageName: String): CompatProfile? = byPackage[packageName]

    val all: List<CompatProfile> get() = byPackage.values.toList()

    override fun adjust(content: PaneContent, bounds: RectDp, densityDpi: Int): SurfaceAdjustment {
        val app = content as? PaneContent.App
        val profile = app?.takeIf { it.mode != HostingMode.SHORTCUT }?.let { byPackage[it.packageName] }
            ?: return SurfaceAdjustment(bounds, densityDpi)
        return SurfaceAdjustment(profile.surface(bounds), profile.densityDpi ?: densityDpi)
    }

    fun pairedWidth(packageName: String, width: Double, height: Double): Double? =
        byPackage[packageName]?.pairedWidth(width, height)

    override fun pairedWidth(content: PaneContent, areaWidthDp: Double, areaHeightDp: Double): Double? {
        val app = content as? PaneContent.App ?: return null
        if (app.mode == HostingMode.SHORTCUT) return null
        return pairedWidth(app.packageName, areaWidthDp, areaHeightDp)
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        val NONE: CompatProfiles = CompatProfiles(emptyList())

        /**
         * The built-in table, as code. It was a JSON classpath resource; on Android reading one opens the APK as a jar
         * on the calling thread, which at app start is the main thread. A test pins it to the table as recorded.
         */
        private val BUILT_IN: CompatProfiles = CompatProfiles(
            listOf(
                CompatProfile(
                    packageName = "com.amazon.mp3",
                    notes = "Measured by the owner on a Galaxy Tab S11 at 688x480, 688x478 and 800x478 dp.",
                    insets = listOf(
                        InsetRule(
                            whenSize = SizeMatch(widthDp = DpRange(672.0, 800.0), heightDp = DpRange(480.0, 480.0)),
                            top = 1.0,
                            bottom = 1.0,
                            why = "At exactly 480 dp tall the landscape player overlays Lyrics and X-Ray on its " +
                                    "transport controls; 478 dp selects its compact control row.",
                        ),
                    ),
                    pairing = PairingRule(
                        heightFactor = 0.78,
                        maxWidthDp = 560.0,
                        minWidthDp = 320.0,
                        minCompanionWidthDp = 352.0,
                    ),
                ),
            ),
        )

        fun parse(text: String): Parsed<CompatProfiles> = try {
            Parsed.Ok(CompatProfiles(json.decodeFromString(ListSerializer(CompatProfile.serializer()), text)))
        } catch (e: IllegalArgumentException) {
            Parsed.Invalid("The compatibility table is not valid: ${e.message?.lineSequence()?.firstOrNull()}")
        }

        /** The table shipped with `:core`: no file, no resource, nothing read. */
        fun builtIn(): CompatProfiles = BUILT_IN
    }
}
