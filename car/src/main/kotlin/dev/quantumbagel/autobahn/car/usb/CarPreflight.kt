// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.usb

import dev.quantumbagel.autobahn.link.state.DiagnosisCode

/** One `<usb-accessory>` element of an app's accessory filter; a null attribute matches anything. */
data class AccessoryFilterEntry(val manufacturer: String?, val model: String?, val version: String?) {
    /**
     * Whether a car announcing the strings of [AccessoryFilter] can match it. The version a car sends is not known in
     * advance (the earlier project's car sent "1.0"), so a filter naming one is taken as possibly matching.
     */
    val mayMatchCar: Boolean
        get() = (manufacturer == null || manufacturer == AccessoryFilter.MANUFACTURER) &&
                (model == null || model in AccessoryFilter.MODELS)
}

/**
 * Another installed app that declares the accessory-attached intent ([listed]: Android lists an enabled activity of it
 * for that intent). [entries] is its accessory filter, or null when it could not be read (then it is taken as one that
 * may take the car). A known projection app that is installed but not listed is reported without blame.
 */
data class OtherHandler(
    val label: String,
    val packageName: String,
    val entries: List<AccessoryFilterEntry>?,
    val knownProjectionApp: Boolean = false,
    val listed: Boolean = true,
) {
    // The instrumentation APK inherits the USB filter. It can really intercept a connection, so name it
    // without presenting a package identifier as a user-facing app on every screen.
    val displayName: String get() = if (packageName == "dev.quantumbagel.autobahn.car.test" && label == packageName) {
        "Autobahn car tests"
    } else label

    val mayTakeCar: Boolean get() = listed && (knownProjectionApp || entries == null || entries.any { it.mayMatchCar })
}

/**
 * What Autobahn can see about the car connection without special access. Null fields could not be read.
 * [accessorySupported]: the phone declares USB accessory mode (`android.hardware.usb.accessory`);
 * [accessories]: what `UsbManager.accessoryList` lists now; [permitted]: whether Autobahn holds USB permission for the
 * listed car; [others]: other apps declaring the accessory-attached intent (visible through the manifest's `<queries>`).
 */
data class PreflightFacts(
    val accessorySupported: Boolean?,
    val accessories: List<AccessoryFacts>?,
    val permitted: Boolean?,
    val others: List<OtherHandler>?,
)

/**
 * One finding: a code of the L01-L03 family when something stands in the way (null: nothing wrong), a few words saying
 * what it is, and one or two sentences with what to do (blank when the title says it all). [known] is false when
 * Autobahn could not look (the finding then says so, and is neither a problem nor an all-clear). The code is kept
 * apart from the words: the app shows it only under its connection details.
 */
data class PreflightLine(val code: String?, val title: String, val sentence: String, val known: Boolean = true) {
    /** Something stands in the way of a connection, and the sentence says what to do. */
    val needsAttention: Boolean get() = code != null
}

/**
 * Turns [PreflightFacts] into findings for the Car screen page, before the first drive and when "Connect via USB" finds
 * nothing. The point is the case no session can explain: another app (Google's Android Auto above all) set as
 * Android's default for the car's accessory, so Android never hands Autobahn the car. Android offers no way to see or
 * change another app's default; Autobahn names the apps that may hold it and says how the person clears it. Pure.
 */
object CarPreflight {
    /** Google's Android Auto (phone app), the one projection app known to take the same accessory. */
    const val ANDROID_AUTO: String = "com.google.android.projection.gearhead"

    /** Packages known to be projection apps for this accessory, whether or not their filter can be read. */
    val KNOWN_PROJECTION_APPS: Set<String> = setOf(ANDROID_AUTO)

    private val L01 = DiagnosisCode.ACCESSORY_NOT_OFFERED.code
    private val L02 = DiagnosisCode.PERMISSION_DENIED.code

    fun check(f: PreflightFacts): List<PreflightLine> = buildList {
        add(connection(f))
        if (f.accessorySupported == false) {
            add(
                PreflightLine(
                    L01, "This phone can't connect to a car over USB",
                    "Cars need USB accessory mode, which this phone doesn't support.",
                ),
            )
        }
        val others = f.others
        if (others == null) {
            add(
                PreflightLine(
                    null,
                    "Other apps not checked",
                    "Autobahn couldn't check whether another app may take the car's connection.",
                    known = false,
                )
            )
        } else {
            val takers = others.filter { it.mayTakeCar }
            for (o in takers) add(otherApp(o))
            for (o in others.filter { !it.listed && it.knownProjectionApp }) {
                add(
                    PreflightLine(
                        null, "${o.label} is installed",
                        "Android doesn't offer it the car's connection now.",
                    ),
                )
            }
            if (takers.isEmpty()) {
                add(
                    PreflightLine(
                        null, "No other app found for this car", "",
                    ),
                )
            }
        }
    }

    /** Labels of the other apps that may take the car (for the L01 explanation). */
    fun otherHandlerLabels(f: PreflightFacts): List<String> =
        f.others.orEmpty().filter { it.mayTakeCar }.map { it.displayName }.distinct()

    private fun connection(f: PreflightFacts): PreflightLine {
        val listed = f.accessories
            ?: return PreflightLine(
                null,
                "USB not checked",
                "Autobahn couldn't read which USB devices are connected.",
                known = false,
            )
        val car = listed.firstOrNull { it.matches }
        val other = listed.firstOrNull()
        return when {
            car != null && f.permitted == true -> PreflightLine(
                null, "Car plugged in",
                "If nothing starts, tap Connect via USB.",
            )

            car != null -> PreflightLine(
                L02, "Allow access to your car",
                "Unplug and plug in again, then choose Autobahn when Android asks. Or tap Connect via USB, then Allow.",
            )

            other != null -> PreflightLine(
                L01, "Not a car connection",
                "The USB device (${other.manufacturer} / ${other.model}) isn't a car that supports phone projection. Use your car's phone projection USB port. Some ports only charge.",
            )

            else -> PreflightLine(
                null, "No car plugged in",
                "When you plug in and Android asks, choose Autobahn and tick Always.",
            )
        }
    }

    private fun otherApp(o: OtherHandler): PreflightLine = PreflightLine(
        L01, "${o.displayName} may open instead",
        "If it opens when you plug in, go to Settings > Apps > ${o.label} > Open by default > Clear default preferences. " +
                "Reconnect the cable and choose Autobahn. Autobahn can't change this for you.",
    )
}
