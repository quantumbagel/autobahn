// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.usb

import android.app.Activity
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Bundle
import androidx.core.content.IntentCompat
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.service.CarProjectionService

/**
 * Started by Android on `USB_ACCESSORY_ATTACHED` when the user chose Autobahn for this car (which also grants USB
 * permission). Draws nothing: hands the accessory to [CarProjectionService] while this activity is in the foreground
 * (so the foreground-service start is allowed) and finishes.
 *
 * It has to be exported, so any app can start it with any extras. It acts only on the attach action, and only for an
 * accessory that `UsbManager.accessoryList` lists and that passes the car filter, handing on Android's own instance
 * ([AttachCheck]); anything else is ignored without starting the service. While a session is live the service only
 * notes the attach ([AttachVerdict.LINK_LIVE]).
 */
class AccessoryAttachActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val claimed = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
        val attached = runCatching {
            getSystemService(UsbManager::class.java)?.accessoryList?.toList()
        }.getOrNull().orEmpty()
        val check = AttachCheck.check(
            intent?.action, claimed, attached,
            isCar = { AccessoryFilter.matches(it.manufacturer, it.model) },
            linkLive = false, // decided by the service, which notes it
        )
        if (check.verdict == AttachVerdict.ACCEPTED && CarProjection.carModeAllowed()) {
            // A refusal is recorded for the app to show (CarProjection.state), not thrown.
            CarProjectionService.startForAccessory(this, check.accessory)
        }
        finish()
    }
}
