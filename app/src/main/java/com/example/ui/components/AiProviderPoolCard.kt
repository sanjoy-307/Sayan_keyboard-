package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.core.ai.CircuitState
import com.example.core.ai.ProviderPoolEntry
import com.example.core.ai.ProviderStatus
import com.example.core.ai.UniversalProviderCatalog
import com.example.ui.LipiStudioViewModel
import com.example.ui.ProviderProbeUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun formatCheckTime(epochMs: Long): String {
    if (epochMs <= 0L) return "Never"
    return SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(epochMs))
}

/**
 * Unified "Sayan AI" status card.
 *
 * Normal user mode deliberately hides internal provider names, vendor switching,
 * pool size, and model identifiers ("USER -> SAYAN AI -> BEST AVAILABLE AI").
 * Turning on Diagnostic / Admin Mode reveals the full per-provider health dashboard
 * and the honest 22-ecosystem Universal Provider Catalog.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiProviderPoolCard(
    viewModel: LipiStudioViewModel,
    modifier: Modifier = Modifier
) {
    val prefs by viewModel.preferences.collectAsStateWithLifecycle()
    val poolEntries by viewModel.providerPoolEntries.collectAsStateWithLifecycle()
    val probeState by viewModel.providerProbeState.collectAsStateWithLifecycle()
    val imageLane by viewModel.imageLaneStatus.collectAsStateWithLifecycle()
    var diagnosticMode by remember { mutableStateOf(false) }
    var showCatalog by remember { mutableStateOf(false) }

    val configuredCount = remember(poolEntries) { poolEntries.count { it.configured } }
    val notConfiguredCount = remember(poolEntries) { poolEntries.count { !it.configured } }
    val liveVerifiedCount = remember(poolEntries) { poolEntries.count { it.liveVerified } }
    val healthyCount = remember(poolEntries) {
        poolEntries.count {
            it.configured && it.authorized &&
                it.status != ProviderStatus.COOLDOWN &&
                it.status != ProviderStatus.RATE_LIMITED &&
                it.status != ProviderStatus.UNAVAILABLE
        }
    }
    val degradedOrCooldown = remember(poolEntries) {
        poolEntries.count {
            it.status == ProviderStatus.COOLDOWN ||
                it.status == ProviderStatus.RATE_LIMITED ||
                it.status == ProviderStatus.DEGRADED ||
                it.status == ProviderStatus.UNAVAILABLE
        }
    }

    val unifiedStatusLabel = when {
        prefs.incognitoMode -> "Paused (Incognito Mode)"
        !prefs.allowCloudAi -> "On-Device Only (Cloud AI Off)"
        liveVerifiedCount > 0 -> "Sayan AI Active"
        healthyCount > 0 -> "Sayan AI Ready"
        else -> "Sayan AI Unavailable — Local Core Active"
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(18.dp),
        modifier = modifier
            .fillMaxWidth()
            .testTag("ai_provider_pool_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Unified Normal-User Header ("Sayan AI" — no vendor complexity)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Sayan AI",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = unifiedStatusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = { viewModel.refreshProviderPool() },
                    modifier = Modifier.testTag("provider_pool_refresh_btn")
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Refresh Sayan AI status",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Text(
                text = "Sayan AI automatically routes each request to the best available local or cloud capability while preserving your privacy settings and language preference. Core typing, layouts, dictionary, clipboard, and calculator always work offline.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { viewModel.runLiveProviderCheck() },
                    enabled = probeState !is ProviderProbeUiState.Checking,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("provider_pool_live_check_btn")
                ) {
                    if (probeState is ProviderProbeUiState.Checking) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Checking...")
                    } else {
                        Icon(
                            imageVector = Icons.Default.NetworkCheck,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Check Availability")
                    }
                }
            }

            when (val probe = probeState) {
                ProviderProbeUiState.Idle,
                ProviderProbeUiState.Checking -> Unit
                is ProviderProbeUiState.Result -> {
                    Surface(
                        color = if (probe.isError) MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
                        else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("provider_pool_probe_result")
                    ) {
                        Column(
                            modifier = Modifier.padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = probe.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (probe.isError) MaterialTheme.colorScheme.onErrorContainer
                                else MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            if (diagnosticMode && !probe.diagnosticDetail.isNullOrBlank()) {
                                Text(
                                    text = "Diagnostic: ${probe.diagnosticDetail}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (probe.isError) MaterialTheme.colorScheme.onErrorContainer
                                    else MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    }
                }
            }

            // Explicit Admin / Diagnostic Toggle (hidden provider details live strictly underneath)
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Diagnostic / Admin Mode",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Inspect internal orchestration, health, quotas & provider catalog",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = diagnosticMode,
                        onCheckedChange = { diagnosticMode = it },
                        modifier = Modifier.testTag("provider_diagnostic_mode_switch")
                    )
                }
            }

            AnimatedVisibility(
                visible = diagnosticMode,
                enter = fadeIn(spring()) + expandVertically(spring()),
                exit = fadeOut(spring()) + shrinkVertically(spring())
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.testTag("provider_diagnostic_panel")
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PoolMetricPill(
                            label = "Pool: ${poolEntries.size}",
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        PoolMetricPill(
                            label = "Configured: $configuredCount",
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        PoolMetricPill(
                            label = "Awaiting Keys: $notConfiguredCount",
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        PoolMetricPill(
                            label = "Live Verified: $liveVerifiedCount",
                            containerColor = if (liveVerifiedCount > 0) MaterialTheme.colorScheme.tertiaryContainer
                            else MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = if (liveVerifiedCount > 0) MaterialTheme.colorScheme.onTertiaryContainer
                            else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (degradedOrCooldown > 0) {
                            PoolMetricPill(
                                label = "Cooling: $degradedOrCooldown",
                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                contentColor = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        poolEntries.forEachIndexed { index, entry ->
                            DiagnosticProviderRow(rank = index + 1, entry = entry)
                        }
                        DiagnosticProviderRow(rank = null, entry = imageLane)
                    }

                    OutlinedButton(
                        onClick = { showCatalog = !showCatalog },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("provider_catalog_toggle_btn")
                    ) {
                        Icon(
                            imageVector = if (showCatalog) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (showCatalog) "Hide ecosystem catalog" else "Show ecosystem catalog",
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (showCatalog) "Hide Ecosystem Catalog (${UniversalProviderCatalog.allEcosystems.size})"
                            else "View Supported Ecosystem Catalog (${UniversalProviderCatalog.allEcosystems.size})"
                        )
                    }

                    AnimatedVisibility(visible = showCatalog) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            UniversalProviderCatalog.allEcosystems.forEach { item ->
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = "${item.displayName} (${item.defaultModelId}) • ${if (item.adapterReady) "Adapter Ready" else "Enterprise Proxy Required"}",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            text = "Cost: ${item.costTier.label} • ${item.notes}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "No provider quota bypass or fake unlimited usage is implemented. Unconfigured adapters remain disabled until authorized credentials are supplied. Future providers must pass DISCOVER → VERIFY → AUTHORIZE → CAPABILITY CHECK → HEALTH CHECK → LIVE TEST → REGISTER → FAILOVER POOL.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PoolMetricPill(
    label: String,
    containerColor: androidx.compose.ui.graphics.Color,
    contentColor: androidx.compose.ui.graphics.Color
) {
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(999.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun DiagnosticProviderRow(
    rank: Int?,
    entry: ProviderPoolEntry
) {
    val dotColor = when (entry.status) {
        ProviderStatus.ACTIVE -> MaterialTheme.colorScheme.primary
        ProviderStatus.LIVE_NOT_TESTED -> MaterialTheme.colorScheme.tertiary
        ProviderStatus.DEGRADED,
        ProviderStatus.COOLDOWN,
        ProviderStatus.RATE_LIMITED,
        ProviderStatus.UNAVAILABLE -> MaterialTheme.colorScheme.error
        ProviderStatus.NOT_CONFIGURED -> MaterialTheme.colorScheme.outline
    }
    val statusIcon = when (entry.status) {
        ProviderStatus.ACTIVE -> Icons.Default.CloudDone
        ProviderStatus.NOT_CONFIGURED -> Icons.Default.CloudOff
        ProviderStatus.COOLDOWN,
        ProviderStatus.RATE_LIMITED,
        ProviderStatus.DEGRADED,
        ProviderStatus.UNAVAILABLE -> Icons.Default.WarningAmber
        ProviderStatus.LIVE_NOT_TESTED -> Icons.Default.Hub
    }

    var rowExpanded by remember { mutableStateOf(false) }

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { rowExpanded = !rowExpanded }
            .testTag("provider_row_${entry.id}")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (rank != null) "$rank. ${entry.displayName}" else entry.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "${entry.modelId} • ${entry.status.label} • Role: ${entry.currentRole.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.width(6.dp))
                Icon(
                    imageVector = statusIcon,
                    contentDescription = entry.status.label,
                    tint = dotColor,
                    modifier = Modifier.size(18.dp)
                )
            }

            AnimatedVisibility(
                visible = rowExpanded,
                enter = fadeIn(spring()) + expandVertically(spring()),
                exit = fadeOut(spring()) + shrinkVertically(spring())
            ) {
                Column(
                    modifier = Modifier.padding(top = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "Authorized: ${if (entry.authorized) "Yes" else "No"} • Live Verified: ${if (entry.liveVerified) "Yes" else "No"} • Cost: ${entry.costTier.label}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Health: ${entry.circuitState.name} • Reliability: ${(entry.reliabilityScore * 100).toInt()}% (ok=${entry.totalSuccesses}, fail=${entry.totalFailures})" +
                            (if (entry.avgLatencyMs > 0L) " • Avg: ${entry.avgLatencyMs}ms" else ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Quota: ${if (entry.isRateLimited) "Rate Limited (${entry.rateLimitReason ?: "429"})" else "OK"}" +
                            (if (entry.remainingCooldownMs > 0L) " • Cooldown: ${(entry.remainingCooldownMs + 999L) / 1000L}s" else "") +
                            (if (entry.circuitState == CircuitState.HALF_OPEN) " • Recovering" else ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Last OK: ${formatCheckTime(entry.lastSuccessMs)} • Last Fail: ${formatCheckTime(entry.lastFailureMs)}" +
                            (if (!entry.lastFailureReason.isNullOrBlank()) " (${entry.lastFailureReason})" else ""),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Capabilities: ${entry.capabilities.joinToString { it.name }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (entry.supportedLanguages.isNotEmpty()) {
                        Text(
                            text = "Languages: ${entry.supportedLanguages.joinToString(", ")}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
