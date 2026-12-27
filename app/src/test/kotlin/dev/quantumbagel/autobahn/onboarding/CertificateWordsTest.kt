// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.onboarding

import dev.quantumbagel.autobahn.R
import dev.quantumbagel.autobahn.car.identity.IdentityStatus
import dev.quantumbagel.autobahn.car.identity.ImportOutcome
import dev.quantumbagel.autobahn.car.identity.RemoveOutcome
import dev.quantumbagel.autobahn.car.identity.UnreadableReason
import dev.quantumbagel.autobahn.car.identity.VaultMetadata
import dev.quantumbagel.autobahn.link.secure.IdentityProblem
import dev.quantumbagel.autobahn.link.secure.KeyFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

/** The plain words for `:car`'s typed certificate results. Synthetic metadata only. */
class CertificateWordsTest {
    private val meta = VaultMetadata(
        subject = "CN=Synthetic", issuer = "CN=Synthetic CA", serialHex = "01",
        notBefore = Instant.parse("2026-01-01T00:00:00Z"), notAfter = Instant.parse("2027-01-01T00:00:00Z"),
        sha256Fingerprint = "00", keyAlgorithm = "EC", keyBits = 256, chainLength = 1, selfSigned = true,
        format = "PKCS#12", importedAt = Instant.parse("2026-02-01T00:00:00Z"),
    )
    private val ready = IdentityStatus.Ready(meta, daysUntilExpiry = 200, expiringSoon = false)

    @Test
    fun onlyShowDetailForWarningsOrNextSteps() {
        val none = CertificateWords.line(IdentityStatus.None)
        assertEquals(R.string.certificate_state_none, none.state)
        assertFalse(none.ready)
        assertNull(none.detail)

        val ok = CertificateWords.line(ready)
        assertEquals(R.string.certificate_state_ready, ok.state)
        assertTrue(ok.ready)
        assertNull(ok.detail)
        assertNull(ok.detailPlural)

        val soon = CertificateWords.line(ready.copy(daysUntilExpiry = 9, expiringSoon = true))
        assertEquals(R.string.identity_expiring, soon.state)
        assertTrue("still usable", soon.ready)
        assertEquals(R.plurals.certificate_expiring_detail, soon.detailPlural)
        assertEquals(9, soon.count)

        assertEquals(R.string.identity_expired, CertificateWords.line(IdentityStatus.Expired(meta)).state)
        assertEquals(R.string.identity_not_yet_valid, CertificateWords.line(IdentityStatus.NotYetValid(meta)).state)
        for (s in listOf(IdentityStatus.Expired(meta), IdentityStatus.NotYetValid(meta))) {
            assertFalse("$s", CertificateWords.line(s).ready)
        }
    }

    @Test
    fun everyUnreadableReasonHasItsOwnNextStep() {
        for (reason in UnreadableReason.entries) {
            val line = CertificateWords.line(IdentityStatus.Unreadable(reason))
            assertEquals(R.string.identity_unreadable, line.state)
            assertFalse(line.ready)
        }
        assertEquals(
            R.string.certificate_key_missing,
            CertificateWords.line(IdentityStatus.Unreadable(UnreadableReason.KEY_MISSING)).detail,
        )
        assertEquals(
            R.string.car_identity_remove_unverified,
            CertificateWords.line(IdentityStatus.Unreadable(UnreadableReason.REMOVAL_UNVERIFIED)).detail,
        )
    }

    @Test
    fun eachImportOutcomeIsOneShortSentence() {
        assertEquals(
            CertificateNote(true, R.string.certificate_imported),
            CertificateWords.imported(ImportOutcome.Stored(ready, null))
        )
        assertEquals(
            CertificateNote(true, R.string.certificate_replaced),
            CertificateWords.imported(ImportOutcome.Stored(ready, meta))
        )
        assertEquals(
            CertificateNote(false, R.string.certificate_wrong_password),
            CertificateWords.imported(ImportOutcome.Rejected(IdentityProblem.WrongPassphrase)),
        )
        assertEquals(
            CertificateNote(false, R.string.certificate_not_a_certificate),
            CertificateWords.imported(ImportOutcome.Rejected(IdentityProblem.Malformed("no key"))),
        )
        assertEquals(
            CertificateNote(false, R.string.certificate_not_saved),
            CertificateWords.imported(ImportOutcome.StorageFailed("IOException")),
        )
        val problems = listOf(
            IdentityProblem.Malformed("x"), IdentityProblem.WrongPassphrase, IdentityProblem.KeyCertificateMismatch,
            IdentityProblem.ChainOutOfOrder("x"), IdentityProblem.NotYetValid(Instant.EPOCH),
            IdentityProblem.Expired(Instant.EPOCH), IdentityProblem.UnsupportedAlgorithm("x"),
        )
        assertEquals("one sentence per problem", problems.size, problems.map(CertificateWords::rejected).toSet().size)
        assertFalse(CertificateWords.unreadableFile.ok)
    }

    @Test
    fun aKeyFileThatNeedsAnotherFormSaysWhichWayOut() {
        fun words(file: KeyFile?) = CertificateWords.rejected(IdentityProblem.UnsupportedAlgorithm("x", file))
        assertEquals(R.string.certificate_key_old_format, words(KeyFile.RSA))
        assertEquals(R.string.certificate_key_old_format, words(KeyFile.EC))
        assertEquals(R.string.certificate_key_encrypted, words(KeyFile.ENCRYPTED))
        assertEquals(R.string.certificate_unsupported_key, words(null))
    }

    @Test
    fun creatingOneSaysWhatItReplaces() {
        val own = meta.copy(madeHere = true)
        assertNull(CertificateWords.replacedByOwn(IdentityStatus.None))
        assertEquals(R.string.certificate_own_replaces_imported, CertificateWords.replacedByOwn(ready))
        assertEquals(R.string.certificate_own_replaces_imported, CertificateWords.replacedByOwn(IdentityStatus.Expired(meta)))
        assertEquals(R.string.certificate_own_replaces_own, CertificateWords.replacedByOwn(ready.copy(metadata = own)))
        assertEquals(R.string.certificate_own_ready, CertificateWords.line(ready.copy(metadata = own)).detail)
        assertTrue(CertificateWords.created(ImportOutcome.Stored(ready, meta)).ok)
        assertFalse(CertificateWords.created(ImportOutcome.StorageFailed("x")).ok)
    }

    @Test
    fun removingSaysWhetherItWasConfirmed() {
        assertEquals(
            CertificateNote(true, R.string.car_identity_removed),
            CertificateWords.removed(RemoveOutcome(true, true))
        )
        assertEquals(
            CertificateNote(false, R.string.car_identity_remove_unverified),
            CertificateWords.removed(RemoveOutcome(fileGone = true, keyGone = false)),
        )
    }
}
