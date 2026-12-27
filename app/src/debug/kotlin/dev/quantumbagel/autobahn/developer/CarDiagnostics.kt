// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.developer

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.CarScrollTiming
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.SecondaryButton
import dev.quantumbagel.autobahn.ui.SectionTitle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Application-scoped so a sample survives leaving Settings to scroll in a different pane. */
internal class CarDiagnostics(private val container: AppContainer) {
    private var timer by mutableStateOf<Job?>(null)
    private var report by mutableStateOf("")

    private fun startSample(generation: Int) {
        val fps = CarProjection.state.value.output?.encoderFps
        CarScrollTiming.start()
        report = ""
        timer = container.scope.launch(Dispatchers.Main) {
            try {
                withTimeoutOrNull(15_000) {
                    CarProjection.state.first { it.generation != generation || it.link !is LinkState.Streaming }
                }
            } finally {
                CarScrollTiming.stop()
                report = "Configured encoder: ${fps ?: "unknown"} fps\n${CarScrollTiming.snapshotText()}"
                timer = null
            }
        }
    }

    @Composable
    fun Controls() {
        // A presentation has no activity to own Android's consent flow.
        if (LocalActivityResultRegistryOwner.current == null) return
        val state by CarProjection.state.collectAsState()
        val streaming = state.link is LinkState.Streaming
        val status by MusicProbeService.status.collectAsState()
        val context = LocalContext.current
        val parkedOnly = stringResource(R.string.probe_park)
        val cancelled = stringResource(R.string.probe_cancelled)
        var target by rememberSaveable { mutableIntStateOf(-1) }
        fun refused() {
            MusicProbeService.status.value = ProbeStatus(false, cancelled)
        }
        val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            if (result.resultCode == Activity.RESULT_OK && data != null) MusicProbeService.start(context, data, target)
            else refused()
        }
        fun askConsent() {
            consent.launch(context.getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent())
        }
        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            if (it) askConsent() else refused()
        }
        fun start(generation: Int) {
            if (!container.appInteraction.allowed()) {
                MusicProbeService.status.value = ProbeStatus(false, parkedOnly)
                return
            }
            target = generation
            if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                askConsent()
            } else permission.launch(Manifest.permission.RECORD_AUDIO)
        }

        SectionTitle(stringResource(R.string.probe_title))
        Body(stringResource(R.string.probe_detail), muted = true)
        if (status.message.isNotEmpty()) Body(status.message)
        if (status.running) {
            SecondaryButton(stringResource(R.string.probe_stop), onClick = {
                context.stopService(Intent(context, MusicProbeService::class.java))
            })
        } else {
            SecondaryButton(stringResource(R.string.probe_meter), onClick = { start(-1) })
            val ready = streaming && !state.replyPlaying && CarProjection.canPlayReply(MusicProbe.FORMAT)
            SecondaryButton(stringResource(R.string.probe_send), enabled = ready, onClick = { start(state.generation) })
            if (!ready) Body(stringResource(R.string.probe_not_ready), muted = true)
        }

        SectionTitle(stringResource(R.string.scroll_title))
        Body(stringResource(R.string.scroll_detail), muted = true)
        if (timer == null) {
            SecondaryButton(stringResource(R.string.scroll_start), enabled = streaming, onClick = {
                if (container.appInteraction.allowed()) startSample(state.generation)
                else report = parkedOnly
            })
        } else {
            Body(stringResource(R.string.scroll_running))
            SecondaryButton(stringResource(R.string.scroll_stop), onClick = { timer?.cancel() })
        }
        if (report.isNotEmpty()) SelectionContainer { Body(report) }
    }
}
