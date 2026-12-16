package com.example.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayDisabled
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.local.ActivityLogEntity
import com.example.data.model.ActivityEventType
import com.example.data.model.RetentionWindow
import com.example.ui.GuardUiState
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.JetBrainsMonoFontFamily
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ActivityScreen(
    uiState: GuardUiState,
    onRequestUnlockDialog: () -> Unit,
    onSetRetentionWindow: (RetentionWindow) -> Unit,
    onClearLogs: () -> Unit
) {
    var selectedRangeIndex by remember { mutableIntStateOf(1) } // 0=24h, 1=7d, 2=30d
    var selectedType by remember { mutableStateOf<ActivityEventType?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var showClearConfirm by remember { mutableStateOf(false) }

    val rangeDays = when (selectedRangeIndex) {
        0 -> 1L
        1 -> 7L
        else -> 30L
    }
    val cutoffMillis = remember(selectedRangeIndex, uiState.activityLogs.size) {
        System.currentTimeMillis() - rangeDays * 24L * 60L * 60L * 1000L
    }

    val rangeLogs = remember(uiState.activityLogs, cutoffMillis) {
        uiState.activityLogs.filter { it.timestamp >= cutoffMillis }
    }

    val dnsCount = remember(rangeLogs) {
        rangeLogs.filter { it.eventType == ActivityEventType.DNS_BLOCKED.name }.sumOf { it.triggerCount }
    }
    val shortFormCount = remember(rangeLogs) {
        rangeLogs.filter { it.eventType == ActivityEventType.SHORT_FORM_VIDEO.name }.sumOf { it.triggerCount }
    }
    val skinMaskCount = remember(rangeLogs) {
        rangeLogs.filter { it.eventType == ActivityEventType.SKIN_MASKED.name }.sumOf { it.triggerCount }
    }
    val blackoutCount = remember(rangeLogs) {
        rangeLogs.filter { it.eventType == ActivityEventType.CONTENT_BLACKED_OUT.name }.sumOf { it.triggerCount }
    }
    val appGuardCount = remember(rangeLogs) {
        rangeLogs.filter { it.eventType == ActivityEventType.APP_GUARD.name }.sumOf { it.triggerCount }
    }

    val filteredLogs = remember(rangeLogs, selectedType, searchQuery) {
        rangeLogs.filter { log ->
            val matchesType = selectedType == null || log.eventType == selectedType!!.name
            val q = searchQuery.trim()
            val matchesQuery = q.isEmpty() ||
                log.target.contains(q, ignoreCase = true) ||
                log.categoryOrSource.contains(q, ignoreCase = true) ||
                log.details.contains(q, ignoreCase = true)
            matchesType && matchesQuery
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text("Clear All Activity Logs?") },
            text = { Text("This permanently deletes all recorded DNS blocks, short-form video intercepts, and skin-masking telemetry from local storage.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        onClearLogs()
                    }
                ) {
                    Text("Clear Logs", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // 1. Time Window Selector
        item {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                val labels = listOf("24 Hours", "7 Days", "30 Days")
                labels.forEachIndexed { idx, label ->
                    SegmentedButton(
                        selected = selectedRangeIndex == idx,
                        onClick = { selectedRangeIndex = idx },
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = labels.size),
                        modifier = Modifier.testTag("activity_range_$idx")
                    ) {
                        Text(label)
                    }
                }
            }
        }

        // 2. Analytics Summary & Breakdown Chart Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Text(
                        text = "Protection Analytics",
                        style = MaterialTheme.typography.titleMedium
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        AnalyticsMetricBox(
                            title = "DNS Blocked",
                            count = dnsCount,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f)
                        )
                        AnalyticsMetricBox(
                            title = "Short-Form",
                            count = shortFormCount,
                            color = AmberWarning,
                            modifier = Modifier.weight(1f)
                        )
                        AnalyticsMetricBox(
                            title = "Skin Masks",
                            count = skinMaskCount,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    // Responsive Canvas Horizontal Bar Breakdown
                    val dnsColor = MaterialTheme.colorScheme.error
                    val shortColor = AmberWarning
                    val skinColor = MaterialTheme.colorScheme.primary
                    val appColor = MaterialTheme.colorScheme.tertiary
                    val trackColor = MaterialTheme.colorScheme.surfaceVariant

                    val maxVal = maxOf(1, dnsCount, shortFormCount, skinMaskCount, blackoutCount, appGuardCount)
                    val bars = listOf(
                        Triple("DNS", dnsCount, dnsColor),
                        Triple("Short-Form", shortFormCount, shortColor),
                        Triple("Skin Mask", skinMaskCount, skinColor),
                        Triple("Blackout", blackoutCount, MaterialTheme.colorScheme.secondary),
                        Triple("App Guard", appGuardCount, appColor)
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        bars.forEach { (label, count, color) ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.width(82.dp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Canvas(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(14.dp)
                                ) {
                                    val radius = CornerRadius(size.height / 2f, size.height / 2f)
                                    drawRoundRect(
                                        color = trackColor,
                                        topLeft = Offset.Zero,
                                        size = size,
                                        cornerRadius = radius
                                    )
                                    val fraction = (count.toFloat() / maxVal.toFloat()).coerceIn(0f, 1f)
                                    if (count > 0) {
                                        drawRoundRect(
                                            color = color,
                                            topLeft = Offset.Zero,
                                            size = Size((size.width * fraction).coerceAtLeast(size.height), size.height),
                                            cornerRadius = radius
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = count.toString(),
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                    modifier = Modifier.width(40.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // 3. Log Retention Settings Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Filled.History,
                                contentDescription = "Retention",
                                tint = MaterialTheme.colorScheme.secondary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text("Log Retention Policy", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "Auto-prunes entries older than ${uiState.settings.logRetentionWindow.label}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                if (uiState.isUnlocked) showClearConfirm = true else onRequestUnlockDialog()
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.testTag("clear_logs_button")
                        ) {
                            Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Clear", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(RetentionWindow.entries) { window ->
                            FilterChip(
                                selected = uiState.settings.logRetentionWindow == window,
                                onClick = {
                                    if (uiState.isUnlocked) {
                                        onSetRetentionWindow(window)
                                    } else {
                                        onRequestUnlockDialog()
                                    }
                                },
                                label = { Text(window.label) },
                                modifier = Modifier.testTag("retention_${window.days}d")
                            )
                        }
                    }
                }
            }
        }

        // 4. Search & Type Filter Bar
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search blocked domains, videos, or masks...") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "Search activity logs") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("activity_search_input")
                )

                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = selectedType == null,
                            onClick = { selectedType = null },
                            label = { Text("All (${rangeLogs.size})") }
                        )
                    }
                    items(ActivityEventType.entries) { eventType ->
                        FilterChip(
                            selected = selectedType == eventType,
                            onClick = { selectedType = eventType },
                            label = { Text(eventType.label) }
                        )
                    }
                }
            }
        }

        // 5. Recorded Event Stream
        if (filteredLogs.isEmpty()) {
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "No protection events recorded in this view",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Once the DNS VPN Shield or Real-Time Skin Masking engine intercepts requests or frames, live events appear here automatically.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(filteredLogs, key = { it.id }) { log ->
                ActivityLogRowCard(log = log)
            }
        }
    }
}

@Composable
private fun AnalyticsMetricBox(
    title: String,
    count: Int,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.headlineSmall,
                color = color,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun ActivityLogRowCard(log: ActivityLogEntity) {
    val eventType = runCatching { ActivityEventType.valueOf(log.eventType) }
        .getOrDefault(ActivityEventType.DNS_BLOCKED)

    val (icon, tint) = when (eventType) {
        ActivityEventType.DNS_BLOCKED -> Icons.Filled.Block to MaterialTheme.colorScheme.error
        ActivityEventType.SHORT_FORM_VIDEO -> Icons.Filled.PlayDisabled to AmberWarning
        ActivityEventType.SKIN_MASKED -> Icons.Filled.VisibilityOff to MaterialTheme.colorScheme.primary
        ActivityEventType.CONTENT_BLACKED_OUT -> Icons.Filled.VisibilityOff to MaterialTheme.colorScheme.secondary
        ActivityEventType.APP_GUARD -> Icons.Filled.Security to MaterialTheme.colorScheme.tertiary
    }

    val timeLabel = remember(log.timestamp) {
        SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault()).format(Date(log.timestamp))
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = icon,
                contentDescription = eventType.label,
                tint = tint,
                modifier = Modifier.padding(top = 2.dp)
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = log.target,
                        style = MaterialTheme.typography.titleSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                        modifier = Modifier.weight(1f)
                    )
                    if (log.triggerCount > 1) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = tint.copy(alpha = 0.14f)
                        ) {
                            Text(
                                text = "×${log.triggerCount}",
                                style = MaterialTheme.typography.labelSmall,
                                color = tint,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Text(
                    text = "${log.categoryOrSource} • $timeLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = tint
                )
                Text(
                    text = log.details,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
