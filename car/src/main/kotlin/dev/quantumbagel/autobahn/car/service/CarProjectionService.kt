// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import dev.quantumbagel.autobahn.car.CarProjection
import dev.quantumbagel.autobahn.car.CarProjectionConfig
import dev.quantumbagel.autobahn.car.R
import dev.quantumbagel.autobahn.car.history.AttemptRecorder
import dev.quantumbagel.autobahn.car.history.ConnectionHistory
import dev.quantumbagel.autobahn.car.usb.AttachVerdict
import dev.quantumbagel.autobahn.car.usb.UsbAccessoryPort
import dev.quantumbagel.autobahn.car.usb.UsbObservation
import dev.quantumbagel.autobahn.car.usb.facts
import dev.quantumbagel.autobahn.car.wireless.PairedCar
import dev.quantumbagel.autobahn.car.wireless.WirelessConnection
import dev.quantumbagel.autobahn.car.wireless.WirelessProblem
import dev.quantumbagel.autobahn.car.wireless.WirelessProjection
import dev.quantumbagel.autobahn.car.wireless.WirelessStage
import dev.quantumbagel.autobahn.car.wireless.wirelessAttempt
import dev.quantumbagel.autobahn.link.state.AccessoryPort
import dev.quantumbagel.autobahn.link.state.Diagnosis
import dev.quantumbagel.autobahn.link.state.DiagnosisCode
import dev.quantumbagel.autobahn.link.state.LinkState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The foreground service (type `connectedDevice`) that owns one car session: a [CarProjectionHost] over the USB
 * accessory or a user-selected wireless car, an ongoing notification with **Stop**, and the detach receiver.
 *
 * Lifetime (see the README table): started only by a cable attach (through [dev.quantumbagel.autobahn.car.usb.AccessoryAttachActivity])
 * or by wireless selection or the user's "Look for a connected car"; `START_NOT_STICKY`, so after process death nothing restarts by itself;
 * no boot receiver; swiping the app from recents does not stop it ([onTaskRemoved] is deliberately empty); it stops
 * itself shortly after the link ends. A dropped connection is brought back by the link itself, a bounded number of times
 * (`CarProjectionConfig.reconnect`). The microphone is never reopened by anything here.
 */
class CarProjectionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CarProjection.failures)
    private val guard = EventGuard { _, e -> CarProjection.config?.onFailure?.invoke(e) }
    private lateinit var port: UsbAccessoryPort
    private var host: CarProjectionHost? = null
    private var stateJob: Job? = null
    private var stopJob: Job? = null
    private var locateJob: Job? = null
    private var foreground = false
    private var lastStartId = 0
    private var stopping = false
    @Volatile
    private var wireless: WirelessConnection? = null

    /** A cable attach that came while another connection was running or ending ([usbStart]); used once that is over. */
    private var kept: UsbAccessory? = null
    private var setup: Job? = null

    /** The wireless car whose picture is not up yet; remembered as a known car once it is. */
    private var unproven: PairedCar? = null

    /** Whom the wireless connection was set up with; null over a cable. */
    @Volatile
    private var pairedWith: String? = null
    private var setupStartedAt = 0L
    private val wake by lazy { WakeHold(this) }

    private val detachReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != UsbManager.ACTION_USB_ACCESSORY_DETACHED) return
            // The detach of the old connection can arrive after the attach of the new one: ask Android, not the order.
            kept?.let { if (port.verify(it, linkLive = false).accessory == null) forgetKept() }
            if (wireless != null) return
            val gone = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
            val ours = port.accessory
            if (gone == null || ours == null || gone == ours) {
                port.handles.detached()
                host?.detached()
                port.abandonPermission()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        port = UsbAccessoryPort(this) { o -> host?.observe(o) }
        UsbAccessoryPort.watchForReplug(this)
        ContextCompat.registerReceiver(
            this, detachReceiver, IntentFilter(UsbManager.ACTION_USB_ACCESSORY_DETACHED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        // First, on every path (also those that end at once): Android requires startForeground promptly after
        // startForegroundService. A refusal is recorded for the app and the service stops without a crash.
        val entered = goForeground()
        if (entered is ForegroundOutcome.Refused) {
            if (intent?.action == ACTION_WIRELESS) WirelessProjection.finish(WirelessStage.BLUETOOTH, WirelessProblem.START_REFUSED)
            CarProjection.noteStartRefused(entered)
            port.abandonPermission()
            host?.stop()
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val config = CarProjection.config
        if (config == null) {
            if (intent?.action == ACTION_WIRELESS) WirelessProjection.finish(WirelessStage.BLUETOOTH, WirelessProblem.START_REFUSED)
            // The app never called CarProjection.install: nothing to show.
            finishSoon(0)
            return START_NOT_STICKY
        }
        // One session at a time. A cable cannot steal the wireless session or tear it down on detach.
        val reserved = wireless != null || WirelessProjection.state.value.active
        if (intent?.action == ACTION_SCAN || intent?.action == ACTION_ATTACH) {
            val action = if (!config.carModeEnabled()) UsbStart.IGNORE else usbStart(
                attach = intent.action == ACTION_ATTACH, reserved, host?.link?.state?.value, port.accessory != null, stopping,
            )
            val accessory = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
            when (action) {
                UsbStart.BEGIN -> WirelessProjection.finish()
                UsbStart.REJOIN -> rejoin(accessory)
                UsbStart.KEEP -> keep(accessory, config)
                UsbStart.IGNORE -> if (host == null && !reserved) finishSoon(0, keepResult = false)
            }
            if (action != UsbStart.BEGIN) return START_NOT_STICKY
        }
        when (intent?.action) {
            ACTION_WIRELESS -> if (wireless == null) beginWireless(config)
            ACTION_CABLE -> useCable(config)
            ACTION_ATTACH -> onAttach(
                config,
                IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
            )

            ACTION_SCAN -> onScan(config)
            ACTION_STOP -> {
                stopping = true
                forgetKept()
                if (wireless != null && host == null) {
                    endWireless(null, null)
                } else {
                    host?.stop() ?: finishSoon(0, keepResult = false)
                    port.abandonPermission()
                }
            }
            else -> if (host == null) finishSoon(0)
        }
        return START_NOT_STICKY
    }

    /** Remembers an attach that cannot be used now; during wireless it is offered to the person. */
    private fun keep(accessory: UsbAccessory?, config: CarProjectionConfig) {
        val real = accessory?.let { port.verify(it, linkLive = false).accessory } ?: return
        kept = real
        host?.observe(UsbObservation.AttachIgnored(AttachVerdict.LINK_LIVE))
        if (wireless == null && !WirelessProjection.state.value.active) return
        CarProjection.offerCable(true)
        val live = host?.link?.state?.value ?: LinkState.Idle
        notify(notification(live, config, host?.state?.value?.waitingForCarScreen == true))
    }

    private fun forgetKept() {
        kept = null
        CarProjection.offerCable(false)
    }

    /** Starts the USB connection whose attach was kept, if the car is still plugged in. */
    private fun useKept(config: CarProjectionConfig): Boolean {
        val a = kept ?: return false
        forgetKept()
        if (!config.carModeEnabled() || port.verify(a, linkLive = false).accessory == null) return false
        WirelessProjection.finish()
        onAttach(config, a)
        return true
    }

    /** The car came back while its dropped session waits to reconnect: the next attempt takes it at once. */
    private fun rejoin(accessory: UsbAccessory?) {
        val real = accessory?.let { port.verify(it, linkLive = false).accessory } ?: return
        kept = null
        port.accessory = real
        port.handles.attached(real)
        host?.accessoryAttached(port.hasPermission(real))
    }

    /** The person chose the cable over the running wireless connection. */
    private fun useCable(config: CarProjectionConfig) {
        if (kept == null) kept = port.scan().first
        val h = host
        when {
            wireless != null && kept == null -> forgetKept() // unplugged again: keep what works
            wireless != null && h != null -> h.stop() // says goodbye; its end uses the kept cable
            wireless != null -> endWireless(config, null)
            h == null && !useKept(config) -> finishSoon(0, keepResult = false)
        }
    }

    private fun beginWireless(config: CarProjectionConfig) {
        val car = WirelessProjection.takeSelection()
        // A pending USB permission or identity read already owns this service, even before the link is live.
        val obstacle = WirelessProjection.obstacle(this)
        if (host != null || car == null || !config.carModeEnabled() || obstacle != null) {
            WirelessProjection.finish(WirelessStage.IDLE, obstacle)
            if (host == null) finishSoon(0, keepResult = false)
            return
        }
        stopJob?.cancel()
        stopping = false
        val app = applicationContext
        val connection = WirelessConnection(
            scope, ready = { config.carModeEnabled() && WirelessProjection.obstacle(app) == null }, clock = ELAPSED_REALTIME,
        ) { timeout -> wirelessAttempt(app, car, timeout) }
        wireless = connection
        unproven = car
        pairedWith = car.address
        setupStartedAt = System.currentTimeMillis()
        wake.acquire(SETUP)
        setup = scope.launch {
            try {
                val ready = connection.connect { stage ->
                    WirelessProjection.advance(stage)
                    notify(notification(LinkState.Idle, config))
                }
                if (!WirelessProjection.permitted(applicationContext)) throw SecurityException()
                if (!config.carModeEnabled()) {
                    endWireless(config, null)
                    return@launch
                }
                WirelessProjection.advance(WirelessStage.SESSION)
                ensureHost(config, ready).accessoryAttached(permitted = true)
            } catch (failure: Exception) {
                // A stopped or superseded request must not overwrite the next result. Never log radio errors.
                if (wireless === connection) {
                    // A radio switched off meanwhile explains whatever broke because of it.
                    val problem = WirelessProjection.obstacle(applicationContext) ?: connection.problem ?: when (failure) {
                        is SecurityException -> WirelessProblem.PERMISSION
                        is java.net.SocketTimeoutException, is kotlinx.coroutines.TimeoutCancellationException -> WirelessProblem.TIMEOUT
                        else -> null
                    }
                    endWireless(config, WirelessProjection.state.value.stage, problem)
                }
            }
        }
    }

    private fun endWireless(config: CarProjectionConfig?, failure: WirelessStage?, problem: WirelessProblem? = null) {
        // What a running session ended with stays readable for a moment; a setup that failed is on the phone's screen.
        val explained = host != null && failure != null
        releaseWireless(failure, problem)
        releaseHost()
        if (config != null && useKept(config)) return
        finishSoon(if (explained) FINISH_DELAY_MILLIS else 0, keepResult = explained)
    }

    private fun releaseWireless(failure: WirelessStage?, problem: WirelessProblem? = null) {
        val connection = wireless ?: return
        if (host == null) recordSetup(connection, failure, problem)
        wireless = null
        unproven = null
        pairedWith = null
        setup?.cancel()
        setup = null
        connection.close()
        wake.release(SETUP)
        WirelessProjection.finish(failure, problem)
    }

    /** A setup that never became a session; the host records everything after that. */
    private fun recordSetup(connection: WirelessConnection, failure: WirelessStage?, problem: WirelessProblem?) {
        val started = setupStartedAt
        val facts = connection.facts.let { it.copy(problem = problem ?: it.problem) }
        val end = if (failure == null) Diagnosis(DiagnosisCode.STOPPED_BY_USER) else null
        val record = AttemptRecorder.ofSetup(started, (System.currentTimeMillis() - started).coerceAtLeast(0), facts, end)
        CarProjection.processScope.launch(Dispatchers.IO) { ConnectionHistory.of(applicationContext).add(record) }
    }

    private fun onAttach(config: CarProjectionConfig, accessory: UsbAccessory?) {
        val h = ensureHost(config)
        h.newAttempt()
        if (accessory == null) {
            h.observe(UsbObservation.AttachIntent(null, false))
            h.carExpected()
            return
        }
        val check = port.verify(accessory, linkLive = false)
        val real = check.accessory
        if (real == null) {
            h.observe(UsbObservation.AttachIgnored(check.verdict))
            h.carExpected()
            return
        }
        port.accessory = real
        port.handles.attached(real) // a cable event: the connection is fresh
        val permitted = port.hasPermission(real)
        h.observe(UsbObservation.AttachIntent(real.facts(), permitted))
        if (throttle.admit(SystemClock.elapsedRealtime())) h.accessoryAttached(permitted)
        else {
            h.observe(UsbObservation.AttachThrottled)
            h.carExpected() // bounded L01, never open automatically
        }
    }

    private fun onScan(config: CarProjectionConfig) {
        val h = ensureHost(config)
        throttle.reset()
        h.newAttempt()
        val (match, _) = port.scan()
        if (match != null) {
            port.accessory = match
            h.accessoryAttached(port.hasPermission(match))
        } else {
            h.carExpected()
        }
    }

    private fun ensureHost(config: CarProjectionConfig, connection: AccessoryPort = port): CarProjectionHost {
        host?.let { return it }
        stopJob?.cancel()
        stopping = false
        port.accessory = null
        val h = CarProjectionHost(
            context = this,
            parent = CarProjection.processScope,
            port = connection,
            identitySource = config.identitySource,
            ui = config.ui,
            options = config.output,
            sessionConfig = config.session,
            reconnect = config.reconnect,
            wake = wake,
            otherHandlers = { if (connection === port) UsbAccessoryPort.otherHandlers(this) else emptyList() },
            loadSignals = AndroidLoadSignals(this),
            signals = CarProjection.signals,
            lifecycle = SurfaceLifecycle { CarProjection.publishSurface(it) },
            history = ConnectionHistory.of(this),
            setup = { wireless?.facts },
            paired = { pairedWith },
        )
        host = h
        CarProjection.attach(h)
        stateJob = scope.launch {
            h.state.collect { st ->
                // A service that cannot follow the end of its session must not stay behind it.
                val letGo: suspend (Exception) -> Unit = {
                    if (st.link is LinkState.Ended) try { releaseHost() } finally { finishSoon(0) }
                }
                guard.run("following the session", letGo) { follow(st, config) }
            }
        }
        return h
    }

    private fun follow(st: ProjectionState, config: CarProjectionConfig) {
        notify(notification(st.link, config, st.waitingForCarScreen))
        val link = st.link
        if (link is LinkState.Ended) {
            if (wireless != null) {
                val code = link.diagnosis.code
                val dropped = !stopping && code in setOf(DiagnosisCode.DETACHED, DiagnosisCode.TRANSPORT_FAILURE)
                val loss = if (dropped) WirelessProjection.obstacle(applicationContext) ?: wireless?.problem else null
                val failed = code.failure || loss != null || st.outputProblem != null || link.attempts > 0
                endWireless(config, WirelessStage.SESSION.takeIf { failed }, loss)
            } else {
                // Keep the result notification briefly, not the ended host. A manual retry or
                // wireless selection must not be refused or killed by the previous finish timer.
                releaseHost()
                if (!attachIsNewerThan(link, st.outputProblem != null)) forgetKept()
                if (!useKept(config)) finishSoon(FINISH_DELAY_MILLIS)
            }
        } else if (link.isLive) {
            stopJob?.cancel()
            if (link is LinkState.Streaming && link.videoFocused) rememberCar(st)
            if (link is LinkState.Reconnecting && wireless == null) kept?.let(::rejoin)
        }
    }

    /** The car took our picture over wireless: offer it by name next time. */
    private fun rememberCar(st: ProjectionState) {
        val car = unproven ?: return
        unproven = null
        val name = st.carIdentity?.describe() ?: car.name
        CarProjection.processScope.launch(Dispatchers.IO) { WirelessProjection.known(applicationContext).remember(car.address, name) }
    }

    private fun finishSoon(delayMillis: Long, keepResult: Boolean = true) {
        stopJob?.cancel()
        stopJob = scope.launch {
            delay(delayMillis)
            // Setup may have ended before a host could replace the ongoing notification with a result.
            val flags = if (keepResult) ServiceCompat.STOP_FOREGROUND_DETACH else ServiceCompat.STOP_FOREGROUND_REMOVE
            ServiceCompat.stopForeground(this@CarProjectionService, flags)
            leftForeground()
            // Only if no newer start arrived meanwhile (that one entered the foreground and has work to do).
            stopSelfResult(lastStartId)
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Deliberately nothing: projection keeps running when the app is swiped from recents. Stop is in the
        // notification and in the app. If Android then destroys the service, onDestroy releases everything.
    }

    // Android 14 (short-service type) and 15+ (types with a time limit) call these when the service's time is up. The
    // connectedDevice type has no limit, so neither is expected; if one comes, end now: the host's teardown in
    // onDestroy releases the picture, microphone, audio, wake lock and identity.
    override fun onTimeout(startId: Int) = endNow()

    override fun onTimeout(startId: Int, fgsType: Int) = endNow()

    private fun endNow() {
        port.abandonPermission()
        host?.stop()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        leftForeground()
        stopSelf()
    }

    override fun onDestroy() {
        leftForeground()
        port.abandonPermission()
        runCatching { unregisterReceiver(detachReceiver) }
        forgetKept()
        releaseWireless(null)
        releaseHost()
        scope.cancel()
        super.onDestroy()
    }

    private fun releaseHost() {
        stateJob?.cancel()
        host?.let { h ->
            // Detach after close, so the mirrored state ends with the teardown (and its RELEASED phase) done.
            CarProjection.processScope.launch {
                h.close()
                CarProjection.detach(h)
            }
        }
        host = null
    }

    // -------------------------------------------------------------------------------------------------- notification

    private fun goForeground(): ForegroundOutcome {
        if (foreground) return ForegroundOutcome.Started
        val outcome = ForegroundStart.enter(Build.VERSION.SDK_INT) { type ->
            ensureChannel()
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(LinkState.Idle, CarProjection.config), type)
        }
        foreground = outcome == ForegroundOutcome.Started
        if (foreground) followLocation()
        return outcome
    }

    private fun leftForeground() {
        foreground = false
        locateJob?.cancel()
        locateJob = null
        CarProjection.noteLocating(false)
    }

    /** Adds the type `location` while the person allows it, and tries again when Autobahn comes to the front: see [ForegroundStart.locate]. */
    private fun followLocation() {
        val locate = CarProjection.config?.locate ?: return
        locateJob?.cancel()
        locateJob = scope.launch {
            combine(locate, CarProjection.inUse) { wanted, _ -> wanted }.collect { wanted ->
                val may = CarProjection.locating.value
                if (wanted == may) return@collect
                val current = notification(host?.link?.state?.value ?: LinkState.Idle, CarProjection.config, host?.state?.value?.waitingForCarScreen == true)
                val start = { type: Int -> ServiceCompat.startForeground(this@CarProjectionService, NOTIFICATION_ID, current, type) }
                val sdk = Build.VERSION.SDK_INT
                val outcome = if (wanted) ForegroundStart.locate(sdk, start) else ForegroundStart.enter(sdk, start)
                CarProjection.noteLocating(wanted && outcome == ForegroundOutcome.Started)
            }
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.car_channel_name), NotificationManager.IMPORTANCE_LOW)
                .apply { description = getString(R.string.car_channel_description) },
        )
    }

    /** Works whether or not POST_NOTIFICATIONS was granted; when denied Android simply does not show it. */
    private fun notify(n: Notification) {
        if (!foreground) return
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, n)
    }

    private fun notification(link: LinkState, config: CarProjectionConfig?, waitingForCarScreen: Boolean = false): Notification {
        val text = if (waitingForCarScreen && link.isLive) getString(R.string.car_status_car_shows_own_screen) else when (link) {
            LinkState.Idle, LinkState.WaitingForAccessory -> getString(when (WirelessProjection.state.value.stage) {
                WirelessStage.BLUETOOTH -> R.string.car_setup_radio
                WirelessStage.NEGOTIATING -> R.string.car_setup_offer
                WirelessStage.WIFI -> R.string.car_setup_wifi
                WirelessStage.TCP, WirelessStage.SESSION -> R.string.car_status_connecting
                WirelessStage.IDLE -> R.string.car_status_waiting
            })
            LinkState.WaitingForPermission -> getString(R.string.car_status_permission)
            is LinkState.Opening, is LinkState.Connecting -> getString(
                if (link.isReconnecting) R.string.car_status_reconnecting else R.string.car_status_connecting,
            )
            // Focus taken away is the waiting branch above; Streaming without focus otherwise lasts a moment at the start.
            is LinkState.Streaming -> getString(
                if (link.attempt > 0) R.string.car_status_reconnected else R.string.car_status_projecting,
            )

            is LinkState.Reconnecting -> getString(R.string.car_status_reconnecting)
            is LinkState.Stopping -> getString(R.string.car_status_stopping)
            // What happened, in words; the code is for the app's connection details, not the notification.
            is LinkState.Ended -> host?.state?.value?.explanation?.sentence ?: link.diagnosis.sentence
        }
        val b = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.car_ic_projection)
            .setContentTitle(getString(R.string.car_notification_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(link !is LinkState.Ended)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        config?.openApp?.let { b.setContentIntent(it) }
        if (link !is LinkState.Ended) {
            val stop = PendingIntent.getService(
                this, REQUEST_STOP,
                Intent(this, CarProjectionService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            b.addAction(0, getString(R.string.car_action_stop), stop)
            if (CarProjection.cableOffered.value) {
                val cable = PendingIntent.getService(
                    this, REQUEST_CABLE,
                    Intent(this, CarProjectionService::class.java).setAction(ACTION_CABLE),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                b.addAction(0, getString(R.string.car_action_cable), cable)
            }
        }
        return b.build()
    }

    companion object {
        private const val ACTION_WIRELESS = "dev.quantumbagel.autobahn.car.action.WIRELESS"
        const val ACTION_ATTACH: String = "dev.quantumbagel.autobahn.car.action.ATTACH"
        const val ACTION_SCAN: String = "dev.quantumbagel.autobahn.car.action.SCAN"
        const val ACTION_STOP: String = "dev.quantumbagel.autobahn.car.action.STOP"
        private const val CHANNEL_ID = "car-projection"
        private const val NOTIFICATION_ID = 0x4a12
        private const val REQUEST_STOP = 1
        private const val REQUEST_CABLE = 2
        private const val ACTION_CABLE = "dev.quantumbagel.autobahn.car.action.CABLE"

        /** Holds the CPU awake while wireless is set up, before there is a host that does. */
        private const val SETUP = "wireless-setup"
        // The service can be recreated between cable events in the same minute.
        private val throttle = AttachThrottle()
        private const val FINISH_DELAY_MILLIS = 2_000L

        /** From the attach activity, while it is in the foreground. A refusal is recorded, never thrown. */
        fun startForAccessory(context: Context, accessory: UsbAccessory?): ForegroundOutcome {
            val i = Intent(context, CarProjectionService::class.java).setAction(ACTION_ATTACH)
            accessory?.let { i.putExtra(UsbManager.EXTRA_ACCESSORY, it) }
            return start(context, i)
        }

        /** From the app's own screen ("Look for a connected car"). A refusal is recorded, never thrown. */
        fun startScan(context: Context): ForegroundOutcome =
            start(context, Intent(context, CarProjectionService::class.java).setAction(ACTION_SCAN))

        internal fun startWireless(context: Context): ForegroundOutcome =
            start(context, Intent(context, CarProjectionService::class.java).setAction(ACTION_WIRELESS))

        internal fun switchToCable(context: Context): ForegroundOutcome =
            start(context, Intent(context, CarProjectionService::class.java).setAction(ACTION_CABLE))

        private fun start(context: Context, intent: Intent): ForegroundOutcome {
            val outcome = ForegroundStart.launch { ContextCompat.startForegroundService(context, intent) }
            if (outcome is ForegroundOutcome.Refused) CarProjection.noteStartRefused(outcome)
            return outcome
        }

        /** Stop from the app: sends Stop to a running service; does nothing (and starts nothing) otherwise. */
        fun stop(context: Context) {
            if (CarProjection.state.value.link.isLive || WirelessProjection.state.value.active) {
                val command = Intent(context, CarProjectionService::class.java).setAction(ACTION_STOP)
                try {
                    context.startService(command)
                } catch (_: RuntimeException) {
                    // A background-start refusal must not turn Stop into a crash. Destruction also
                    // cancels setup, unregisters receivers and releases the current host.
                    runCatching { context.stopService(command) }
                }
            }
        }
    }
}

/**
 * Whether an attach kept during a USB session is a new connection. A goodbye came over the old one, after the attach, so
 * that attach was the same connection reported twice, and a car that said goodbye is left alone. After a picture this
 * phone could not make, starting again would fail the same way.
 */
internal fun attachIsNewerThan(end: LinkState.Ended, pictureFailed: Boolean): Boolean =
    end.diagnosis.code != DiagnosisCode.HEAD_UNIT_ENDED && !pictureFailed

/** What to do with a cable attach or "Connect via USB". */
internal enum class UsbStart {
    /** Nothing else runs, or a scan waits for this very attach. */
    BEGIN,

    /** The car came back to its dropped session, which is waiting to reconnect. */
    REJOIN,

    /** Another connection runs or is ending: use the attach once that is over, or offer it while wireless runs. */
    KEEP,
    IGNORE,
}

/**
 * [claimed]: a connection already has an accessory. That blocks a second attach even in the interval before the
 * background reducer advances out of Idle or WaitingForAccessory.
 */
internal fun usbStart(
    attach: Boolean, wirelessReserved: Boolean, hostState: LinkState?, claimed: Boolean, stopping: Boolean,
): UsbStart = when {
    !attach -> if (hostState == null && !wirelessReserved) UsbStart.BEGIN else UsbStart.IGNORE
    wirelessReserved -> UsbStart.KEEP
    hostState == null -> UsbStart.BEGIN
    stopping -> UsbStart.KEEP
    hostState is LinkState.Reconnecting -> UsbStart.REJOIN
    !claimed && (hostState == LinkState.Idle || hostState == LinkState.WaitingForAccessory) -> UsbStart.BEGIN
    else -> UsbStart.KEEP
}
