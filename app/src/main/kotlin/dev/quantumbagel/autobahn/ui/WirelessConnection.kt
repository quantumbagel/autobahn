// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.wireless.KnownCar
import dev.quantumbagel.autobahn.car.wireless.PairedCar
import dev.quantumbagel.autobahn.car.wireless.WirelessProblem
import dev.quantumbagel.autobahn.car.wireless.WirelessProjection
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.WirelessStatus
import dev.quantumbagel.autobahn.car.wireless.withWirelessPairing
import dev.quantumbagel.autobahn.link.timeline.Mark
import dev.quantumbagel.autobahn.settings.Note
import dev.quantumbagel.autobahn.settings.OpensPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Watch the device's default network. The car's own Wi-Fi is local, even when mobile data still works. */
@Composable
internal fun wirelessInternet(wireless: WirelessStatus?): Boolean? {
    if (wireless?.stage != WirelessStage.SESSION) return null
    val manager = LocalContext.current.getSystemService(ConnectivityManager::class.java) ?: return null
    var online by remember(manager) { mutableStateOf<Boolean?>(null) }
    DisposableEffect(manager) {
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                online = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }

            override fun onLost(network: Network) {
                online = false
            }
        }
        // With no default network Android has no initial callback to send.
        val registered = runCatching { manager.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper())) }.isSuccess
        if (registered && runCatching { manager.activeNetwork == null }.getOrNull() == true) online = false
        onDispose { if (registered) runCatching { manager.unregisterNetworkCallback(callback) } }
    }
    return online
}

/** Overrides the USB prompt during setup. A session can be negotiating video or still waiting for the car screen. [black]: it has shown nothing yet. */
internal fun wirelessDetail(status: WirelessStatus, phase: Phase, black: Boolean = false): Int? = when (status.stage) {
    WirelessStage.IDLE -> when (status.problem) {
        WirelessProblem.START_REFUSED -> R.string.projection_refused
        WirelessProblem.PERMISSION -> R.string.car_wireless_denied
        WirelessProblem.BLUETOOTH_OFF -> R.string.wireless_bluetooth_off
        WirelessProblem.WIFI_OFF -> R.string.wireless_wifi_off
        WirelessProblem.RADIO_LOST -> R.string.projection_radio_lost
        WirelessProblem.WIFI_LOST -> R.string.projection_wifi_lost
        WirelessProblem.TIMEOUT, null -> failedStep(status.failure)
    }
    WirelessStage.BLUETOOTH -> R.string.car_wireless_bluetooth
    WirelessStage.NEGOTIATING -> R.string.car_wireless_negotiating
    WirelessStage.WIFI -> R.string.car_wireless_wifi
    WirelessStage.TCP -> R.string.car_wireless_tcp
    WirelessStage.SESSION -> when (phase) {
        Phase.PROJECTING, Phase.RECONNECTING, Phase.STOPPING -> null
        Phase.WAITING_FOR_CAR_SCREEN -> if (black) R.string.car_black_next else R.string.car_phase_car_screen_detail
        else -> R.string.car_phase_connecting_detail
    }
}

private fun failedStep(step: WirelessStage?): Int? = when (step) {
    null -> null
    WirelessStage.IDLE -> R.string.car_wireless_rejected
    WirelessStage.BLUETOOTH -> R.string.car_wireless_bluetooth_failed
    WirelessStage.NEGOTIATING -> R.string.car_wireless_negotiating_failed
    WirelessStage.WIFI -> R.string.car_wireless_wifi_failed
    WirelessStage.TCP -> R.string.car_wireless_tcp_failed
    WirelessStage.SESSION -> R.string.car_wireless_session_failed
}

/** The Android screen where a [problem] is put right, and what the button that opens it says. */
internal enum class WirelessFix(val problem: WirelessProblem, @StringRes val label: Int, val action: String) {
    PERMISSIONS(WirelessProblem.PERMISSION, R.string.wireless_open_permissions, Settings.ACTION_APPLICATION_DETAILS_SETTINGS),
    BLUETOOTH(WirelessProblem.BLUETOOTH_OFF, R.string.wireless_open_bluetooth, Settings.ACTION_BLUETOOTH_SETTINGS),
    WIFI(WirelessProblem.WIFI_OFF, R.string.wireless_open_wifi, Settings.ACTION_WIFI_SETTINGS);

    fun open(context: Context) {
        val intent = Intent(action)
        if (this == PERMISSIONS) intent.setData(Uri.fromParts("package", context.packageName, null))
        for (candidate in listOf(intent, Intent(Settings.ACTION_SETTINGS))) {
            try {
                return context.startActivity(candidate.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
                // A phone without that page: its settings are the closest place.
            }
        }
    }

    companion object {
        fun of(problem: WirelessProblem?): WirelessFix? = entries.firstOrNull { it.problem == problem }
    }
}

/** The button that puts [problem] right; nothing when no Android setting would. */
@Composable
internal fun WirelessFixButton(problem: WirelessProblem?) {
    val fix = WirelessFix.of(problem) ?: return
    val context = LocalContext.current
    SecondaryButton(stringResource(fix.label), onClick = { fix.open(context) }, modifier = Modifier.fillMaxWidth())
}

/**
 * The one way on after a failure: the Android setting that stands in the way and, once that was opened, another try.
 * The try looks again, so a setting left as it was is offered again. [failure] tells one failure from the next. [main]:
 * the page has no other main action.
 */
@Composable
private fun WayOn(failure: Any?, fix: WirelessFix?, retry: String, main: Boolean, onRetry: () -> Unit) {
    val context = LocalContext.current
    var opened by remember(failure) { mutableStateOf(false) }
    val setting = fix?.takeUnless { opened }
    val label = if (setting == null) retry else stringResource(setting.label)
    val act = {
        if (setting == null) onRetry() else {
            setting.open(context)
            opened = true
        }
    }
    if (main) PrimaryButton(label, act, Modifier.fillMaxWidth()) else SecondaryButton(label, act, Modifier.fillMaxWidth())
}

/** One tap from the wireless connection to the cable that was just plugged in. */
@Composable
internal fun CableOffer() {
    val offered by CarProjection.cableOffered.collectAsState()
    if (!offered) return
    val context = LocalContext.current
    Body(stringResource(R.string.connection_cable))
    PrimaryButton(
        stringResource(R.string.connection_use_cable), onClick = { CarProjection.switchToCable(context) },
        modifier = Modifier.fillMaxWidth(), icon = R.drawable.ic_cable,
    )
}

/** No splash/config-only acknowledgement counts, and boot-relative timestamps stay off the screen. */
internal fun readyMillis(marks: List<Pair<Mark, Long>>): Long? {
    val times = marks.toMap()
    val start = times[Mark.VERSION_REQUEST] ?: return null
    val picture = times[Mark.FIRST_FRAME_ACKNOWLEDGED] ?: return null
    val input = times[Mark.INPUT_BOUND] ?: return null
    return maxOf(picture, input) - start
}

/** Show only as many trailing octets as needed to tell even identically named devices apart. */
internal fun addressSuffixes(addresses: List<String>): List<String> = addresses.map { address ->
    var length = 5
    while (length < address.length && addresses.any { it != address && it.endsWith(address.takeLast(length)) }) {
        length += 3
    }
    address.takeLast(length)
}

/** For each name and address, the end of the address where another device has the same name; null where the name does. */
internal fun nameSuffixes(devices: List<Pair<String, String>>): List<String?> = devices.map { device ->
    val same = devices.filter { it.first == device.first }
    if (same.size < 2) null else addressSuffixes(same.map { it.second })[same.indexOf(device)]
}

/** Never saved across recreation. The exact bonded devices live only in the open picker. */
internal sealed interface WirelessPicker {
    /** Waiting for Android's permission prompt, then [next]. */
    class Requesting(val next: WirelessPicker) : WirelessPicker

    /** Reading the paired devices, to show them with [note] above. */
    class Loading(@param:StringRes val note: Int? = null) : WirelessPicker

    /** Finding a car that connected before among the paired ones, then connecting. */
    class Known(val car: KnownCar) : WirelessPicker
    class Pairing : WirelessPicker {
        val returned = CompletableDeferred<Unit>()
    }

    /** The paired devices, those Android has seen offer wireless Android Auto apart from the rest. */
    class Choices(cars: List<PairedCar>, @param:StringRes val note: Int? = null) : WirelessPicker {
        private val named = cars.zip(nameSuffixes(cars.map { it.name to it.address }))
        val detected: List<Pair<PairedCar, String?>> = named.filter { (car, _) -> car.projectionServiceSeen }
        val others: List<Pair<PairedCar, String?>> = named.filterNot { (car, _) -> car.projectionServiceSeen }
    }
    data object Starting : WirelessPicker

    /** [next]: what Try again goes back to. */
    class Problem(@param:StringRes val message: Int, val next: WirelessPicker, val fix: WirelessFix? = null) : WirelessPicker {
        /** Go through the permission check again and read today's bonds, without retrying the old address. */
        val another = if (next is Known) Loading() else null
    }
}

/** What tells one of [cars] from another with the same name: the end of its address, or null when its name does. */
internal fun knownCarSuffix(car: KnownCar, cars: List<KnownCar>): String? =
    nameSuffixes(cars.map { it.name to it.address })[cars.indexOf(car)]

@Composable
private fun nameOf(name: String): String = name.ifBlank { stringResource(R.string.car_unknown_vehicle) }

/**
 * "Connect to …" for each car that worked over wireless before. [onForget] null: this page does not offer to forget.
 * Forgetting is asked about, because its button sits beside the one that connects.
 */
@Composable
private fun KnownCarRows(cars: List<KnownCar>, onConnect: (KnownCar) -> Unit, onForget: ((KnownCar) -> Unit)?) {
    var asked by remember { mutableStateOf<KnownCar?>(null) }
    cars.forEach { car ->
        val name = nameOf(car.name)
        val suffix = knownCarSuffix(car, cars)
        ListRow(
            title = stringResource(R.string.known_car_connect, name),
            detail = if (suffix == null) stringResource(R.string.known_car_detail) else stringResource(R.string.known_car_detail_same_name, suffix),
            icon = R.drawable.ic_car,
            onClick = { onConnect(car) },
            trailing = if (onForget == null) null else {
                { IconAction(R.drawable.ic_trash, stringResource(R.string.known_car_forget, name)) { asked = car } }
            },
        )
    }
    val car = asked ?: return
    Question(
        stringResource(R.string.known_car_forget_title, nameOf(car.name)), stringResource(R.string.known_car_forget_body),
        confirm = stringResource(R.string.known_car_forget_confirm), dismiss = stringResource(R.string.action_cancel),
        onConfirm = {
            asked = null
            onForget?.invoke(car)
        },
        onDismiss = { asked = null }, deletes = true,
    )
}

/** What can be started over wireless while nothing is picked. */
@Composable
private fun WirelessStart(
    cars: List<KnownCar>,
    /** The car that just failed to connect, if this page knows it. */
    failed: KnownCar?,
    retry: Boolean,
    problem: WirelessProblem?,
    main: Boolean,
    permitted: Boolean,
    onBegin: (WirelessPicker) -> Unit,
    onForget: (KnownCar) -> Unit,
) {
    val fix = WirelessFix.of(problem)
    if (retry) WayOn(
        problem, fix,
        if (failed == null) stringResource(R.string.projection_retry) else stringResource(R.string.projection_retry_car, nameOf(failed.name)),
        main = main,
    ) { onBegin(failed?.let(WirelessPicker::Known) ?: WirelessPicker.Loading()) }

    // The car used last is one tap away; the others, and forgetting, are one row further.
    val last = cars.firstOrNull()?.takeUnless { retry && it.address == failed?.address }
    if (last != null) {
        val label = stringResource(R.string.known_car_connect, nameOf(last.name))
        val connect = { onBegin(WirelessPicker.Known(last)) }
        if (main && !retry) PrimaryButton(label, connect, Modifier.fillMaxWidth(), icon = R.drawable.ic_car)
        else SecondaryButton(label, connect, Modifier.fillMaxWidth(), icon = R.drawable.ic_car)
    }
    val another: @Composable (Int) -> Unit = { title ->
        ListRow(
            title = stringResource(title),
            detail = stringResource(R.string.car_wireless_detail),
            onClick = { onBegin(WirelessPicker.Loading()) },
            trailing = { OpensPage() },
        )
        if (!permitted) Note(stringResource(R.string.car_wireless_asks))
    }
    if (cars.isEmpty()) {
        // Without a car to try again, Try again already leads to the list.
        if (!retry || failed != null || fix != null) another(R.string.car_wireless_try)
        return
    }
    var open by rememberSaveable { mutableStateOf(false) }
    Paper {
        FoldRow(
            stringResource(R.string.car_wireless_more), open, { open = it },
            detail = stringResource(R.string.car_wireless_more_detail),
        )
        if (open) Folded {
            KnownCarRows(cars, onConnect = { onBegin(WirelessPicker.Known(it)) }, onForget = onForget)
            another(R.string.car_wireless_another)
        }
    }
}

/**
 * Connecting over wireless, from the cars that worked before to pairing a new one. Shows what is going on in [picker]
 * instead of the start, one step at a time; Back leaves it.
 *
 * [knownOnly]: just the cars that connected before, for a page that is not about setting one up. [retry]: the last try
 * failed, over [problem] if that is known. [main]: the page has no other main action. [tried] keeps the car picked last
 * for Try again, in memory only.
 */
@Composable
internal fun WirelessSetup(
    container: AppContainer, picker: MutableState<WirelessPicker?>, retry: Boolean, knownOnly: Boolean = false,
    displayName: String? = null,
    main: Boolean = false, problem: WirelessProblem? = null, tried: MutableState<KnownCar?>? = null,
) {
    val context = LocalContext.current
    // A permission dialog or the bonded-device read can take a while, and a cable may have been plugged in.
    fun allowed(): Boolean {
        val source = container.carSources.value
        return !source.simulated && !source.state.value.link.isLive &&
                !WirelessProjection.state.value.active
    }

    /** What stands in the way of [next] now, named; null when wireless can start. */
    fun blocked(next: WirelessPicker): WirelessPicker.Problem? = WirelessProjection.obstacle(context)?.let { obstacle ->
        WirelessPicker.Problem(
            checkNotNull(wirelessDetail(WirelessStatus(WirelessStage.IDLE, problem = obstacle), Phase.IDLE)), next, WirelessFix.of(obstacle),
        )
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        (picker.value as? WirelessPicker.Requesting)?.let { asked ->
            picker.value = if (allowed()) blocked(asked.next) ?: asked.next else null
        }
    }

    /** Goes to [next] once wireless may be used, asking Android first when it may not yet. */
    fun begin(next: WirelessPicker) {
        if (picker.value != null || !allowed()) return
        if (WirelessProjection.permitted(context)) {
            picker.value = blocked(next) ?: next
        } else {
            // Keep coarse and precise location together on versions that require both.
            picker.value = WirelessPicker.Requesting(next)
            request.launch(WirelessProjection.requiredPermissions())
        }
    }

    suspend fun paired(): List<PairedCar>? = withContext(Dispatchers.IO) {
        try {
            WirelessProjection.paired(context.applicationContext)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Access can change after the prompt. Never surface Bluetooth exception text or identifiers.
            null
        }
    }

    fun connect(car: PairedCar): WirelessPicker? {
        if (!allowed()) return null
        val picked = KnownCar(car.address, car.name, 0)
        tried?.value = picked
        if (WirelessProjection.start(context, car)) return WirelessPicker.Starting
        val again = WirelessPicker.Known(picked)
        return blocked(again) ?: WirelessPicker.Problem(R.string.car_wireless_rejected, again)
    }

    val known = remember(context) { WirelessProjection.known(context) }
    val cars by known.cars.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(known) { withContext(Dispatchers.IO) { known.load() } }
    val mobileData = remember(context) { context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY_DATA) }
    if (picker.value == null && !mobileData) {
        Note(stringResource(R.string.car_wireless_internet))
    }
    // Added while a step is open, so it is asked before the page's own Back. A start under way is ended by its button.
    if (picker.value.let { it != null && it != WirelessPicker.Starting }) BackHandler { picker.value = null }
    when (val step = picker.value) {
        null -> if (knownOnly) {
            // The most recent display may have used a cable. Name a wireless target if it could be another car.
            val only = cars.singleOrNull()
            if (cars.size > 1) KnownCarRows(cars, onConnect = { begin(WirelessPicker.Known(it)) }, onForget = null)
            else {
                val label = if (only == null || only.name == displayName) stringResource(R.string.car_wireless_try)
                else stringResource(R.string.known_car_connect, nameOf(only.name))
                val connect = { begin(only?.let(WirelessPicker::Known) ?: WirelessPicker.Loading()) }
                if (main) PrimaryButton(label, connect, Modifier.fillMaxWidth()) else SecondaryButton(label, connect, Modifier.fillMaxWidth())
            }
        } else {
            WirelessStart(
                cars, tried?.value, retry, problem, main, WirelessProjection.permitted(context), onBegin = ::begin,
                onForget = { car -> scope.launch(Dispatchers.IO) { known.forget(car.address) } },
            )
        }

        is WirelessPicker.Known -> {
            Progress(R.string.car_phase_connecting)
            LaunchedEffect(step) {
                val found = paired()
                if (picker.value !== step) return@LaunchedEffect
                val car = found?.firstOrNull { it.address == step.car.address }
                picker.value = when {
                    car != null -> connect(car)
                    found == null -> blocked(step) ?: WirelessPicker.Problem(R.string.car_wireless_unavailable, step)
                    else -> WirelessPicker.Problem(R.string.known_car_unpaired, step, WirelessFix.BLUETOOTH)
                }
            }
        }

        is WirelessPicker.Requesting -> Progress(R.string.car_wireless_asking)
        is WirelessPicker.Loading -> {
            Note(stringResource(R.string.gear_loading))
            LaunchedEffect(step) {
                if (!allowed()) {
                    picker.value = null
                    return@LaunchedEffect
                }
                val found = paired()
                if (picker.value !== step) return@LaunchedEffect
                picker.value = when {
                    !allowed() -> null
                    found == null -> blocked(step) ?: WirelessPicker.Problem(R.string.car_wireless_unavailable, step)
                    else -> WirelessPicker.Choices(found, step.note)
                }
            }
        }

        is WirelessPicker.Pairing -> {
            val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
                // Settings returns no reliable result code. Re-read bonds even after Back.
                step.returned.complete(Unit)
            }
            Progress(R.string.car_wireless_pairing)
            LaunchedEffect(step) {
                if (!allowed()) {
                    picker.value = null
                    return@LaunchedEffect
                }
                val next = try {
                    val returned = withWirelessPairing(context.applicationContext) {
                        if (picker.value === step && allowed()) {
                            settings.launch(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                            step.returned.await()
                        }
                    }
                    // Pairing can have worked after the time was up, so the list is what comes next either way.
                    WirelessPicker.Loading(if (returned) null else R.string.car_wireless_pair_expired)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    val list = WirelessPicker.Loading()
                    blocked(list) ?: WirelessPicker.Problem(R.string.car_wireless_pair_failed, list)
                }
                if (picker.value === step) picker.value = next.takeIf { allowed() }
            }
        }

        is WirelessPicker.Choices -> PairedCars(
            step,
            onPick = { car -> if (picker.value === step) picker.value = connect(car) },
            onPair = { if (picker.value === step) picker.value = if (allowed()) WirelessPicker.Pairing() else null },
        )

        WirelessPicker.Starting -> {
            // Keep USB out until the service publishes its first stage.
            Progress(R.string.car_phase_connecting)
            SecondaryButton(
                stringResource(R.string.car_companion_cancel),
                onClick = {
                    CarProjection.stop(context)
                    picker.value = null
                },
                modifier = Modifier.fillMaxWidth(),
                icon = R.drawable.ic_close,
            )
            return
        }

        is WirelessPicker.Problem -> {
            Progress(step.message)
            WayOn(step, step.fix, stringResource(R.string.projection_retry), main = main) {
                picker.value = null
                begin(step.next)
            }
            step.another?.let { another ->
                SecondaryButton(
                    stringResource(R.string.car_choose_another), onClick = {
                        picker.value = null
                        begin(another)
                    }, modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
    if (picker.value != null) {
        val dismiss = if (picker.value is WirelessPicker.Problem) R.string.action_close else R.string.action_cancel
        SecondaryButton(stringResource(dismiss), onClick = { picker.value = null }, modifier = Modifier.fillMaxWidth())
    }
}

/** What is going on, or what went wrong, said by a screen reader when it takes the place of what was there. */
@Composable
private fun Progress(@StringRes text: Int) {
    Body(stringResource(text), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
}

/** The paired devices: the likely cars first, headsets and watches after them, then the way to pair another. */
@Composable
private fun PairedCars(step: WirelessPicker.Choices, onPick: (PairedCar) -> Unit, onPair: () -> Unit) {
    val rows: @Composable (List<Pair<PairedCar, String?>>) -> Unit = { cars ->
        cars.forEach { (car, suffix) ->
            ListRow(
                title = nameOf(car.name),
                detail = suffix?.let { stringResource(R.string.car_wireless_suffix, it) },
                icon = R.drawable.ic_car,
                onClick = { onPick(car) },
            )
        }
    }
    step.note?.let { Progress(it) }
    if (step.detected.isEmpty() && step.others.isEmpty()) Body(stringResource(R.string.car_wireless_empty))
    if (step.detected.isNotEmpty()) {
        SectionTitle(stringResource(R.string.car_wireless_seen))
        rows(step.detected)
    }
    if (step.others.isNotEmpty()) {
        SectionTitle(stringResource(R.string.car_wireless_unconfirmed))
        Note(stringResource(R.string.car_wireless_unconfirmed_detail))
        rows(step.others)
    }
    ListRow(title = stringResource(R.string.car_wireless_pair), onClick = onPair, trailing = { OpensPage() })
    // Not in the row, which would cut it off: other devices can see this phone meanwhile.
    Note(stringResource(R.string.car_wireless_pair_detail))
}
