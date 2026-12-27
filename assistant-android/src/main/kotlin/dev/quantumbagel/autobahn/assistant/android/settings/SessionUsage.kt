// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import dev.quantumbagel.autobahn.assistant.android.R
import dev.quantumbagel.autobahn.assistant.android.ui.BodyText
import dev.quantumbagel.autobahn.assistant.android.ui.Title
import dev.quantumbagel.autobahn.assistant.metrics.Counter
import dev.quantumbagel.autobahn.assistant.metrics.Histogram
import dev.quantumbagel.autobahn.assistant.metrics.MetricsSnapshot

/** Reported [tokens], and how many [responses] they come from. */
data class TokenCount(val tokens: Long, val responses: Long)

/** What the running session counted, for the person to read. A null is unknown, never zero. */
data class SessionUsage(
    val requests: Long,
    val rateLimits: Long,
    /** Over the requests that were answered, failed or timed out; one that was stopped has no time. */
    val meanRoundMs: Long?,
    val localTurns: Long,
    val workflowRuns: Long,
    val skippedCalls: Long,
    /** Responses with any token count. Each [TokenCount] has a coverage of its own. */
    val usageReported: Long,
    val promptTokens: TokenCount?,
    val completionTokens: TokenCount?,
    /** Part of [promptTokens], not in addition to them. */
    val cachedTokens: TokenCount?,
)

internal fun MetricsSnapshot.sessionUsage(): SessionUsage {
    fun tokens(sum: Counter, reported: Counter): TokenCount? {
        val responses = counter(reported)
        return if (responses > 0) counters[sum]?.let { TokenCount(it, responses) } else null
    }
    return SessionUsage(
        requests = counter(Counter.PROVIDER_REQUESTS),
        rateLimits = counter(Counter.PROVIDER_RATE_LIMITS),
        meanRoundMs = histograms[Histogram.PROVIDER_ROUND_MS]?.takeIf { it.count > 0 }?.let { it.sumMs / it.count },
        localTurns = counter(Counter.LOCAL_TURNS),
        workflowRuns = counter(Counter.WORKFLOW_RUNS),
        skippedCalls = counter(Counter.GROUPED_CALLS_SKIPPED),
        usageReported = counter(Counter.PROVIDER_USAGE_REPORTED),
        promptTokens = tokens(Counter.PROVIDER_PROMPT_TOKENS, Counter.PROVIDER_PROMPT_TOKENS_REPORTED),
        completionTokens = tokens(Counter.PROVIDER_COMPLETION_TOKENS, Counter.PROVIDER_COMPLETION_TOKENS_REPORTED),
        cachedTokens = tokens(Counter.PROVIDER_CACHED_TOKENS, Counter.PROVIDER_CACHED_TOKENS_REPORTED),
    )
}

internal enum class UsageCoverage { NO_REQUESTS, NONE, PARTIAL, ALL }

internal fun usageCoverage(reported: Long, requests: Long): UsageCoverage = when {
    requests <= 0 -> UsageCoverage.NO_REQUESTS
    reported <= 0 -> UsageCoverage.NONE
    reported < requests -> UsageCoverage.PARTIAL
    else -> UsageCoverage.ALL
}

/** The Provider page's last row: closed until the person wants the numbers. [usage] is null while no session runs. */
@Composable
internal fun SessionUsageSection(usage: SessionUsage?, onIntent: (SettingsIntent) -> Unit) {
    var open by remember { mutableStateOf(false) }
    UsageHeader(usage, open) {
        open = !open
        if (open) onIntent(SettingsIntent.Refresh)
    }
    if (!open) return
    if (usage != null) {
        Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            UsageRow(R.string.assistant_metrics_requests, number(usage.requests))
            UsageRow(R.string.assistant_metrics_rate_limits, number(usage.rateLimits))
            UsageRow(R.string.assistant_metrics_mean_round, duration(usage.meanRoundMs))
            UsageRow(R.string.assistant_metrics_local_turns, number(usage.localTurns))
            UsageRow(R.string.assistant_metrics_workflow_runs, number(usage.workflowRuns))
            UsageRow(R.string.assistant_metrics_skipped_calls, number(usage.skippedCalls))
            if (usage.requests > 0) {
                TokenRow(R.string.assistant_metrics_prompt_tokens, usage.promptTokens, usage.requests)
                TokenRow(R.string.assistant_metrics_cached_tokens, usage.cachedTokens, usage.requests)
                TokenRow(R.string.assistant_metrics_completion_tokens, usage.completionTokens, usage.requests)
            }
        }
        when (usageCoverage(usage.usageReported, usage.requests)) {
            UsageCoverage.NO_REQUESTS, UsageCoverage.ALL -> Unit
            UsageCoverage.NONE -> Note(stringResource(R.string.assistant_metrics_coverage_none))
            UsageCoverage.PARTIAL ->
                Note(stringResource(R.string.assistant_metrics_coverage_partial, usage.usageReported, usage.requests))
        }
    }
    Note(stringResource(R.string.assistant_metrics_scope))
    Note(stringResource(R.string.assistant_metrics_voice))
}

@Composable
private fun UsageHeader(usage: SessionUsage?, open: Boolean, onToggle: () -> Unit) {
    val shown = stringResource(if (open) R.string.assistant_metrics_opened else R.string.assistant_metrics_closed)
    val action = stringResource(if (open) R.string.assistant_metrics_hide else R.string.assistant_metrics_show)
    Row(
        Modifier.settingsRow(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(role = Role.Button, onClickLabel = action, onClick = onToggle)
            .semantics { stateDescription = shown }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Title(stringResource(R.string.assistant_metrics_title))
            BodyText(
                if (usage == null) stringResource(R.string.assistant_metrics_not_running)
                else pluralStringResource(
                    R.plurals.assistant_metrics_summary,
                    usage.requests.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), usage.requests,
                ),
                muted = true,
            )
        }
        Spacer(Modifier.width(12.dp))
        Icon(
            painterResource(R.drawable.assistant_ic_chevron),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.rotate(if (open) 90f else 0f),
        )
    }
}

@Composable
private fun TokenRow(label: Int, count: TokenCount?, requests: Long) = UsageRow(
    label,
    if (count == null) stringResource(R.string.assistant_metrics_unknown) else number(count.tokens),
    count?.takeIf { usageCoverage(it.responses, requests) == UsageCoverage.PARTIAL }
        ?.let { stringResource(R.string.assistant_metrics_tokens_from, it.responses, requests) },
)

@Composable
private fun UsageRow(label: Int, value: String, detail: String? = null) = Row(
    Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
    verticalAlignment = Alignment.Top,
) {
    Column(Modifier.weight(1f)) {
        BodyText(stringResource(label))
        if (detail != null) BodyText(detail, muted = true)
    }
    Spacer(Modifier.width(12.dp))
    BodyText(value)
}

@Composable
private fun number(n: Long): String = stringResource(R.string.assistant_metrics_number, n)

@Composable
private fun duration(ms: Long?): String = when {
    ms == null -> stringResource(R.string.assistant_metrics_unknown)
    ms < 1_000 -> stringResource(R.string.assistant_metrics_ms, ms)
    else -> stringResource(R.string.assistant_metrics_seconds, ms / 1_000.0)
}
