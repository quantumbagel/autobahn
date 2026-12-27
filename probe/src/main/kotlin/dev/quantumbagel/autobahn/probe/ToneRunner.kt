// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.probe

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import android.util.Log
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** Plays a short tone generated in code (no audio assets) and reports where Android routed it. */
object ToneRunner {
    private const val SAMPLE_RATE = 22_050
    private const val DURATION_MS = 300
    private const val FREQUENCY_HZ = 440.0

    fun play(context: Context, onResult: (String) -> Unit) {
        val appContext = context.applicationContext
        Thread({ onResult(playBlocking(appContext)) }, "probe-tone").start()
    }

    private fun playBlocking(context: Context): String {
        val frames = SAMPLE_RATE * DURATION_MS / 1000
        val fade = SAMPLE_RATE / 100
        val pcm = ShortArray(frames) { i ->
            val envelope = min(1.0, min(i, frames - 1 - i).toDouble() / fade)
            (sin(2.0 * PI * FREQUENCY_HZ * i / SAMPLE_RATE) * 0.2 * envelope * Short.MAX_VALUE).toInt().toShort()
        }
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(frames * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
        } catch (e: Exception) {
            return "error ${e.javaClass.simpleName}: ${e.message}"
        }
        try {
            track.write(pcm, 0, frames)
            track.play()
            var device: AudioDeviceInfo? = null
            val deadline = SystemClock.uptimeMillis() + DURATION_MS + 400
            while (SystemClock.uptimeMillis() < deadline) {
                device = device ?: track.routedDevice
                if (device != null && track.playbackHeadPosition >= frames) break
                Thread.sleep(20)
            }
            val outputs = context.getSystemService(AudioManager::class.java)
                .getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .joinToString(",") { typeName(it.type) }
            val route = if (device == null) {
                "routedDevice=null head=${track.playbackHeadPosition}/$frames outputs=[$outputs]"
            } else {
                "routedDevice=${typeName(device.type)} id=${device.id} product=${device.productName} " +
                        "head=${track.playbackHeadPosition}/$frames outputs=[$outputs]"
            }
            Log.i(PROBE_TAG, "tone $route")
            return route
        } finally {
            track.release()
        }
    }

    private fun typeName(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "BUILTIN_EARPIECE"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "BUILTIN_SPEAKER"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "WIRED_HEADSET"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "WIRED_HEADPHONES"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "BLUETOOTH_SCO"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "BLUETOOTH_A2DP"
        AudioDeviceInfo.TYPE_HDMI -> "HDMI"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB_DEVICE"
        AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB_ACCESSORY"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB_HEADSET"
        AudioDeviceInfo.TYPE_TELEPHONY -> "TELEPHONY"
        AudioDeviceInfo.TYPE_REMOTE_SUBMIX -> "REMOTE_SUBMIX"
        AudioDeviceInfo.TYPE_BUS -> "BUS"
        AudioDeviceInfo.TYPE_IP -> "IP"
        else -> "TYPE_$type"
    }
}
