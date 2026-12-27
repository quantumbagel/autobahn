// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.onboarding

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.app.AppContainer
import dev.quantumbagel.autobahn.assistant.android.ports.MediaAccess
import dev.quantumbagel.autobahn.assistant.android.provider.VaultState
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.SettingsIntent
import dev.quantumbagel.autobahn.banners.BannerAccess
import dev.quantumbagel.autobahn.banners.BannerDetail
import dev.quantumbagel.autobahn.car.identity.IdentityStatus
import dev.quantumbagel.autobahn.prefs.SettingsPage
import dev.quantumbagel.autobahn.prefs.StartChoice
import dev.quantumbagel.autobahn.render.focusRing
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.Body
import dev.quantumbagel.autobahn.ui.DashSurface
import dev.quantumbagel.autobahn.ui.LocalDashSurface
import dev.quantumbagel.autobahn.ui.SectionTitle
import dev.quantumbagel.autobahn.ui.targetSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Setup: every part Autobahn needs or can use, each with its state in words and one button for the next step
 * ([SetupPlan]). What reads notifications shares a card, because Android gives that access once. It looks again whenever
 * the person comes back from Android's settings.
 */
@Composable
fun SetupPage(container: AppContainer, onOpen: (SettingsPage) -> Unit, onRunAgain: () -> Unit) {
    val context = LocalContext.current
    val device = remember(context) { SetupDevice(context) }
    var looks by remember { mutableIntStateOf(0) }
    var usesCar by remember { mutableStateOf(container.prefs.startChoice == StartChoice.CAR_SCREEN) }
    // The switch opened last, and those that came back without the access.
    var opened by rememberSaveable { mutableStateOf<SetupItem?>(null) }
    var tried by rememberSaveable { mutableStateOf(emptyList<SetupItem>()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        opened?.let { tried = tried + it }
        opened = null
        looks++
        container.assistant.runtime.onSettingsIntent(SettingsIntent.Refresh)
    }
    val vault by produceState<IdentityStatus?>(null) {
        withContext(Dispatchers.IO) { container.identityVault }.status.collect { value = it }
    }
    val car by container.car.state.collectAsState()
    val assistant by container.assistant.runtime.settings.collectAsState()
    val onPower by container.openOnPower.on.collectAsState()
    val facts = remember(looks, vault, car, assistant, usesCar, tried, onPower) {
        SetupFacts(
            usesCar = usesCar,
            certificate = vault?.let { it is IdentityStatus.Ready },
            carConnected = car.projecting && !car.simulated,
            music = assistant.mediaAccess.let { AccessFact(it.componentEnabled, it.grantedInAndroid) },
            alerts = device.alerts.let { AccessFact(it.enabled, it.granted) },
            messages = device.alerts.let { it.previews || it.onCar.detail == BannerDetail.TEXT },
            calls = device.alerts.calls,
            turns = device.alerts.turns,
            microphone = device.microphone,
            control = assistant.assistedControl.let { AccessFact(it.componentEnabled, it.grantedInAndroid) },
            assistantReady = assistant.settings.provider.target() != null &&
                    assistant.credentials[CredentialField.PROVIDER_KEY] is VaultState.Configured,
            assistantOn = assistant.settings.enabled,
            batteryFree = device.batteryFree,
            backgroundRestricted = device.backgroundRestricted,
            notifications = device.notifications,
            restricted = device.restricted(assistant.restrictedSettingsLikely),
            triedSwitch = tried.toSet(),
            openOnPower = if (onPower) container.openOnPower.way else null,
        )
    }
    val askNotifications = rememberNotificationPermission { looks++ }
    val askMicrophone = rememberMicrophonePermission { looks++ }
    var unavailable by remember { mutableStateOf<SetupItem?>(null) }

    fun act(item: SetupItem, action: SetupAction) {
        fun settings(intent: SettingsIntent) = container.assistant.runtime.onSettingsIntent(intent)

        /** Turns one use on. Android is only asked for what it has not allowed yet. */
        fun read(use: BannerAccess.() -> Unit) {
            device.alerts.use()
            if (!device.alerts.granted && !device.alerts.openAndroidSettings()) unavailable = item
        }
        unavailable = null
        when (action) {
            SetupAction.OPEN_CAR -> onOpen(SettingsPage.CAR_SCREEN)
            SetupAction.USE_CAR -> {
                container.prefs.startChoice = StartChoice.CAR_SCREEN
                usesCar = true
            }

            SetupAction.TURN_ON_MUSIC -> {
                settings(SettingsIntent.SetMediaAccess(true))
                if (!device.mediaAllowed) settings(SettingsIntent.OpenNotificationAccess)
            }

            SetupAction.MUSIC_SWITCH -> settings(SettingsIntent.OpenNotificationAccess)
            SetupAction.TURN_ON_ALERTS -> read { enable(true) }
            SetupAction.TURN_ON_MESSAGES -> read {
                enable(true)
                showPreviews(true)
            }

            SetupAction.TURN_ON_CALLS -> read { showCalls(true) }
            SetupAction.TURN_ON_TURNS -> read { showTurns(true) }
            SetupAction.ALERTS_SWITCH -> if (!device.alerts.openAndroidSettings()) unavailable = item
            SetupAction.CONTROL_SWITCH -> settings(SettingsIntent.OpenAccessibilitySettings)
            SetupAction.ALLOW_RESTRICTED -> {
                // Next time the switch itself again: Android has let go of it by then, or says so once more.
                tried = tried - (if (item in SetupItem.READ_NOTIFICATIONS) SetupItem.READ_NOTIFICATIONS else setOf(item))
                if (!device.appInfo()) unavailable = item
            }

            SetupAction.SET_UP_ASSISTANT -> onOpen(SettingsPage.ASSISTANT)
            SetupAction.TURN_ON_ASSISTANT -> settings(SettingsIntent.SetEnabled(true))
            SetupAction.ALLOW_BATTERY -> if (!device.askBattery()) unavailable = item
            SetupAction.ALLOW_BACKGROUND -> if (!device.appInfo()) unavailable = item
            SetupAction.ALLOW_MICROPHONE -> askMicrophone()
            SetupAction.ALLOW_NOTIFICATIONS -> if (!askNotifications() && !device.notificationSettings()) unavailable = item
        }
        if (action in SWITCHES) opened = item
        looks++
    }

    var showCompleted by rememberSaveable { mutableStateOf(false) }
    val rows = SetupPlan.rows(facts)
    val waiting = SetupPlan.waiting(rows)
    Body(
        if (waiting == 0) stringResource(R.string.setup_all_ready)
        else pluralStringResource(R.plurals.setup_waiting, waiting, waiting),
        modifier = Modifier.semantics { heading() },
    )
    for (section in SetupPlan.sections(rows)) key(section.mark) {
        when (section.mark) {
            SetupMark.NEEDS_YOU -> Unit // The count above heads this section.
            SetupMark.OPTIONAL -> SectionTitle(stringResource(R.string.setup_optional_features))
            SetupMark.READY -> CompletedToggle(section.cards.size, showCompleted) { showCompleted = it }
        }
        for (card in section.visibleCards(showCompleted)) key(card.rows.first().item) {
            SetupCardView(card, unavailable = card.rows.any { it.item == unavailable }, onAction = ::act)
        }
    }
    SetupButton(stringResource(R.string.setup_run_again), Modifier.padding(top = Dash.space4), onClick = onRunAgain)
    Body(stringResource(R.string.setup_run_again_detail), muted = true)
}

private val SWITCHES = setOf(
    SetupAction.TURN_ON_MUSIC, SetupAction.MUSIC_SWITCH, SetupAction.TURN_ON_ALERTS, SetupAction.ALERTS_SWITCH,
    SetupAction.CONTROL_SWITCH, SetupAction.TURN_ON_MESSAGES, SetupAction.TURN_ON_CALLS, SetupAction.TURN_ON_TURNS,
)

@Composable
private fun CompletedToggle(count: Int, expanded: Boolean, onChange: (Boolean) -> Unit) {
    val state = stringResource(if (expanded) R.string.setup_expanded else R.string.setup_collapsed)
    SetupButton(
        stringResource(if (expanded) R.string.setup_hide_completed else R.string.setup_show_completed, count),
        modifier = Modifier.fillMaxWidth().padding(top = Dash.space4).semantics {
            heading()
            stateDescription = state
            if (expanded) collapse { onChange(false); true } else expand { onChange(true); true }
        },
    ) { onChange(!expanded) }
}

/** Like SecondaryButton, but the whole action must fit even on a narrow screen with large text. */
@Composable
private fun SetupButton(text: String, modifier: Modifier = Modifier, onCard: Boolean = false, onClick: () -> Unit) {
    val palette = LocalPalette.current
    val interaction = remember { MutableInteractionSource() }
    val car = LocalDashSurface.current == DashSurface.CAR
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = targetSize()).focusRing(interaction, palette.onSurface.toColor(), Dash.control),
        interactionSource = interaction,
        shape = Dash.control,
        colors = ButtonDefaults.buttonColors(
            containerColor = (if (onCard) palette.surface else palette.surfaceRaised).toColor(),
            contentColor = palette.onSurface.toColor(),
        ),
    ) {
        Text(
            text, textAlign = TextAlign.Center,
            style = if (car) MaterialTheme.typography.titleLarge else MaterialTheme.typography.labelLarge,
        )
    }
}

@Composable
private fun SetupCardView(card: SetupCard, unavailable: Boolean, onAction: (SetupItem, SetupAction) -> Unit) {
    val palette = LocalPalette.current
    // What the head of the card is about: its only row, or what all its rows wait for.
    val lead = card.access ?: card.rows.singleOrNull()
    val title = stringResource(if (card.grouped) R.string.setup_reading else card.rows.first().item.title)
    val unwritten = if (lead?.isOff == true) stringResource(lead.state) else null
    Column(
        Modifier.fillMaxWidth().clip(Dash.control).background(palette.surfaceRaised.toColor()).padding(Dash.space4),
        verticalArrangement = Arrangement.spacedBy(Dash.space2),
    ) {
        Row(
            Modifier.fillMaxWidth().readAsOne(unwritten),
            horizontalArrangement = Arrangement.spacedBy(Dash.space3), verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painterResource(card.rows.first().item.icon), contentDescription = null, tint = palette.onSurface.toColor(),
                modifier = Modifier.size(24.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = palette.onSurface.toColor())
                if (lead != null) StateWords(lead)
            }
        }
        lead?.detail?.let { Body(stringResource(it), muted = true) }
        if (card.grouped) Body(stringResource(R.string.setup_reading_detail), muted = true)
        if (unavailable) Body(stringResource(R.string.setup_no_screen))
        if (lead?.action != null) ActionButton(lead.action, title) { onAction(lead.item, lead.action) }
        if (card.grouped) for (row in card.rows) key(row.item) { UseOfNotifications(row) { onAction(row.item, it) } }
    }
}

/** One use of notifications, with a consent of its own: what it shows is said before the button that turns it on. */
@Composable
private fun UseOfNotifications(row: SetupRow, onAction: (SetupAction) -> Unit) {
    val title = stringResource(row.item.title)
    val unwritten = if (row.isOff) stringResource(row.state) else null
    Column(Modifier.padding(top = Dash.space2), verticalArrangement = Arrangement.spacedBy(Dash.space2)) {
        Column(Modifier.fillMaxWidth().readAsOne(unwritten)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = LocalPalette.current.onSurface.toColor())
            StateWords(row)
            row.detail?.let { Body(stringResource(it), muted = true) }
        }
        row.action?.let { ActionButton(it, title) { onAction(it) } }
    }
}

/** "Turn on" already shows that something is off, so only a screen reader is told ([readAsOne]). */
private val SetupRow.isOff: Boolean get() = state == R.string.setup_off && action != null

@Composable
private fun StateWords(row: SetupRow) {
    if (row.isOff) return
    val palette = LocalPalette.current
    Text(
        stringResource(row.state), style = MaterialTheme.typography.bodyLarge,
        color = (if (row.mark == SetupMark.NEEDS_YOU) palette.warning else palette.onSurfaceMuted).toColor(),
    )
}

/** Spoken as one, with the state that is not written out, if any. */
private fun Modifier.readAsOne(unwritten: String?): Modifier =
    semantics(mergeDescendants = true) { if (unwritten != null) stateDescription = unwritten }

@Composable
private fun ActionButton(action: SetupAction, about: String, onClick: () -> Unit) {
    val label = stringResource(action.label)
    val spoken = stringResource(R.string.setup_action_for_item, label, about)
    SetupButton(label, Modifier.semantics { contentDescription = spoken }, onCard = true, onClick = onClick)
}

/** Android's side of the Setup page. Each question is asked anew. */
internal class SetupDevice(private val context: Context) {
    val alerts = BannerAccess(context)

    /** Android lets some listener of Autobahn's look, which is enough to see what plays. */
    val mediaAllowed: Boolean get() = MediaAccess(context).allowedInAndroid()

    val microphone: Boolean
        get() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    val batteryFree: Boolean
        get() = context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) != false

    val backgroundRestricted: Boolean
        get() = context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true

    val notifications: Boolean
        get() = context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() != false

    /**
     * Android's own answer where it gives one (the operation behind "Allow restricted settings" has a name but no public
     * constant), else [likely], a guess from where the install came from.
     */
    fun restricted(likely: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val mode = try {
            context.getSystemService(AppOpsManager::class.java)
                ?.unsafeCheckOpNoThrow("android:access_restricted_settings", Process.myUid(), context.packageName)
        } catch (_: RuntimeException) {
            null
        }
        return when (mode) {
            AppOpsManager.MODE_ALLOWED -> false
            AppOpsManager.MODE_IGNORED, AppOpsManager.MODE_ERRORED -> true
            else -> likely
        }
    }

    /** The one question Android asks for this; a store would not allow it, and this app is in none. */
    @SuppressLint("BatteryLife")
    fun askBattery(): Boolean =
        open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, self)) ||
                open(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))

    fun appInfo(): Boolean = open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, self))

    fun notificationSettings(): Boolean = open(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
    )

    private val self: Uri get() = Uri.fromParts("package", context.packageName, null)

    private fun open(intent: Intent): Boolean = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: RuntimeException) {
        // Not on this phone, or refused.
        Log.w("Autobahn", "no settings screen: ${e.javaClass.simpleName}")
        false
    }
}

/**
 * Asks for the notification permission. The result says whether Android can still show its question: false on Android 12
 * and older (there is none) and after it was refused for good, when only the app's notification settings help.
 */
@Composable
internal fun rememberNotificationPermission(onAnswer: () -> Unit): () -> Boolean {
    val activity: Activity? = LocalActivity.current
    val device = remember(activity) { activity?.let(::SetupDevice) }
    var couldExplain by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        // No question was shown: Android refuses by itself after the second no.
        if (!granted && !couldExplain && !activity.canExplain()) device?.notificationSettings()
        onAnswer()
    }
    return {
        if (activity == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) false else {
            couldExplain = activity.canExplain()
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            true
        }
    }
}

/** Asks for the microphone. After a second no Android asks no more: then App info is where it can be allowed. */
@Composable
private fun rememberMicrophonePermission(onAnswer: () -> Unit): () -> Unit {
    val activity: Activity? = LocalActivity.current
    val permission = Manifest.permission.RECORD_AUDIO
    var couldExplain by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted && !couldExplain && !activity.canExplain(permission)) activity?.let { SetupDevice(it).appInfo() }
        onAnswer()
    }
    return {
        couldExplain = activity.canExplain(permission)
        launcher.launch(permission)
    }
}

private fun Activity?.canExplain(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && canExplain(Manifest.permission.POST_NOTIFICATIONS)

private fun Activity?.canExplain(permission: String): Boolean =
    this != null && ActivityCompat.shouldShowRequestPermissionRationale(this, permission)
