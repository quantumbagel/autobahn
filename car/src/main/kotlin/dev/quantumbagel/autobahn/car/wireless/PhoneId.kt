// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.wireless

import android.content.Context
import androidx.core.content.edit
import dev.quantumbagel.autobahn.link.wireless.PhoneIdentity
import java.util.UUID

/**
 * What cars know this phone by over wireless. Random, made once and kept, so a car that was told yes recognizes the
 * phone next time. Touches the disk: call off the main thread.
 */
internal fun phoneIdentity(context: Context): PhoneIdentity {
    val prefs = context.getSharedPreferences("autobahn-wireless", Context.MODE_PRIVATE)
    val id = prefs.getString("phone", null) ?: UUID.randomUUID().toString().also { prefs.edit { putString("phone", it) } }
    return PhoneIdentity(serial = id.filter(Char::isLetterOrDigit).take(16).uppercase(), id = id)
}
