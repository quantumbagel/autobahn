// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.core.content.ContextCompat
import dev.quantumbagel.autobahn.assistant.android.audio.MicPermissionRequester
import dev.quantumbagel.autobahn.assistant.android.ports.PermissionRequester
import dev.quantumbagel.autobahn.places.LocationAccess
import dev.quantumbagel.autobahn.prefs.Navigator
import dev.quantumbagel.autobahn.mounted.HomeApp
import dev.quantumbagel.autobahn.mounted.OneDashboard
import dev.quantumbagel.autobahn.prefs.Route
import dev.quantumbagel.autobahn.talk.WindowBrightness
import dev.quantumbagel.autobahn.ui.AutobahnApp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Local mode's host. Thin: the application already started the controller (which reads the saved layout before
 * anything optional), the car projection and the assistant; this shows [AutobahnApp] and, while in front, lets the
 * assistant show Android's microphone prompt (only ever on a Talk the person pressed). It calls `reportFullyDrawn()`
 * after the first frame drawn with the saved screens and logs the startup phases once ([STARTUP_TAG]).
 */
class MainActivity : ComponentActivity() {
    private val app get() = application as AutobahnApplication
    private val container get() = app.container

    private var pending: ((Boolean) -> Unit)? = null
    private var micGranted: Boolean? = null
    private lateinit var askMic: ActivityResultLauncher<String>
    private lateinit var askNotifications: ActivityResultLauncher<String>
    private var located: CompletableDeferred<Boolean>? = null
    private lateinit var askLocation: ActivityResultLauncher<Array<String>>

    /** On the phone the first request that needs a position may ask in place. */
    private val locationQuestion: suspend () -> Boolean = {
        withContext(Dispatchers.Main.immediate) {
            CompletableDeferred<Boolean>().also {
                located = it
                askLocation.launch(LocationAccess.ROUGH.toTypedArray())
            }.await()
        }
    }

    private var pendingOthers: ((Boolean) -> Unit)? = null
    private lateinit var askOthers: ActivityResultLauncher<Array<String>>
    private val brightness by lazy { WindowBrightness(this) }

    private val others = PermissionRequester { permissions, onResult ->
        pendingOthers = onResult
        askOthers.launch(permissions.toTypedArray())
    }

    private val requester = MicPermissionRequester { onResult ->
        pending = onResult
        askMic.launch(Manifest.permission.RECORD_AUDIO)
    }

    private val ask: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val isHome = HomeApp.isHome(intent)
        if (OneDashboard.startOf(isHome, container.homeApp.held) == OneDashboard.Start.GO_TO_HOME) {
            startActivity(HomeApp.goHome())
            return finish()
        }
        OneDashboard.stays(this)
        // Behind Home there is nothing to go back to. Otherwise Back leaves Autobahn running: finishing closes every app in its
        // windows, and Android spares only an activity that the launcher's icon started. Added first, so it is asked last.
        onBackPressedDispatcher.addCallback(this) { if (!isHome) moveTaskToBack(true) }
        askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            pending?.invoke(granted)
            pending = null
        }
        // Android decides whether there is still something to ask. The answer is read where it matters.
        askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
        askOthers = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
            pendingOthers?.invoke(granted.isNotEmpty() && granted.values.all { it })
            pendingOthers = null
        }
        askLocation = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            container.locationAccess.refresh()
            located?.complete(container.locationAccess.rough)
            located = null
        }
        enableEdgeToEdge()
        container.controller.start()
        val navigator = Navigator(container.prefs)
        // reportFullyDrawn() and the startup line come after the first frame drawn with the saved screens on the real
        // first screen: not before, and not on the background-only frame shown while the first-launch answer is read.
        fullyDrawnReporter.addOnReportDrawnListener {
            val route = if (!container.safeStart && !container.controller.state.value.appWindowsOn) {
                "app-windows"
            } else when (navigator.start()) {
                Route.Home -> "home"
                Route.Choose -> "choose"
                else -> "starting"
            }
            app.startup.firstHomeFrame(route)?.let { Log.d(STARTUP_TAG, it) }
            container.recovery.homeDrawn()
        }
        setContent {
            AutobahnApp(container, navigator)
            val ui by container.controller.state.collectAsState()
            val first by produceState(navigator.start()) { value = navigator.awaitStart() }
            ReportDrawnWhen { first != Route.Starting && ui.ready && ui.document != null }
        }
    }

    private fun leaves(event: KeyEvent) = event.keyCode == KeyEvent.KEYCODE_ESCAPE && event.hasNoModifiers()

    /** Escape on a keyboard is Back: one level for one press. An app that has the keyboard in its window gets its own. */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (!leaves(event)) return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0) event.startTracking()
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        // Not tracked: only the release comes here, because the press has closed a window in front of this one.
        if (!leaves(event) || !event.isTracking || event.isCanceled) return super.onKeyUp(keyCode, event)
        // With nothing left to close, Back would leave Autobahn. A key pressed once too often shouldn't.
        if (onBackPressedDispatcher.hasEnabledCallbacks()) onBackPressedDispatcher.onBackPressed()
        return true
    }

    override fun onStart() {
        super.onStart()
        container.inSight.value = true
        brightness.start()
        container.brightness = brightness
    }

    override fun onStop() {
        container.inSight.value = false
        if (container.brightness === brightness) container.brightness = null
        brightness.stop()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        container.micPermission = requester
        container.askNotifications = ask
        container.permissions = others
        container.askLocation = locationQuestion
        container.onInFront()
        // The user may have switched 12/24 h or the time zone while away.
        container.clockService.refresh()
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        // Only a grant that disappeared is a revocation; a permission never given is not.
        if (micGranted == true && !granted) container.withAssistant { runtime.onMicPermissionRevoked() }
        micGranted = granted
    }

    override fun onPause() {
        if (container.micPermission === requester) container.micPermission = null
        if (container.askNotifications === ask) container.askNotifications = null
        if (container.permissions === others) container.permissions = null
        if (container.askLocation === locationQuestion) container.askLocation = null
        super.onPause()
    }

    private companion object {
        /** `adb logcat -s AutobahnStartup:D` shows the one startup line. */
        const val STARTUP_TAG = "AutobahnStartup"
    }
}
