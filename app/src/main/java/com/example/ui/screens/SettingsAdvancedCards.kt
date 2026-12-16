package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.TextFormat
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.model.DigestFrequency
import com.example.security.DowntimeScheduler
import com.example.security.GuardSettingsSnapshot
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberOnContainer
import java.util.Calendar

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CustomOcrWordlistCard(
    words: Set<String>,
    onAddWord: (String) -> Unit,
    onRemoveWord: (String) -> Unit
) {
    var input by remember { mutableStateOf("") }
    val sortedWords = remember(words) { words.sorted() }
    val quickSuggestions = listOf("muse ai", "celebrity", "horoscope", "dating", "casino", "gossip")

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.TextFormat,
                    contentDescription = "Custom OCR Wordlist",
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text("Custom On-Screen Blackout Wordlist", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "Any word or phrase listed below is automatically covered by a 100% opaque black bar in any app when Visual Shield is running.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    label = { Text("Word or phrase (min 2 chars)") },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("custom_ocr_word_input")
                )
                Button(
                    onClick = {
                        val trimmed = input.trim()
                        if (trimmed.length >= 2) {
                            onAddWord(trimmed)
                            input = ""
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
                    modifier = Modifier.testTag("custom_ocr_word_add_button")
                ) {
                    Icon(Icons.Filled.Add, contentDescription = "Add word", modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Add")
                }
            }

            Text("Quick-Add Suggestions", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                quickSuggestions.filter { it !in words }.forEach { suggestion ->
                    FilterChip(
                        selected = false,
                        onClick = { onAddWord(suggestion) },
                        label = { Text("+ $suggestion") },
                        modifier = Modifier.testTag("ocr_suggest_${suggestion.replace(" ", "_")}")
                    )
                }
            }

            HorizontalDivider()
            if (sortedWords.isEmpty()) {
                Text(
                    text = "No custom blackout words configured yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Text(
                    text = "Active Blackout Terms (${sortedWords.size})",
                    style = MaterialTheme.typography.titleSmall
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    sortedWords.forEach { word ->
                        InputChip(
                            selected = true,
                            onClick = { onRemoveWord(word) },
                            label = { Text(word) },
                            trailingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Remove $word",
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            modifier = Modifier.testTag("ocr_word_chip_${word.replace(" ", "_")}")
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScheduledDowntimeCard(
    settings: GuardSettingsSnapshot,
    isDowntimeActiveNow: Boolean,
    onSaveSchedule: (
        enabled: Boolean,
        startHour: Int,
        startMinute: Int,
        endHour: Int,
        endMinute: Int,
        days: Set<Int>,
        includeTrustedApps: Boolean
    ) -> Unit,
    onOverrideDowntimeMinutes: (Int) -> Unit,
    onClearDowntimeOverride: () -> Unit
) {
    var enabled by remember(settings.downtimeEnabled) { mutableStateOf(settings.downtimeEnabled) }
    var startHour by remember(settings.downtimeStartHour) { mutableIntStateOf(settings.downtimeStartHour) }
    var startMinute by remember(settings.downtimeStartMinute) { mutableIntStateOf(settings.downtimeStartMinute) }
    var endHour by remember(settings.downtimeEndHour) { mutableIntStateOf(settings.downtimeEndHour) }
    var endMinute by remember(settings.downtimeEndMinute) { mutableIntStateOf(settings.downtimeEndMinute) }
    var selectedDays by remember(settings.downtimeDays) { mutableStateOf(settings.downtimeDays) }
    var includeTrusted by remember(settings.downtimeIncludeTrustedApps) { mutableStateOf(settings.downtimeIncludeTrustedApps) }

    val now = System.currentTimeMillis()
    val isOverrideActive = settings.downtimeOverrideUntilMillis > now

    fun adjustStart(deltaMinutes: Int) {
        val total = ((startHour * 60 + startMinute + deltaMinutes) % 1440 + 1440) % 1440
        startHour = total / 60
        startMinute = total % 60
    }

    fun adjustEnd(deltaMinutes: Int) {
        val total = ((endHour * 60 + endMinute + deltaMinutes) % 1440 + 1440) % 1440
        endHour = total / 60
        endMinute = total % 60
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Filled.Bedtime,
                    contentDescription = "Scheduled Downtime",
                    tint = MaterialTheme.colorScheme.secondary
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("Scheduled Downtime / Bedtime Freeze", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "Freezes apps (Device Owner) and blocks web DNS automatically during bedtime, school, or study hours.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = enabled,
                    onCheckedChange = {
                        enabled = it
                        onSaveSchedule(it, startHour, startMinute, endHour, endMinute, selectedDays, includeTrusted)
                    },
                    modifier = Modifier.testTag("downtime_enabled_switch")
                )
            }

            if (isDowntimeActiveNow || isOverrideActive) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = AmberContainer
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = if (isDowntimeActiveNow) {
                                "Downtime Active Now (${DowntimeScheduler.formatWindow(settings)})"
                            } else {
                                val minsLeft = ((settings.downtimeOverrideUntilMillis - now) / 60_000L).coerceAtLeast(1L)
                                "Parent Override Active (${minsLeft}m remaining)"
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = AmberOnContainer,
                            modifier = Modifier.weight(1f)
                        )
                        if (isDowntimeActiveNow) {
                            FilledTonalButton(
                                onClick = { onOverrideDowntimeMinutes(60) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.testTag("downtime_pause_1h_button")
                            ) {
                                Text("Pause 1h")
                            }
                        } else {
                            FilledTonalButton(
                                onClick = onClearDowntimeOverride,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.testTag("downtime_resume_schedule_button")
                            ) {
                                Text("Resume")
                            }
                        }
                    }
                }
            }

            // Quick Schedule Presets
            Text("Quick Presets", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = startHour == 21 && startMinute == 0 && endHour == 7 && endMinute == 0,
                    onClick = {
                        startHour = 21; startMinute = 0; endHour = 7; endMinute = 0
                    },
                    label = { Text("Bedtime 9 PM–7 AM") }
                )
                FilterChip(
                    selected = startHour == 8 && startMinute == 0 && endHour == 15 && endMinute == 0,
                    onClick = {
                        startHour = 8; startMinute = 0; endHour = 15; endMinute = 0
                    },
                    label = { Text("School 8 AM–3 PM") }
                )
                FilterChip(
                    selected = startHour == 22 && startMinute == 0 && endHour == 6 && endMinute == 30,
                    onClick = {
                        startHour = 22; startMinute = 0; endHour = 6; endMinute = 30
                    },
                    label = { Text("Late Night 10 PM–6:30 AM") }
                )
            }

            // Custom Start & End Time Steppers
            TimeStepperRow(
                title = "Freeze Starts",
                formattedTime = DowntimeScheduler.formatTime(startHour, startMinute),
                onMinusHour = { adjustStart(-60) },
                onMinus15 = { adjustStart(-15) },
                onPlus15 = { adjustStart(15) },
                onPlusHour = { adjustStart(60) }
            )

            TimeStepperRow(
                title = "Freeze Ends",
                formattedTime = DowntimeScheduler.formatTime(endHour, endMinute),
                onMinusHour = { adjustEnd(-60) },
                onMinus15 = { adjustEnd(-15) },
                onPlus15 = { adjustEnd(15) },
                onPlusHour = { adjustEnd(60) }
            )

            // Days of Week Selector
            Text("Active Days", style = MaterialTheme.typography.titleSmall)
            val allDays = listOf(
                Calendar.SUNDAY, Calendar.MONDAY, Calendar.TUESDAY,
                Calendar.WEDNESDAY, Calendar.THURSDAY, Calendar.FRIDAY, Calendar.SATURDAY
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                allDays.forEach { day ->
                    val isSelected = day in selectedDays
                    FilterChip(
                        selected = isSelected,
                        onClick = {
                            val next = if (isSelected && selectedDays.size > 1) {
                                selectedDays - day
                            } else {
                                selectedDays + day
                            }
                            selectedDays = next
                        },
                        label = { Text(DowntimeScheduler.dayShortLabel(day)) },
                        modifier = Modifier.testTag("downtime_day_$day")
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Also Freeze Trusted / Bypass Apps", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        text = "Phone Dialer, Emergency, Settings & Tznius Guard always stay accessible.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = includeTrusted,
                    onCheckedChange = { includeTrusted = it },
                    modifier = Modifier.testTag("downtime_include_trusted_switch")
                )
            }

            Button(
                onClick = {
                    onSaveSchedule(enabled, startHour, startMinute, endHour, endMinute, selectedDays, includeTrusted)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("downtime_save_button")
            ) {
                Text("Save & Apply Downtime Schedule")
            }
        }
    }
}

@Composable
private fun TimeStepperRow(
    title: String,
    formattedTime: String,
    onMinusHour: () -> Unit,
    onMinus15: () -> Unit,
    onPlus15: () -> Unit,
    onPlusHour: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(title, style = MaterialTheme.typography.labelLarge)
                Text(
                    text = formattedTime,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = onMinusHour,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.weight(1f)
                ) { Text("-1h") }
                OutlinedButton(
                    onClick = onMinus15,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.weight(1f)
                ) { Text("-15m") }
                OutlinedButton(
                    onClick = onPlus15,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.weight(1f)
                ) { Text("+15m") }
                OutlinedButton(
                    onClick = onPlusHour,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.weight(1f)
                ) { Text("+1h") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ParentTamperDigestCard(
    settings: GuardSettingsSnapshot,
    onSaveConfig: (
        email: String,
        phone: String,
        frequency: DigestFrequency,
        alertOnFailedPins: Boolean,
        alertOnVpnTamper: Boolean,
        alertOnVisionTamper: Boolean
    ) -> Unit,
    onSendEmailDigest: (String) -> Unit,
    onSendSmsDigest: (String) -> Unit,
    onCopyDigestReport: () -> Unit
) {
    var email by remember(settings.tamperAlertEmail) { mutableStateOf(settings.tamperAlertEmail) }
    var phone by remember(settings.tamperAlertPhone) { mutableStateOf(settings.tamperAlertPhone) }
    var frequency by remember(settings.tamperDigestFrequency) { mutableStateOf(settings.tamperDigestFrequency) }
    var alertFailedPins by remember(settings.alertOnFailedPins) { mutableStateOf(settings.alertOnFailedPins) }
    var alertVpn by remember(settings.alertOnVpnTamper) { mutableStateOf(settings.alertOnVpnTamper) }
    var alertVision by remember(settings.alertOnVisionTamper) { mutableStateOf(settings.alertOnVisionTamper) }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Filled.NotificationsActive,
                    contentDescription = "Parent Tamper Digest",
                    tint = MaterialTheme.colorScheme.error
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text("Parent Tamper Alerts & Email/SMS Digest", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "Instant tamper notifications plus customizable Email & SMS activity summaries (zero restricted SMS permissions — Play Store compliant).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            OutlinedTextField(
                value = email,
                onValueChange = { email = it },
                label = { Text("Parent Email Address") },
                placeholder = { Text("parent@example.com") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("tamper_email_input")
            )

            OutlinedTextField(
                value = phone,
                onValueChange = { phone = it },
                label = { Text("Parent Mobile Number (SMS Digest)") },
                placeholder = { Text("+1 555 123 4567") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("tamper_phone_input")
            )

            Text("Digest Reminder Schedule", style = MaterialTheme.typography.titleSmall)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DigestFrequency.entries.forEach { freq ->
                    FilterChip(
                        selected = frequency == freq,
                        onClick = { frequency = freq },
                        label = { Text(freq.label) },
                        modifier = Modifier.testTag("digest_freq_${freq.name.lowercase()}")
                    )
                }
            }

            Text("Alert Triggers", style = MaterialTheme.typography.titleSmall)
            TamperTriggerToggleRow("Failed Admin PIN / Lockout Attempts", alertFailedPins) { alertFailedPins = it }
            TamperTriggerToggleRow("External DNS VPN Revocation", alertVpn) { alertVpn = it }
            TamperTriggerToggleRow("External Visual Shield Stop Pill", alertVision) { alertVision = it }

            Button(
                onClick = {
                    onSaveConfig(email, phone, frequency, alertFailedPins, alertVpn, alertVision)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("tamper_save_config_button")
            ) {
                Text("Save Alert Preferences")
            }

            HorizontalDivider()
            Text("Send or Copy Live Digest Now", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = { onSendEmailDigest(email) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("tamper_send_email_button")
                ) {
                    Icon(Icons.Filled.Email, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Email")
                }
                FilledTonalButton(
                    onClick = { onSendSmsDigest(phone) },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("tamper_send_sms_button")
                ) {
                    Icon(Icons.Filled.Sms, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("SMS")
                }
                OutlinedButton(
                    onClick = onCopyDigestReport,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("tamper_copy_digest_button")
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Copy")
                }
            }
        }
    }
}

@Composable
private fun TamperTriggerToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f)
        )
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
