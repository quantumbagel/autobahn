// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.developer

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.app.DeveloperTools
import dev.quantumbagel.autobahn.assistant.android.audio.CarAudioSeam
import dev.quantumbagel.autobahn.banners.Urgency
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.geometry.DisplayProfiles
import dev.quantumbagel.autobahn.core.screen.ScreenDocument
import dev.quantumbagel.autobahn.core.screen.formatDp
import dev.quantumbagel.autobahn.headunit.HeadUnitFaults
import dev.quantumbagel.autobahn.headunit.HeadUnitProfile
import dev.quantumbagel.autobahn.headunit.IdentityRejection
import dev.quantumbagel.autobahn.headunit.SimStage
import dev.quantumbagel.autobahn.home.EditIntent
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.ListRow
import dev.quantumbagel.autobahn.ui.SecondaryButton
import dev.quantumbagel.autobahn.ui.SectionTitle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** Simulated head unit (bench), simulated drive and display-profile forcing, for testing without a car. */
class DeveloperToolsImpl(private val container: AppContainer, context: Context, val testTiles: TestTiles) : DeveloperTools {
    private val forced = MutableStateFlow<DisplayProfile?>(null)

    /** Off by default: simulated drives run no automation. */
    private val realAutomations = MutableStateFlow(false)

    override val realAutomationsWhileSimulated: Boolean get() = realAutomations.value

    /**
     * The acceptance suite runs inside this process (`am instrument`), which puts its runner on the class path; a
     * person's debug install has no such class. So the tests get the layout with the counter and people do not.
     */
    override val testLayout: ScreenDocument? by lazy {
        try {
            Class.forName("androidx.test.platform.app.InstrumentationRegistry")
            TestTiles.screen()
        } catch (e: ClassNotFoundException) {
            null
        } catch (e: LinkageError) {
            null
        }
    }

    /** For the instrumented suite and the page's switch. */
    fun setRealAutomationsWhileSimulated(on: Boolean) {
        realAutomations.value = on
    }

    val drive = SimulatedDrive(
        container.deviceMonitor, container.vehicleClock,
        CoroutineScope(container.scope.coroutineContext + container.controller.editorDispatcher),
        container.vehicleSimulated,
    )
    val bench = BenchControl(context, container, drive)
    internal val voice = VoiceCheck(context, container, bench)
    override val simulatedCarAudio: CarAudioSeam? get() = voice.carAudio
    override val stopSimulated: () -> Unit = { bench.stop() }
    private val diagnostics = CarDiagnostics(container)

    override fun onCarConnected() = drive.stop()

    override val forcedProfile: StateFlow<DisplayProfile?> get() = forced

    /** What the page's display-preset rows do (for the instrumented suite): null is this device again. */
    fun forceProfile(profile: DisplayProfile?) {
        forced.value = profile
    }

    /**
     * Puts the test layout ([TestTiles]) on Home, as one edit through the pipeline: it is refused while driving like any
     * edit, and Undo brings the previous layout back.
     */
    fun useTestLayout() = container.controller.onIntent(EditIntent.UseLayout(TestTiles.screen().layout))

    @Composable
    override fun SettingsPage() {
        diagnostics.Controls()
        DriveSection()
        BenchSection()
        ProfileSection()
        TestLayoutSection()
        AnnouncerSection()
    }

    /** The only way to hear [dev.quantumbagel.autobahn.banners.Announcer] until something uses it. */
    @Composable
    private fun AnnouncerSection() {
        var end by remember { mutableStateOf<String?>(null) }
        val sentence = stringResource(R.string.dev_announce_sentence)
        fun sayLater(urgency: Urgency) {
            end = "..."
            // Not the page's own scope: it is meant to be left while this waits.
            container.scope.launch {
                delay(ANNOUNCE_AFTER_MS)
                end = container.spokenMessages.announcer.say(sentence, urgency).name.lowercase()
            }
        }
        SectionTitle(stringResource(R.string.dev_announce_title))
        Body(stringResource(R.string.dev_announce_detail), muted = true)
        Buttons {
            SecondaryButton(stringResource(R.string.dev_announce_passing), onClick = { sayLater(Urgency.PASSING) })
            SecondaryButton(stringResource(R.string.dev_announce_due), onClick = { sayLater(Urgency.DUE) })
        }
        end?.let { Body(stringResource(R.string.dev_announce_end, it), muted = true) }
    }

    @Composable
    private fun DriveSection() {
        val status by drive.state.collectAsState()
        var driveRefused by remember { mutableStateOf(false) }
        val locale = LocalLocale.current.platformLocale
        SectionTitle(stringResource(R.string.dev_drive_title))
        Body(
            stringResource(R.string.dev_drive_detail),
            muted = true
        )
        when (val s = status) {
            SimulatedDrive.Status.Idle -> Body(stringResource(R.string.dev_drive_idle))
            is SimulatedDrive.Status.Running -> {
                Body(
                    stringResource(
                        R.string.dev_drive_running,
                        s.phase ?: "-",
                        String.format(locale, "%.1f", s.atMs / 1000.0),
                        String.format(locale, "%.1f", s.durationMs / 1000.0),
                    ),
                )
                Body(stringResource(R.string.dev_drive_decision, s.decision), muted = true)
            }
        }
        if (driveRefused) Body(stringResource(R.string.dev_drive_refused), muted = true)
        Buttons {
            SecondaryButton(stringResource(R.string.dev_drive_start), onClick = { driveRefused = !drive.start() })
            SecondaryButton(
                stringResource(R.string.dev_drive_stop),
                onClick = { drive.stop() },
                enabled = status != SimulatedDrive.Status.Idle,
            )
        }
        // What simulated drives do with approved automations, said plainly, and the developer's switch.
        val real by realAutomations.collectAsState()
        DeveloperSwitch(stringResource(R.string.dev_drive_automations_toggle), real, ::setRealAutomationsWhileSimulated)
        Body(
            stringResource(if (real) R.string.dev_drive_automations_real else R.string.dev_drive_automations_off),
            muted = true,
        )
    }

    @Composable
    private fun DeveloperSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = Dash.TARGET)
                .toggleable(value = checked, role = Role.Switch, onValueChange = onChange),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Body(label, modifier = Modifier.weight(1f))
            Switch(checked = checked, onCheckedChange = null)
        }
    }

    @Composable
    private fun BenchSection() {
        val flow by bench.states.collectAsState()
        val st by flow.collectAsState()
        var refused by remember { mutableStateOf(false) }
        SectionTitle(stringResource(R.string.dev_bench_title))
        Body(stringResource(R.string.dev_bench_detail), muted = true)
        Body(stringResource(R.string.dev_bench_state, st.phase.name.lowercase(), st.generation))
        if (refused) Body(stringResource(R.string.dev_bench_refused), muted = true)
        Buttons {
            SecondaryButton(
                stringResource(R.string.dev_bench_wide),
                onClick = { refused = !bench.connect(HeadUnitProfile.WIDE) },
            )
            SecondaryButton(
                stringResource(R.string.dev_bench_compact),
                onClick = { refused = !bench.connect(HeadUnitProfile.COMPACT) },
            )
            // Behaves as the earlier project's evidence says one real car did (version 4.1, late video focus, a Talk
            // key without a release, ...). Still a simulator, not a car.
            SecondaryButton(
                stringResource(R.string.dev_bench_real_shaped),
                onClick = { refused = !bench.connect(HeadUnitProfile.REAL_SHAPED) },
            )
            SecondaryButton(
                stringResource(R.string.dev_bench_no_touch),
                onClick = { refused = !bench.connect(HeadUnitProfile.WIDE_NO_TOUCH) },
            )
        }
        Buttons {
            SecondaryButton(
                stringResource(R.string.dev_bench_unplug),
                onClick = { bench.unplug() },
                enabled = st.link.isLive,
            )
            SecondaryButton(
                stringResource(R.string.dev_bench_stop),
                onClick = { bench.stop() },
                enabled = st.link.isLive,
            )
        }
        Body(stringResource(R.string.dev_bench_faults), muted = true)
        Buttons {
            FAULTS.forEach { (label, faults) ->
                SecondaryButton(stringResource(label), onClick = { refused = !bench.connect(HeadUnitProfile.WIDE, faults) })
            }
            SecondaryButton(
                stringResource(R.string.dev_bench_newer),
                onClick = { refused = !bench.connect(HeadUnitProfile.WIDE.copy(protocolMajor = 6, protocolMinor = 1)) },
            )
        }
        st.explanation?.let { Body(stringResource(R.string.dev_bench_explanation, it.code, it.sentence), muted = true) }
        val v = st.video
        val i = st.input
        Body(
            stringResource(R.string.dev_bench_stats, v.sent, v.keyframesSent, i.tapsConsumed, st.resources.total),
            muted = true,
        )
        val lines = TimelineReport.lines(st.timeline)
        if (lines.isNotEmpty()) {
            SectionTitle(stringResource(R.string.dev_bench_marks))
            lines.forEach {
                Body(stringResource(R.string.dev_bench_mark, it.mark.name, it.sinceStartMs, it.sincePreviousMs))
            }
            TimelineReport.intervals(st.timeline).forEach {
                Body(stringResource(R.string.dev_bench_interval, it.from.name, it.to.name, it.millis), muted = true)
            }
        }
    }

    @Composable
    private fun ProfileSection() {
        SectionTitle(stringResource(R.string.dev_profile_title))
        Body(stringResource(R.string.dev_profile_detail), muted = true)
        val current by forced.collectAsState()
        ListRow(
            title = stringResource(R.string.profile_this_device),
            selected = current == null,
            onClick = { forced.value = null },
        )
        DisplayProfiles.ALL.forEach { profile ->
            ListRow(
                title = stringResource(
                    R.string.dev_profile_row,
                    stringResource(profileLabel(profile)),
                    formatDp(profile.widthDp),
                    formatDp(profile.heightDp),
                ),
                selected = current == profile,
                onClick = { forced.value = profile },
            )
        }
    }

    @Composable
    private fun TestLayoutSection() {
        SectionTitle(stringResource(R.string.dev_layout_title))
        Body(stringResource(R.string.dev_layout_detail), muted = true)
        SecondaryButton(stringResource(R.string.dev_layout_apply), onClick = ::useTestLayout)
    }

    @Composable
    private fun Buttons(content: @Composable () -> Unit) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Dash.space2),
            verticalArrangement = Arrangement.spacedBy(Dash.space2),
        ) { content() }
    }

    private companion object {
        /** A car that refuses, in the order of the steps it can stop at. The Car page then shows it as it would a real one. */
        val FAULTS: List<Pair<Int, HeadUnitFaults>> = listOf(
            R.string.dev_bench_silent to HeadUnitFaults(silentFrom = SimStage.VERSION),
            R.string.dev_bench_refuses to HeadUnitFaults(rejectIdentity = IdentityRejection.TLS_ALERT),
            R.string.dev_bench_expired to HeadUnitFaults(rejectIdentity = IdentityRejection.EXPIRED),
            R.string.dev_bench_hangs_up to HeadUnitFaults(hangUpAt = SimStage.AUTH),
            R.string.dev_bench_hangs_up_late to HeadUnitFaults(hangUpAt = SimStage.CHANNELS),
            R.string.dev_bench_black to HeadUnitFaults(grantFocus = false),
            R.string.dev_bench_unconfirmed to HeadUnitFaults(acknowledge = false),
        )

        /** Time to start music, press Talk or call the phone. */
        const val ANNOUNCE_AFTER_MS = 5_000L
    }
}

/** The name of a reference display. */
private fun profileLabel(profile: DisplayProfile): Int = when (profile) {
    DisplayProfiles.WIDE_CAR -> R.string.profile_wide_car
    DisplayProfiles.COMPACT -> R.string.profile_compact_car
    DisplayProfiles.TABLET -> R.string.profile_tablet
    DisplayProfiles.PORTRAIT_PHONE -> R.string.profile_portrait_phone
    else -> R.string.profile_this_device
}
