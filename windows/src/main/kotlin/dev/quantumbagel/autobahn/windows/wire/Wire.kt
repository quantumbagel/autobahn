// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.wire

/**
 * Constants shared by the companion and the app. Both are built from the same module, so they always match within
 * one APK; [PROTOCOL] and the APK path in the hello tell an app apart from a companion left over from an older one.
 */
object Wire {
    /**
     * Bumped whenever the AIDL interfaces or a key below change meaning. 6 has both what two development builds each
     * called 5: keys into an app, and places and routes for a map app. 7: apps in the car's windows behind the phone's lock.
     * 8: every connected car is told, with what the person lets it do, and answered by its number; the accessibility service is
     * connected again after an update. 9: an app can be handed words to search for.
     */
    const val PROTOCOL = 9

    /** Shown to the owner ("companion 1.0.0"). */
    const val COMPANION_VERSION = "1.10.0"

    /**
     * The companion's process name (`app_process --nice-name`, and its main thread's name), what `pkill` matches.
     * At most 15 characters, the kernel's limit for a process name.
     */
    const val PROCESS_NAME = "autobahn-appwin"

    /** The class `app_process` starts. */
    const val MAIN_CLASS = "dev.quantumbagel.autobahn.windows.companion.CompanionMain"

    /** The app's provider authority is its package name followed by this. */
    const val AUTHORITY_SUFFIX = ".windows.companion"
    const val METHOD_HELLO = "hello"

    /** android.os.Process.SHELL_UID: the adb shell user, the only identity the companion runs as. */
    const val SHELL_UID = 2000

    // The Shizuku starter (IHelperStarter, a one-shot UserService that runs the launcher on the phone).
    /** The UserService tag, so Shizuku names the same service whatever R8 calls its class. */
    const val STARTER_TAG = "autobahn-helper-starter"

    /** The launcher's exit status (int; absent when it did not end in time or was not run). */
    const val STARTER_KEY_STATUS = "status"

    /** What the launcher printed, at most [STARTER_MAX_LINES] lines (string array). */
    const val STARTER_KEY_LINES = "lines"

    /** True when the launcher did not end in time and was stopped. */
    const val STARTER_KEY_TIMED_OUT = "timedOut"

    /** Why the starter ran nothing (a [dev.quantumbagel.autobahn.windows.companion.StarterRefusal] name). */
    const val STARTER_KEY_REFUSED = "refused"
    const val STARTER_MAX_LINES = 40

    // Hello (companion -> app, provider extras).
    const val KEY_PROTOCOL = "protocol"
    const val KEY_VERSION = "version"
    const val KEY_APK = "apk"
    const val KEY_PID = "pid"
    const val KEY_UID = "uid"
    const val KEY_SDK = "sdk"
    const val KEY_CAPABILITIES = "capabilities"

    /** Capability name to the reason it is missing on this Android version (parallel string arrays). */
    const val KEY_MISSING = "missing"
    const val KEY_MISSING_REASONS = "missingReasons"
    const val KEY_COMPANION = "companion"

    // Hello reply (app -> companion).
    const val KEY_ACCEPTED = "accepted"
    const val KEY_EVENTS = "events"
    const val KEY_ERROR = "error"

    /** True in a refusal after which the companion should end (it is outdated or unsupported). */
    const val KEY_EXIT = "exit"

    // Status codes of two-way calls.
    const val OK = 0
    const val ERR_DENIED = 1
    const val ERR_STALE = 2
    const val ERR_NO_PANE = 3
    const val ERR_BAD_REQUEST = 4
    const val ERR_UNSUPPORTED = 5
    const val ERR_FAILED = 6
    const val ERR_LIMIT = 7

    /** The companion's target policy refused what was asked (a denied surface, a non-exported activity, …). */
    const val ERR_REFUSED = 8

    // Pane events (companion -> app).
    const val EV_ATTACHED = 1
    const val EV_LAUNCHED = 2
    const val EV_TOP = 3
    const val EV_RESIZED = 4
    const val EV_SUSPENDED = 5
    const val EV_RESUMED = 6
    const val EV_ERROR = 7
    const val EV_CLOSED = 8
    const val EV_TASK_MOVED = 9

    /** The first touch-down of a pane generation and the platform state when it was injected (diagnostics). */
    const val EV_FIRST_TOUCH = 10

    /**
     * A touch gesture the companion declined or abandoned (protocol 3): [KEY_INPUT], [KEY_DECLINE] (a `DeclineReason`
     * name: `SETTLING`, `NO_TARGET`, `BACKLOG`, `DENIED_SURFACE`) and [KEY_MESSAGE]. Once per gesture.
     */
    const val EV_INPUT_DECLINED = 11

    /**
     * The answer to `explainPicture` (protocol 4): [KEY_PROTECTED], and [KEY_PACKAGE] of the app on top. "Cannot tell" is
     * sent as not protected.
     */
    const val EV_PICTURE = 12

    /** In EV_PICTURE: the window on top is marked secure, so Android draws black in its place on the pane's display. */
    const val KEY_PROTECTED = "protected"

    // Event and count fields.
    const val KEY_DISPLAY_ID = "displayId"
    const val KEY_COMPONENT = "component"
    const val KEY_PACKAGE = "package"
    const val KEY_TASK_ID = "taskId"
    const val KEY_VISIBLE = "visible"
    const val KEY_WIDTH = "width"
    const val KEY_HEIGHT = "height"
    const val KEY_DPI = "dpi"
    const val KEY_CODE = "code"
    const val KEY_MESSAGE = "message"

    /** With [ERR_REFUSED]: the refusal's name (`DENIED_SURFACE`, `NOT_EXPORTED`, …). */
    const val KEY_REFUSAL = "refusal"
    const val KEY_DISPLAYS = "displays"
    const val KEY_PANES = "panes"
    const val KEY_TASKS_ON_DISPLAYS = "tasksOnDisplays"
    const val KEY_LAUNCHED_TASKS_ALIVE = "launchedTasksAlive"
    const val KEY_REFUSED_CALLS = "refusedCalls"
    const val KEY_STALE_REQUESTS = "staleRequests"
    const val KEY_EVENTS_DROPPED = "eventsDropped"
    const val KEY_REFUSED_TARGETS = "refusedTargets"
    const val KEY_DELIVERED = "delivered"
    const val KEY_TASK_FOCUSED = "taskFocused"
    const val KEY_TASK_RUNNING = "taskRunning"
    const val KEY_INPUT_FOCUS = "inputFocus"
    const val KEY_FOCUS_REQUEST = "focusRequest"
    const val KEY_APP_WINDOW = "appWindow"
    const val KEY_STARTING_WINDOW = "startingWindow"
    const val KEY_DIAGNOSED = "diagnosed"

    /** In EV_TOP: the top app's window takes touches (absent from a companion before 1.2.0: taken as true). */
    const val KEY_INPUT_READY = "inputReady"
    const val KEY_INPUT_REASON = "inputReason"

    /**
     * In EV_TOP (with inputReady false), EV_RESIZED, EV_RESUMED and EV_TASK_MOVED (protocol 3): the display's size
     * changed and the app's window is settling on it; touches are declined until an EV_TOP says ready.
     */
    const val KEY_SETTLING = "settling"

    /** In EV_INPUT_DECLINED: the `DeclineReason` name. */
    const val KEY_DECLINE = "decline"

    /**
     * In liveCounts (protocol 3): a Bundle per pane id (key: the id as text) with [KEY_FORWARDED], [KEY_DELIVERED],
     * [KEY_ABANDONED], [KEY_IN_FLIGHT] and one `declined.<REASON>` int per reason.
     */
    const val KEY_INPUT_COUNTS = "inputCounts"
    const val KEY_FORWARDED = "forwarded"
    const val KEY_ABANDONED = "abandoned"
    const val KEY_IN_FLIGHT = "inFlight"
    const val KEY_DECLINED_PREFIX = "declined."

    /** In liveCounts: 1 px relayouts applied after task moves, dumpsys runs and failed or killed runs, foreign tasks kept. */
    const val KEY_RELAYOUTS = "relayouts"
    const val KEY_DUMPS = "dumps"
    const val KEY_DUMP_FAILURES = "dumpFailures"
    const val KEY_EVICTION_FAILURES = "evictionFailures"

    /** With [EV_TOP]: a task of the pane's intended app is still on the display (under whatever is on top). */
    const val KEY_INTENDED_TASK = "intendedTask"

    /** With [EV_TOP]: what is on top belongs to a surface the target policy denies (Settings, the permission dialog). */
    const val KEY_TOP_DENIED = "topDenied"

    /** With a refusal of input ([ERR_REFUSED]): which input, `touch`, `focus` or `move`. */
    const val KEY_INPUT = "input"

    /** The phone and the car can have eight windows each. What nobody sees is let go when memory runs short. */
    const val MAX_PANES = 16
    const val MAX_POINTERS = 16
    const val MIN_SIZE_PX = 16
    const val MAX_SIZE_PX = 8192
    const val MIN_DPI = 72
    const val MAX_DPI = 960

    fun statusName(code: Int): String = when (code) {
        OK -> "ok"
        ERR_DENIED -> "denied"
        ERR_STALE -> "stale generation"
        ERR_NO_PANE -> "no such pane"
        ERR_BAD_REQUEST -> "bad request"
        ERR_UNSUPPORTED -> "not supported on this Android version"
        ERR_FAILED -> "failed"
        ERR_LIMIT -> "too many panes"
        ERR_REFUSED -> "refused by the companion's target policy"
        else -> "status $code"
    }
}

/** What the person lets the connected car do while the phone is locked. Names travel in `carConnected` (protocol 8). */
enum class CarMay {
    /** Its apps stop with the lock. */
    STOP_WITH_THE_LOCK,

    /** They go on, from the first time the phone is open after the car connected. */
    GO_ON_ONCE_UNLOCKED,
    GO_ON,
}

/** Whether the apps in the car's windows go on while the phone is locked. Names travel in `onWhileLocked` (protocol 7). */
enum class WhileLocked {
    /** They are not to, or no car is connected. */
    OFF,
    ON,

    /** This phone's Android can't do it. */
    UNSUPPORTED,

    /** Autobahn has no car display. */
    NO_CAR,

    /** The phone has to be unlocked first: it wasn't yet since the car connected, or [LockBar] says why. */
    UNLOCK_FIRST,
}

/** What else than its lock keeps the phone closed, whatever the car may do. Names travel in `onWhileLocked` (protocol 8). */
enum class LockBar {
    NONE,

    /** Android wants the credential for a reason of its own (Lockdown, a restart, a remote lock, ...), and the phone wasn't opened since. */
    MORE_THAN_A_LOCK,

    /** Another person's user is in front. */
    OTHER_USER,

    /** This Android doesn't say. */
    UNREADABLE,
}

/** What a companion can do on this device. Names travel in the hello as strings. */
enum class Capability(val essential: Boolean) {
    /** A trusted virtual display that renders into the app's surface. */
    DISPLAY(true),

    /** Starting an activity on that display. */
    LAUNCH(true),

    /** Reading which activity is on top of that display. */
    TOP_ACTIVITY(true),

    /** Touch events into that display. */
    TOUCH(true),

    /** Key events (Back) into that display. */
    KEYS(false),

    /** The on-screen keyboard opens on the pane's display, not on the phone screen. */
    KEYBOARD_IN_PANE(false),

    /** Giving the pane's task key focus. */
    FOCUS(false),

    /** Moving a task to another pane's display. */
    MOVE_TASK(false),

    /** Removing a pane's task when it closes. */
    REMOVE_TASK(false),

    /** An app's display that goes on while the phone is locked and its screen is off. */
    WHILE_LOCKED(false),
    ;

    companion object {
        fun parse(names: Iterable<String>): Set<Capability> =
            names.mapNotNull { name -> entries.firstOrNull { it.name == name } }.toSet()
    }
}
