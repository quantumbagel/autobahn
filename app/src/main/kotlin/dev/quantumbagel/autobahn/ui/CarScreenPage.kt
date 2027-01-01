// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.identity.IdentityStatus
import dev.quantumbagel.autobahn.car.service.ConnectionStep
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.car.service.stillBlack
import dev.quantumbagel.autobahn.car.usb.CarPreflight
import dev.quantumbagel.autobahn.car.usb.PreflightFacts
import dev.quantumbagel.autobahn.car.usb.PreflightLine
import dev.quantumbagel.autobahn.car.usb.UsbAccessoryPort
import dev.quantumbagel.autobahn.car.wireless.KnownCar
import dev.quantumbagel.autobahn.car.wireless.WirelessProjection
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.WirelessStatus
import dev.quantumbagel.autobahn.carlink.CarHeadline
import dev.quantumbagel.autobahn.carlink.CarKeysFor
import dev.quantumbagel.autobahn.carlink.CarLinkPhase
import dev.quantumbagel.autobahn.carlink.CarPictures
import dev.quantumbagel.autobahn.carlink.CarProfiles
import dev.quantumbagel.autobahn.carlink.CarScreenPresenter
import dev.quantumbagel.autobahn.carlink.CarStatus
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.core.screen.formatDp
import dev.quantumbagel.autobahn.display.KnownCarDisplay
import dev.quantumbagel.autobahn.drive.CarDataLine
import dev.quantumbagel.autobahn.drive.CarDataPresenter
import dev.quantumbagel.autobahn.drive.GearDeliveryView
import dev.quantumbagel.autobahn.home.CarScreenIntent
import dev.quantumbagel.autobahn.link.state.Cause
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import dev.quantumbagel.autobahn.onboarding.rememberNotificationPermission
import dev.quantumbagel.autobahn.prefs.forgetCarProfile
import dev.quantumbagel.autobahn.settings.ChoiceRow
import dev.quantumbagel.autobahn.settings.ExpandMark
import dev.quantumbagel.autobahn.settings.Note
import dev.quantumbagel.autobahn.settings.OpensPage
import dev.quantumbagel.autobahn.settings.SettingsGroup
import dev.quantumbagel.autobahn.settings.StepRow
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.CarLink
import dev.quantumbagel.autobahn.ui.LocalOnPaper
import dev.quantumbagel.autobahn.ui.Paper
import dev.quantumbagel.autobahn.ui.Question
import dev.quantumbagel.autobahn.ui.edged
import dev.quantumbagel.autobahn.vehicle.policy.GearDeliveryResolver
import dev.quantumbagel.autobahn.vehicle.policy.GearDeliverySetting
import dev.quantumbagel.autobahn.vehicle.policy.GearExplanation
import dev.quantumbagel.autobahn.vehicle.policy.GearHoldCode
import dev.quantumbagel.autobahn.vehicle.policy.LearnedDelivery
import dev.quantumbagel.autobahn.vehicle.signals.GearPosition
import dev.quantumbagel.autobahn.windows.ModeState
import dev.quantumbagel.autobahn.windows.ui.appWindowsStateWord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The Car page. The connection first: one headline, one step and one main action, or Stop. Until there is a certificate,
 * getting one is that step, and nothing offers to connect. Then one row each for the certificate, every car and the recent
 * connections, with what is needed seldom folded behind it. What needs attention is never behind a row. The phone stays
 * usable here while projecting.
 */
@Composable
fun CarScreenContent(container: AppContainer, onReport: () -> Unit, onOpenAppWindows: () -> Unit) {
    val context = LocalContext.current
    val source by container.carSources.collectAsState()
    val projection by source.state.collectAsState()
    val status by container.car.state.collectAsState()
    val notifications = rememberNotificationAsk()
    val live = projection.link.isLive
    val phase = projection.phase

    val wireless by WirelessProjection.state.collectAsState()
    val connecting = live || wireless.active
    val wirelessStatus = wireless.takeIf { it.active || (!live && !source.simulated && it.failure != null) }
    val certificate = container.certificate.collectAsState().value?.let { it is IdentityStatus.Ready }
    val canChoose = offersWireless(certificate == true, source.simulated, connecting)
    val picker = remember(canChoose, wireless) { mutableStateOf<WirelessPicker?>(null) }
    val picking = picker.value != null
    val tried = remember { mutableStateOf<KnownCar?>(null) }
    val known by remember(context) { WirelessProjection.known(context) }.cars.collectAsState()

    // USB checks and advice do not apply while choosing a wireless car or bringing up its link.
    val usb = if (!live && wirelessStatus == null && !picking && !source.simulated) usbNow(phase) else null
    val cable = usb?.let { Cable.of(it.facts, used = carriedASession(projection.usb) && !it.fresh) }

    // How this car's gear is treated, re-read on every vehicle frame (once a second): the hold changes with time. Kept
    // in a state object so only the sections that read it recompose.
    val gear = remember(status.carKey) { mutableStateOf<GearDeliveryView?>(null) }
    val gearActive = status.phase != CarLinkPhase.NONE
    LaunchedEffect(status.carKey, gearActive) {
        if (!gearActive) {
            gear.value = null
            return@LaunchedEffect
        }
        container.vehicleFeed.frames.collect {
            gear.value = withContext(Dispatchers.IO) { container.gearSettings.view(status.carKey) }
        }
    }

    // A wireless setup that never became a session leaves the shared state with what an earlier one ended with.
    val told = wirelessStatus == null || wirelessStatus.failure == WirelessStage.SESSION
    var replaced by remember(projection.generation) { mutableStateOf(false) }
    val refused = told && !connecting && !replaced &&
            (projection.link as? LinkState.Ended)?.diagnosis?.let {
                // Without an encryption both know, nobody looked at the certificate.
                it.code == DiagnosisCode.IDENTITY_REJECTED && it.cause?.what != Cause.What.TLS_FAILED_HERE
            } == true
    val noCar = foundNoCar(projection)
    // One main action on the page: what the last connection stopped at, else the cable that is in, else a wireless car.
    val ways = if (connecting) Ways() else waysOn(
        brokenAt(projection, wirelessStatus).takeUnless { replaced }, refused, certificate == true, cable,
        retry = cable?.connects == true || source.simulated, wireless = wirelessStatus != null, noCar,
    )
    val choosing = remember { mutableStateOf(false) }
    val find = {
        notifications.askThen {
            if (picker.value == null && !WirelessProjection.state.value.active && !source.state.value.link.isLive) {
                CarProjection.lookForCar(context)
            }
        }
    }

    SectionTitle(stringResource(R.string.car_link_title))
    if (!picking) {
        ConnectionStatus(projection, wirelessStatus, source.simulated, certificate, cable, wirelessCar = known.isNotEmpty(), replaced) {
            if (connecting) StopButton(phase, wireless.active) {
                // Read now: a cable can replace a simulated session at any moment.
                if (container.carSources.value.simulated) container.developer?.stopSimulated?.invoke()
                else CarProjection.stop(context)
            } else if (ways != Ways()) Column(verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
                val go: (Way) -> Unit = {
                    when (it) {
                        Way.CONNECT, Way.TRY_AGAIN -> find()
                        Way.CERTIFICATE -> choosing.value = true
                        Way.REPORT -> onReport()
                    }
                }
                // While a certificate is picked below, the green button is there.
                ways.main?.let { WayButton(it, main = !choosing.value, go) }
                ways.other?.let { WayButton(it, main = false, go) }
            }
        }
        if (connecting && wireless.active) CableOffer()
    }
    if (status.phase == CarLinkPhase.CONNECTED) LostCarData(gear)
    if (notifications.showDenied(connecting)) {
        ListRow(
            title = stringResource(R.string.car_notifications_off_title),
            detail = stringResource(R.string.car_notifications_off_detail),
            icon = R.drawable.ic_warning,
            onClick = notifications::turnOn,
            trailing = { OpensPage() },
        )
    }
    if (canChoose) {
        WirelessSetup(
            container, picker, retry = wirelessStatus != null && !refused, main = ways.main == null && certificate == true,
            problem = wirelessStatus?.problem, tried = tried,
        )
    }
    if (certificate == true && !connecting && !picking) {
        ConnectionHelp(
            usb?.lines.orEmpty(), if (told && !replaced) otherSteps(projection, cable) else emptyList(),
            onFind = find.takeUnless { ways.main == Way.CONNECT || Way.TRY_AGAIN in listOf(ways.main, ways.other) },
        )
    }
    CertificateSetup(container, choosing, onStored = { replaced = true })

    val appWindows by container.windows.mode.collectAsState()
    if (appWindows !is ModeState.On) AppWindowsRow(appWindows, onOpenAppWindows)

    if (describesThisCar(wireless.active, phase, status.phase)) {
        YourCars(container, status, projection, gear, overWireless = wireless.active) {
            ConnectionFacts(container, source.label, wirelessStatus, projection, status, gear, usb?.lines)
        }
    }
    RecentConnections(onReport)
    Note(stringResource(R.string.car_setup_untested))
}

/** [fresh]: no car was plugged in at some look since the phase changed, so one that is now came after the session. */
private class UsbNow(val facts: PreflightFacts, val lines: List<PreflightLine>, val fresh: Boolean)

/**
 * What USB shows, looked at again with every [phase], when the page comes back to the front (Android's question or the
 * other app that took the car were in front of it) and when a car is unplugged. Null until the first look.
 */
@Composable
private fun usbNow(phase: Phase): UsbNow? {
    val app = LocalContext.current.applicationContext
    var looks by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { looks++ }
    DisposableEffect(app) {
        val gone = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                looks++
            }
        }
        ContextCompat.registerReceiver(
            app, gone, IntentFilter(UsbManager.ACTION_USB_ACCESSORY_DETACHED), ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose { app.unregisterReceiver(gone) }
    }
    var fresh by remember(phase) { mutableStateOf(false) }
    val now by produceState<UsbNow?>(null, phase, looks) {
        val facts = withContext(Dispatchers.IO) { UsbAccessoryPort.preflight(app) }
        if (facts.accessories?.none { it.matches } == true) fresh = true
        value = UsbNow(facts, CarPreflight.check(facts), fresh)
    }
    return now
}

@Composable
private fun WayButton(way: Way, main: Boolean, onPress: (Way) -> Unit) {
    val (text, icon) = when (way) {
        Way.CONNECT -> R.string.car_find to R.drawable.ic_cable
        Way.TRY_AGAIN -> R.string.projection_retry to null
        Way.CERTIFICATE -> R.string.car_try_certificate to null
        Way.REPORT -> R.string.report_title to null
    }
    if (main) PrimaryButton(stringResource(text), { onPress(way) }, Modifier.fillMaxWidth(), icon = icon)
    else SecondaryButton(stringResource(text), { onPress(way) }, Modifier.fillMaxWidth(), icon = icon)
}

/**
 * The steps of the connection under the line. What lies before [open] worked, and [open] itself is where it broke, or what is still to
 * come. Null: all of it worked.
 */
@Composable
private fun Milestones(open: ConnectionStep?, broken: Boolean, wireless: Boolean) {
    FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Arrangement.spacedBy(Dash.space1)) {
        ConnectionStep.entries.forEach { step ->
            val name = stringResource(
                when (step) {
                    ConnectionStep.CABLE -> if (wireless) R.string.car_step_wireless else R.string.car_step_cable
                    ConnectionStep.HELLO -> R.string.car_step_hello
                    ConnectionStep.CERTIFICATE -> R.string.car_step_certificate
                    ConnectionStep.PICTURE -> R.string.car_step_picture
                },
            )
            val went = if (open == null || step < open) Went.WORKED else if (step == open && broken) Went.BROKE else Went.AHEAD
            val said = when (went) {
                Went.WORKED -> R.string.car_step_worked
                Went.BROKE -> R.string.car_step_broke
                Went.AHEAD -> R.string.car_step_ahead
            }
            Milestone(name, went, stringResource(said, name))
        }
    }
}

/**
 * The phone, the car and the line between them, with a headline and at most two sentences a screen reader says when they change, and what
 * to press. [next]: what the person can do, after what happened in [lines]. [steps] stand right under the line.
 */
@Composable
private fun ConnectionCard(
    link: LinkLook, title: String, lines: List<String>, warning: Boolean = false, next: String? = null, steps: (@Composable () -> Unit)? = null,
    action: @Composable () -> Unit = {},
) {
    val palette = LocalPalette.current
    CompositionLocalProvider(LocalOnPaper provides true) {
        Column(
            Modifier.fillMaxWidth().clip(Dash.group).background(palette.surface.toColor()).edged(Dash.group).padding(Dash.space4),
            verticalArrangement = Arrangement.spacedBy(Dash.space4), horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CarLink(link.done, link.there, Modifier.padding(top = Dash.space1), broken = link.broken != null)
            steps?.invoke()
            Column(
                Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                verticalArrangement = Arrangement.spacedBy(Dash.space1), horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Dash.space2)) {
                    if (warning) Icon(
                        painterResource(R.drawable.ic_warning), contentDescription = null, tint = palette.warning.toColor(), modifier = Modifier.size(24.dp),
                    )
                    Text(title, color = palette.onSurface.toColor(), textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold))
                }
                lines.forEach { Text(it, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium, color = palette.onSurfaceMuted.toColor()) }
                next?.let { Text(it, Modifier.padding(top = Dash.space1), palette.onSurface.toColor(), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge) }
            }
            action()
        }
    }
}

/**
 * What the connection is doing, or what went wrong with the one thing to do next. [cable] is null while it is not looked
 * at. [wirelessCar]: a car can be connected to over wireless with one tap. [replaced]: there is another certificate since the last
 * connection ended, so what that one stopped at is over.
 */
@Composable
private fun ConnectionStatus(
    projection: ProjectionState,
    wireless: WirelessStatus?,
    simulated: Boolean,
    certificate: Boolean?,
    cable: Cable?,
    wirelessCar: Boolean,
    replaced: Boolean,
    action: @Composable () -> Unit,
) {
    val link = linkLook(projection, wireless, certificate).let { if (replaced && it.broken != null) it.copy(done = 0f, broken = null) else it }
    val view = CarScreenPresenter.status(projection)
    val failure = CarScreenPresenter.diagnosis(projection)
    val setup = wireless?.let { wirelessDetail(it, projection.phase) }
    // A session that failed explains itself better than the setup step it was.
    val session = wireless?.active == false && wireless.failure == WirelessStage.SESSION && wireless.problem == null && view.reason != null
    val live = projection.link.isLive
    val black = projection.stillBlack
    val stays = lasting(black)
    val steps: (@Composable () -> Unit)? = link.broken?.let { { Milestones(it, broken = true, wireless != null) } }
    when {
        stays -> ConnectionCard(
            link.copy(done = upTo(ConnectionStep.PICTURE)), stringResource(R.string.car_black), listOf(stringResource(R.string.car_black_worked)),
            next = stringResource(if (projection.phase == Phase.PROJECTING) R.string.car_black_stays else R.string.car_black_next),
            steps = { Milestones(ConnectionStep.PICTURE, broken = false, wireless != null) }, action = action,
        )

        // The car is about to switch to us. It usually takes a moment.
        black -> ConnectionCard(link, stringResource(R.string.car_phase_connecting), emptyList(), action = action)

        wireless != null && setup != null && !session -> ConnectionCard(
            link, stringResource(if (wireless.active) R.string.car_phase_connecting else R.string.car_wireless_failed),
            listOf(stringResource(setup)), steps = steps, action = action,
        )

        live || wireless?.active == true -> {
            val touchOff = touchIsOff(projection)
            val title = if (view.headline != CarHeadline.CONNECTED) headlineText(view.headline) else when {
                simulated -> R.string.car_companion_simulated
                wireless?.active == true -> R.string.car_companion_wireless
                else -> R.string.car_companion_usb
            }
            val line = when {
                touchOff -> R.string.car_touch_off
                projection.phase == Phase.ASKING_PERMISSION -> R.string.projection_usb_wait
                view.reconnected -> R.string.connection_reconnected
                view.headline == CarHeadline.WAITING_FOR_CAR_SCREEN -> R.string.car_phase_car_screen_detail
                view.headline == CarHeadline.DISCONNECTING -> R.string.car_phase_stopping_detail
                else -> null
            }
            ConnectionCard(
                link, stringResource(title), listOfNotNull(line?.let { stringResource(it) }), warning = touchOff,
                steps = if (projection.phase == Phase.PROJECTING) { { Milestones(null, broken = false, wireless != null) } } else null, action = action,
            )
        }

        view.reason != null && !endedAsExpected(projection) && !replaced -> {
            val noCar = foundNoCar(projection)
            val step = ownStep(failure?.code, noCar, cable)?.let { stringResource(it) }
                ?: view.fixes.firstOrNull() ?: cable?.let { stringResource(cableStep(it)) }
            // The car's own words for a stream that ended hold only while the car is still plugged in.
            val either = hungUpOrUnplugged(projection, cable)
            val title = when {
                noCar -> stringResource(R.string.car_usb_no_car)
                either -> stringResource(R.string.car_broke_off)
                else -> failure?.title ?: stringResource(R.string.car_phase_ended)
            }
            val reason = when {
                noCar -> stringResource(R.string.car_usb_no_car_detail)
                either -> stringResource(R.string.car_broke_off_detail)
                else -> failure?.worked ?: view.reason
            }
            ConnectionCard(link, title, listOfNotNull(reason), warning = link.broken == null, next = step, steps = steps, action = action)
        }

        else -> {
            val step = when {
                certificate == false -> R.string.car_needs_certificate
                cable == Cable.NONE && wirelessCar -> R.string.car_idle_wireless
                else -> cable?.let(::cableStep)
            }
            ConnectionCard(
                link, stringResource(headlineText(view.headline)),
                listOfNotNull(
                    // That the person stopped it or pulled the cable is no news to them; that the car did is.
                    view.reason.takeIf { failure?.code == DiagnosisCode.HEAD_UNIT_ENDED.code },
                    step?.let { stringResource(it) },
                ),
                action = action,
            )
        }
    }
}

/** What else `:car` advises about a failure besides the step the status gives. */
private fun otherSteps(projection: ProjectionState, cable: Cable?): List<String> {
    if (projection.link.isLive || endedAsExpected(projection)) return emptyList()
    val fixes = CarScreenPresenter.status(projection).fixes
    val own = ownStep(CarScreenPresenter.diagnosis(projection)?.code, foundNoCar(projection), cable)
    return if (own != null) fixes else fixes.drop(1)
}

/** Ends the connection or, before anything of ours shows, the attempt. Never disabled: asking again is safe. */
@Composable
private fun StopButton(phase: Phase, wirelessActive: Boolean, onStop: () -> Unit) {
    val attempt = companionLink(phase, wirelessActive) == CompanionLink.CONNECTING
    SecondaryButton(
        stringResource(if (attempt) R.string.car_companion_cancel else R.string.car_companion_stop),
        onClick = onStop, modifier = Modifier.fillMaxWidth(), icon = if (attempt) R.drawable.ic_close else R.drawable.ic_stop,
    )
}

/** The car stopped sending its data, or has gone quiet while Park is kept: automations wait, so it is not folded away. */
@Composable
private fun LostCarData(gear: MutableState<GearDeliveryView?>) {
    val problem = gear.value?.explanation?.let(::carDataProblem) ?: return
    StatusRow(stringResource(R.string.gear_title), stringResource(R.string.car_data_stopped), carDataText(problem), ready = false)
}

private fun carDataProblem(g: GearExplanation): CarDataLine? =
    CarDataPresenter.lines(g).firstOrNull { it is CarDataLine.SensorsLost || it is CarDataLine.Quiet }

/**
 * Why nothing may happen when a car is plugged in: other apps, ports and Android's question, with what [more] a failure
 * advised. [onFind] null: the connection's card already offers to look for the car.
 */
@Composable
private fun ConnectionHelp(lines: List<PreflightLine>, more: List<String>, onFind: (() -> Unit)?) {
    var open by rememberSaveable { mutableStateOf(false) }
    Paper {
        FoldRow(
            stringResource(R.string.car_help_title), open, { open = it },
            detail = stringResource(R.string.car_help_detail), icon = R.drawable.ic_info,
        )
        if (open) Folded {
            more.forEach { Body(it) }
            lines.filter { it.needsAttention }.forEach { StatusRow(it.title, "", it.sentence, ready = false) }
            Body(stringResource(R.string.car_help_ports))
            if (onFind != null) {
                SecondaryButton(stringResource(R.string.car_find), onFind, Modifier.fillMaxWidth(), icon = R.drawable.ic_cable)
            }
        }
    }
}

@Composable
private fun AppWindowsRow(mode: ModeState, onOpen: () -> Unit) {
    ListRow(
        title = stringResource(R.string.car_app_windows_title),
        detail = stringResource(R.string.car_app_windows_detail),
        icon = R.drawable.ic_window,
        onClick = onOpen,
        trailing = {
            Text(
                appWindowsStateWord(mode),
                style = MaterialTheme.typography.labelLarge,
                color = LocalPalette.current.onSurfaceMuted.toColor(),
                maxLines = 1,
            )
        },
    )
}

/** A row that opens what is needed seldom under itself, and says whether it is open. [state] stands before the mark. */
@Composable
internal fun FoldRow(
    title: String,
    open: Boolean,
    onOpen: (Boolean) -> Unit,
    detail: String? = null,
    @DrawableRes icon: Int? = null,
    state: (@Composable () -> Unit)? = null,
) {
    ListRow(
        title = title,
        detail = detail,
        icon = icon,
        ground = LocalPalette.current.surface.toColor(),
        onClick = { onOpen(!open) },
        trailing = {
            if (state != null) {
                state()
                Spacer(Modifier.width(Dash.space2))
            }
            ExpandMark(open)
        },
    )
}

/** What a [FoldRow] opened, on the same [Paper]. */
@Composable
internal fun Folded(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(start = Dash.space4, end = Dash.space4, top = Dash.space1, bottom = Dash.space4),
        verticalArrangement = Arrangement.spacedBy(Dash.space2),
        content = content,
    )
}

/** The cars shown before "Show all" while none is connected. */
private const val SHORT_CARS = 3

/**
 * One car on the page. [key] is null while it has given no name and shown no picture, [display] while it isn't known. Its
 * session is on while it is [connected].
 */
private class CarRow(val key: String?, val name: String?, val display: DisplayProfile?, val connected: Boolean) {
    /** What is set for it may be about other cars too, which nothing tells apart. */
    val unnamed: Boolean get() = key == null || CarProfiles.isPicture(key)
}

/**
 * Every car that has connected, the one of now first, each behind one row: whether it may be used behind the phone's lock,
 * the four-corner check, Forget and, for the car the phone heard from last, what helps when something is wrong with it,
 * ending in [facts]. Hidden until a car has connected.
 */
@Composable
private fun YourCars(
    container: AppContainer, status: CarStatus, projection: ProjectionState, gear: MutableState<GearDeliveryView?>,
    overWireless: Boolean, facts: @Composable () -> Unit,
) {
    val connected = connectedKey(status)
    var version by remember { mutableIntStateOf(0) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var all by rememberSaveable { mutableStateOf(false) }
    val read by produceState<List<KnownCarDisplay>?>(null, connected, status.carName, version) {
        value = withContext(Dispatchers.IO) { container.carDisplays.cars() }
    }
    val known = read ?: return
    // A car without a name is known by its picture alone, which is gone once it left.
    val here = CarKeysFor.of(projection.carIdentity) ?: connected ?: container.carDisplays.latest
    val inSession = status.phase != CarLinkPhase.NONE
    val heard = inSession || CarPictures.key(projection.carIdentity, projection.pictureOffer) != null &&
            container.carDisplays.forgottenSession != projection.generation
    val rows = buildList {
        if (inSession || heard && known.none { it.key == here }) {
            add(CarRow(here, projection.carIdentity?.describe(), status.profile, inSession))
        }
        known.filter { !inSession || it.key != here }.forEach { add(CarRow(it.key, it.name, it.display, connected = false)) }
    }
    if (rows.isEmpty()) return
    // The four-corner check covers the car display, so while it runs its Stop is not behind a closed row.
    val checking by container.carPictures.checking.collectAsState()
    val checked = checking && projection.phase == Phase.PROJECTING

    SectionTitle(stringResource(R.string.car_your_car_title))
    val short = if (inSession) 1 else SHORT_CARS
    // A button to show one more car would take the room of that car.
    val cut = !all && rows.size > short + 1
    (if (cut) rows.take(short) else rows).forEach { row ->
        val heardLast = row.key == here
        val id = row.key.orEmpty()
        val shown = open == id || checked && heardLast
        key(id) {
            Paper {
                FoldRow(
                    carTitle(row), shown, { open = if (it) id else null },
                    detail = if (row.connected) stringResource(R.string.car_connected_now) else null, icon = R.drawable.ic_car,
                )
                if (shown) Folded {
                    if (row.unnamed) Note(stringResource(R.string.picture_unnamed))
                    CarLockSwitches(container, row.key, connected = row.connected)
                    if (heardLast) CornerCheckRow(container, touchHint(projection, overWireless))
                    // A safe start leaves saved windows alone, so it can't remove a car's either.
                    if (!container.safeStart) ForgetCar(container, row, projection.takeIf { heardLast }) {
                        open = null
                        version++
                    }
                    if (heardLast) Troubleshooting(container, gear, connected = status.phase == CarLinkPhase.CONNECTED, facts)
                }
            }
        }
    }
    if (cut) {
        SecondaryButton(stringResource(R.string.history_all, rows.size), { all = true }, Modifier.fillMaxWidth())
    }
}

/** What Autobahn keeps about a car goes at once, after a question. Not while it is connected: it uses all of that. */
@Composable
private fun ForgetCar(container: AppContainer, row: CarRow, heard: ProjectionState?, onForgotten: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var asking by rememberSaveable(row.connected) { mutableStateOf(false) }
    ListRow(
        title = stringResource(R.string.car_forget),
        detail = if (row.connected) stringResource(R.string.car_forget_connected) else null,
        icon = R.drawable.ic_trash,
        enabled = !row.connected,
        onClick = { asking = true },
    )
    if (asking) Question(
        stringResource(R.string.known_car_forget_title, carTitle(row)), stringResource(R.string.car_forget_body),
        confirm = stringResource(R.string.known_car_forget_confirm), dismiss = stringResource(R.string.action_cancel),
        onConfirm = {
            asking = false
            scope.launch {
                withContext(Dispatchers.IO) { forget(container, context.applicationContext, row, heard) }
                onForgotten()
            }
        },
        onDismiss = { asking = false }, deletes = true,
    )
}

/** [heard]: the last session, if it was this car's. */
private fun forget(container: AppContainer, context: Context, row: CarRow, heard: ProjectionState?) {
    // First whether it may be used behind the lock: that must not stay if something after it fails.
    container.carsWhileLocked.forget(row.key.takeUnless { row.unnamed })
    row.key?.let { key ->
        container.controller.onIntent(CarScreenIntent.Forget(key))
        forgetCarProfile(context, key)
        if (!row.unnamed) container.gearSettings.forgetCar(key)
    }
    val picture = if (row.unnamed) heard?.let { CarPictures.key(it.carIdentity, it.pictureOffer) } else row.key
    picture?.let(container.carPictures::reset)
    row.name?.let(WirelessProjection.known(context)::forgetNamed)
    container.carDisplays.forget(row.key, heard?.generation)
}

/** What only helps when something is wrong with this car, all behind one row. */
@Composable
private fun Troubleshooting(
    container: AppContainer, gear: MutableState<GearDeliveryView?>, connected: Boolean, facts: @Composable () -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    Paper {
        FoldRow(
            stringResource(R.string.car_trouble_title), open, { open = it },
            detail = stringResource(R.string.car_trouble_detail), icon = R.drawable.ic_info,
        )
        if (open) Folded {
            CarPictureSettings(container)
            gear.value?.let { ParkSettings(container, gear, it, connected) }
            facts()
        }
    }
}

/** What `:car` says while the picture is up and no touch has come back; null otherwise. */
@Composable
private fun touchHint(projection: ProjectionState, overWireless: Boolean): String? {
    if (projection.phase != Phase.PROJECTING) return null
    val hint = CarScreenPresenter.diagnosis(projection)?.takeIf { it.code == DiagnosisCode.INPUT_NOT_WORKING.code } ?: return null
    return if (overWireless) stringResource(R.string.projection_touch) else hint.sentence
}

@Composable
private fun carTitle(row: CarRow): String = row.name
    ?: row.display?.let { stringResource(R.string.car_unknown_vehicle_display, it.widthPx, it.heightPx) }
    ?: stringResource(R.string.car_unknown_vehicle)

/**
 * How this car's Park is recognised, and the per-car setting: the last gear reported with why Park is or is not kept
 * (or, first, a lost sensor channel or a quiet car), Automatic or the two ways a car can report its gear, Reset
 * detection, and the movement-data limit. `:vehicle`'s own full sentences are among the technical details.
 */
@Composable
private fun ParkSettings(container: AppContainer, gear: MutableState<GearDeliveryView?>, v: GearDeliveryView, connected: Boolean) {
    val scope = rememberCoroutineScope()
    val key = v.carKey
    var saveFailed by remember(key) { mutableStateOf(false) }
    fun save(change: () -> Boolean) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { change() }
            saveFailed = !ok
            gear.value = withContext(Dispatchers.IO) { container.gearSettings.view(key) }
        }
    }

    val g = v.explanation
    // A lost sensor channel or a quiet car says more than the hold: it is the reason, with what follows from it. A
    // dropped link resets those, and the connection's own status says enough.
    val problem = if (connected) carDataProblem(g) else null
    SectionTitle(stringResource(R.string.gear_title))
    StatusRow(
        stringResource(R.string.gear_last),
        g.lastReport?.let { stringResource(gearLabel(it)) } ?: stringResource(R.string.gear_none_yet),
        problem?.let { carDataText(it) } ?: stringResource(holdText(g.hold)),
        ready = g.hold == GearHoldCode.FRESH || g.held,
    )
    if (!v.canChange) {
        Note(stringResource(R.string.gear_no_key))
        return
    }
    SettingsGroup(Modifier.selectableGroup()) {
        GearDeliverySetting.entries.forEach { option ->
            ChoiceRow(
                stringResource(settingLabel(option)), selected = v.setting == option, detail = stringResource(settingDetail(option)),
            ) { save { container.gearSettings.set(key, option) } }
        }
    }
    v.learned?.let { learned ->
        ListRow(
            title = stringResource(R.string.gear_reset),
            detail = stringResource(
                when (learned) {
                    LearnedDelivery.PERIODIC -> R.string.gear_learned_periodic
                    LearnedDelivery.ON_CHANGE -> R.string.gear_learned_on_change
                },
            ),
            icon = R.drawable.ic_undo,
            onClick = { save { container.gearSettings.forget(key) } },
        )
    }
    MovementDataRule(v.movementWithinMs) { within -> save { container.gearSettings.setMovementWithin(key, within) } }
    if (saveFailed) Text(
        stringResource(R.string.gear_save_failed),
        style = MaterialTheme.typography.bodyLarge, color = LocalPalette.current.warning.toColor(),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** The limits offered for the movement-data rule (the default among them); a stored value outside them is shown too. */
private val MOVEMENT_CHOICES_MS = listOf(5_000L, GearDeliveryResolver.DEFAULT_MOVEMENT_WITHIN_MS, 30_000L, 60_000L)

/**
 * `:vehicle`'s movement-data limit for this car: Park is kept only while speed or driving status keeps arriving
 * within the time chosen. Always on; choosing the default stores no setting. The choices sit in one compact row.
 */
@Composable
private fun MovementDataRule(withinMs: Long, onChange: (Long?) -> Unit) {
    val palette = LocalPalette.current
    Text(
        stringResource(R.string.car_data_rule_title),
        style = MaterialTheme.typography.titleMedium,
        color = palette.onSurface.toColor(),
        modifier = Modifier.padding(top = Dash.space2),
    )
    Note(stringResource(R.string.car_data_rule_detail))
    val choices = (MOVEMENT_CHOICES_MS + withinMs).distinct().sorted()
    val seconds = choices.map { (it / 1_000).toInt() }
    StepRow(
        seconds.map { stringResource(R.string.car_data_rule_choice, it) }, choices.indexOf(withinMs),
        said = seconds.map { stringResource(R.string.car_data_rule_within, it) },
    ) { i -> onChange(choices[i].takeUnless { it == GearDeliveryResolver.DEFAULT_MOVEMENT_WITHIN_MS }) }
    if (withinMs != GearDeliveryResolver.DEFAULT_MOVEMENT_WITHIN_MS) Note(
        stringResource(R.string.car_data_rule_default, (GearDeliveryResolver.DEFAULT_MOVEMENT_WITHIN_MS / 1_000).toInt()),
    )
}

/**
 * The connection and its state, the last diagnosis with its code, the car display and the key it is remembered under,
 * `:vehicle`'s own sentences about Park, what the car is sending, every pre-flight check with its code, the startup marks,
 * and in debug builds where the simulated car is.
 */
@Composable
private fun ConnectionFacts(
    container: AppContainer,
    sourceLabel: String,
    wireless: WirelessStatus?,
    projection: ProjectionState,
    status: CarStatus,
    gear: MutableState<GearDeliveryView?>,
    preflight: List<PreflightLine>?,
) {
    SectionTitle(stringResource(R.string.car_details_title))
    val label = if (wireless != null) stringResource(R.string.car_source_wireless) else sourceLabel
    Note(stringResource(R.string.car_details_source, label))
    if (wireless != null && wireless.milestones.isNotEmpty()) {
        val ended = stringResource(R.string.projection_setup_end)
        val times = wireless.milestones.entries.joinToString(", ") { (step, ms) ->
            val label = if (step == WirelessStage.IDLE) ended else step.name
            "$label +$ms ms"
        }
        Note(stringResource(R.string.projection_wireless_timing, times))
    }
    val stage = wireless?.failure ?: wireless?.stage
    // Until projection starts, the shared state may still hold a previous USB session and its diagnosis.
    if (stage != null && stage != WirelessStage.SESSION) {
        Note(stringResource(R.string.car_details_state, stage.name))
        return
    }
    Note(stringResource(R.string.car_details_state, projection.phase.name))
    CarScreenPresenter.diagnosis(projection)?.let { d ->
        StatusRow(
            d.title ?: stringResource(if (projection.link is LinkState.Streaming) R.string.car_details_touch else R.string.car_details_problem),
            d.code,
            (listOf(d.sentence) + d.actions).joinToString(" "),
            // A stop, an unplug or the car ending it is not a fault: its code is not in the warning colour.
            ready = DiagnosisCode.entries.firstOrNull { it.code == d.code }?.failure == false,
        )
    }
    projection.outputFailure?.let { Note(it) }
    status.profile?.let { car ->
        Note(
            stringResource(
                R.string.car_details_display,
                car.widthPx, car.heightPx, car.densityDpi, formatDp(car.widthDp), formatDp(car.heightDp),
            ),
        )
        Note(stringResource(R.string.car_details_key, CarKeysFor.preferences(status.identity, car)))
    }
    gear.value?.explanation?.let { g ->
        Note(stringResource(R.string.car_details_gear, g.holdCode, g.modeCode, g.sourceCode))
        Note(g.sentence)
        Note(g.deliverySentence)
        g.learnedSentence?.let { Note(it) }
        val sending = if (status.phase == CarLinkPhase.CONNECTED) CarDataPresenter.lines(g) else emptyList()
        if (sending.isNotEmpty()) {
            SectionTitle(stringResource(R.string.car_details_sending))
            sending.forEach { Note(carDataText(it)) }
        }
    }
    if (!preflight.isNullOrEmpty()) {
        SectionTitle(stringResource(R.string.car_details_checks))
        preflight.forEach { l ->
            StatusRow(
                l.title,
                l.code ?: stringResource(if (l.known) R.string.car_details_fine else R.string.car_details_not_checked),
                l.sentence,
                ready = l.code == null,
            )
        }
    }
    if (projection.timeline.isNotEmpty()) {
        val origin = projection.timeline.first().second
        readyMillis(projection.timeline)?.let { ms ->
            Note(stringResource(R.string.projection_ready_time, ms))
        }
        Note(
            stringResource(
                R.string.car_details_startup,
                projection.timeline.joinToString(", ") { (mark, ms) -> "${mark.name} +${ms - origin} ms" },
            ),
        )
    }
    if (container.developer != null) Note(stringResource(R.string.car_sim_detail))
}

/**
 * Android hides the projection notification (and its Disconnect) until the person allows notifications. It is
 * asked for here, when it matters and can be explained: when the person turns the car display on or looks for a car,
 * never at app start and never on Home. Whatever the answer, the action goes ahead; a denial is fine (projection still
 * runs and Disconnect stays on this page) and is said plainly. Android itself stops showing the prompt after the person
 * declined twice.
 */
private class NotificationAsk(private val check: () -> Boolean) {
    var granted by mutableStateOf(check())
        private set
    var asked by mutableStateOf(false)
        private set

    /** Shows Android's prompt; set by [rememberNotificationAsk] on every composition. */
    var prompt: (() -> Unit)? = null
    private var pending: (() -> Unit)? = null

    fun askThen(action: () -> Unit) {
        val show = prompt
        if (granted || asked || show == null) return action()
        asked = true
        pending = action
        show()
    }

    /** Asks again, or opens Android's page once it no longer asks; set like [prompt]. */
    var ask: (() -> Unit)? = null

    fun turnOn() {
        ask?.invoke()
    }

    /** Looks again, after Android's settings may have been in front. */
    fun look() {
        granted = check()
    }

    fun answered() {
        look()
        val action = pending
        pending = null
        action?.invoke()
    }

    /** Say that notifications are off once the person was asked here, or while a session runs without them. */
    fun showDenied(linkLive: Boolean): Boolean =
        !granted && (asked || linkLive)
}

@Composable
private fun rememberNotificationAsk(): NotificationAsk {
    val context = LocalContext.current
    val ask = remember {
        NotificationAsk {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ask.answered() }
    ask.prompt = { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }
    val again = rememberNotificationPermission(ask::look)
    ask.ask = { again() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { ask.look() }
    return ask
}

private fun headlineText(h: CarHeadline): Int = when (h) {
    CarHeadline.NOT_CONNECTED -> R.string.car_phase_idle
    CarHeadline.LOOKING -> R.string.car_phase_waiting
    CarHeadline.ALLOW_ACCESS -> R.string.car_phase_permission
    CarHeadline.CONNECTING -> R.string.car_phase_connecting
    CarHeadline.WAITING_FOR_CAR_SCREEN -> R.string.car_phase_car_screen
    CarHeadline.CONNECTED -> R.string.car_companion_usb
    CarHeadline.RECONNECTING -> R.string.car_phase_reconnecting
    CarHeadline.DISCONNECTING -> R.string.car_phase_stopping
    CarHeadline.DISCONNECTED -> R.string.car_phase_ended
}

private fun settingLabel(s: GearDeliverySetting): Int = when (s) {
    GearDeliverySetting.AUTOMATIC -> R.string.gear_setting_automatic
    GearDeliverySetting.PERIODIC -> R.string.gear_setting_periodic
    GearDeliverySetting.ON_CHANGE -> R.string.gear_setting_on_change
}

private fun settingDetail(s: GearDeliverySetting): Int = when (s) {
    GearDeliverySetting.AUTOMATIC -> R.string.gear_setting_automatic_detail
    GearDeliverySetting.PERIODIC -> R.string.gear_setting_periodic_detail
    GearDeliverySetting.ON_CHANGE -> R.string.gear_setting_on_change_detail
}

private fun gearLabel(p: GearPosition): Int = when (p) {
    GearPosition.PARK -> R.string.car_gear_park
    GearPosition.REVERSE -> R.string.car_gear_reverse
    GearPosition.NEUTRAL -> R.string.car_gear_neutral
    GearPosition.DRIVE -> R.string.car_gear_drive
}
