// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.developer

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import dev.quantumbagel.autobahn.AutobahnApplication
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.audio.ReplyOutcome
import dev.quantumbagel.autobahn.link.state.LinkState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** One Android consent grant per test. No virtual display, microphone source, file, network upload or token reuse. */
internal class MusicProbeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var test: Job? = null
    private var projection: MediaProjection? = null
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() = finishTest("Android ended playback capture.")
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP || intent == null) {
            finishTest("Stopped.")
            return START_NOT_STICKY
        }
        if (test != null) return START_NOT_STICKY
        val generation = intent.getIntExtra(SESSION, -1)
        try {
            val channel = "music-probe"
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(channel, getString(R.string.probe_title), NotificationManager.IMPORTANCE_LOW),
            )
            val stop = PendingIntent.getService(
                this, 0, Intent(this, MusicProbeService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = Notification.Builder(this, channel)
                .setContentTitle(getString(R.string.probe_title))
                .setContentText(getString(if (generation < 0) R.string.probe_meter else R.string.probe_send))
                .setSmallIcon(android.R.drawable.ic_media_play).setOngoing(true)
                .addAction(Notification.Action.Builder(null, getString(R.string.probe_stop), stop).build()).build()
            startForeground(6821, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            check(allowed()) { "Park before starting this test." }
            @Suppress("DEPRECATION")
            val consent = checkNotNull(intent.getParcelableExtra<Intent>(GRANT))
            val mp = checkNotNull(getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(Activity.RESULT_OK, consent))
            projection = mp
            mp.registerCallback(callback, Handler(Looper.getMainLooper()))
            status.value = ProbeStatus(true, "Testing Amazon Music for 20 seconds…")
            test = scope.launch {
                val probe = MusicProbe()
                val watch = if (generation < 0) null else launch {
                    CarProjection.state.first { it.generation != generation || it.link !is LinkState.Streaming }
                    finishTest("Car disconnected.")
                }
                try {
                    val result = withTimeoutOrNull(23_000) {
                        withContext(Dispatchers.IO) {
                            val outcome = probe.run(samples(mp), if (generation < 0) null else { pcm ->
                                val state = CarProjection.state.value
                                check(state.generation == generation && state.link is LinkState.Streaming)
                                check(!state.replyPlaying && CarProjection.canPlayReply(MusicProbe.FORMAT))
                                CarProjection.playReply(pcm, MusicProbe.FORMAT)
                            })
                            when {
                                probe.bytes == 0L -> "No samples received."
                                !probe.hasSignal -> "Silence. Check playback and capture policy."
                                generation < 0 -> "Signal detected. Nothing sent."
                                outcome is ReplyOutcome.Completed -> "Sent ${outcome.bytes} bytes. Confirm by listening."
                                outcome is ReplyOutcome.Interrupted -> "Interrupted: ${outcome.reason}, ${outcome.bytesSent} bytes sent."
                                outcome is ReplyOutcome.Refused -> "Car refused audio focus or format."
                                else -> "No active car audio session."
                            }
                        }
                    } ?: "Audio test timed out."
                    status.value = ProbeStatus(false, "$result Captured ${probe.bytes} bytes · peak ${probe.peak}/32768 · ${probe.dropped} blocks dropped.")
                } catch (e: CancellationException) {
                    throw e
                } catch (_: PackageManager.NameNotFoundException) {
                    status.value = ProbeStatus(false, "Amazon Music is not installed for this user.")
                } catch (e: Exception) {
                    status.value = ProbeStatus(false, "Audio test failed: ${e.javaClass.simpleName}.")
                } finally {
                    watch?.cancel()
                    stopSelf()
                }
            }
        } catch (e: RuntimeException) {
            finishTest("Could not start capture: ${e.javaClass.simpleName}.")
        }
        return START_NOT_STICKY
    }

    private fun allowed() = (application as AutobahnApplication).container.appInteraction.allowed()

    private fun samples(mp: MediaProjection) = flow {
        val uid = packageManager.getApplicationInfo("com.amazon.mp3", 0).uid
        check(packageManager.getPackagesForUid(uid)?.singleOrNull() == "com.amazon.mp3")
        val capture = AudioPlaybackCaptureConfiguration.Builder(mp)
            .addMatchingUid(uid).addMatchingUsage(AudioAttributes.USAGE_MEDIA).build()
        val format = AudioFormat.Builder().setSampleRate(MusicProbe.FORMAT.sampleRate)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        check(checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
        val recorder = AudioRecord.Builder().setAudioPlaybackCaptureConfig(capture).setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(MusicProbe.BLOCK * 5, AudioRecord.getMinBufferSize(
                format.sampleRate, format.channelMask, format.encoding,
            ))).build()
        try {
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            val until = SystemClock.elapsedRealtime() + 20_000
            var block = ByteArray(MusicProbe.BLOCK)
            var filled = 0
            while (SystemClock.elapsedRealtime() < until) {
                currentCoroutineContext().ensureActive()
                val n = recorder.read(block, filled, block.size - filled, AudioRecord.READ_NON_BLOCKING)
                check(n >= 0)
                if (n == 0) delay(5)
                filled += n
                if (filled == block.size) {
                    check(allowed())
                    emit(block)
                    block = ByteArray(MusicProbe.BLOCK)
                    filled = 0
                }
            }
        } finally {
            recorder.release()
        }
    }

    private fun finishTest(message: String) {
        status.value = ProbeStatus(false, message)
        test?.cancel()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        projection?.unregisterCallback(callback)
        projection?.stop()
        if (status.value.running) status.value = ProbeStatus(false, "Stopped.")
        super.onDestroy()
    }

    companion object {
        private const val STOP = "stop"
        private const val GRANT = "grant"
        private const val SESSION = "session"
        val status = MutableStateFlow(ProbeStatus(false, ""))

        fun start(context: Context, grant: Intent, generation: Int) {
            try {
                context.startForegroundService(Intent(context, MusicProbeService::class.java)
                    .putExtra(GRANT, grant).putExtra(SESSION, generation))
            } catch (e: RuntimeException) {
                status.value = ProbeStatus(false, "Android refused the test: ${e.javaClass.simpleName}.")
            }
        }
    }
}

internal data class ProbeStatus(val running: Boolean, val message: String)
