// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.ports

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract.CommonDataKinds.Nickname
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.Contacts
import android.provider.ContactsContract.Data
import android.telecom.TelecomManager
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.port.Contact
import dev.quantumbagel.autobahn.assistant.port.ContactNumber
import dev.quantumbagel.autobahn.assistant.port.ContactsPort
import dev.quantumbagel.autobahn.assistant.port.NumberKind
import dev.quantumbagel.autobahn.assistant.port.Texted
import dev.quantumbagel.autobahn.assistant.port.TextingPort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

private fun Context.may(permission: String) =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

/** Said once where something is missing, also in the car, where nobody can allow it. */
private fun Context.unless(allowed: Boolean, @StringRes words: Int): String? = if (allowed) null else getString(words)

/** The phone's contacts, read anew for every request and never kept. */
class AndroidContacts(private val context: Context) : ContactsPort {
    override val off: String? get() = context.unless(context.may(Manifest.permission.READ_CONTACTS), R.string.assistant_people_no_contacts)

    private class Entry(val name: String, val starred: Boolean) {
        val numbers = ArrayList<ContactNumber>()
        val also = ArrayList<String>()
    }

    override suspend fun all(): List<Contact> = withContext(Dispatchers.IO) {
        val all = LinkedHashMap<String, Entry>()
        rows(
            Phone.CONTENT_URI, null, Phone.LOOKUP_KEY, Phone.DISPLAY_NAME_PRIMARY, Phone.STARRED, Phone.NUMBER, Phone.TYPE, Phone.IS_SUPER_PRIMARY,
        ) { c ->
            val name = c.text(1) ?: return@rows
            val number = c.text(3) ?: return@rows
            val kind = kind(c.getInt(4)) ?: return@rows
            all.getOrPut(c.getString(0)) { Entry(name, c.getInt(2) != 0) }.numbers += ContactNumber(number, kind, preferred = c.getInt(5) != 0)
        }
        // Those without a number too, or a name that is there would be called missing.
        rows(Contacts.CONTENT_URI, "${Contacts.HAS_PHONE_NUMBER} = 0", Contacts.LOOKUP_KEY, Contacts.DISPLAY_NAME_PRIMARY, Contacts.STARRED) { c ->
            val name = c.text(1)?.takeIf { '@' !in it } ?: return@rows
            all.getOrPut(c.getString(0)) { Entry(name, c.getInt(2) != 0) }
        }
        rows(Data.CONTENT_URI, "${Data.MIMETYPE} = '${Nickname.CONTENT_ITEM_TYPE}'", Data.LOOKUP_KEY, Nickname.NAME) { c ->
            c.text(1)?.let { all[c.getString(0)]?.also?.add(it) }
        }
        all.map { (key, e) -> Contact(key, e.name, e.numbers.distinctBy { PhoneNumberUtils.stripSeparators(it.number) }, e.also, e.starred) }
    }

    private fun rows(uri: Uri, where: String?, vararg columns: String, each: (Cursor) -> Unit) {
        // A provider that doesn't answer isn't an empty address book.
        val cursor = checkNotNull(context.contentResolver.query(uri, columns, where, null, null)) { "the contacts did not answer" }
        cursor.use { c ->
            var left = MOST
            while (left-- > 0 && c.moveToNext()) if (c.getString(0) != null) each(c)
        }
    }

    private fun Cursor.text(column: Int): String? = getString(column)?.trim()?.take(MAX_TEXT)?.ifEmpty { null }

    /** Null for a fax or a pager, which nobody means. */
    private fun kind(type: Int): NumberKind? = when (type) {
        Phone.TYPE_HOME -> NumberKind.HOME
        Phone.TYPE_MOBILE -> NumberKind.MOBILE
        Phone.TYPE_WORK, Phone.TYPE_WORK_MOBILE, Phone.TYPE_COMPANY_MAIN -> NumberKind.WORK
        Phone.TYPE_FAX_HOME, Phone.TYPE_FAX_WORK, Phone.TYPE_OTHER_FAX, Phone.TYPE_PAGER, Phone.TYPE_WORK_PAGER -> null
        else -> NumberKind.OTHER
    }

    private companion object {
        const val MOST = 20_000
        const val MAX_TEXT = 100
    }
}

/** Text messages through Android's own SMS service. They then stand in the phone's messages app like any other. */
class AndroidTexting(private val context: Context) : TextingPort {
    override val off: String?
        get() = context.unless(context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY), R.string.assistant_people_no_texting_here)
            ?: context.unless(context.may(Manifest.permission.SEND_SMS), R.string.assistant_people_no_texting)

    override suspend fun send(number: String, text: String, handed: () -> Unit): Texted {
        val manager = manager() ?: return Texted.Failed(context.getString(R.string.assistant_people_no_sim))
        // Nobody else can know the name, and the receiver takes nothing from other apps.
        val action = "${context.packageName}.TEXTED.${UUID.randomUUID()}"
        val results = Channel<Int>(Channel.UNLIMITED)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                results.trySend(resultCode)
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            val parts = manager.divideMessage(text)
            val sent = parts.indices.map {
                PendingIntent.getBroadcast(
                    context, it, Intent(action).setPackage(context.packageName), PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
                )
            }
            try {
                manager.sendMultipartTextMessage(PhoneNumberUtils.stripSeparators(number), null, parts, ArrayList(sent), null)
            } catch (_: RuntimeException) {
                return Texted.Failed(context.getString(R.string.assistant_people_text_refused))
            }
            handed()
            val codes = ArrayList<Int>()
            withTimeoutOrNull(ANSWER_MS) { repeat(parts.size) { codes += results.receive() } }
            val failed = codes.firstOrNull { it != android.app.Activity.RESULT_OK }
            return when {
                failed != null -> Texted.Failed(context.getString(why(failed)), partly = codes.any { it == android.app.Activity.RESULT_OK })
                codes.size < parts.size -> Texted.Unknown
                else -> Texted.Sent
            }
        } finally {
            context.unregisterReceiver(receiver)
        }
    }

    /** On the SIM the person set for text messages, or without one the SIM for calls. Never on one that Autobahn picked. */
    private fun manager(): SmsManager? {
        val sim = listOf(SmsManager.getDefaultSmsSubscriptionId(), SubscriptionManager.getDefaultVoiceSubscriptionId())
            .firstOrNull { it != SubscriptionManager.INVALID_SUBSCRIPTION_ID } ?: return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) context.getSystemService(SmsManager::class.java)?.createForSubscriptionId(sim)
        else @Suppress("DEPRECATION") SmsManager.getSmsManagerForSubscriptionId(sim)
    }

    @StringRes
    private fun why(code: Int): Int = when (code) {
        SmsManager.RESULT_ERROR_NO_SERVICE, SmsManager.RESULT_ERROR_RADIO_OFF -> R.string.assistant_people_no_signal
        SmsManager.RESULT_ERROR_LIMIT_EXCEEDED -> R.string.assistant_people_text_limit
        else -> R.string.assistant_people_text_failed
    }

    private companion object {
        /** Less than a tool may take. */
        const val ANSWER_MS = 15_000L
    }
}

/** Calls through Android's telecom service: placing one, and answering or ending the one there is where its notification has no button. */
class AndroidTelecom(private val context: Context) {
    private val telecom get() = context.getSystemService(TelecomManager::class.java)
    private val phone get() = context.getSystemService(TelephonyManager::class.java)

    /** Why no call can be placed, or null. */
    val off: String?
        get() = context.unless(context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY), R.string.assistant_people_no_calls_here)
            ?: context.unless(context.may(Manifest.permission.CALL_PHONE), R.string.assistant_people_no_calls)

    /** Android's own answer, for the country the phone is in and its SIM. */
    fun emergency(number: String): Boolean {
        val digits = PhoneNumberUtils.stripSeparators(number)
        if (digits in EVERYWHERE) return true
        return try {
            phone?.isEmergencyNumber(digits) ?: (digits in COMMON)
        } catch (_: RuntimeException) {
            digits in COMMON
        }
    }

    /** 112 works on every mobile network but is not what people know in the countries that have 911. */
    val emergencyNumber: String
        get() = listOf(phone?.networkCountryIso, phone?.simCountryIso, context.resources.configuration.locales[0].country)
            .firstOrNull { !it.isNullOrBlank() }.let { if (it?.lowercase() in WITH_911) "911" else "112" }

    /** The phone's dialer with [number] in it. The person presses the button there. */
    fun dial(number: String): Boolean = try {
        context.startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: RuntimeException) {
        false
    }

    /** True once Android took it, which is no proof of a call. */
    @SuppressLint("MissingPermission") // [off] says so first, and a permission taken back meanwhile is an exception.
    fun place(number: String): Boolean = attempt {
        placeCall(Uri.fromParts("tel", number, null), Bundle())
        true
    }

    /** Whether [answer] and [end] can be asked for at all. */
    val controls: Boolean get() = context.may(Manifest.permission.ANSWER_PHONE_CALLS)

    // Deprecated for phone apps, which have calls of their own. For any other app there is nothing newer.
    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun answer(): Boolean = controls && attempt {
        acceptRingingCall()
        true
    }

    /** Ends the call, or declines the one that rings. Android never ends one to an emergency number this way. */
    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    fun end(): Boolean = controls && attempt { endCall() }

    private fun attempt(block: TelecomManager.() -> Boolean): Boolean = try {
        telecom?.block() == true
    } catch (_: RuntimeException) {
        false
    }

    private companion object {
        val EVERYWHERE = setOf("911", "112")

        /** Where Android can't say. */
        val COMMON = setOf("999", "000", "110", "118", "119")
        val WITH_911 = setOf("us", "ca", "mx", "pr", "ph", "ar", "cr", "do", "ec", "gt", "hn", "ni", "pa", "py", "sv", "uy", "ve")
    }
}
