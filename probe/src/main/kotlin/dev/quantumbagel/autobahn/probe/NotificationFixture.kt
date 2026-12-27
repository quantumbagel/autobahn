// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.probe

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.TextView
import android.widget.Toast

/** No receiver, external input or automatic permission prompt. Only a deliberate tap can queue the fixture. */
internal object NotificationFixture {
    private const val CHANNEL = "probe.thread"
    private const val ID = 42
    private val main = Handler(Looper.getMainLooper())
    private var queued: Runnable? = null

    fun schedule(context: Context) {
        val app = context.applicationContext
        if (!permitted(app)) return hint(app, R.string.fixture_disabled)
        queued?.let(main::removeCallbacks)
        val post = Runnable {
            queued = null
            try {
                if (permitted(app)) post(app) else hint(app, R.string.fixture_disabled)
            } catch (_: RuntimeException) {
                hint(app, R.string.fixture_disabled)
            }
        }
        queued = post
        main.postDelayed(post, 8_000)
        hint(app, R.string.fixture_scheduled)
    }

    private fun hint(context: Context, res: Int) = Toast.makeText(context, res, Toast.LENGTH_SHORT).show()

    private fun permitted(app: Context) = (Build.VERSION.SDK_INT < 33 ||
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            app.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    private fun post(app: Context) {
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, app.getString(R.string.fixture_title),
            NotificationManager.IMPORTANCE_DEFAULT))
        val token = PendingIntent.getActivity(app, ID, Intent(app, FixtureThreadActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT or PendingIntent.FLAG_ONE_SHOT)
        val notification = Notification.Builder(app, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentTitle(app.getString(R.string.fixture_title))
            .setContentText(app.getString(R.string.fixture_body))
            .setContentIntent(token).setAutoCancel(true).setTimeoutAfter(60_000).build()
        manager.notify(ID, notification)
    }

    fun remove(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(ID)
}

/** Registered only by the debug manifest. A launcher-only fallback cannot show this marker. */
class FixtureThreadActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NotificationFixture.remove(this)
        setContentView(TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 24f
            setOnClickListener { finish() }
            addOnAttachStateChangeListener(object : android.view.View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: android.view.View) {
                    text = getString(R.string.fixture_marker, view.display.displayId)
                }
                override fun onViewDetachedFromWindow(view: android.view.View) = Unit
            })
        })
    }
}
