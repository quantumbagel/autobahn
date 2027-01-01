// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.windows

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import dev.quantumbagel.autobahn.windows.wire.IWindowsCompanion

/**
 * A caller that is not the app: an isolated process has a uid of its own. Transaction [CODE_TRY] carries the
 * companion's binder; the service calls it twice and answers its uid and what each call did.
 */
class ForeignCallerService : Service() {
    override fun onBind(intent: Intent?): IBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != CODE_TRY) return super.onTransact(code, data, reply, flags)
            val companion = IWindowsCompanion.Stub.asInterface(data.readStrongBinder())
            val outcomes = listOf(
                attempt { companion.liveCounts(); "answered" },
                attempt { "status ${companion.closePane(1, 1, false)}" },
            )
            reply?.writeInt(Process.myUid())
            reply?.writeStringList(outcomes)
            return true
        }
    }

    private fun attempt(block: () -> String): String = try {
        block()
    } catch (e: Exception) {
        "${e.javaClass.simpleName}: ${e.message}"
    }

    companion object {
        const val CODE_TRY = IBinder.FIRST_CALL_TRANSACTION + 1
    }
}
