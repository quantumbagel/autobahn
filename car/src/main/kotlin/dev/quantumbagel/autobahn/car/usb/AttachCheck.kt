// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.usb

import android.hardware.usb.UsbManager

/** What was decided about one attach intent. Only [ACCEPTED] starts anything. */
enum class AttachVerdict {
    ACCEPTED,

    /** The intent's action is not `USB_ACCESSORY_ATTACHED` (someone started the exported activity by hand). */
    WRONG_ACTION,

    /** The accessory named in the intent is not one Android currently lists as attached (forged or already gone). */
    NOT_ATTACHED,

    /** The accessory is attached but is not a car (not in the accessory filter). */
    NOT_A_CAR,

    /**
     * A session is live: an attach never replaces the accessory it uses. The service keeps the attach and uses it if
     * that session then ends by itself.
     */
    LINK_LIVE,
}

/**
 * Checks an attach intent against what Android itself reports, because the attach activity is exported (Android must
 * be able to start it) and so any app can start it with any extras, including a parcel-forged `UsbAccessory`.
 * Pure (generic over the accessory type) so it is unit-tested without a device.
 */
object AttachCheck {
    class Result<A>(val verdict: AttachVerdict, val accessory: A?)

    /**
     * [claimed] is the intent's `EXTRA_ACCESSORY`; [attached] is `UsbManager.accessoryList`. The accessory returned is
     * the one from [attached] (Android's own instance), never the claimed one. An intent without an accessory takes
     * the one attached car, if there is exactly one.
     */
    fun <A> check(
        action: String?,
        claimed: A?,
        attached: List<A>,
        isCar: (A) -> Boolean,
        linkLive: Boolean,
    ): Result<A> {
        if (action != UsbManager.ACTION_USB_ACCESSORY_ATTACHED) return Result(AttachVerdict.WRONG_ACTION, null)
        val real = if (claimed != null) {
            attached.firstOrNull { it == claimed } ?: return Result(AttachVerdict.NOT_ATTACHED, null)
        } else {
            attached.filter(isCar).singleOrNull() ?: return Result(AttachVerdict.NOT_ATTACHED, null)
        }
        if (!isCar(real)) return Result(AttachVerdict.NOT_A_CAR, null)
        if (linkLive) return Result(AttachVerdict.LINK_LIVE, null)
        return Result(AttachVerdict.ACCEPTED, real)
    }
}
