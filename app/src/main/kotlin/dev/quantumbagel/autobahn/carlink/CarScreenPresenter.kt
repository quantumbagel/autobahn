// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.carlink

import dev.quantumbagel.autobahn.car.identity.IdentityStatus
import dev.quantumbagel.autobahn.car.identity.ImportOutcome
import dev.quantumbagel.autobahn.car.identity.VaultMetadata
import dev.quantumbagel.autobahn.car.service.Phase
import dev.quantumbagel.autobahn.car.service.ProjectionState
import dev.quantumbagel.autobahn.link.state.LinkState
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * The diagnosis line: a stable code (`L05`), a short title when `:car` gives one, its sentence and what to do. The
 * Car page shows the sentence and the actions in its status, and the code only under its connection details.
 */
data class DiagnosisLine(val code: String, val title: String?, val sentence: String, val actions: List<String>)

/** How the identity is described: the kind decides the wording and colour, [facts] are shown as they are. */
enum class IdentityKind { NONE, READY, EXPIRING_SOON, EXPIRED, NOT_YET_VALID, UNREADABLE }

data class IdentityFacts(
    val subject: String,
    val issuer: String,
    val validFrom: String,
    val validUntil: String,
    val fingerprint: String,
    val daysLeft: Long?,
    val format: String,
    val madeHere: Boolean = false,
)

data class IdentityView(val kind: IdentityKind, val explanation: String, val facts: IdentityFacts?)

/** What a finished import tells the person. [ok] false leaves the previous identity in place. */
data class ImportMessage(val ok: Boolean, val text: String)

/** The one headline of the Car page's status: one state for one fact. */
enum class CarHeadline {
    NOT_CONNECTED, LOOKING, ALLOW_ACCESS, CONNECTING, WAITING_FOR_CAR_SCREEN, CONNECTED, RECONNECTING, DISCONNECTING,
    DISCONNECTED,
}

/** The one action the Car page offers for the state: look for a car, or end the session that runs. */
enum class CarAction { FIND, DISCONNECT }

/**
 * The status block of the Car page: [headline], the [reason] when something explains the state (why the last session
 * ended, Android's refusal, the live L11 hint), what to do about it ([fixes]), and the one [action]. Null [reason]: the
 * page says the headline's own sentence.
 */
data class CarStatusView(
    val headline: CarHeadline,
    val reason: String?,
    val fixes: List<String>,
    val action: CarAction,
    /** The connection dropped a short while ago and is back. */
    val reconnected: Boolean = false,
)

/** Turns `:car`'s state and identity status into what the Car screen page shows. Pure. */
object CarScreenPresenter {
    /**
     * The status block. The action follows the link alone, as the two buttons it replaces did: Disconnect while a
     * session is live, Connect via USB otherwise. A reason is shown only when it says something the headline does not:
     * after a session (or a start Android refused), or the live hint while projecting.
     */
    fun status(state: ProjectionState): CarStatusView {
        val headline = when (state.phase) {
            Phase.IDLE -> CarHeadline.NOT_CONNECTED
            Phase.WAITING_FOR_CAR -> CarHeadline.LOOKING
            Phase.ASKING_PERMISSION -> CarHeadline.ALLOW_ACCESS
            Phase.OPENING, Phase.CONNECTING -> CarHeadline.CONNECTING
            Phase.WAITING_FOR_CAR_SCREEN -> CarHeadline.WAITING_FOR_CAR_SCREEN
            Phase.PROJECTING -> CarHeadline.CONNECTED
            Phase.RECONNECTING -> CarHeadline.RECONNECTING
            Phase.STOPPING -> CarHeadline.DISCONNECTING
            Phase.ENDED -> CarHeadline.DISCONNECTED
        }
        val live = state.link.isLive
        val d = diagnosis(state)
        val explains = d != null && when {
            !live -> state.phase == Phase.IDLE || state.phase == Phase.ENDED
            else -> state.phase == Phase.PROJECTING
        }
        return CarStatusView(
            headline = headline,
            reason = d?.sentence.takeIf { explains },
            fixes = d?.actions?.takeIf { explains } ?: emptyList(),
            action = if (live) CarAction.DISCONNECT else CarAction.FIND,
            reconnected = state.phase == Phase.PROJECTING && (state.link as? LinkState.Streaming)?.let { it.attempt > 0 } == true,
        )
    }

    /**
     * Why the last session ended (with `:car`'s code, title, sentence and actions), or the live hint (L11 when the
     * picture is up but no touches came back). Null while nothing needs explaining.
     */
    fun diagnosis(state: ProjectionState): DiagnosisLine? {
        state.explanation?.let { return DiagnosisLine(it.code, it.title, it.sentence, it.actions) }
        val hint = when (val l = state.link) {
            is LinkState.Streaming -> l.hint
            is LinkState.Stopping -> l.hint
            is LinkState.Reconnecting -> l.after
            is LinkState.Ended -> l.diagnosis
            else -> null
        } ?: return null
        return DiagnosisLine(hint.code.code, null, hint.sentence, emptyList())
    }

    fun identity(status: IdentityStatus, zone: ZoneId = ZoneId.systemDefault(), locale: Locale = Locale.getDefault()):
            IdentityView = when (status) {
        IdentityStatus.None -> IdentityView(IdentityKind.NONE, status.explanation, null)
        is IdentityStatus.Ready -> IdentityView(
            if (status.expiringSoon) IdentityKind.EXPIRING_SOON else IdentityKind.READY,
            status.explanation,
            facts(status.metadata, status.daysUntilExpiry, zone, locale),
        )

        is IdentityStatus.Expired ->
            IdentityView(IdentityKind.EXPIRED, status.explanation, facts(status.metadata, 0, zone, locale))

        is IdentityStatus.NotYetValid ->
            IdentityView(IdentityKind.NOT_YET_VALID, status.explanation, facts(status.metadata, null, zone, locale))

        is IdentityStatus.Unreadable -> IdentityView(
            IdentityKind.UNREADABLE,
            status.explanation,
            status.metadata?.let { facts(it, null, zone, locale) },
        )
    }

    /** `:link`'s and `:car`'s own sentences: what was wrong with the file, or why it could not be stored. */
    fun importMessage(outcome: ImportOutcome): ImportMessage = when (outcome) {
        is ImportOutcome.Stored -> ImportMessage(true, outcome.status.explanation)
        is ImportOutcome.Rejected -> ImportMessage(false, outcome.explanation)
        is ImportOutcome.StorageFailed -> ImportMessage(false, outcome.detail)
    }

    private fun facts(m: VaultMetadata, daysLeft: Long?, zone: ZoneId, locale: Locale): IdentityFacts {
        val f = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).withZone(zone)
        return IdentityFacts(
            subject = m.subject,
            issuer = m.issuer,
            validFrom = f.format(m.notBefore),
            validUntil = f.format(m.notAfter),
            fingerprint = m.sha256Fingerprint,
            daysLeft = daysLeft,
            format = m.format,
            madeHere = m.madeHere,
        )
    }
}
