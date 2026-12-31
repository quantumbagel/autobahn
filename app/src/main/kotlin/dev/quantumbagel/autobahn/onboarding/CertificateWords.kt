// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.onboarding

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.identity.IdentityStatus
import dev.quantumbagel.autobahn.car.identity.ImportOutcome
import dev.quantumbagel.autobahn.car.identity.RemoveOutcome
import dev.quantumbagel.autobahn.car.identity.UnreadableReason
import dev.quantumbagel.autobahn.link.secure.IdentityProblem
import dev.quantumbagel.autobahn.link.secure.KeyFile
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The certificate's state and any next step or warning. [detailPlural] (with [count]) is used instead of [detail] where
 * the sentence holds a number of days and that number is above zero. [ready]: a car connection can use it.
 */
data class CertificateLine(
    @StringRes val state: Int,
    @StringRes val detail: Int?,
    val ready: Boolean,
    @PluralsRes val detailPlural: Int? = null,
    val count: Int = 0,
)

/** One short sentence after an import or a removal. [ok] false: what was stored before is still there. */
data class CertificateNote(val ok: Boolean, @StringRes val text: Int)

/**
 * Plain words for `:car`'s typed certificate results. `:car` and `:link` keep their own detailed sentences for logs;
 * these are what a person reads.
 */
object CertificateWords {
    fun line(status: IdentityStatus): CertificateLine = when (status) {
        IdentityStatus.None -> CertificateLine(R.string.certificate_state_none, null, false)
        is IdentityStatus.Ready -> if (status.expiringSoon) {
            CertificateLine(
                R.string.identity_expiring, R.string.certificate_expiring_detail_fallback, true,
                detailPlural = R.plurals.certificate_expiring_detail,
                count = status.daysUntilExpiry.coerceIn(0, Int.MAX_VALUE.toLong()).toInt(),
            )
        } else {
            val detail = if (status.metadata.madeHere) R.string.certificate_own_ready else null
            CertificateLine(R.string.certificate_state_ready, detail, true)
        }

        is IdentityStatus.Expired -> CertificateLine(
            R.string.identity_expired,
            R.string.certificate_expired_detail,
            false
        )

        is IdentityStatus.NotYetValid ->
            CertificateLine(R.string.identity_not_yet_valid, R.string.certificate_not_yet_valid_detail, false)

        is IdentityStatus.Unreadable -> CertificateLine(R.string.identity_unreadable, unreadable(status.reason), false)
    }

    /** The day a certificate that works, or did, ends; null where there is something else to say first. */
    fun validUntil(status: IdentityStatus, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()): String? {
        val stored = when (status) {
            is IdentityStatus.Ready -> status.metadata
            is IdentityStatus.Expired -> status.metadata
            else -> return null
        }
        return DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).withZone(zone).format(stored.notAfter)
    }

    fun imported(outcome: ImportOutcome): CertificateNote = when (outcome) {
        is ImportOutcome.Stored -> CertificateNote(
            true,
            if (outcome.replaced != null) R.string.certificate_replaced else R.string.certificate_imported,
        )

        is ImportOutcome.Rejected -> CertificateNote(false, rejected(outcome.problem))
        is ImportOutcome.StorageFailed -> CertificateNote(false, R.string.certificate_not_saved)
    }

    /** What creating a certificate would destroy, or null when nothing is stored. */
    @StringRes
    fun replacedByOwn(status: IdentityStatus): Int? {
        val stored = when (status) {
            IdentityStatus.None -> return null
            is IdentityStatus.Ready -> status.metadata
            is IdentityStatus.Expired -> status.metadata
            is IdentityStatus.NotYetValid -> status.metadata
            is IdentityStatus.Unreadable -> status.metadata
        }
        return if (stored?.madeHere == true) R.string.certificate_own_replaces_own else R.string.certificate_own_replaces_imported
    }

    fun created(outcome: ImportOutcome): CertificateNote = when (outcome) {
        is ImportOutcome.Stored -> CertificateNote(true, R.string.certificate_own_created)
        is ImportOutcome.Rejected, is ImportOutcome.StorageFailed -> CertificateNote(false, R.string.certificate_own_failed)
    }

    /** The file could not be opened or read (missing, empty, far too large). */
    val unreadableFile: CertificateNote = CertificateNote(false, R.string.car_identity_read_failed)

    fun removed(outcome: RemoveOutcome): CertificateNote =
        if (outcome.verified) CertificateNote(true, R.string.car_identity_removed)
        else CertificateNote(false, R.string.car_identity_remove_unverified)

    @StringRes
    fun rejected(problem: IdentityProblem): Int = when (problem) {
        is IdentityProblem.Malformed -> R.string.certificate_not_a_certificate
        IdentityProblem.WrongPassphrase -> R.string.certificate_wrong_password
        IdentityProblem.KeyCertificateMismatch -> R.string.certificate_key_mismatch
        is IdentityProblem.ChainOutOfOrder -> R.string.certificate_chain_order
        is IdentityProblem.NotYetValid -> R.string.certificate_file_not_yet_valid
        is IdentityProblem.Expired -> R.string.certificate_file_expired
        is IdentityProblem.UnsupportedAlgorithm -> when (problem.file) {
            KeyFile.RSA, KeyFile.EC -> R.string.certificate_key_old_format
            KeyFile.ENCRYPTED -> R.string.certificate_key_encrypted
            null -> R.string.certificate_unsupported_key
        }
    }

    @StringRes
    private fun unreadable(reason: UnreadableReason): Int = when (reason) {
        UnreadableReason.KEY_MISSING -> R.string.certificate_key_missing
        UnreadableReason.DAMAGED, UnreadableReason.CANNOT_DECRYPT -> R.string.certificate_damaged
        UnreadableReason.NO_LONGER_VALID -> R.string.certificate_no_longer_valid
        UnreadableReason.STORAGE_ERROR -> R.string.certificate_storage_error
        UnreadableReason.REMOVAL_UNVERIFIED -> R.string.car_identity_remove_unverified
    }
}
