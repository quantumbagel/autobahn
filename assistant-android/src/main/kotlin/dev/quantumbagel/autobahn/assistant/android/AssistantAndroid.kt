// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android

import android.app.AppOpsManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import androidx.core.content.FileProvider
import dev.quantumbagel.autobahn.assistant.android.audio.AndroidAudioFocus
import dev.quantumbagel.autobahn.assistant.android.audio.AndroidMicPermission
import dev.quantumbagel.autobahn.assistant.android.audio.AndroidSpeechInput
import dev.quantumbagel.autobahn.assistant.android.audio.AndroidSpeechOutput
import dev.quantumbagel.autobahn.assistant.android.audio.CarAudioPort
import dev.quantumbagel.autobahn.assistant.android.audio.CarAudioSeam
import dev.quantumbagel.autobahn.assistant.android.audio.CarOutput
import dev.quantumbagel.autobahn.assistant.android.audio.ChunkedSpeechOutput
import dev.quantumbagel.autobahn.assistant.android.audio.FallbackSpeechInput
import dev.quantumbagel.autobahn.assistant.android.audio.MainPoster
import dev.quantumbagel.autobahn.assistant.android.audio.ManagedAudioPort
import dev.quantumbagel.autobahn.assistant.android.audio.MicPermissionRequester
import dev.quantumbagel.autobahn.assistant.android.audio.OwnerThreadPcmRecognizer
import dev.quantumbagel.autobahn.assistant.android.audio.OwnerThreadSpeechInput
import dev.quantumbagel.autobahn.assistant.android.audio.OwnerThreadSpeechOutput
import dev.quantumbagel.autobahn.assistant.android.audio.PhoneAudioPort
import dev.quantumbagel.autobahn.assistant.android.audio.PhoneOutput
import dev.quantumbagel.autobahn.assistant.android.audio.AndroidSuppliedAudio
import dev.quantumbagel.autobahn.assistant.android.audio.FileSynthesizer
import dev.quantumbagel.autobahn.assistant.android.audio.PipedPcmRecognizer
import dev.quantumbagel.autobahn.assistant.android.audio.Poster
import dev.quantumbagel.autobahn.assistant.android.audio.CallFocus
import dev.quantumbagel.autobahn.assistant.android.audio.RouteSounds
import dev.quantumbagel.autobahn.assistant.android.audio.SoundOrder
import dev.quantumbagel.autobahn.assistant.android.audio.SpeechPreferences
import dev.quantumbagel.autobahn.assistant.android.audio.TalkSounds
import dev.quantumbagel.autobahn.assistant.android.audio.recognizerLanguages
import dev.quantumbagel.autobahn.assistant.android.control.A11yEvent
import dev.quantumbagel.autobahn.assistant.android.control.A11yHost
import dev.quantumbagel.autobahn.assistant.android.control.AssistedControlHub
import dev.quantumbagel.autobahn.assistant.android.control.AssistedControlService
import dev.quantumbagel.autobahn.assistant.android.control.ServiceLink
import dev.quantumbagel.autobahn.assistant.android.control.ServiceState
import dev.quantumbagel.autobahn.assistant.android.journal.JournalFiles
import dev.quantumbagel.autobahn.assistant.android.ports.ActiveSessions
import dev.quantumbagel.autobahn.assistant.android.ports.AndroidContacts
import dev.quantumbagel.autobahn.assistant.android.ports.AndroidCalendar
import dev.quantumbagel.autobahn.assistant.android.ports.AndroidIntentLauncher
import dev.quantumbagel.autobahn.assistant.android.ports.AndroidMediaBrowserGateway
import dev.quantumbagel.autobahn.assistant.android.ports.AndroidPackageSource
import dev.quantumbagel.autobahn.assistant.android.ports.AndroidTexting
import dev.quantumbagel.autobahn.assistant.android.ports.IntentLauncher
import dev.quantumbagel.autobahn.assistant.android.ports.MediaAccess
import dev.quantumbagel.autobahn.assistant.android.ports.MediaBrowserGateway
import dev.quantumbagel.autobahn.assistant.android.ports.PackageSource
import dev.quantumbagel.autobahn.assistant.android.ports.PermissionRequester
import dev.quantumbagel.autobahn.assistant.port.CalendarPort
import dev.quantumbagel.autobahn.assistant.android.ports.ResolvedComponent
import dev.quantumbagel.autobahn.assistant.android.ports.PreferenceFiles
import dev.quantumbagel.autobahn.assistant.android.provider.CredentialVault
import dev.quantumbagel.autobahn.assistant.android.provider.FileSecretStorage
import dev.quantumbagel.autobahn.assistant.android.provider.KeystoreSecretCipher
import dev.quantumbagel.autobahn.assistant.android.provider.RemoveResult
import dev.quantumbagel.autobahn.assistant.android.ports.HttpsPageFetcher
import dev.quantumbagel.autobahn.assistant.android.ports.PageFetcher
import dev.quantumbagel.autobahn.assistant.android.provider.UrlConnectionHttpPort
import dev.quantumbagel.autobahn.assistant.android.settings.AssistantSettingsStore
import dev.quantumbagel.autobahn.assistant.android.settings.CredentialField
import dev.quantumbagel.autobahn.assistant.android.settings.KeyValueStore
import dev.quantumbagel.autobahn.assistant.android.settings.SharedPreferencesStore
import dev.quantumbagel.autobahn.assistant.android.settings.SpecialAccessControls
import dev.quantumbagel.autobahn.assistant.android.settings.SpecialAccessState
import dev.quantumbagel.autobahn.assistant.android.settings.SystemScreens
import dev.quantumbagel.autobahn.assistant.memory.PreferenceStore
import dev.quantumbagel.autobahn.assistant.android.ports.WorkflowFiles
import dev.quantumbagel.autobahn.assistant.port.ContactsPort
import dev.quantumbagel.autobahn.assistant.port.TextingPort
import dev.quantumbagel.autobahn.assistant.workflow.WorkflowStore
import dev.quantumbagel.autobahn.assistant.provider.chat.HttpPort
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File

/**
 * The one entry point for the app:
 *
 * ```
 * val assistant = AssistantAndroid.create(context, mainScope, AssistantDeps(editor = { home.editor }, ...))
 * // Talk surface:   TalkSurface(assistant.talk.collectAsState().value, assistant::onTalkIntent)
 * // Settings page:  AssistantSettingsScreen(assistant.settings.collectAsState().value, assistant::onSettingsIntent, onBack)
 * ```
 *
 * With the assistant off (the default) nothing touches the network, the microphone or any optional service.
 */
object AssistantAndroid {
    fun create(context: Context, scope: CoroutineScope, deps: AssistantDeps): AssistantRuntime =
        // The seam is the platform itself in a release build; debug builds let an instrumented test replace its audio.
        AssistantRuntime(
            AssistantPlatformSeam.wrap(AndroidAssistantPlatform(context.applicationContext, deps.launcherApps)), scope, deps,
        )
}

/** The real [AssistantPlatform]. Every Android behaviour behind it is implemented but unverified on a device. */
class AndroidAssistantPlatform(
    private val context: Context,
    private val launcherApps: (() -> List<ResolvedComponent>)? = null,
) : AssistantPlatform {
    private var speech: AndroidSpeechOutput? = null
    private val dir: File = File(context.noBackupFilesDir, "assistant")

    override val ownPackage: String = context.packageName

    /** Where platform calls run: the main thread (the speech classes require it). */
    private val main: Poster = MainPoster()
    private var bound: Poster = main

    /** Where ports deliver events: the session's serialized dispatcher once the runtime bound it. */
    override val poster: Poster get() = bound

    override fun bindPoster(poster: Poster) {
        bound = poster
    }

    private var soundScope: CoroutineScope? = null
    private var soundsOn: () -> Boolean = { false }

    override fun bindSounds(scope: CoroutineScope, on: () -> Boolean) {
        // Opening an output can take a while, and a sound must not hold up the session.
        soundScope = CoroutineScope(scope.coroutineContext + Dispatchers.IO)
        soundsOn = on
    }

    private var speechWanted: () -> SpeechPreferences = { SpeechPreferences.NONE }

    override fun bindSpeech(wanted: () -> SpeechPreferences) {
        speechWanted = wanted
    }

    private var calling: () -> Boolean = { false }

    override fun bindCalls(calling: () -> Boolean) {
        this.calling = calling
    }

    override suspend fun speechLanguages(): List<String> = recognizerLanguages(context)

    private val soundOrder = SoundOrder()

    /** On the route a reply takes: the car's channel, or this phone's own output. */
    override fun sounds(car: CarAudioSeam?): TalkSounds {
        val scope = soundScope ?: return TalkSounds.NONE
        return RouteSounds(scope, soundsOn, soundOrder) { if (car != null) CarOutput(car.replies) else PhoneOutput() }
    }

    override fun settings(): KeyValueStore =
        SharedPreferencesStore(context.getSharedPreferences(AssistantSettingsStore.PREFS_NAME, Context.MODE_PRIVATE))

    override fun vault(field: CredentialField): CredentialVault =
        field.name.lowercase().let { CredentialVault(sealedFile(it), cipher(it)) }

    override fun removeOldKey(name: String): Boolean = CredentialVault.erase(sealedFile(name), cipher(name)) == RemoveResult.Removed

    private fun sealedFile(name: String) = FileSecretStorage(File(dir, "vault-$name.bin"))

    private fun cipher(name: String) = KeystoreSecretCipher(KeystoreSecretCipher.aliasFor(name))

    override fun preferences(): PreferenceStore = PreferenceFiles.store(context.noBackupFilesDir)

    override fun workflowStore(): WorkflowStore = WorkflowFiles.store(context.noBackupFilesDir)

    override fun peopleStore(): PreferenceStore = PreferenceFiles.people(context.noBackupFilesDir)

    override fun wayStore(): PreferenceStore = PreferenceFiles.ways(context.noBackupFilesDir)

    override fun appVersion(packageName: String): Long = try {
        context.packageManager.getPackageInfo(packageName, 0).longVersionCode
    } catch (_: PackageManager.NameNotFoundException) {
        0
    }

    override fun contacts(): ContactsPort = AndroidContacts(context)

    override fun texting(): TextingPort = AndroidTexting(context)

    override fun access(): SpecialAccessControls = Access(context)

    override fun screens(): SystemScreens = Screens(context)

    override fun recordings(facts: () -> Map<String, Any?>): JournalFiles =
        JournalFiles(File(context.noBackupFilesDir, JournalFiles.FOLDER), File(context.cacheDir, JournalFiles.SHARED), facts, ::share)

    /** Only a page on the phone leads here, and the sheet opens on the phone. The app's file provider lends this one copy. */
    private fun share(copy: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.shared", copy)
        val send = Intent(Intent.ACTION_SEND).setType("application/x-ndjson").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // The chooser reads the grant from here.
        send.clipData = ClipData.newRawUri(null, uri)
        try {
            context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            // Android itself has the sheet.
        }
    }

    override fun about(): Map<String, Any?> {
        val own = context.packageManager.getPackageInfo(context.packageName, 0)
        return mapOf(
            "version" to own.versionName, "version_code" to own.longVersionCode, "commit" to commit(), "installed_at_ms" to own.lastUpdateTime,
            "debuggable" to (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0),
            "android" to Build.VERSION.RELEASE, "api" to Build.VERSION.SDK_INT, "device" to "${Build.MANUFACTURER} ${Build.MODEL}",
        )
    }

    /** What the Android build tools put into the app about the commit it was built from. */
    private fun commit(): String? = javaClass.classLoader?.getResourceAsStream("META-INF/version-control-info.textproto")?.use {
        Regex("revision: \"([0-9a-f]{7,40})\"").find(it.readBytes().toString(Charsets.UTF_8))?.groupValues?.get(1)
    }

    override fun http(): HttpPort = UrlConnectionHttpPort()

    override fun pages(): PageFetcher = HttpsPageFetcher()

    override fun phoneAudio(permission: () -> MicPermissionRequester?): ManagedAudioPort {
        // One speech engine per switch-on; PhoneAudioPort.close() shuts it down.
        val output = AndroidSpeechOutput(context, poster).also { speech = it }
        return PhoneAudioPort(
            OwnerThreadSpeechInput(
                FallbackSpeechInput(
                    AndroidSpeechInput(context, onDevice = true) { speechWanted() },
                    AndroidSpeechInput(context, onDevice = false) { speechWanted() },
                    language = { speechWanted().language },
                ),
                main,
            ),
            OwnerThreadSpeechOutput(ChunkedSpeechOutput(output), main),
            CallFocus(AndroidAudioFocus(context)) { calling() },
            AndroidMicPermission(context, permission),
            poster,
            sounds(null),
        )
    }

    override fun carAudio(
        seam: CarAudioSeam,
        permission: () -> MicPermissionRequester?,
        scope: CoroutineScope
    ): ManagedAudioPort {
        val output = speech ?: AndroidSpeechOutput(context, poster).also { speech = it }
        // Supplied audio exists from Android 13 (API 33); below it the recognizer says so and Talk fails plainly.
        val supplied =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) AndroidSuppliedAudio(context) { speechWanted() } else null
        // Reply files live in the app's own cache only, and are deleted after each reply.
        val synthesizer =
            FileSynthesizer(output, { File(context.cacheDir, "assistant-tts") }).also { it.clearLeftovers() }
        return CarAudioPort(
            seam,
            OwnerThreadPcmRecognizer(PipedPcmRecognizer(supplied, scope, main, language = { speechWanted().language }), main),
            synthesizer,
            AndroidMicPermission(context, permission),
            scope,
            poster,
            CallFocus(AndroidAudioFocus(context)) { calling() },
            sounds(seam),
        )
    }

    override fun voices(): List<String> = speech?.voices().orEmpty()

    override fun packages(): PackageSource = AndroidPackageSource(context, launcherApps)

    override fun mediaGateway(): MediaBrowserGateway = AndroidMediaBrowserGateway(context)

    override fun activeSessions(): ActiveSessions = MediaAccess(context)

    /**
     * Android has no network for this app, or only a mobile one that is suspended: out of range, as in a tunnel. A Wi-Fi without
     * internet counts as one, because the provider can be a server on it. So does whatever Android gives no answer about.
     */
    override fun offline(): Boolean = try {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val network = manager?.activeNetwork
        val now = network?.let(manager::getNetworkCapabilities)
        when {
            manager == null -> false
            network == null -> true
            else -> now != null && now.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                    !now.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
        }
    } catch (_: RuntimeException) {
        false
    }

    override fun intents(): IntentLauncher = AndroidIntentLauncher(context)

    override fun calendar(ask: () -> PermissionRequester?): CalendarPort = AndroidCalendar(context, ask)

    override fun accessibility(): A11yHost? = AssistedControlHub.host

    override fun accessibilityMissing(): String = ServiceLink.of(context).missing()

    override fun listenAccessibility(listener: ((A11yEvent) -> Unit)?) = AssistedControlHub.listen(listener)

    override fun watchAccessibility(packages: Set<String>) = AssistedControlHub.watch(packages)

    private class Access(private val context: Context) : SpecialAccessControls {
        private val media = MediaAccess(context)
        private val service = ComponentName(context, AssistedControlService::class.java)

        override fun mediaAccess(): SpecialAccessState {
            val enabled = media.componentEnabled()
            return SpecialAccessState(enabled, enabled, media.accessGranted())
        }

        override fun setMediaAccessComponent(on: Boolean) = media.setOptIn(on)

        override fun assistedControl(): SpecialAccessState {
            val enabled =
                context.packageManager.getComponentEnabledSetting(service) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            val state = ServiceLink.of(context).state()
            return SpecialAccessState(enabled, enabled, state != ServiceState.OFF, stuck = state == ServiceState.STUCK)
        }

        override fun setAssistedControlComponent(on: Boolean) = AssistedControlService.setComponentEnabled(context, on)

        override fun permitted(permission: String): Boolean =
            context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

        /**
         * Android's own answer where it gives one (the operation behind "Allow restricted settings" has a name but no public
         * constant), else a guess from where the install came from.
         */
        override fun restrictedSettingsLikely(): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
            val mode = runCatching {
                context.getSystemService(AppOpsManager::class.java)
                    ?.unsafeCheckOpNoThrow("android:access_restricted_settings", Process.myUid(), context.packageName)
            }.getOrNull()
            when (mode) {
                AppOpsManager.MODE_ALLOWED -> return false
                AppOpsManager.MODE_IGNORED, AppOpsManager.MODE_ERRORED -> return true
            }
            val installer = runCatching {
                context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
            }.getOrNull()
            return installer == null || installer in SIDELOAD_INSTALLERS
        }

        companion object {
            val SIDELOAD_INSTALLERS = setOf(
                "com.google.android.packageinstaller", "com.android.packageinstaller", "com.android.shell",
            )
        }
    }

    private class Screens(private val context: Context) : SystemScreens {
        private fun start(intent: Intent) {
            runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }

        override fun notificationAccess() {
            val component = ComponentName(
                context,
                dev.quantumbagel.autobahn.assistant.android.ports.MediaAccessListenerService::class.java
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                start(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component.flattenToString()),
                )
            } else {
                start(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }

        override fun accessibility() = start(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))

        override fun appInfo() = start(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
        )
    }
}
