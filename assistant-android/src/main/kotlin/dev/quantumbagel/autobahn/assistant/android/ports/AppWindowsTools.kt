// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.session.LivePlacementWrapper
import dev.quantumbagel.autobahn.assistant.tools.WindowPlaceTool
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import kotlinx.serialization.json.JsonPrimitive

/**
 * Carries "App windows exist but are off" to the model, which `:assistant`'s ports cannot express: `InstalledApp` has
 * no field for a mode that exists but is unavailable, and `ReferenceResolver` builds an app pane from the modes
 * available *now* (`bestMode`), so with the mode off a placement asks for a shortcut pane. Two thin decorators, nothing
 * else changes:
 *
 * - `installed_apps`: the result gets the fact [FIELD] (`on`, `off`, `unsupported`), once for all apps.
 * - `window_place` and `sets`: a *new* app window that would only be a shortcut, while the mode exists but is off or unsupported,
 *   is answered `UNSUPPORTED` with that hint and nothing is submitted. Everything else (an `EMBEDDED` pane, an app
 *   already on screen, a tile, a host without the mode) goes to the real tool and `:core`'s own capability check,
 *   which reads the live mode again, so a mode that drops in between is refused there.
 *
 * Hosts with [AppPaneHosting.NONE] see exactly the old behaviour.
 */
object AppWindowsTools {
    const val FIELD: String = "app_windows"
    const val INSTALLED_APPS: String = "installed_apps"
    const val WINDOW_PLACE: String = "window_place"
    const val SETS: String = "sets"

    fun adapt(registry: ToolRegistry, hosting: AppPaneHosting, catalog: AndroidAppCatalog): ToolRegistry =
        ToolRegistry.of(
            registry.all.map { t ->
                when (t.name) {
                    INSTALLED_APPS -> InstalledAppsWithHint(t, hosting)
                    WINDOW_PLACE, SETS -> PlaceWithHint(t, hosting, catalog)
                    else -> t
                }
            },
        )

    internal fun hint(e: EmbeddedPanes): AppWindowsHint? = when (e) {
        EmbeddedPanes.Off -> AppWindowsHint.OFF
        is EmbeddedPanes.Unsupported -> AppWindowsHint.UNSUPPORTED
        EmbeddedPanes.Available, EmbeddedPanes.Absent -> null
    }

    internal fun state(e: EmbeddedPanes): String? = when (e) {
        EmbeddedPanes.Available -> "on"
        EmbeddedPanes.Off -> "off"
        is EmbeddedPanes.Unsupported -> "unsupported"
        EmbeddedPanes.Absent -> null
    }
}

private class InstalledAppsWithHint(private val inner: Tool, private val hosting: AppPaneHosting) : Tool by inner {
    override val ownFields get() = inner.ownFields + AppWindowsTools.FIELD

    override val guidance: String
        get() = listOfNotNull(
            inner.guidance,
            "When ${AppWindowsTools.FIELD} is off, apps could run in a window once the person turns App windows on in Settings, App windows; say that rather than only refusing.",
        ).joinToString(" ")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val r = inner.execute(args, ctx)
        val state = AppWindowsTools.state(hosting.embedded()) ?: return r
        return r.copy(facts = r.facts + (AppWindowsTools.FIELD to JsonPrimitive(state)))
    }
}

private class PlaceWithHint(
    private val inner: Tool,
    private val hosting: AppPaneHosting,
    private val catalog: AndroidAppCatalog,
) : Tool by inner, LivePlacementWrapper {
    override val placement = inner as? WindowPlaceTool
    override val ownFields get() = inner.ownFields + setOf(AppWindowsTools.FIELD, "unsupported_reason")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val new = (listOfNotNull(args.content("app")) + args.contents("apps"))
            .firstOrNull { it.existingPane == null && (it.content as? PaneContent.App)?.mode == HostingMode.SHORTCUT }
        val app = new?.content as? PaneContent.App
        if (app != null) {
            val now = hosting.embedded()
            val hint = AppWindowsTools.hint(now)
            val launchable =
                catalog.installed().any { it.packageName == app.packageName && HostingMode.SHORTCUT in it.hostingModes }
            if (hint != null && launchable) {
                val message = when (hint) {
                    AppWindowsHint.OFF ->
                        "${app.packageName} can run in a window only with App windows on, and App windows are off. The person can turn them on in Settings, App windows. Nothing was changed."

                    AppWindowsHint.UNSUPPORTED ->
                        "${app.packageName} cannot run in a window on this phone: App windows are not supported here. Nothing was changed."
                }
                val facts = buildMap {
                    if (inner is WindowPlaceTool) put("app", JsonPrimitive("app:${app.packageName}"))
                    put(AppWindowsTools.FIELD, JsonPrimitive(hint.wire))
                    (now as? EmbeddedPanes.Unsupported)?.let { put("unsupported_reason", JsonPrimitive(it.reason)) }
                }
                return ctx.result(this, ResultStatus.UNSUPPORTED, message, facts = facts)
            }
        }
        return inner.execute(args, ctx)
    }
}
