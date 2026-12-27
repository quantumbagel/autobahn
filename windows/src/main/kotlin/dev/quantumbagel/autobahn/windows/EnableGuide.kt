// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.content.Context
import dev.quantumbagel.autobahn.windows.wire.Wire
import java.io.File

/** The words of the guide, from strings.xml (or plain text in tests). `%1$s` in [runCommandStep] is the command. */
data class GuideTexts(
    val title: String,
    val enableDeveloperOptions: String,
    val enableUsbDebugging: String,
    val connectComputer: String,
    val runCommandStep: String,
    val repeatAfterReboot: String,
    val turnOffReboot: String,
    val turnOffCommand: String,
    val turnOffUsbDebugging: String,
)

/**
 * How to turn App windows on and off, as data: the exact command for this install, the steps in order, and how to stop
 * it without the in-app button. The pages in `ui/` show it; nothing here depends on how it is shown. In the interface
 * the companion is called "the helper".
 */
data class EnableGuide(
    val title: String,
    /** The command to run on the computer, with this install's real APK path. */
    val command: String,
    /** The steps in order; the command is part of the step that runs it. */
    val steps: List<String>,
    val turnOff: List<String>,
    /** The command that ends the companion (the helper) from the computer; the in-app button does the same. */
    val stopCommand: String,
    val apkPath: String,
) {
    companion object {
        /** For this app, as installed now. Call again after an update: the APK path changes. */
        fun from(context: Context): EnableGuide =
            build(context.applicationInfo.sourceDir, texts(context))

        fun texts(context: Context): GuideTexts = GuideTexts(
            title = context.getString(R.string.windows_guide_title),
            enableDeveloperOptions = context.getString(R.string.windows_guide_step_developer_options),
            enableUsbDebugging = context.getString(R.string.windows_guide_step_usb_debugging),
            connectComputer = context.getString(R.string.windows_guide_step_connect),
            runCommandStep = context.getString(R.string.windows_guide_step_run),
            repeatAfterReboot = context.getString(R.string.windows_guide_step_repeat),
            turnOffReboot = context.getString(R.string.windows_guide_off_reboot),
            turnOffCommand = context.getString(R.string.windows_guide_off_command),
            turnOffUsbDebugging = context.getString(R.string.windows_guide_off_usb_debugging),
        )

        fun build(apkPath: String, texts: GuideTexts): EnableGuide {
            val command = startCommand(apkPath)
            val stop = stopCommand()
            return EnableGuide(
                title = texts.title,
                command = command,
                steps = listOf(
                    texts.enableDeveloperOptions,
                    texts.enableUsbDebugging,
                    texts.connectComputer,
                    texts.runCommandStep.replace("%1\$s", command),
                    texts.repeatAfterReboot,
                ),
                // Three short lines: restart (it never starts by itself), the command, USB debugging.
                turnOff = listOf(
                    texts.turnOffReboot,
                    texts.turnOffCommand.replace("%1\$s", stop),
                    texts.turnOffUsbDebugging,
                ),
                stopCommand = stop,
                apkPath = apkPath,
            )
        }

        /**
         * `adb shell CLASSPATH=<apk> app_process / <main class>`. Installed APK paths contain only letters, digits and
         * `/._-~=+`, which no common shell expands here; anything else is quoted for both shells involved.
         */
        fun startCommand(apkPath: String): String {
            val device = deviceCommand(apkPath)
            val rest = (listOf(device.program) + device.args).joinToString(" ")
            return if (SAFE_PATH.matches(apkPath)) "adb shell ${device.text}" else "adb shell \"CLASSPATH='$apkPath' $rest\""
        }

        /**
         * The part of [startCommand] that runs on the phone, as data. The Shizuku route runs it with a `ProcessBuilder`
         * (no shell, so nothing in the path is interpreted); the computer command types it after `adb shell`.
         */
        fun deviceCommand(apkPath: String): DeviceCommand {
            requireInstalledApk(apkPath)
            return DeviceCommand(classPath = apkPath, program = "app_process", args = listOf("/", Wire.MAIN_CLASS))
        }

        /**
         * An absolute path to an `.apk` with no quote, no `:` (a class path of two entries, which the companion refuses
         * too) and no control character. Both routes check it the same way; the companion then checks that it is the
         * installed app's APK, with the same signer.
         */
        fun isInstalledApkPath(apkPath: String?): Boolean =
            apkPath != null && apkPath.startsWith("/") && apkPath.endsWith(".apk") &&
                    apkPath.none { it == '\'' || it == '"' || it == ':' || it.isISOControl() }

        fun requireInstalledApk(apkPath: String) {
            require(isInstalledApkPath(apkPath)) { "not an installed APK path: $apkPath" }
        }

        fun stopCommand(): String = "adb shell pkill ${Wire.PROCESS_NAME}"

        private val SAFE_PATH = Regex("[A-Za-z0-9/._~=+-]+")
    }
}

/** `CLASSPATH=<classPath> <program> <args>`: the companion's launcher, as the shell user runs it on the phone. */
data class DeviceCommand(val classPath: String, val program: String, val args: List<String>) {
    /** As typed after `adb shell`, for a path that needs no quoting. */
    val text: String get() = "CLASSPATH=$classPath $program ${args.joinToString(" ")}"

    /** The program as an absolute path when [binDir] has it (the starter does not rely on its PATH), then the args. */
    fun argv(binDir: File = File("/system/bin")): List<String> {
        val absolute = File(binDir, program)
        return listOf(if (absolute.canExecute()) absolute.path else program) + args
    }
}
