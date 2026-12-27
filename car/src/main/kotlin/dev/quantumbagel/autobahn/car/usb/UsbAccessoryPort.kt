// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import dev.quantumbagel.autobahn.link.state.AccessoryPort
import dev.quantumbagel.autobahn.link.transport.LinkTransport
import dev.quantumbagel.autobahn.link.transport.StreamTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

fun UsbAccessory.facts(): AccessoryFacts = AccessoryFacts(manufacturer, model, version)

/**
 * `:link`'s [AccessoryPort] over `UsbManager`, for the accessory Android handed us ([accessory] is set by the service
 * before each attach). Every step is reported to [observe] so the explanation can say exactly where it stopped.
 */
class UsbAccessoryPort(
    private val context: Context,
    private val observe: (UsbObservation) -> Unit,
) : AccessoryPort {
    private val usb: UsbManager = context.getSystemService(UsbManager::class.java)

    @Volatile
    var accessory: UsbAccessory? = null

    /** Which accessory a session already opened, so a stale handle is not reused ([AccessoryHandles]). */
    val handles get() = processHandles

    fun hasPermission(a: UsbAccessory): Boolean = runCatching { usb.hasPermission(a) }.getOrDefault(false)

    /** Android's own instance of [claimed] if it is currently attached and a car, else why not. */
    fun verify(claimed: UsbAccessory, linkLive: Boolean): AttachCheck.Result<UsbAccessory> = AttachCheck.check(
        UsbManager.ACTION_USB_ACCESSORY_ATTACHED, claimed,
        runCatching { usb.accessoryList?.toList() }.getOrNull().orEmpty(),
        isCar = { AccessoryFilter.matches(it.manufacturer, it.model) },
        linkLive = linkLive,
    )

    private val permissionWait = PermissionWait()

    /**
     * Asks the person (Android's prompt on the phone's screen) and waits at most a minute: the answer, a detach of the
     * accessory, the time limit or [abandonPermission] ends the wait, each recorded as its own [PermissionOutcome].
     */
    override suspend fun requestPermission(): Boolean {
        val a = accessory ?: return false.also { observe(UsbObservation.PermissionAnswered(PermissionOutcome.REQUEST_FAILED)) }
        if (hasPermission(a)) return true.also { observe(UsbObservation.PermissionAnswered(PermissionOutcome.GRANTED)) }
        observe(UsbObservation.PermissionRequested)
        val outcome = permissionWait.await(AndroidPermissionRequester(context, usb, a))
        currentCoroutineContext().ensureActive()
        observe(UsbObservation.PermissionAnswered(outcome))
        return outcome == PermissionOutcome.GRANTED
    }

    /** The link no longer waits for the prompt (Stop, detach, the service ending): end the wait and unregister. */
    fun abandonPermission() = permissionWait.abandon()

    override suspend fun open(): LinkTransport? {
        val a = accessory ?: return null
        val claim = handles.claim(a)
        if (claim == null) {
            observe(UsbObservation.OpenResult(opened = false, reuseRefused = true))
            return null
        }
        // A Binder call can return a descriptor after Stop; withContext can discard its return value.
        var opened: ParcelFileDescriptor? = null
        var handedOff = false
        try {
            withContext(Dispatchers.IO) { opened = runCatching { usb.openAccessory(a) }.getOrNull() }
            currentCoroutineContext().ensureActive()
            observe(UsbObservation.OpenResult(opened != null))
            return opened?.let { wrap(it).also { handedOff = true } }
        } finally {
            if (opened == null) handles.failed(claim)
            else if (!handedOff) closeDescriptor(checkNotNull(opened))
        }
    }

    /**
     * After a drop, the car Android lists now. [AccessoryHandles] normally refuses a connection that already carried a
     * session, because it may begin with that session's leftovers. A reconnect may use it: leftovers only make that
     * attempt fail, the number of attempts is bounded, and the person is told about the drop, not about them.
     */
    override suspend fun reopen(): LinkTransport? {
        val car = scan().first?.takeIf(::hasPermission) ?: return null
        accessory = car
        handles.detached()
        return open()
    }

    /** All accessories Android currently lists, and whether we may use the first matching one. */
    fun scan(): Pair<UsbAccessory?, List<AccessoryFacts>> {
        val list = runCatching { usb.accessoryList?.toList() }.getOrNull().orEmpty()
        val match = list.firstOrNull { AccessoryFilter.matches(it.manufacturer, it.model) }
        observe(UsbObservation.Scan(list.map { it.facts() }, match?.let(::hasPermission)))
        return match to list.map { it.facts() }
    }

    companion object {
        private val processHandles = AccessoryHandles<UsbAccessory>()
        internal const val REQUEST_PERMISSION = 0x4a11
        private val watching = AtomicBoolean()

        /**
         * Notices a cable pulled while no session runs, for the life of the process: the next "Connect via USB" may then use
         * the car even if Android gave the new attach to another app or to nobody.
         */
        fun watchForReplug(context: Context) {
            if (!watching.compareAndSet(false, true)) return
            val gone = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    if (intent.action == UsbManager.ACTION_USB_ACCESSORY_DETACHED) processHandles.detached()
                }
            }
            ContextCompat.registerReceiver(
                context.applicationContext, gone, IntentFilter(UsbManager.ACTION_USB_ACCESSORY_DETACHED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        }

        /**
         * The accessory descriptor as a [StreamTransport] ([AccessoryStreams]): `Os.read`/`Os.write` on the descriptor,
         * 16 KiB reads, one `write(2)` per frame, a zero-length read retried (not taken for end of stream), an errno
         * passed on as an IOException naming it (EIO/ENODEV count as the car going away).
         * Close order (inside `StreamTransport.close`): mark closed → the input and output streams (they do not own
         * the descriptor: nothing happens) → `ParcelFileDescriptor.close()`, the only close of the descriptor. In libcore
         * (knowledge, not observed here) that invalidates the `FileDescriptor` first, then signals any thread blocked in
         * a read or write on it, then closes the number: the blocked read fails (classified as a local close, since the
         * transport is already marked closed), and a write that comes after fails with EBADF instead of reaching a
         * descriptor number the process may have reused.
         */
        fun wrap(pfd: ParcelFileDescriptor): StreamTransport {
            val fd = pfd.fileDescriptor
            return AccessoryStreams.transport(
                read = { b, off, len -> errno { Os.read(fd, b, off, len) } },
                write = { b, off, len -> errno { Os.write(fd, b, off, len) } },
                onClose = { closeDescriptor(pfd) },
            )
        }

        private inline fun errno(call: () -> Int): Int = try {
            call()
        } catch (e: ErrnoException) {
            throw IOException(e.message, e) // "read failed: EIO (I/O error)": StreamTransport reads the errno name
        }

        private fun closeDescriptor(pfd: ParcelFileDescriptor) {
            try {
                pfd.close()
            } catch (e: IOException) {
                // Closing is the last step of a teardown that already happened; nothing is left to release.
                android.util.Log.w("autobahn-car", "closing the accessory descriptor: ${e.javaClass.simpleName}")
            }
        }

        /** Labels of other installed apps that may take the car's accessory (one of them may be the default handler). */
        fun otherHandlers(context: Context): List<String> =
            otherApps(context)?.filter { it.mayTakeCar }?.map { it.label }?.distinct().orEmpty()

        /**
         * What the pre-flight check can see now, with no special access: whether the phone has USB accessory mode,
         * the accessories `UsbManager` lists, whether Autobahn holds permission for the car among them, and the other
         * apps that declare the accessory-attached intent (with their accessory filter) or are known projection apps,
         * as the manifest's `<queries>` lets Autobahn see them. A part that cannot be read is null. Reads package
         * metadata: call off the main thread.
         */
        fun preflight(context: Context): PreflightFacts {
            val usb: UsbManager? = context.getSystemService(UsbManager::class.java)
            val listed = try {
                usb?.accessoryList?.toList().orEmpty()
            } catch (e: RuntimeException) {
                null
            }
            val car = listed?.firstOrNull { AccessoryFilter.matches(it.manufacturer, it.model) }
            val permitted = try {
                car?.let { usb?.hasPermission(it) }
            } catch (e: RuntimeException) {
                null
            }
            return PreflightFacts(
                accessorySupported = context.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_ACCESSORY),
                accessories = listed?.map { it.facts() },
                permitted = permitted,
                others = otherApps(context),
            )
        }

        private fun otherApps(context: Context): List<OtherHandler>? = try {
            val pm = context.packageManager
            val intent = Intent(UsbManager.ACTION_USB_ACCESSORY_ATTACHED)
            @Suppress("DEPRECATION") // the flags overload is API 33; the int one is the same query on every level
            val declaring = pm.queryIntentActivities(intent, PackageManager.GET_META_DATA or PackageManager.MATCH_ALL)
                .map { it.activityInfo }
                .filter { it.packageName != context.packageName }
                .groupBy { it.packageName }
                .map { (pkg, activities) ->
                    OtherHandler(
                        label = activities.first().applicationInfo.loadLabel(pm).toString(),
                        packageName = pkg,
                        entries = activities.map { filterOf(pm, it) }.let { all -> if (all.any { it == null }) null else all.flatMap { it!! } },
                        knownProjectionApp = pkg in CarPreflight.KNOWN_PROJECTION_APPS,
                    )
                }
            // A known projection app that is installed but has no enabled activity for the intent: said, not blamed.
            val known = CarPreflight.KNOWN_PROJECTION_APPS.filter { pkg -> declaring.none { it.packageName == pkg } }
                .mapNotNull { pkg ->
                    installedLabel(pm, pkg)?.let { OtherHandler(it, pkg, emptyList(), knownProjectionApp = true, listed = false) }
                }
            declaring + known
        } catch (e: RuntimeException) {
            null
        }

        private fun installedLabel(pm: PackageManager, pkg: String): String? = try {
            @Suppress("DEPRECATION") // as above: the flags overload is API 33
            pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }

        /** The `<usb-accessory>` entries of [activity]'s accessory filter, or null when it cannot be read. */
        private fun filterOf(pm: PackageManager, activity: ActivityInfo): List<AccessoryFilterEntry>? {
            val parser = try {
                activity.loadXmlMetaData(pm, UsbManager.ACTION_USB_ACCESSORY_ATTACHED)
            } catch (e: RuntimeException) {
                null
            } ?: return null
            return try {
                buildList {
                    var event = parser.next()
                    while (event != XmlPullParser.END_DOCUMENT) {
                        if (event == XmlPullParser.START_TAG && parser.name == "usb-accessory") {
                            add(
                                AccessoryFilterEntry(
                                    parser.getAttributeValue(null, "manufacturer"),
                                    parser.getAttributeValue(null, "model"),
                                    parser.getAttributeValue(null, "version"),
                                ),
                            )
                        }
                        event = parser.next()
                    }
                }
            } catch (e: XmlPullParserException) {
                null
            } catch (e: java.io.IOException) {
                null
            } finally {
                parser.close()
            }
        }

    }
}

/**
 * The prompt over `UsbManager`: one receiver for the answer (our own explicit, mutable `PendingIntent`: `UsbManager`
 * adds `EXTRA_PERMISSION_GRANTED` to it, so it must be mutable, which Android 12+ requires saying and Android 14+ allows
 * only for an explicit intent; the package is set), one for the accessory's detach. Both are registered not exported
 * (`ContextCompat` passes `RECEIVER_NOT_EXPORTED` on Android 13+ and uses a signature permission before that; the answer
 * is sent with this app's identity and the detach by the system, so both still arrive).
 */
private class AndroidPermissionRequester(
    private val context: Context,
    private val usb: UsbManager,
    private val accessory: UsbAccessory,
) : PermissionRequester {
    private var pending: PendingIntent? = null
    private val action = "${context.packageName}.car.USB_PERMISSION." + UUID.randomUUID()

    override fun register(onAnswer: (Boolean) -> Unit, onDetached: () -> Unit): AutoCloseable {
        val answer = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.action != action) return
                val which = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
                if (which != accessory) return
                onAnswer(intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) &&
                    runCatching { usb.hasPermission(accessory) }.getOrDefault(false))
            }
        }
        val gone = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                if (intent.action != UsbManager.ACTION_USB_ACCESSORY_DETACHED) return
                val which = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
                if (which == null || which == accessory) onDetached()
            }
        }
        ContextCompat.registerReceiver(context, answer, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            ContextCompat.registerReceiver(
                context, gone, IntentFilter(UsbManager.ACTION_USB_ACCESSORY_DETACHED), ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        } catch (e: RuntimeException) {
            context.unregisterReceiver(answer)
            throw e
        }
        return AutoCloseable {
            runCatching { pending?.cancel() }
            pending = null
            try {
                context.unregisterReceiver(answer)
            } finally {
                context.unregisterReceiver(gone)
            }
        }
    }

    override fun request() {
        val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(
            context, UsbAccessoryPort.REQUEST_PERMISSION, Intent(action).setPackage(context.packageName),
            mutable or PendingIntent.FLAG_ONE_SHOT,
        )
        pending = pi
        usb.requestPermission(accessory, pi)
    }
}
