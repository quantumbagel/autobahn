// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.banners

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle

/** What was found to answer with: sending, and the short answers the app offers beside it. */
internal class DirectReply(val choices: List<String>, val send: (String) -> Boolean)

/** Accept only an unambiguous Android reply, not a guessed action label or a generic text input. */
internal fun Notification.directReply(context: Context, pkg: String): DirectReply? {
    // Older releases cannot verify the token type, mutability and authentication requirement.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || category != Notification.CATEGORY_MESSAGE) return null
    val reply = actions?.singleOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY } ?: return null
    val token = reply.actionIntent ?: return null
    if (!token.belongsTo(pkg) || token.isActivity) return null
    if (token.isImmutable || reply.isAuthenticationRequired) return null
    val typed = reply.remoteInputs?.singleOrNull()?.takeIf { it.allowFreeFormInput } ?: return null
    val resultKey = typed.resultKey?.takeIf { it.isNotBlank() && it.length <= 128 } ?: return null
    // Retain only the sending capability, its key and short plain answers. Do not forward extras, URIs or attachments.
    return DirectReply(BannerPolicy.choices(typed.choices)) { text ->
        runCatching {
            val input = RemoteInput.Builder(resultKey).build()
            val intent = Intent()
            val results = Bundle().apply { putCharSequence(resultKey, text) }
            RemoteInput.addResultsToIntent(arrayOf(input), intent, results)
            RemoteInput.setResultsSource(intent, RemoteInput.SOURCE_FREE_FORM_INPUT)
            token.send(context, 0, intent)
            true
        }.getOrDefault(false)
    }
}
