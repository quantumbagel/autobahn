// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.panes

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.core.geometry.DisplayProfile
import dev.quantumbagel.autobahn.home.AppPaneAction
import dev.quantumbagel.autobahn.home.InstalledPackages
import dev.quantumbagel.autobahn.home.SurfaceIntent
import dev.quantumbagel.autobahn.render.AppPaneRenderer
import dev.quantumbagel.autobahn.render.PaneModel
import dev.quantumbagel.autobahn.theme.Dash
import dev.quantumbagel.autobahn.theme.LocalPalette
import dev.quantumbagel.autobahn.theme.toColor
import dev.quantumbagel.autobahn.ui.DashSurface
import dev.quantumbagel.autobahn.ui.LocalDashSurface
import dev.quantumbagel.autobahn.ui.SecondaryButton

/**
 * App windows through [apps]; one whose app is not on this device says so instead, with a way on. A layout keeps the
 * window of such an app ([dev.quantumbagel.autobahn.core.edit.EditOp.keepsMissingApps]). Everything else a window says
 * about its app is [WindowCovers]'.
 */
class MissingAppWindow(
    private val installed: () -> InstalledPackages,
    private val apps: AppPaneRenderer,
) : AppPaneRenderer {
    @Composable
    override fun Content(
        render: AppPaneRender, pane: PaneModel, profile: DisplayProfile, send: (SurfaceIntent) -> Unit,
    ) {
        val packages = remember { installed() }
        val changes by packages.changes.collectAsStateWithLifecycle()
        val there = remember(render.packageName, changes) { packages.isInstalled(render.packageName) }
        if (there) apps.Content(render, pane, profile, send)
        else NotInstalled(render.label) { send(SurfaceIntent.AppPaneButton(pane.id, it)) }
    }
}

@Composable
private fun NotInstalled(app: String, onAction: (AppPaneAction) -> Unit) {
    val palette = LocalPalette.current
    val type = MaterialTheme.typography
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(Dash.space2),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dash.space2),
        ) {
            Text(
                stringResource(R.string.window_not_installed, app),
                style = type.titleMedium, color = palette.onSurface.toColor(), textAlign = TextAlign.Center,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            // The store is on the phone.
            if (LocalDashSurface.current == DashSurface.CAR) Text(
                stringResource(R.string.window_on_phone), style = type.bodyLarge,
                color = palette.onSurfaceMuted.toColor(), textAlign = TextAlign.Center,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Dash.space2, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(Dash.space2),
            ) {
                SecondaryButton(stringResource(R.string.window_install), { onAction(AppPaneAction.INSTALL) })
                SecondaryButton(stringResource(R.string.window_choose), { onAction(AppPaneAction.CHOOSE) })
            }
        }
    }
}

/** The app's page in whichever store this phone has. */
internal fun storeIntent(packageName: String): Intent = Intent(Intent.ACTION_VIEW, "market://details?id=$packageName".toUri())

/** Opens [storeIntent]. False when there is no store. */
internal fun openStore(context: Context, packageName: String): Boolean = try {
    context.startActivity(storeIntent(packageName))
    true
} catch (e: ActivityNotFoundException) {
    false
}
