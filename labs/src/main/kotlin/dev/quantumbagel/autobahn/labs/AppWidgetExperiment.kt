// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.labs

import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.Intent
import java.util.Locale

/**
 * E5: app widgets. Lists installed providers, then allocates a widget id through an [AppWidgetHost] and asks
 * `bindAppWidgetIdIfAllowed` for a clock widget. A `false` return is the expected "needs the user's consent"
 * answer; this experiment records the `ACTION_APPWIDGET_BIND` intent that would ask the user, but never launches it
 * (a consent dialog must be answered by a person) and never touches any permission or setting.
 */
class AppWidgetExperiment : BaseExperiment("E5", "Bind a stock clock widget through an AppWidgetHost") {
    override fun execute(context: Context, b: ResultBuilder) {
        b.api = "AppWidgetManager.getInstalledProviders() ; AppWidgetHost.allocateAppWidgetId() ; " +
                "AppWidgetManager.bindAppWidgetIdIfAllowed(appWidgetId, providerComponent) ; AppWidgetHost.deleteAppWidgetId"
        val manager = AppWidgetManager.getInstance(context)
        val pm = context.packageManager
        val providers = manager.installedProviders
        for (info in providers) {
            b.records += mapOf(
                "provider" to info.provider.flattenToShortString(),
                "label" to info.loadLabel(pm),
                "categories" to info.widgetCategory.toString(),
                "minSizePx" to "${info.minWidth}x${info.minHeight}",
                "configureActivity" to (info.configure?.flattenToShortString() ?: "none"),
                "resizeMode" to info.resizeMode.toString(),
            )
        }
        b.observe("installedProviders", providers.size)

        val clockPackage = Targets.clock(context).packageName
        val clockProvider = providers.firstOrNull { it.provider.packageName == clockPackage }
            ?: providers.firstOrNull { it.loadLabel(pm).lowercase(Locale.ROOT).contains("clock") }
        if (clockProvider == null) {
            b.observe("note", "no clock widget provider is installed; bind attempted on no widget")
            b.outcome = Outcome.TARGET_NOT_INSTALLED
            return
        }
        b.targetPackage = clockProvider.provider.packageName
        b.observe("provider", clockProvider.provider.flattenToShortString())
        bindAttempt(context, manager, clockProvider, b)
    }

    private fun bindAttempt(
        context: Context,
        manager: AppWidgetManager,
        provider: AppWidgetProviderInfo,
        b: ResultBuilder
    ) {
        val host = AppWidgetHost(context, HOST_ID)
        val id = host.allocateAppWidgetId()
        b.observe("allocatedAppWidgetId", id)
        try {
            val bound = manager.bindAppWidgetIdIfAllowed(id, provider.provider)
            b.observe("bindAppWidgetIdIfAllowed", bound)
            if (bound) {
                val view = host.createView(context, id, provider)
                b.observe("hostViewCreated", view != null)
                b.observe("contradictsDeskResearch", "bindAppWidgetIdIfAllowed returned true with no consent step")
                b.outcome = Outcome.SUPPORTED
            } else {
                val consent = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, provider.provider)
                val resolved = context.packageManager.resolveActivity(consent, 0)
                b.observe("consentIntentAction", consent.action)
                b.observe(
                    "consentIntentResolvesTo",
                    resolved?.activityInfo?.let { "${it.packageName}/${it.name}" } ?: "not visible to this app")
                b.observe("consentIntentLaunched", false)
                b.outcome = Outcome.CONSENT_REQUIRED
            }
        } catch (t: Throwable) {
            b.exception(t)
            b.outcome = if (t is SecurityException) Outcome.BLOCKED else Outcome.INCONCLUSIVE
        } finally {
            host.deleteAppWidgetId(id)
        }
    }

    private companion object {
        const val HOST_ID = 0x6C61
    }
}
