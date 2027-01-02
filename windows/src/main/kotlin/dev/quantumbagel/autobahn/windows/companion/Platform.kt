// SPDX-License-Identifier: GPL-3.0-or-later
// The companion's only contact with Android internals. It runs as the adb shell user, started by app_process, never
// inside an app process, so the hidden-API restrictions for apps do not apply to it. Lint's private-API checks are
// suppressed for this file only, for that reason; nothing outside companion/ uses reflection on platform classes.
@file:Suppress("DEPRECATION")
@file:SuppressLint("PrivateApi", "DiscouragedPrivateApi", "SoonBlockedPrivateApi", "BlockedPrivateApi")

package dev.quantumbagel.autobahn.windows.companion

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.ActivityOptions
import android.app.SearchManager
import android.app.admin.DevicePolicyManager
import android.app.role.RoleManager
import android.content.AttributionSource
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.input.InputManager
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import android.view.Display
import android.view.InputEvent
import android.view.Surface
import android.view.SurfaceControl
import dev.quantumbagel.autobahn.windows.wire.Capability
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.security.MessageDigest

/** One root task, as the companion needs it. */
internal data class TaskSnapshot(
    val taskId: Int,
    val displayId: Int,
    val topActivity: ComponentName?,
    val baseActivity: ComponentName?,
    val visible: Boolean,
    /** `TaskInfo.isFocused` (the task holds focus on its display), null if this Android version has no such field. */
    val focused: Boolean? = null,
    /** `TaskInfo.isRunning`, null if unknown. */
    val running: Boolean? = null,
)

/** The package the companion serves, as installed now. */
internal data class InstalledApp(
    val packageName: String,
    val uid: Int,
    val sourceDir: String,
    val signerDigests: Set<String>,
)

/**
 * The compatibility layer: every version-specific platform call the companion makes, looked up once at start.
 *
 * Built on Android 17 (API 37), and tried on 13 to 16 on emulators. Each lookup that fails records which [Capability] it costs and
 * why, so the app can say exactly what is not supported yet on a given version instead of failing later.
 */
internal class Platform private constructor(val context: Context) : PaneTouchscreen.Devices {
    val sdk = Build.VERSION.SDK_INT
    val missing = LinkedHashMap<Capability, String>()
    val notes = ArrayList<String>()

    private val activityManager: Any = serviceOf("android.app.ActivityManager")
    private val taskManager: Any = serviceOf("android.app.ActivityTaskManager")

    // WindowManagerGlobal.getWindowManagerService() throws "ApplicationSharedMemory not initialized" in an
    // app_process on API 37, so the binder is taken from the service manager directly.
    private val windowManager: Any? = try {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
            .invoke(null, Context.WINDOW_SERVICE) as? IBinder
            ?: throw IllegalStateException("no \"window\" service")
        Class.forName("android.view.IWindowManager\$Stub").getMethod("asInterface", IBinder::class.java)
            .invoke(null, binder)
            ?: throw IllegalStateException("IWindowManager.Stub.asInterface returned null")
    } catch (e: Exception) {
        val reason = "no window manager service: ${(e as? InvocationTargetException)?.cause ?: e}"
        missing[Capability.KEYBOARD_IN_PANE] = reason
        notes += reason
        null
    }

    val displays: DisplayManager = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
        .apply { isAccessible = true }
        .newInstance(context)
    private val input: InputManager? = context.getSystemService(Context.INPUT_SERVICE) as? InputManager

    private val startActivity: Method? = method(
        activityManager, Capability.LAUNCH,
        "IActivityManager.startActivityAsUserWithFeature"
    ) {
        findByName(it, "startActivityAsUserWithFeature", 12)
    }
    private val rootTasksOnDisplay: Method? = method(
        taskManager, Capability.TOP_ACTIVITY,
        "IActivityTaskManager.getAllRootTaskInfosOnDisplay"
    ) {
        findByName(it, "getAllRootTaskInfosOnDisplay", 1)
    }
    private val allRootTasks: Method? = findByName(taskManager, "getAllRootTaskInfos", 0)
    private val setFocusedTask: Method? = method(taskManager, Capability.FOCUS, "IActivityTaskManager.setFocusedTask") {
        findByName(it, "setFocusedTask", 1)
    }
    private val moveTaskToDisplay: Method? = method(
        taskManager, Capability.MOVE_TASK,
        "IActivityTaskManager.moveRootTaskToDisplay"
    ) {
        findByName(it, "moveRootTaskToDisplay", 2)
    }
    private val removeTask: Method? = method(taskManager, Capability.REMOVE_TASK, "IActivityTaskManager.removeTask") {
        findByName(it, "removeTask", 1)
    }

    /** For "is the pane's task focused already" (one focus request per gesture at most); optional. */
    private val focusedRootTask: Method? = findByName(taskManager, "getFocusedRootTaskInfo", 0)
    private val runningProcesses: Method? = findByName(activityManager, "getRunningAppProcesses", 0)
    private val providerGet: Method? = findByName(activityManager, "getContentProviderExternal", 4)
    private val providerRemove: Method? = findByName(activityManager, "removeContentProviderExternalAsUser", 3)
        ?: findByName(activityManager, "removeContentProviderExternal", 2)
    private val injectEvent: Method? =
        if (input == null) null else method(input, Capability.TOUCH, "InputManager.injectInputEvent") {
            try {
                InputManager::class.java.getMethod(
                    "injectInputEvent",
                    InputEvent::class.java,
                    Int::class.javaPrimitiveType
                )
            } catch (_: NoSuchMethodException) {
                null
            }
        }
    private val setDisplayId: Method? = try {
        InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
    } catch (_: NoSuchMethodException) {
        missing.putIfAbsent(Capability.TOUCH, "InputEvent.setDisplayId not found")
        null
    }
    private val setImePolicy: Method? = if (windowManager == null) null else method(
        windowManager, Capability.KEYBOARD_IN_PANE,
        "IWindowManager.setDisplayImePolicy"
    ) {
        findByName(it, "setDisplayImePolicy", 2)
    }
    private val getImePolicy: Method? = windowManager?.let { findByName(it, "getDisplayImePolicy", 1) }
    private val setLaunchWindowingMode: Method? = try {
        ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
    } catch (_: NoSuchMethodException) {
        notes += "ActivityOptions.setLaunchWindowingMode not found: apps open in the display's default mode"
        null
    }

    /**
     * Display flags: `PUBLIC | OWN_CONTENT_ONLY` plus hidden ones looked up by name. `PUBLIC` is needed for the keyboard:
     * on API 37 the input method (another app's uid) cannot put its window on a private display, so the probe's text
     * field got focus and the keyboard was asked for but never shown (`ImeTracker … onFailed at
     * PHASE_SERVER_SET_REMOTE_TARGET_IME_VISIBILITY`, `C_ProbePaneTest.t3`, 2026-12-19); launch, frames, touch and the
     * handover worked without it. A public display is listed to every app and any app may launch onto it (observed: an
     * unrelated app started its own activity in a pane), so the companion evicts any task on its displays whose app is
     * not one a pane intends ([CompanionServer.poll]).
     */
    val displayFlags: Int

    /** [displayFlags] for a display whose apps go on behind the phone's lock, or null where Android has no such display. */
    private val whileLockedFlags: Int?
    private val displayService: Any? = try {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
            .invoke(null, Context.DISPLAY_SERVICE) as? IBinder
        Class.forName("android.hardware.display.IDisplayManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)
    } catch (_: Exception) {
        null
    }

    /** Samsung's: names the apps that keep the whole device at 60 Hz. Null on other phones. See [blank]. */
    private val limitRefreshRate: Method? = try {
        SurfaceControl::class.java.getDeclaredMethod("restrictHighRefreshRate", IntArray::class.java).apply { isAccessible = true }
    } catch (_: NoSuchMethodException) {
        null
    }
    private val requestPower: Method? = displayService?.let { findByName(it, "requestDisplayPower", 2) }
    private val keyguardLocked: Method? = windowManager?.let { findByName(it, "isKeyguardLocked", 0) }
    private val power: PowerManager? = context.getSystemService(PowerManager::class.java)
    private val inputService: Any? = try {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
            .invoke(null, Context.INPUT_SERVICE) as? IBinder
        Class.forName("android.hardware.input.IInputManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)
    } catch (_: Exception) {
        null
    }

    // By the port alone from Android 16 on; before that the call had no such ending.
    private val tieInput: Method? = inputService?.let {
        findByName(it, "addUniqueIdAssociationByPort", 2) ?: findByName(it, "addUniqueIdAssociation", 2)
    }
    private val untieInput: Method? = inputService?.let {
        findByName(it, "removeUniqueIdAssociationByPort", 1) ?: findByName(it, "removeUniqueIdAssociation", 1)
    }

    init {
        var flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        val trusted = hiddenFlag("VIRTUAL_DISPLAY_FLAG_TRUSTED")
        if (trusted == null) missing[Capability.DISPLAY] =
            "DisplayManager.VIRTUAL_DISPLAY_FLAG_TRUSTED not found" else flags = flags or trusted
        for (name in OPTIONAL_FLAGS) {
            val value = hiddenFlag(name)
            if (value == null) notes += "$name not found; displays are made without it" else flags = flags or value
        }
        displayFlags = flags
        whileLockedFlags = WHILE_LOCKED_FLAGS.map(::hiddenFlag).reduce { a, b -> if (a == null || b == null) null else a or b }?.or(flags)
        whyNotWhileLocked()?.let { missing[Capability.WHILE_LOCKED] = it }
        if (startActivity == null) missing.putIfAbsent(Capability.LAUNCH, "no activity start call found")
        if (injectEvent == null || setDisplayId == null) {
            missing.putIfAbsent(Capability.TOUCH, "no input injection call found")
            missing.putIfAbsent(Capability.KEYS, "no input injection call found")
        }
    }

    val capabilities: Set<Capability> get() = Capability.entries.filter { it !in missing }.toSet()

    // ---------------------------------------------------------------------------------------------- displays

    fun createDisplay(name: String, width: Int, height: Int, dpi: Int, surface: Surface?): VirtualDisplay =
        make(name, width, height, dpi, surface, displayFlags) ?: throw IllegalStateException("createVirtualDisplay returned null")

    private fun make(name: String, width: Int, height: Int, dpi: Int, surface: Surface?, flags: Int): VirtualDisplay? =
        PACE.change(new = true) { displays.createVirtualDisplay(name, width, height, dpi, surface, flags) }

    /** Changes a display that is there, such as its size or surface: never in the moment in which another goes. */
    fun change(change: () -> Unit) = PACE.change { change() }

    /**
     * Takes the surface away from [display], which turns it off. Samsung holds the whole device at 60 Hz while certain apps show on any display,
     * but doesn't notice that they stopped on one that is off. Games then stayed at 60 Hz until a restart. So this lifts that limit, once
     * Android knows that the display is off: before that it could set it again.
     */
    fun blank(display: VirtualDisplay) {
        val shown = display.surface != null
        display.surface = null
        if (shown && limitRefreshRate != null) WATCHDOG.schedule(::liftRefreshLimit, KNOWN_OFF_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    /** An app on the phone's own screen that wants the limit loses it too, until it is opened again. */
    private fun liftRefreshLimit() {
        try {
            limitRefreshRate?.let { unwrap { it.invoke(null, IntArray(0)) } }
        } catch (e: Exception) {
            Log.w(LOG_TAG, "could not lift the 60 Hz limit: $e")
        }
    }

    /** Ends [display]. It shows nothing any more at once, and is gone when [DisplayPace] allows it. */
    fun release(display: VirtualDisplay) {
        blank(display)
        PACE.end(display::release)
    }

    /** Waits until each of them is gone, for a moment at most. The companion may end right after. */
    fun awaitReleased(): Boolean = PACE.awaitAllGone(ALL_GONE_MS).also { liftRefreshLimit() }

    /**
     * The same, for apps that go on behind the phone's lock. Null when Android didn't make it one of those. Android 17 turns
     * it off with the phone's screen, and puts a black layer over it that stays until the phone wakes. One made while the
     * phone sleeps goes off too, a moment later, but without that layer, and stays on once it is turned on again ([keepOn]).
     */
    fun createWhileLocked(name: String, width: Int, height: Int, dpi: Int, surface: Surface?): VirtualDisplay? {
        val display = make(name, width, height, dpi, surface, whileLockedFlags ?: return null) ?: return null
        // Android drops the flag without a word where its rules for such displays aren't met.
        if (display.display.flags and FLAG_ALWAYS_UNLOCKED == 0) {
            release(display)
            return null
        }
        if (!isAwake()) stayOn(display)
        return display
    }

    /**
     * Turns the new [display] on until it stays so: Android turns it off once more, mostly 30 to 60 ms after it was made, and later when it is
     * busy. An app that comes before that is stopped for five seconds, and a surface that does gets Android's black layer for as long as the phone
     * sleeps: it takes a picture of the display for that, which fails without a surface. So this waits for that one time ([turnedOff]).
     * Its state doesn't tell, since a display without a surface always says off.
     */
    private fun stayOn(display: VirtualDisplay) {
        val begun = SystemClock.uptimeMillis()
        var changedAt = begun
        var turnedOff = -1
        while (true) {
            val changed = turnOn(display)
            val now = SystemClock.uptimeMillis()
            if (changed) {
                changedAt = now
                turnedOff++
            }
            if (now - changedAt >= STAYS_MS && turnedOff > 0 || now - begun > STAYS_WAIT_MS || isAwake()) return
            SystemClock.sleep(STAYS_LOOK_MS)
        }
    }

    /** Whether that changed anything: false when it was on already. */
    private fun turnOn(display: VirtualDisplay): Boolean {
        val call = requestPower ?: return false
        // Android 15 took a boolean here.
        val on: Any = if (call.parameterTypes[1] == Boolean::class.javaPrimitiveType) true else Display.STATE_ON
        return unwrap { call.invoke(displayService, display.display.displayId, on) } as? Boolean == true
    }

    /**
     * Waits until [display], whose surface was taken away, draws nowhere any more. That happens a moment later, and a display that is
     * given the same surface before stays black for good. The compositor lists what it draws; it is only read. (Trying the
     * surface with a producer of one's own instead changes its buffer queue, and once hung the compositor, and with it Android,
     * for a minute.) False after [UNDRAWN_WAIT_MS], or when the list can't be read.
     */
    fun awaitUndrawn(display: VirtualDisplay): Boolean {
        val name = "\"${uniqueId(display)}\""
        val until = SystemClock.uptimeMillis() + UNDRAWN_WAIT_MS
        while (SystemClock.uptimeMillis() < until) {
            val drawn = try {
                dumpOf("SurfaceFlinger", "--display-id")
            } catch (_: Exception) {
                return false
            }
            if (name !in drawn) return true
            SystemClock.sleep(5)
        }
        return false
    }

    /** The phone's screen is on, or about to be. */
    fun isAwake(): Boolean = power?.isInteractive != false

    override fun open(): PaneTouchscreen.Device {
        val fd = Os.open(UHID, OsConstants.O_RDWR, 0)
        return object : PaneTouchscreen.Device {
            override fun write(message: ByteArray) {
                Os.write(fd, message, 0, message.size)
            }

            override fun close() = Os.close(fd)
        }
    }

    override fun tie(port: String, displayUniqueId: String?) {
        if (displayUniqueId == null) untieInput?.let { unwrap { it.invoke(inputService, port) } }
        else unwrap { checkNotNull(tieInput).invoke(inputService, port, displayUniqueId) }
    }

    /** What Android's input calls [display]. */
    fun uniqueId(display: VirtualDisplay): String = Display::class.java.getMethod("getUniqueId").invoke(display.display) as String

    /** Tried once with a display nobody sees. */
    private fun whyNotWhileLocked(): String? = when {
        whileLockedFlags == null -> "no display that stays unlocked on API $sdk"
        requestPower == null -> "IDisplayManager.requestDisplayPower (Android 15+): not found on API $sdk"
        keyguardLocked == null -> "IWindowManager.isKeyguardLocked: not found on API $sdk"
        tieInput == null || untieInput == null -> "IInputManager.addUniqueIdAssociation: not found on API $sdk"
        else -> try {
            val display = createWhileLocked("autobahn-trial", TRIAL_PX, TRIAL_PX, TRIAL_DPI, null)
            display?.let(::release)
            if (display != null) open().close()
            if (display == null) "Android made no display that stays unlocked" else null
        } catch (e: Exception) {
            "no display that stays unlocked and takes touches: $e"
        }
    }

    /**
     * Turns [display] on again when it went off with the phone's screen, whose power Android 17 gives every virtual display that
     * others can see. Only ever called for a display of the companion's own; the phone's stays as it is.
     */
    fun keepOn(display: VirtualDisplay) {
        if (display.display.state == Display.STATE_OFF) turnOn(display)
    }

    /** Whether the lock screen is up. A phone that can't say counts as locked. KeyguardManager doesn't work in an app_process. */
    fun isLocked(): Boolean = try {
        keyguardLocked?.let { call -> unwrap { call.invoke(windowManager) } as? Boolean } ?: true
    } catch (_: Exception) {
        true
    }

    /** The same for what must not be refused on a phone that can't say. */
    fun surelyLocked(): Boolean = keyguardLocked != null && isLocked()

    /** The phone sleeps or shows its lock screen: Android then shows no app on an ordinary display of ours. */
    fun hidesApps(): Boolean = !isAwake() || surelyLocked()

    /** `dumpsys trust` and `dumpsys display`, read as this (shell) process for [LockRule]; null when they can't be. */
    fun dumpsysTrust(): String? = dumpOrNull("trust")
    fun dumpsysDisplay(): String? = dumpOrNull(Context.DISPLAY_SERVICE)

    private fun dumpOrNull(service: String): String? = try {
        dumpOf(service)
    } catch (_: Exception) {
        null
    }

    /** Android's list of accessibility services that are turned on, and what became of them, for [ServiceRepair]. */
    val accessibility = object : ServiceRepair.Android {
        override fun enabled(): String? = settings("get", ENABLED_SERVICES).trim().takeIf { it.isNotEmpty() && it != "null" }

        override fun enable(services: List<String>) {
            if (services.isEmpty()) settings("delete", ENABLED_SERVICES) else settings("put", ENABLED_SERVICES, services.joinToString(":"))
        }

        override fun state(): String? = dumpOrNull(Context.ACCESSIBILITY_SERVICE)
        override fun sleep(ms: Long) = SystemClock.sleep(ms)

        private fun settings(what: String, name: String, value: String? = null): String {
            val p = ProcessBuilder(listOfNotNull("/system/bin/settings", what, "secure", name, value)).redirectErrorStream(true).start()
            val watchdog = WATCHDOG.schedule({ p.destroyForcibly() }, DUMPSYS_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            try {
                val text = p.inputStream.bufferedReader().use { it.readText() }
                if (p.waitFor() != 0) throw java.io.IOException("settings $what: ${text.take(80)}")
                return text
            } finally {
                watchdog.cancel(false)
            }
        }
    }

    /** Tells [changed] of every display that comes, goes or changes, its power above all. */
    fun watchDisplays(changed: () -> Unit) = displays.registerDisplayListener(object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = heard()
        override fun onDisplayRemoved(displayId: Int) = heard()
        override fun onDisplayChanged(displayId: Int) = heard()
        private fun heard() {
            PACE.stirred()
            changed()
        }
    }, Handler(Looper.getMainLooper()))

    /**
     * The keyboard opens on the pane's display, inside the pane, instead of on the phone screen. Right after the
     * display is made the window manager may not know it yet: the owner's previous companion saw the call fail, and on
     * API 37 it can also return without effect. So the policy is read back, and set again for up to 2 s. Blocks; call
     * before the app is started on the display (the keyboard's display is chosen when the app's window gains focus).
     */
    fun keepKeyboardOnDisplay(displayId: Int, log: (String) -> Unit): Boolean {
        val call = setImePolicy ?: return false
        val wm = windowManager ?: return false
        val read = getImePolicy
        var last: Throwable? = null
        for (attempt in 0 until 20) {
            try {
                call.invoke(wm, displayId, DISPLAY_IME_POLICY_LOCAL)
                val now = read?.invoke(wm, displayId) as? Int
                if (read == null || now == DISPLAY_IME_POLICY_LOCAL) {
                    if (attempt > 0) log("keyboard policy of display $displayId set on attempt ${attempt + 1}")
                    return true
                }
                last = IllegalStateException("policy reads $now")
            } catch (e: InvocationTargetException) {
                val cause = e.cause
                // A call whose signature differs on this build does not get better by retrying.
                if (cause is LinkageError) return mismatch(displayId, cause, log)
                last = cause
            } catch (e: ReflectiveOperationException) {
                last = e
            } catch (e: IllegalArgumentException) {
                // Same name and count, other parameter types (another Android version or an OEM build).
                return mismatch(displayId, e, log)
            } catch (e: SecurityException) {
                return mismatch(displayId, e, log)
            }
            SystemClock.sleep(100)
        }
        log("could not keep the keyboard on display $displayId: $last")
        return false
    }

    private fun mismatch(displayId: Int, e: Throwable, log: (String) -> Unit): Boolean {
        log("could not keep the keyboard on display $displayId: IWindowManager.setDisplayImePolicy differs on this build ($e)")
        return false
    }

    // ---------------------------------------------------------------------------------------------- activities

    /** The package's launcher entries, in the package manager's order, for [TargetPolicy]. */
    // The companion runs as the shell user, which sees every package; package visibility rules are for apps.
    @SuppressLint("QueryPermissionsNeeded")
    fun launcherActivities(packageName: String): List<ActivityFacts> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(packageName)
        return context.packageManager.queryIntentActivities(intent, 0).map { r ->
            val a = r.activityInfo
            ActivityFacts(a.packageName, a.name, a.exported, a.isEnabled, a.permission)
        }
    }

    /** One activity, or null when [component] names none (disabled ones are reported, as not enabled). */
    fun activityFacts(component: ComponentName): ActivityFacts? = try {
        val a = context.packageManager.getActivityInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS)
        ActivityFacts(a.packageName, a.name, a.exported, a.isEnabled, a.permission)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** Whether the installed package [packageName] (the Autobahn app) holds [permission]. */
    fun holds(packageName: String, permission: String): Boolean =
        context.packageManager.checkPermission(permission, packageName) == PackageManager.PERMISSION_GRANTED

    /**
     * The system surfaces a pane must not open, as installed on this device: the packages whose system activities
     * handle the Settings, app-info, permission-request, permission-management, install, uninstall, autofill and
     * credential-provider settings and device-admin intents, the holder of the device-policy role, and the packages the
     * framework's configuration names for system UI and the credential selector. Package → why. Only read; best effort
     * (anything that cannot be read is left to [TargetPolicy.FALLBACK]).
     */
    @SuppressLint("QueryPermissionsNeeded")
    fun resolveDeniedSurfaces(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        val pm = context.packageManager
        val anyPackage = Uri.fromParts("package", "android", null)
        val probes = listOf(
            Intent(Settings.ACTION_SETTINGS) to "the Settings app",
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, anyPackage) to "app info",
            Intent("android.content.pm.action.REQUEST_PERMISSIONS") to "the permission controller",
            Intent("android.intent.action.MANAGE_APP_PERMISSIONS") to "the permission controller",
            Intent(Intent.ACTION_INSTALL_PACKAGE)
                .setDataAndType(Uri.parse("content://autobahn.invalid/a.apk"), "application/vnd.android.package-archive")
                to "the package installer",
            Intent(Intent.ACTION_UNINSTALL_PACKAGE, anyPackage) to "the package installer",
            Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE, anyPackage) to "autofill settings",
            Intent("android.settings.CREDENTIAL_PROVIDER") to "credential settings",
            Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN) to "device-admin activation",
            Intent(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE) to "device-admin provisioning",
        )
        for ((intent, why) in probes) {
            try {
                for (r in pm.queryIntentActivities(intent, PackageManager.MATCH_DISABLED_COMPONENTS)) {
                    val app = r.activityInfo?.applicationInfo ?: continue
                    if (app.flags and ApplicationInfo.FLAG_SYSTEM != 0) out.putIfAbsent(app.packageName, why)
                }
            } catch (_: Exception) {
                // Left to the fallback list.
            }
        }
        // System UI and the credential selector are named by the framework's own configuration.
        for ((res, why) in listOf(
            "config_systemUIServiceComponent" to "system UI",
            "config_credentialManagerDialogComponent" to "the credential manager",
        )) {
            try {
                val sys = android.content.res.Resources.getSystem()
                val id = sys.getIdentifier(res, "string", "android")
                if (id != 0) ComponentName.unflattenFromString(sys.getString(id))?.let { out.putIfAbsent(it.packageName, why) }
            } catch (_: Exception) {
                // Left to the fallback list.
            }
        }
        try {
            val roles = context.getSystemService(RoleManager::class.java)
            val holders = RoleManager::class.java.getMethod("getRoleHolders", String::class.java)
            @Suppress("UNCHECKED_CAST")
            val list = holders.invoke(roles, "android.app.role.DEVICE_POLICY_MANAGEMENT") as? List<String>
            list?.forEach { out.putIfAbsent(it, "the device-policy manager") }
        } catch (_: Exception) {
            // Not readable here (role or call missing): left to the fallback list.
        }
        out.remove(SHELL_PACKAGE)
        return out
    }

    /** The activities of [packageName] that open [link], best match first, for [TargetPolicy]. */
    @SuppressLint("QueryPermissionsNeeded")
    fun linkActivities(packageName: String, link: String): List<ActivityFacts> = activities(view(link).setPackage(packageName))

    /**
     * What [packageName] offers for a search by other apps. Most apps have an activity for a search of their own as well, which nobody else may start:
     * it is none of these.
     */
    fun searchActivities(packageName: String): List<ActivityFacts> = activities(searchFor("").setPackage(packageName)).filter { it.exported }

    private fun activities(intent: Intent): List<ActivityFacts> =
        context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY).map { r ->
            val a = r.activityInfo
            ActivityFacts(a.packageName, a.name, a.exported, a.isEnabled, a.permission)
        }

    private fun searchFor(words: String) = Intent(Intent.ACTION_SEARCH).addCategory(Intent.CATEGORY_DEFAULT).putExtra(SearchManager.QUERY, words)

    private fun view(link: String) = Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_DEFAULT)

    /** Starts [component] as a launcher would, on [displayId]. Returns Android's start result (negative = error). */
    fun startOnDisplay(component: ComponentName, displayId: Int): Int = start(
        Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(component)
            // The dashboard already animates the pane from its icon. A second task entrance
            // moves the app inside that pane after its first frame is visible.
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED or Intent.FLAG_ACTIVITY_NO_ANIMATION),
        displayId,
    )

    /** Hands [link] to [component] on [displayId]. Returns Android's start result (negative = error). */
    fun openOnDisplay(component: ComponentName, link: String, displayId: Int): Int =
        // The launcher and route can resolve to the same activity. Deliver the new link even when its task is already in front.
        start(view(link).setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), displayId)

    /** Has [component] search for [words] on [displayId]. Returns Android's start result (negative = error). */
    fun searchOnDisplay(component: ComponentName, words: String, displayId: Int): Int =
        start(searchFor(words).setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), displayId)

    private fun start(intent: Intent, displayId: Int): Int {
        val call = startActivity ?: throw UnsupportedOperationException(missing[Capability.LAUNCH])
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
        setLaunchWindowingMode?.invoke(options, WINDOWING_MODE_FULLSCREEN)
        val args: Array<Any?> = arrayOf(null, SHELL_PACKAGE, null, intent, null, null, null, 0, 0, null, options.toBundle(), USER_OWNER)
        return unwrap { call.invoke(activityManager, *args) as Int }
    }

    fun rootTasks(displayId: Int): List<TaskSnapshot> {
        val call = rootTasksOnDisplay ?: return emptyList()
        val list = unwrap { call.invoke(taskManager, displayId) } as? List<*> ?: return emptyList()

        return list.mapNotNull { snapshot(it, displayId) }.filter { !it.pinned }.map { it.task }
    }

    fun allRootTasks(): List<TaskSnapshot>? {
        val call = allRootTasks ?: return null
        val list = unwrap { call.invoke(taskManager) } as? List<*> ?: return null
        return list.mapNotNull { snapshot(it, -1) }.map { it.task }
    }

    /** The display of the task that holds input focus device-wide, or null when this build cannot say. */
    fun focusedDisplay(): Int? {
        val call = focusedRootTask ?: return null
        val info = unwrap { call.invoke(taskManager) } ?: return null
        return intField(info, "displayId")
    }

    fun focusTask(taskId: Int) {
        val call = setFocusedTask ?: throw UnsupportedOperationException(missing[Capability.FOCUS])
        unwrap { call.invoke(taskManager, taskId) }
    }

    fun moveTask(taskId: Int, displayId: Int) {
        val call = moveTaskToDisplay ?: throw UnsupportedOperationException(missing[Capability.MOVE_TASK])
        unwrap { call.invoke(taskManager, taskId, displayId) }
    }

    fun removeTask(taskId: Int): Boolean {
        val call = removeTask ?: return false
        return unwrap { call.invoke(taskManager, taskId) } as? Boolean ?: false
    }

    // ---------------------------------------------------------------------------------------------- input

    /** Injects [event] into [displayId]. Asynchronous unless [waitForFinish]. */
    fun inject(event: InputEvent, displayId: Int, waitForFinish: Boolean): Boolean {
        val inject = injectEvent ?: throw UnsupportedOperationException(missing[Capability.TOUCH])
        val setId = setDisplayId ?: throw UnsupportedOperationException(missing[Capability.TOUCH])
        unwrap { setId.invoke(event, displayId) }
        return unwrap {
            inject.invoke(
                input,
                event,
                if (waitForFinish) INJECT_WAIT_FOR_FINISH else INJECT_ASYNC
            )
        } as Boolean
    }

    /** Injects [event] into [displayId] and waits until the dispatcher found a target (true) or none (false). */
    fun injectAndConfirm(event: InputEvent, displayId: Int): Boolean {
        val inject = injectEvent ?: throw UnsupportedOperationException(missing[Capability.TOUCH])
        val setId = setDisplayId ?: throw UnsupportedOperationException(missing[Capability.TOUCH])
        unwrap { setId.invoke(event, displayId) }
        return unwrap { inject.invoke(input, event, INJECT_WAIT_FOR_RESULT) } as Boolean
    }

    /**
     * What the input dispatcher and the window manager say about [displayId], for the first-touch report: the output of
     * `dumpsys input` and `dumpsys window windows`, run as this (shell) process and only read. Null when they cannot be
     * run. Takes 100–300 ms; called off the binder threads and the input lanes, only once per pane generation.
     * [inputDump] is the (rate-limited) `dumpsys input` text of [DumpsysSource].
     */
    fun inputDiagnostics(
        displayId: Int,
        packageName: String?,
        inputDump: String?
    ): Pair<TouchDiagnostics.Input, String?>? = try {
        val input = TouchDiagnostics.parseInput(
            inputDump ?: throw java.io.IOException("no dumpsys input"),
            displayId,
            packageName
        )
        input to TouchDiagnostics.startingWindow(dumpsys("window", "windows"), displayId)
    } catch (_: Exception) {
        null
    }

    /**
     * `dumpsys input`, read as this (shell) process, or null when it cannot be read. Asked of the service itself, which
     * takes about 10 ms on a tablet where starting the `dumpsys` program takes 120; the program where that fails.
     */
    fun dumpsysInput(): String? = try {
        dumpOf(Context.INPUT_SERVICE)
    } catch (_: java.util.concurrent.TimeoutException) {
        dumpsysTimeouts++
        null
    } catch (_: Exception) {
        try {
            dumpsys("input")
        } catch (_: Exception) {
            null
        }
    }

    /** What [service] prints when it is asked to dump itself, waiting no longer than [DUMPSYS_TIMEOUT_MS] for all of it. */
    private fun dumpOf(service: String, vararg args: String): String {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
            .invoke(null, service) as? IBinder ?: throw IllegalStateException("no \"$service\" service")
        val deadline = SystemClock.uptimeMillis() + DUMPSYS_TIMEOUT_MS
        val (from, to) = ParcelFileDescriptor.createPipe()
        from.use {
            to.use { binder.dumpAsync(it.fileDescriptor, args) }
            val wait = arrayOf(StructPollfd().apply {
                fd = from.fileDescriptor
                events = OsConstants.POLLIN.toShort()
            })
            val text = java.io.ByteArrayOutputStream(1 shl 18)
            val part = ByteArray(1 shl 16)
            while (true) {
                val left = deadline - SystemClock.uptimeMillis()
                if (left <= 0 || Os.poll(wait, left.toInt()) == 0) throw java.util.concurrent.TimeoutException(service)
                val n = Os.read(from.fileDescriptor, part, 0, part.size)
                if (n <= 0) break
                text.write(part, 0, n)
            }
            if (text.size() == 0) throw java.io.IOException("\"$service\" printed nothing")
            return text.toString("UTF-8")
        }
    }

    /** `dumpsys window windows`, read as this (shell) process, or null when it cannot be run. */
    fun dumpsysWindows(): String? = try {
        dumpsys("window", "windows")
    } catch (_: Exception) {
        null
    }

    /** `dumpsys` runs that were given up at their timeout ([DUMPSYS_TIMEOUT_MS]). */
    @Volatile
    var dumpsysTimeouts = 0
        private set

    /**
     * Runs `dumpsys [args]` and reads its output on the calling thread; a watchdog kills the process after
     * [DUMPSYS_TIMEOUT_MS], so a hung dump never blocks its caller for longer. Throws when it cannot run or ran out.
     */
    private fun dumpsys(vararg args: String): String {
        val p = ProcessBuilder(listOf("/system/bin/dumpsys", *args)).redirectErrorStream(true).start()
        val killed = java.util.concurrent.atomic.AtomicBoolean(false)
        val watchdog = WATCHDOG.schedule({
            killed.set(true)
            p.destroyForcibly()
        }, DUMPSYS_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        try {
            val text = p.inputStream.bufferedReader().use { it.readText() }
            val ended = p.waitFor(DUMPSYS_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!ended) p.destroyForcibly()
            if (killed.get() || !ended) {
                dumpsysTimeouts++
                throw java.io.IOException("dumpsys ${args.joinToString(" ")} ran longer than $DUMPSYS_TIMEOUT_MS ms")
            }
            return text
        } finally {
            watchdog.cancel(false)
        }
    }

    // ---------------------------------------------------------------------------------------------- the app

    fun installedApp(packageName: String): InstalledApp? = try {
        val info = context.packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val app = info.applicationInfo ?: return null
        InstalledApp(packageName, app.uid, app.sourceDir, digests(info))
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** Package name and signer digests of the APK file at [path] (the one this companion was started from). */
    fun archive(path: String): Pair<String, Set<String>>? {
        val info =
            context.packageManager.getPackageArchiveInfo(path, PackageManager.GET_SIGNING_CERTIFICATES) ?: return null
        return info.packageName to digests(info)
    }

    fun isRunning(packageName: String): Boolean {
        val call = runningProcesses ?: return false
        val list = unwrap { call.invoke(activityManager) } as? List<*> ?: return false
        return list.any { (it as? ActivityManager.RunningAppProcessInfo)?.processName == packageName }
    }

    /** The answer of the app's provider, after checking that the provider belongs to [app]. */
    fun callProvider(app: InstalledApp, authority: String, method: String, extras: Bundle): Bundle? {
        val get = providerGet
            ?: throw UnsupportedOperationException("IActivityManager.getContentProviderExternal not found")
        val token = Binder()
        val holder = unwrap { get.invoke(activityManager, authority, USER_OWNER, token, LOG_TAG) }
            ?: throw IllegalStateException("no provider $authority (is the app running, and is it a build with App windows?)")
        try {
            val info = holder.javaClass.getField("info").get(holder) as? ProviderInfo
            if (info == null || info.packageName != app.packageName || info.applicationInfo?.uid != app.uid) {
                throw SecurityException("provider $authority belongs to ${info?.packageName}, not ${app.packageName}")
            }
            val provider = holder.javaClass.getField("provider").get(holder)
                ?: throw IllegalStateException("provider $authority has no binder")
            val call =
                provider.javaClass.methods.firstOrNull { it.name == "call" && it.parameterTypes.size in 5..6 && it.parameterTypes.last() == Bundle::class.java }
                    ?: throw UnsupportedOperationException("IContentProvider.call not found")
            val args: Array<Any?> = when {
                call.parameterTypes[0].name == "android.content.AttributionSource" ->
                    arrayOf(shellAttribution(), authority, method, null, extras)

                call.parameterTypes.size == 6 -> arrayOf(SHELL_PACKAGE, null, authority, method, null, extras)
                else -> arrayOf(SHELL_PACKAGE, authority, method, null, extras)
            }
            return unwrap { call.invoke(provider, *args) } as? Bundle
        } finally {
            try {
                val remove = providerRemove
                if (remove != null && remove.parameterTypes.size == 3) {
                    remove.invoke(activityManager, authority, token, USER_OWNER)
                } else {
                    remove?.invoke(activityManager, authority, token)
                }
            } catch (_: ReflectiveOperationException) {
                // The reference goes when this process ends.
            } catch (_: IllegalArgumentException) {
                // Another signature on this build: the reference goes when this process ends.
            }
        }
    }

    // ---------------------------------------------------------------------------------------------- helpers

    private class Snap(val task: TaskSnapshot, val pinned: Boolean)

    private fun snapshot(info: Any?, displayId: Int): Snap? {
        if (info == null) return null
        val taskId = intField(info, "taskId") ?: return null
        val top = field(info, "topActivity") as? ComponentName
        val base = field(info, "baseActivity") as? ComponentName
        val visible = (field(info, "visible") ?: field(info, "isVisible")) as? Boolean ?: false
        val display = intField(info, "displayId") ?: displayId
        val pinned = try {
            info.javaClass.getMethod("getWindowingMode").invoke(info) == WINDOWING_MODE_PINNED
        } catch (_: ReflectiveOperationException) {
            false
        }
        return Snap(
            TaskSnapshot(
                taskId, display, top, base, visible,
                focused = field(info, "isFocused") as? Boolean,
                running = field(info, "isRunning") as? Boolean,
            ),
            pinned,
        )
    }

    /** Field lookups up the class chain, cached per class and name (a miss is cached as absent). */
    private val fields =
        java.util.concurrent.ConcurrentHashMap<Pair<Class<*>, String>, java.util.Optional<java.lang.reflect.Field>>()

    private fun field(o: Any, name: String): Any? {
        val f = fields.getOrPut(o.javaClass to name) {
            var c: Class<*>? = o.javaClass
            var found: java.lang.reflect.Field? = null
            while (c != null && found == null) {
                found = try {
                    c.getDeclaredField(name).apply { isAccessible = true }
                } catch (_: NoSuchFieldException) {
                    null
                } catch (_: SecurityException) {
                    null
                }
                c = c.superclass
            }
            java.util.Optional.ofNullable(found)
        }
        return if (f.isPresent) f.get().get(o) else null
    }

    private fun intField(o: Any, name: String): Int? = field(o, name) as? Int

    private fun hiddenFlag(name: String): Int? = try {
        DisplayManager::class.java.getField(name).getInt(null)
    } catch (_: ReflectiveOperationException) {
        null
    }

    private inline fun method(target: Any, capability: Capability, what: String, find: (Any) -> Method?): Method? {
        val m = try {
            find(target)
        } catch (_: ReflectiveOperationException) {
            null
        }
        if (m == null) missing.putIfAbsent(capability, "$what: not found on API $sdk")
        return m
    }

    private fun findByName(target: Any, name: String, parameterCount: Int): Method? =
        target.javaClass.methods.firstOrNull { it.name == name && it.parameterTypes.size == parameterCount }

    private inline fun <T> unwrap(block: () -> T): T = HiddenCalls.unwrap(block)

    companion object {
        const val LOG_TAG = "AutobahnWindows"
        const val SHELL_PACKAGE = "com.android.shell"
        private const val USER_OWNER = 0
        private const val DISPLAY_IME_POLICY_LOCAL = 0
        private const val WINDOWING_MODE_FULLSCREEN = 1
        private const val WINDOWING_MODE_PINNED = 2
        private const val INJECT_ASYNC = 0
        private const val INJECT_WAIT_FOR_RESULT = 1
        private const val INJECT_WAIT_FOR_FINISH = 2
        const val DUMPSYS_TIMEOUT_MS = 2_000L

        private val WATCHDOG = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "windows-dumpsys-watchdog").apply { isDaemon = true }
        }

        /**
         * SUPPORTS_TOUCH: apps see a touchscreen. DESTROY_CONTENT_ON_REMOVAL: closing a pane (or the companion dying)
         * ends what ran on it instead of moving it to the phone screen. TOUCH_FEEDBACK_DISABLED: no touch ripple
         * outside the app. OWN_FOCUS: the pane keeps its own focused window. [WHILE_LOCKED_FLAGS] are left out: with them an
         * app goes on behind the phone's lock, which only the car's windows may, and only when asked ([LockRule]).
         */
        private val OPTIONAL_FLAGS = listOf(
            "VIRTUAL_DISPLAY_FLAG_SUPPORTS_TOUCH",
            "VIRTUAL_DISPLAY_FLAG_DESTROY_CONTENT_ON_REMOVAL",
            "VIRTUAL_DISPLAY_FLAG_TOUCH_FEEDBACK_DISABLED",
            "VIRTUAL_DISPLAY_FLAG_OWN_FOCUS",
        )

        /** Android takes the first only together with the second. */
        private val WHILE_LOCKED_FLAGS = listOf("VIRTUAL_DISPLAY_FLAG_ALWAYS_UNLOCKED", "VIRTUAL_DISPLAY_FLAG_OWN_DISPLAY_GROUP")

        /** `Display.FLAG_ALWAYS_UNLOCKED`, hidden. */
        private const val FLAG_ALWAYS_UNLOCKED = 1 shl 9
        private const val UHID = "/dev/uhid"
        private const val UNDRAWN_WAIT_MS = 500L
        private const val STAYS_MS = 80L
        private const val STAYS_LOOK_MS = 20L
        private const val STAYS_WAIT_MS = 1_000L
        private const val TRIAL_PX = 64
        private const val ENABLED_SERVICES = "enabled_accessibility_services"

        /** Here, because the trial at the start needs it before the instance is complete. */
        private val PACE = DisplayPace(SystemClock::uptimeMillis, Thread::sleep) { ms, then ->
            WATCHDOG.schedule(then, ms, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        private const val ALL_GONE_MS = 5_000L

        /** A Galaxy Tab S11 took a few ms. */
        private const val KNOWN_OFF_MS = 300L
        private const val TRIAL_DPI = 160

        fun create(): Platform = Platform(shellContext())

        /**
         * Names this process (its main thread, which is what `pkill NAME` matches; the runtime calls it "main"). Must
         * run on the main thread. False if this Android version has no such call.
         */
        fun nameProcess(name: String): Boolean = try {
            android.os.Process::class.java.getMethod("setArgV0", String::class.java).invoke(null, name)
            true
        } catch (_: ReflectiveOperationException) {
            false
        }

        private fun serviceOf(className: String): Any =
            Class.forName(className).getMethod("getService").invoke(null)
                ?: throw IllegalStateException("$className.getService() returned null")

        fun digests(info: PackageInfo): Set<String> {
            val signers = info.signingInfo?.apkContentsSigners ?: info.signatures ?: return emptySet()
            return signers.map { sig ->
                MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
            }.toSet()
        }

        private fun shellAttribution(): AttributionSource =
            AttributionSource.Builder(android.os.Process.myUid()).setPackageName(SHELL_PACKAGE).build()

        /**
         * A context of the system's, presented as the shell package (the display manager and app ops check that the
         * calling package belongs to the calling uid). Must run on a thread with a Looper.
         */
        private fun shellContext(): Context {
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            at.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }.set(null, thread)
            at.getDeclaredField("mSystemThread").apply { isAccessible = true }.setBoolean(thread, true)
            fillConfigurationController(at, thread)
            val system = at.getDeclaredMethod("getSystemContext").invoke(thread) as Context
            return ShellContext(system)
        }

        private class ShellContext(base: Context) : ContextWrapper(base) {
            override fun getPackageName(): String = SHELL_PACKAGE
            override fun getOpPackageName(): String = SHELL_PACKAGE
            override fun getApplicationContext(): Context = this
            override fun getAttributionSource(): AttributionSource = shellAttribution()
        }

        /** Some builds read the thread's configuration controller while making the system context (seen on Samsung). */
        private fun fillConfigurationController(at: Class<*>, thread: Any) {
            try {
                val field = at.getDeclaredField("mConfigurationController").apply { isAccessible = true }
                if (field.get(thread) != null) return
                val controller = Class.forName("android.app.ConfigurationController")
                val internal = Class.forName("android.app.ActivityThreadInternal")
                val make = controller.getDeclaredConstructor(internal).apply { isAccessible = true }
                field.set(thread, make.newInstance(thread))
            } catch (_: ReflectiveOperationException) {
                // Not this Android version: nothing reads it.
            }
        }
    }
}
