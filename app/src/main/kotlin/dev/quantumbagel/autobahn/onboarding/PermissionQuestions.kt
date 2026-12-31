// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.onboarding

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.app.ActivityCompat

/** Opens a page of Android's settings. False: this device has none, or refused. */
internal fun Context.openAndroid(page: Intent): Boolean = try {
    startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (e: RuntimeException) {
    Log.w("Autobahn", "no settings screen: ${e.javaClass.simpleName}")
    false
}

/** Android's page about Autobahn, with its permissions, battery use and the way to allow restricted settings. */
internal fun Context.openAppInfo(): Boolean =
    openAndroid(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

/**
 * Asks for permissions, one question of Android's after another. [onAnswer] gets those that were refused without a question: Android
 * stops asking after the second no, and then only its settings help.
 */
@Composable
internal fun rememberPermissionQuestions(onAnswer: (refusedSilently: Set<String>) -> Unit): (List<String>) -> Unit {
    val activity: Activity? = LocalActivity.current
    fun explains(permission: String) = activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, permission)
    var refusedBefore by remember { mutableStateOf(emptyList<String>()) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        // Who chose the approximate location was asked: Android calls the precise one refused, and asks about it again.
        val approximate = answers[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        onAnswer(
            answers.filter { (permission, granted) ->
                !granted && permission !in refusedBefore && !explains(permission) && !(approximate && permission == Manifest.permission.ACCESS_FINE_LOCATION)
            }.keys,
        )
    }
    return remember(launcher, activity) {
        { permissions ->
            refusedBefore = permissions.filter(::explains)
            launcher.launch(permissions.toTypedArray())
        }
    }
}

/**
 * Asks for Autobahn's own notifications. The result says whether Android can still show its question: false on Android 12
 * and older, where there is none. After it was refused for good, this opens the settings that help.
 */
@Composable
internal fun rememberNotificationPermission(onAnswer: () -> Unit): () -> Boolean {
    val activity: Activity? = LocalActivity.current
    val ask = rememberPermissionQuestions { refused ->
        if (refused.isNotEmpty()) activity?.openAndroid(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName),
        )
        onAnswer()
    }
    return {
        val asks = activity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        if (asks) ask(listOf(Manifest.permission.POST_NOTIFICATIONS))
        asks
    }
}
