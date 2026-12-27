// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.DeadObjectException
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import android.util.Log
import dev.quantumbagel.autobahn.windows.companion.HelperStarterService
import dev.quantumbagel.autobahn.windows.wire.IHelperStarter
import dev.quantumbagel.autobahn.windows.wire.Wire
import rikka.shizuku.Shizuku
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The [ShizukuGateway] that talks to Shizuku through its public client API (`rikka.shizuku.Shizuku`): binder
 * listeners, `pingBinder`, `isPreV11`, `getVersion`, `getUid`, `checkSelfPermission`, `requestPermission`,
 * `shouldShowRequestPermissionRationale`, and a UserService ([HelperStarterService]) bound once per Turn on and
 * removed again. No `newProcess`, no reflection.
 */
class ShizukuClient(context: Context) : ShizukuGateway {
    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())

    override fun isInstalled(): Boolean = try {
        context.packageManager.getPackageInfo(MANAGER_PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    override fun binderAlive(): Boolean = Shizuku.pingBinder()
    override fun isPreV11(): Boolean = Shizuku.isPreV11()
    override fun serverVersion(): Int = Shizuku.getVersion()
    override fun uid(): Int = Shizuku.getUid()
    override fun permissionGranted(): Boolean = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    override fun permanentlyDenied(): Boolean = Shizuku.shouldShowRequestPermissionRationale()
    override fun requestPermission() = Shizuku.requestPermission(REQUEST_CODE)

    override fun openShizuku(): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(MANAGER_PACKAGE) ?: return false
        return try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "could not open Shizuku: $e")
            false
        }
    }

    override fun openDownload(): Boolean = DOWNLOADS.any { address ->
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(address)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (e: RuntimeException) {
            // No store or no browser on this phone, or it refused.
            Log.w(TAG, "could not open where Shizuku is offered: ${e.javaClass.simpleName}")
            false
        }
    }

    override fun listen(listener: ShizukuGateway.Listener): AutoCloseable {
        val received = Shizuku.OnBinderReceivedListener { listener.onBinderReceived() }
        val dead = Shizuku.OnBinderDeadListener { listener.onBinderDead() }
        val result = Shizuku.OnRequestPermissionResultListener { code, grant ->
            if (code == REQUEST_CODE) listener.onPermissionResult(grant == PackageManager.PERMISSION_GRANTED)
        }
        Shizuku.addBinderReceivedListener(received, main)
        Shizuku.addBinderDeadListener(dead, main)
        Shizuku.addRequestPermissionResultListener(result, main)
        return AutoCloseable {
            Shizuku.removeBinderReceivedListener(received)
            Shizuku.removeBinderDeadListener(dead)
            Shizuku.removeRequestPermissionResultListener(result)
        }
    }

    override fun runStarter(apkPath: String): StarterOutcome {
        check(Looper.myLooper() != Looper.getMainLooper()) { "not on the main thread" }
        val args = Shizuku.UserServiceArgs(ComponentName(context.packageName, HelperStarterService::class.java.name))
            .tag(Wire.STARTER_TAG)
            .version(starterVersion())
            // Ends with the app's process; never kept as a daemon of Shizuku's.
            .daemon(false)
            .debuggable(false)
            .processNameSuffix(PROCESS_SUFFIX)
        val answers = LinkedBlockingQueue<Any>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                answers.offer(service ?: GONE)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                answers.offer(GONE)
            }
        }
        val dead = Shizuku.OnBinderDeadListener { answers.offer(GONE) }
        Shizuku.addBinderDeadListener(dead, main)
        var bound = false
        try {
            try {
                Shizuku.bindUserService(args, connection)
                bound = true
            } catch (_: SecurityException) {
                return StarterOutcome.NotAllowed
            } catch (e: RuntimeException) {
                return if (Shizuku.pingBinder()) StarterOutcome.Broken("bind: $e") else StarterOutcome.ShizukuGone
            }
            val answer = answers.poll(BIND_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                ?: return StarterOutcome.Broken("the starter was not connected within $BIND_TIMEOUT_MS ms")
            val binder = answer as? IBinder ?: return StarterOutcome.ShizukuGone
            val reply = try {
                IHelperStarter.Stub.asInterface(binder).start(apkPath)
            } catch (e: DeadObjectException) {
                return if (Shizuku.pingBinder()) StarterOutcome.Broken("the starter ended: $e") else StarterOutcome.ShizukuGone
            } catch (e: RemoteException) {
                return StarterOutcome.Broken("start: $e")
            } catch (e: RuntimeException) {
                return StarterOutcome.Broken("start: $e")
            }
            return outcome(reply)
        } finally {
            Shizuku.removeBinderDeadListener(dead)
            if (bound) {
                try {
                    Shizuku.unbindUserService(args, connection, true)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "could not remove the starter: $e")
                }
            }
        }
    }

    private fun outcome(reply: Bundle?): StarterOutcome {
        if (reply == null) return StarterOutcome.Broken("the starter answered nothing")
        reply.getString(Wire.STARTER_KEY_REFUSED)?.let { return StarterOutcome.Refused(it) }
        val lines = reply.getStringArray(Wire.STARTER_KEY_LINES)?.take(Wire.STARTER_MAX_LINES).orEmpty()
        if (reply.getBoolean(Wire.STARTER_KEY_TIMED_OUT)) return StarterOutcome.TimedOut(lines)
        if (!reply.containsKey(Wire.STARTER_KEY_STATUS)) return StarterOutcome.Broken("the starter reported no status")
        return StarterOutcome.Ran(reply.getInt(Wire.STARTER_KEY_STATUS), lines)
    }

    /** The app's version code, so a starter of an older install is never reused by Shizuku. */
    private fun starterVersion(): Int = try {
        context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()
    } catch (_: PackageManager.NameNotFoundException) {
        0
    }

    private companion object {
        const val TAG = "AutobahnWindows"

        /** The Shizuku app (`ShizukuProvider.MANAGER_APPLICATION_ID`); declared in the module's `<queries>`. */
        const val MANAGER_PACKAGE = "moe.shizuku.privileged.api"

        /** The store's page first; a phone without a store gets Shizuku's own site. */
        val DOWNLOADS = listOf("market://details?id=$MANAGER_PACKAGE", "https://shizuku.rikka.app/download/")
        const val REQUEST_CODE = 2000
        const val PROCESS_SUFFIX = "helper-starter"
        const val BIND_TIMEOUT_MS = 15_000L
        val GONE = Any()
    }
}
