// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import dev.quantumbagel.autobahn.assistant.session.LivePlacementWrapper
import dev.quantumbagel.autobahn.assistant.tools.LayoutPlaceTool
import dev.quantumbagel.autobahn.assistant.tool.ResultStatus
import dev.quantumbagel.autobahn.assistant.tool.Tool
import dev.quantumbagel.autobahn.assistant.tool.ToolArgs
import dev.quantumbagel.autobahn.assistant.tool.ToolContext
import dev.quantumbagel.autobahn.assistant.tool.ToolRegistry
import dev.quantumbagel.autobahn.assistant.tool.ToolResult
import dev.quantumbagel.autobahn.assistant.tool.result
import dev.quantumbagel.autobahn.core.screen.HostingMode
import dev.quantumbagel.autobahn.core.screen.PaneContent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/**
 * Carries "App windows exist but are off" to the model, which `:assistant`'s ports cannot express: `InstalledApp` has
 * no field for a mode that exists but is unavailable, and `ReferenceResolver` builds an app pane from the modes
 * available *now* (`bestMode`), so with the mode off a placement asks for a shortcut pane. Two thin decorators, nothing
 * else changes:
 *
 * - `installed_apps`: each launchable app that cannot run in a pane now gets the field [FIELD] (`app_windows_off` or
 *   `app_windows_unsupported`), and the result the fact [FIELD] (`on`, `off`, `unsupported`).
 * - `layout_place`: a *new* app pane that would only be a shortcut, while the mode exists but is off or unsupported,
 *   is answered `UNSUPPORTED` with that hint and nothing is submitted. Everything else (an `EMBEDDED` pane, an app
 *   already on screen, a tile, a host without the mode) goes to the real tool and `:core`'s own capability check,
 *   which reads the live mode again, so a mode that drops in between is refused there.
 *
 * Hosts with [AppPaneHosting.NONE] see exactly the old behaviour.
 */
object AppWindowsTools {
    const val FIELD: String = "app_windows"
    const val INSTALLED_APPS: String = "installed_apps"
    const val LAYOUT_PLACE: String = "layout_place"

    fun adapt(registry: ToolRegistry, hosting: AppPaneHosting, catalog: AndroidAppCatalog): ToolRegistry =
        ToolRegistry.of(
            registry.all.map { t ->
                when (t.name) {
                    INSTALLED_APPS -> InstalledAppsWithHint(t, hosting)
                    LAYOUT_PLACE -> PlaceWithHint(t, hosting, catalog)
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
    override val guidance: String
        get() = listOfNotNull(
            inner.guidance,
            "An app whose ${AppWindowsTools.FIELD} is app_windows_off could run inside a pane once the person turns App windows on in Settings, App windows; say that rather than only refusing.",
        ).joinToString(" ")

    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val r = inner.execute(args, ctx)
        val now = hosting.embedded()
        val state = AppWindowsTools.state(now) ?: return r
        val hint = AppWindowsTools.hint(now)
        val items = if (hint == null) r.items else r.items.map { item ->
            val modes =
                (item.fields["hosting_modes"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
            // Only apps that can be launched, and that the inner read did not already see running in a pane.
            if ("shortcut" in modes && "embedded" !in modes) {
                item.copy(fields = item.fields + (AppWindowsTools.FIELD to JsonPrimitive(hint.wire)))
            } else {
                item
            }
        }
        return r.copy(items = items, facts = r.facts + (AppWindowsTools.FIELD to JsonPrimitive(state)))
    }
}

private class PlaceWithHint(
    private val inner: Tool,
    private val hosting: AppPaneHosting,
    private val catalog: AndroidAppCatalog,
) : Tool by inner, LivePlacementWrapper {
    override val placement = inner as? LayoutPlaceTool
    override suspend fun execute(args: ToolArgs, ctx: ToolContext): ToolResult {
        val c = args.content("content")
        val app = c?.content as? PaneContent.App
        if (app != null && c.existingPane == null && app.mode == HostingMode.SHORTCUT) {
            val now = hosting.embedded()
            val hint = AppWindowsTools.hint(now)
            val launchable =
                catalog.installed().any { it.packageName == app.packageName && HostingMode.SHORTCUT in it.hostingModes }
            if (hint != null && launchable) {
                val message = when (hint) {
                    AppWindowsHint.OFF ->
                        "${app.packageName} can run inside a pane only with App windows on, and App windows are off. The person can turn them on in Settings, App windows. Nothing was changed."

                    AppWindowsHint.UNSUPPORTED ->
                        "${app.packageName} cannot run inside a pane on this phone: App windows are not supported here. Nothing was changed."
                }
                val facts = buildMap {
                    put("content", JsonPrimitive("app:${app.packageName}"))
                    put(AppWindowsTools.FIELD, JsonPrimitive(hint.wire))
                    (now as? EmbeddedPanes.Unsupported)?.let { put("unsupported_reason", JsonPrimitive(it.reason)) }
                }
                return ctx.result(this, ResultStatus.UNSUPPORTED, message, facts = facts)
            }
        }
        return inner.execute(args, ctx)
    }
}
