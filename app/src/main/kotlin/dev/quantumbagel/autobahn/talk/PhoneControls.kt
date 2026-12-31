// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.assistant.android.settings.AndroidSwitch
import dev.quantumbagel.autobahn.assistant.android.settings.CarNeed
import dev.quantumbagel.autobahn.assistant.port.PhoneControl
import dev.quantumbagel.autobahn.assistant.port.PhoneControlsPort
import dev.quantumbagel.autobahn.assistant.port.PhoneSurroundings
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/** How bright the phone's screen is while [activity] is on it. It needs no permission, and ends with the activity's time in front. */
class WindowBrightness(private val activity: Activity) {
    private val uri = Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS)

    /** Whoever moves the phone's own slider wants that to count. */
    private val slider = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = set(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
    }

    var percent: Int
        get() = (activity.window.attributes.screenBrightness.takeIf { it >= 0 } ?: phone()).times(100).roundToInt()
        set(value) = set(value / 100f)

    private fun phone(): Float = Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f

    private fun set(value: Float) {
        activity.window.attributes = activity.window.attributes.apply { screenBrightness = value }
    }

    fun start() = activity.contentResolver.registerContentObserver(uri, false, slider)

    fun stop() {
        activity.contentResolver.unregisterContentObserver(slider)
        set(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)
    }
}

/**
 * The phone's media volume, Do Not Disturb, flashlight and screen, as far as Android lets any app change them.
 *
 * Volume: other apps' sound reaches a car over Bluetooth or a cable of its own, never through Autobahn, so it follows the phone's media
 * volume, and after that the car's knob. What Autobahn says itself goes to the car as samples and follows only the knob.
 */
internal class PhoneControls(
    private val context: Context,
    private val around: () -> PhoneSurroundings,
    /** Null while Autobahn isn't on the phone's screen. */
    private val window: () -> WindowBrightness?,
) : PhoneControlsPort {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val cameras = context.getSystemService(CameraManager::class.java)
    private val main = Handler(Looper.getMainLooper())

    override fun surroundings() = around()

    override suspend fun obstacle(control: PhoneControl): String? = when (control) {
        PhoneControl.VOLUME -> R.string.phone_volume_fixed.takeIf { audio.isVolumeFixed }
        PhoneControl.DO_NOT_DISTURB -> R.string.phone_quiet_not_allowed.takeUnless { notifications.isNotificationPolicyAccessGranted }
        PhoneControl.FLASHLIGHT -> R.string.phone_no_flashlight.takeIf { flash() == null }
        PhoneControl.BRIGHTNESS -> when {
            around().onCar -> R.string.phone_brightness_car
            window() == null -> R.string.phone_brightness_away
            else -> null
        }
    }?.let(context::getString)

    override suspend fun read(control: PhoneControl): Int? = when (control) {
        PhoneControl.VOLUME -> if (audio.isStreamMute(MUSIC)) 0 else (audio.getStreamVolume(MUSIC) * 100f / audio.getStreamMaxVolume(MUSIC)).roundToInt()
        PhoneControl.DO_NOT_DISTURB -> when (notifications.currentInterruptionFilter) {
            NotificationManager.INTERRUPTION_FILTER_UNKNOWN -> null
            NotificationManager.INTERRUPTION_FILTER_ALL -> 0
            else -> 100
        }

        PhoneControl.FLASHLIGHT -> lit()?.let { if (it) 100 else 0 }
        PhoneControl.BRIGHTNESS -> withContext(Dispatchers.Main.immediate) { window()?.percent }
    }

    override suspend fun set(control: PhoneControl, percent: Int) {
        try {
            when (control) {
                PhoneControl.VOLUME -> volume(percent)
                PhoneControl.DO_NOT_DISTURB -> notifications.setInterruptionFilter(
                    if (percent > 0) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL,
                )

                PhoneControl.FLASHLIGHT -> flash()?.let { cameras.setTorchMode(it, percent > 0) }
                PhoneControl.BRIGHTNESS -> withContext(Dispatchers.Main.immediate) { window()?.percent = percent }
            }
        } catch (_: CameraAccessException) {
            // What it is now says so.
        } catch (_: IllegalArgumentException) {
        } catch (_: SecurityException) {
        }
        delay(SETTLE_MS)
    }

    private fun volume(percent: Int) {
        val step = (percent * audio.getStreamMaxVolume(MUSIC) / 100f).roundToInt()
        // The least there is, not silence, where somebody asked for 3 percent.
        audio.setStreamVolume(MUSIC, if (percent > 0) step.coerceAtLeast(1) else 0, 0)
        if (percent > 0 && audio.isStreamMute(MUSIC)) audio.adjustStreamVolume(MUSIC, AudioManager.ADJUST_UNMUTE, 0)
    }

    private fun flash(): String? = try {
        cameras.cameraIdList.firstOrNull {
            val facts = cameras.getCameraCharacteristics(it)
            facts[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true && facts[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_BACK
        }
    } catch (_: CameraAccessException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    /** Android tells only listeners whether it is on, and a new one at once. Null: another app has the camera. */
    private suspend fun lit(): Boolean? {
        val id = flash() ?: return null
        var listener: CameraManager.TorchCallback? = null
        try {
            return withTimeoutOrNull(TORCH_MS) {
                suspendCancellableCoroutine { answer: CancellableContinuation<Boolean?> ->
                    listener = object : CameraManager.TorchCallback() {
                        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                            if (cameraId == id && answer.isActive) answer.resume(enabled)
                        }

                        override fun onTorchModeUnavailable(cameraId: String) {
                            if (cameraId == id && answer.isActive) answer.resume(null)
                        }
                    }.also { cameras.registerTorchCallback(it, main) }
                }
            }
        } finally {
            listener?.let(cameras::unregisterTorchCallback)
        }
    }

    companion object {
        private const val MUSIC = AudioManager.STREAM_MUSIC

        /** Android changes these elsewhere and answers before it has. */
        private const val SETTLE_MS = 200L
        private const val TORCH_MS = 500L

        /** Do Not Disturb is a switch in Android's settings, for the page Setup. */
        fun need(context: Context): CarNeed = CarNeed(
            "do_not_disturb", R.string.need_quiet, R.string.need_quiet_why,
            switch = object : AndroidSwitch {
                override fun on(): Boolean = context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted

                override fun open() {
                    runCatching {
                        context.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }

                override val how = dev.quantumbagel.autobahn.assistant.android.R.string.assistant_need_switch

                override val restricted = false
            },
        ) { it }
    }
}
