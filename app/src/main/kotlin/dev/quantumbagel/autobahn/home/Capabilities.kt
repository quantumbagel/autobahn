// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.home

import dev.quantumbagel.autobahn.core.edit.CapabilityCheck
import dev.quantumbagel.autobahn.core.edit.CapabilityVerdict
import dev.quantumbagel.autobahn.core.screen.PaneContent

/** The Android app categories used by the background settings. */
enum class AppCategory(val pauseByDefault: Boolean = false) {
    GAMES(true), AUDIO, VIDEO, OTHER;

    companion object {
        val pausedByDefault = entries.filter { it.pauseByDefault }.toSet()
    }
}

/** An app the launcher can start. */
data class LaunchableApp(val packageName: String, val label: String, val category: AppCategory = AppCategory.OTHER)

/** The launchable apps on this device. Read on demand, off the startup path. */
fun interface LaunchableApps {
    fun list(): List<LaunchableApp>
}

/** The sentences a capability refusal shows; the Android side reads them from string resources. */
interface CapabilityMessages {
    fun notInstalled(label: String): String

    /** An app running in a pane while App windows mode is off: how to turn it on. */
    fun needsAppWindows(label: String): String
}

/**
 * What this build can show. Own windows and empty panes always; an installed app only while App windows mode is on
 * ([appWindowsOn]), otherwise refused with a sentence saying how to turn it on. The edit pipeline asks this at its
 * capability stage, so every source (touch, assistant, automation) gets the same answer.
 */
class AppCapabilityCheck(
    private val installed: InstalledApps,
    private val messages: CapabilityMessages,
    private val appWindowsOn: () -> Boolean = { false },
) : CapabilityCheck {
    override fun check(content: PaneContent): CapabilityVerdict = when (content) {
        is PaneContent.Tile, PaneContent.Empty -> CapabilityVerdict.Supported
        is PaneContent.App -> {
            val label = content.label ?: content.packageName
            when {
                !installed.isInstalled(content.packageName) -> CapabilityVerdict.Unsupported(messages.notInstalled(label))
                !appWindowsOn() -> CapabilityVerdict.Unsupported(messages.needsAppWindows(label), passing = true)
                else -> CapabilityVerdict.Supported
            }
        }
    }
}
