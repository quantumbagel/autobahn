// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.companion

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.os.Binder
import android.os.ParcelFileDescriptor
import java.io.IOException

/**
 * What the phone's apps play, as 16-bit PCM in a pipe for the car and no longer on the phone's own speaker. It ends, and
 * the phone plays its sound itself again, when the reader closes its end or dies. Calls, alarms and notifications stay
 * on the phone. Nothing is kept.
 */
internal class CarSound(private val context: Context, private val bluetooth: CarBluetooth, private val log: (String) -> Unit) {
    private val lock = Any()
    private var running: Capture? = null

    init {
        // A companion before this one may have ended in the middle of a drive.
        Thread(bluetooth::restore, "windows-car-bluetooth").start()
    }

    /** The companion ends. */
    fun close() {
        synchronized(lock) { running?.end() }
        bluetooth.restore()
    }

    /** A new one replaces the last. Null: this Android doesn't let us. */
    fun open(sampleRate: Int, channels: Int, car: String?): ParcelFileDescriptor? = synchronized(lock) {
        running?.end()
        running = null
        // Android asks whether the caller may do this. That's Autobahn, which may not, and not us.
        val caller = Binder.clearCallingIdentity()
        try {
            val capture = Capture(sampleRate, channels, car)
            val (read, write) = ParcelFileDescriptor.createPipe()
            running = capture
            Thread({ capture.pump(write) }, "windows-car-sound").start()
            read
        } catch (e: Exception) {
            log("the apps' sound for the car: $e")
            null
        } catch (e: LinkageError) {
            log("the apps' sound for the car: $e")
            null
        } finally {
            Binder.restoreCallingIdentity(caller)
        }
    }

    private inner class Capture(sampleRate: Int, channels: Int, private val car: String?) {
        private val policyClass = Class.forName("$AUDIO_POLICY.AudioPolicy")
        private val policy: Any
        private val record: AudioRecord
        private val block = ByteArray(sampleRate / 50 * channels * 2)

        @Volatile
        private var ended = false

        init {
            val ruleClass = Class.forName("$AUDIO_POLICY.AudioMixingRule")
            val mixClass = Class.forName("$AUDIO_POLICY.AudioMix")
            fun constant(of: Class<*>, name: String) = of.getField(name).getInt(null)
            val mask = if (channels == 1) AudioFormat.CHANNEL_IN_MONO else AudioFormat.CHANNEL_IN_STEREO
            val (made, recorder) = HiddenCalls.unwrap {
                val rules = Class.forName("$AUDIO_POLICY.AudioMixingRule\$Builder")
                val rule = rules.getConstructor().newInstance()
                rules.getMethod("setTargetMixRole", Int::class.java).invoke(rule, constant(ruleClass, "MIX_ROLE_PLAYERS"))
                val add = rules.getMethod("addMixRule", Int::class.java, Any::class.java)
                for (usage in USAGES) {
                    add.invoke(rule, constant(ruleClass, "RULE_MATCH_ATTRIBUTE_USAGE"), AudioAttributes.Builder().setUsage(usage).build())
                }
                val mixes = Class.forName("$AUDIO_POLICY.AudioMix\$Builder")
                val mix = mixes.getConstructor(ruleClass).newInstance(rules.getMethod("build").invoke(rule))
                mixes.getMethod("setFormat", AudioFormat::class.java).invoke(
                    mix,
                    AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(sampleRate).setChannelMask(mask).build(),
                )
                mixes.getMethod("setRouteFlags", Int::class.java).invoke(mix, constant(mixClass, "ROUTE_FLAG_LOOP_BACK"))
                val built = mixes.getMethod("build").invoke(mix)
                val policies = Class.forName("$AUDIO_POLICY.AudioPolicy\$Builder")
                val builder = policies.getConstructor(Context::class.java).newInstance(context)
                policies.getMethod("addMix", mixClass).invoke(builder, built)
                val policy = policies.getMethod("build").invoke(builder)!!
                val status = AudioManager::class.java.getDeclaredMethod("registerAudioPolicyStatic", policyClass)
                    .apply { isAccessible = true }.invoke(null, policy) as Int
                if (status != 0) throw UnsupportedOperationException("Android refused the audio policy ($status)")
                try {
                    policy to ((policyClass.getMethod("createAudioRecordSink", mixClass).invoke(policy, built) as AudioRecord?
                        ?: throw UnsupportedOperationException("Android gave no recorder for the audio policy")))
                } catch (e: Exception) {
                    unregister(policy)
                    throw e
                }
            }
            policy = made
            record = recorder
        }

        fun pump(pipe: ParcelFileDescriptor) {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(pipe).use { out ->
                    record.startRecording()
                    log("the apps' sound goes to the car")
                    car?.let(bluetooth::quiet)
                    while (!ended) {
                        val n = record.read(block, 0, block.size)
                        if (n <= 0) break
                        out.write(block, 0, n)
                    }
                }
            } catch (_: IOException) {
                // The reader is done.
            } catch (e: RuntimeException) {
                log("the apps' sound for the car: $e")
            } finally {
                // First, so that the phone isn't left silent whatever the rest does.
                unregister(policy)
                record.release()
                if (synchronized(lock) { running == null || running === this }) bluetooth.restore()
                log("the apps' sound is the phone's again")
            }
        }

        fun end() {
            ended = true
        }

        private fun unregister(policy: Any) {
            try {
                AudioManager::class.java.getDeclaredMethod("unregisterAudioPolicyAsyncStatic", policyClass)
                    .apply { isAccessible = true }.invoke(null, policy)
            } catch (e: ReflectiveOperationException) {
                log("giving the sound back: $e")
            }
        }
    }

    private companion object {
        const val AUDIO_POLICY = "android.media.audiopolicy"

        /** Music, video, games and a map's directions. Apps that don't say what they play count as music. */
        val USAGES = intArrayOf(
            AudioAttributes.USAGE_MEDIA, AudioAttributes.USAGE_GAME, AudioAttributes.USAGE_UNKNOWN,
            AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE,
        )
    }
}
