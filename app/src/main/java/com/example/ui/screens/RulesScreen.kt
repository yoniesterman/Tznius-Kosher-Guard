package com.example.ui.screens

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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.ui.unit.dp
import com.example.data.local.DomainRuleEntity
import com.example.data.model.ContentCategory
import com.example.data.model.DomainRuleType
import com.example.data.model.RuleAction
import com.example.data.model.WhitelistPresetPack
import com.example.ui.GuardUiState
import com.example.ui.components.AdminLockGateCard
import com.example.ui.theme.JetBrainsMonoFontFamily

@Composable
fun RulesScreen(
    uiState: GuardUiState,
    onUnlock: (String, (Boolean, String?) -> Unit) -> Unit,
    onToggleCategory: (ContentCategory, Boolean) -> Unit,
    onAddDomainRule: (String, DomainRuleType, RuleAction, String) -> Unit,
    onDeleteDomainRule: (Long) -> Unit,
    onSetBrowserWhitelistOnlyMode: (Boolean) -> Unit,
    onSetWhitelistAllowEssentialOs: (Boolean) -> Unit,
    onApplyWhitelistPresetPack: (WhitelistPresetPack) -> Unit,
    onOpenBackupSettings: () -> Unit
) {
    if (!uiState.isUnlocked) {
        AdminLockGateCard(
            title = "Categories & Domains Locked",
            subtitle = "Unlock with your Admin Password to modify DNS filter categories or domain rules.",
            cooldownSeconds = uiState.pinCooldownRemainingSeconds,
            onUnlock = onUnlock
        )
        return
    }

    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Categories, 1 = Domains
    val enabledMap = remember(uiState.categories) {
        uiState.categories.associate { it.categoryId to it.enabled }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            SegmentedButton(
                selected = selectedTab == 0,
                onClick = { selectedTab = 0 },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                modifier = Modifier.testTag("rules_tab_categories")
            ) {
                Text("Categories (${ContentCategory.entries.size})")
            }
            SegmentedButton(
                selected = selectedTab == 1,
                onClick = { selectedTab = 1 },
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                modifier = Modifier.testTag("rules_tab_domains")
            ) {
                Text("Domains (${uiState.domainRules.size})")
            }
        }

        if (selectedTab == 0) {
            CategoriesList(
                enabledMap = enabledMap,
                onToggleCategory = onToggleCategory
            )
        } else {
            CustomDomainsManager(
                rules = uiState.domainRules,
                whitelistOnlyMode = uiState.settings.browserWhitelistOnlyMode,
                whitelistAllowEssentialOs = uiState.settings.whitelistAllowEssentialOs,
                onSetWhitelistOnlyMode = onSetBrowserWhitelistOnlyMode,
                onSetWhitelistAllowEssentialOs = onSetWhitelistAllowEssentialOs,
                onApplyPresetPack = onApplyWhitelistPresetPack,
                onAddRule = onAddDomainRule,
                onDeleteRule = onDeleteDomainRule,
                onOpenBackupSettings = onOpenBackupSettings
            )
        }
    }
}

@Composable
private fun CategoriesList(
    enabledMap: Map<String, Boolean>,
    onToggleCategory: (ContentCategory, Boolean) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(ContentCategory.entries, key = { it.id }) { category ->
            val isEnabled = enabledMap[category.id] ?: category.defaultEnabled
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = category.title,
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = category.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "${category.builtInDomains.size} curated endpoints enforced locally",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(modifier = Modifier.width(12.dp))
                    Switch(
                        checked = isEnabled,
                        onCheckedChange = { onToggleCategory(category, it) },
                        modifier = Modifier.testTag("category_switch_${category.id}")
                    )
                }
            }
        }
    }
}

@Composable
private fun CustomDomainsManager(
    rules: List<DomainRuleEntity>,
    whitelistOnlyMode: Boolean,
    whitelistAllowEssentialOs: Boolean,
    onSetWhitelistOnlyMode: (Boolean) -> Unit,
    onSetWhitelistAllowEssentialOs: (Boolean) -> Unit,
    onApplyPresetPack: (WhitelistPresetPack) -> Unit,
    onAddRule: (String, DomainRuleType, RuleAction, String) -> Unit,
    onDeleteRule: (Long) -> Unit,
    onOpenBackupSettings: () -> Unit
) {
    var patternInput by remember { mutableStateOf("") }
    var selectedType by remember { mutableStateOf(DomainRuleType.WILDCARD) }
    var selectedAction by remember { mutableStateOf(if (whitelistOnlyMode) RuleAction.ALLOW else RuleAction.BLOCK) }
    var searchQuery by remember { mutableStateOf("") }
    var actionFilter by remember { mutableStateOf<RuleAction?>(null) }

    val allowCount = remember(rules) { rules.count { it.action == RuleAction.ALLOW.name } }

    val filteredRules = remember(rules, searchQuery, actionFilter) {
        rules.filter { rule ->
            val matchesQuery = searchQuery.isBlank() ||
                rule.pattern.contains(searchQuery.trim(), ignoreCase = true) ||
                rule.note.contains(searchQuery.trim(), ignoreCase = true)
            val matchesAction = actionFilter == null || rule.action == actionFilter!!.name
            matchesQuery && matchesAction
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Browser Whitelist-Only Mode Card (Option 4)
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (whitelistOnlyMode) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
                    } else {
                        MaterialTheme.colorScheme.surface
                    }
                )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Browser Whitelist-Only Mode", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = if (whitelistOnlyMode) {
                                    "STRICT LOCK ON — Blocks ALL websites except your $allowCount approved Allow Override rule(s)."
                                } else {
                                    "Block every website on the internet except a custom list of approved sites you add below."
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Switch(
                            checked = whitelistOnlyMode,
                            onCheckedChange = {
                                onSetWhitelistOnlyMode(it)
                                if (it) selectedAction = RuleAction.ALLOW
                            },
                            modifier = Modifier.testTag("whitelist_only_mode_switch")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Keep Essential Android OS Services Working", style = MaterialTheme.typography.bodySmall)
                            Text(
                                text = "Allows system clock, Wi-Fi check & push alerts while blocking all unapproved web sites.",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = whitelistAllowEssentialOs,
                            onCheckedChange = onSetWhitelistAllowEssentialOs,
                            modifier = Modifier.testTag("whitelist_essential_os_switch")
                        )
                    }

                    Text(
                        text = "Customizable Starter Whitelist Packs (editable/removable below):",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        WhitelistPresetPack.entries.forEach { pack ->
                            OutlinedButton(
                                onClick = { onApplyPresetPack(pack) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("whitelist_pack_${pack.name.lowercase()}")
                            ) {
                                Text("+ ${pack.title}", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }

        // Add Rule Bar Card
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Add Domain or Keyword Rule", style = MaterialTheme.typography.titleMedium)
                        OutlinedButton(
                            onClick = onOpenBackupSettings,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier.testTag("domains_backup_shortcut_button")
                        ) {
                            Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("JSON Backup", style = MaterialTheme.typography.labelMedium)
                        }
                    }

                    OutlinedTextField(
                        value = patternInput,
                        onValueChange = { patternInput = it },
                        label = {
                            Text(
                                when (selectedType) {
                                    DomainRuleType.EXACT -> "Exact domain (e.g. example.com)"
                                    DomainRuleType.WILDCARD -> "Wildcard domain (e.g. *.example.com)"
                                    DomainRuleType.KEYWORD -> "URL keyword (e.g. reels)"
                                }
                            )
                        },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("add_domain_input")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        DomainRuleType.entries.forEach { type ->
                            FilterChip(
                                selected = selectedType == type,
                                onClick = { selectedType = type },
                                label = { Text(type.label, style = MaterialTheme.typography.labelMedium) },
                                modifier = Modifier.testTag("rule_type_${type.name.lowercase()}")
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = selectedAction == RuleAction.BLOCK,
                                onClick = { selectedAction = RuleAction.BLOCK },
                                leadingIcon = {
                                    Icon(Icons.Filled.Block, contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                label = { Text("Block") },
                                modifier = Modifier.testTag("rule_action_block")
                            )
                            FilterChip(
                                selected = selectedAction == RuleAction.ALLOW,
                                onClick = { selectedAction = RuleAction.ALLOW },
                                leadingIcon = {
                                    Icon(Icons.Filled.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                label = { Text("Allow Override") },
                                modifier = Modifier.testTag("rule_action_allow")
                            )
                        }

                        Button(
                            onClick = {
                                if (patternInput.isNotBlank()) {
                                    onAddRule(patternInput, selectedType, selectedAction, "")
                                    patternInput = ""
                                }
                            },
                            modifier = Modifier.testTag("add_domain_submit_button")
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Add")
                        }
                    }

                    Text(
                        text = "Allow rules strictly override blocked categories. DNS cache reloads immediately.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Search & Filter Bar
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search custom domains or keywords...") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = "Search rules") },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("domain_search_input")
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = actionFilter == null,
                        onClick = { actionFilter = null },
                        label = { Text("All (${rules.size})") }
                    )
                    FilterChip(
                        selected = actionFilter == RuleAction.BLOCK,
                        onClick = { actionFilter = RuleAction.BLOCK },
                        label = { Text("Blocked") }
                    )
                    FilterChip(
                        selected = actionFilter == RuleAction.ALLOW,
                        onClick = { actionFilter = RuleAction.ALLOW },
                        label = { Text("Whitelisted") }
                    )
                }
            }
        }

        if (filteredRules.isEmpty()) {
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = if (rules.isEmpty()) "No custom domain rules yet" else "No matching rules",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Add an exact domain, *.wildcard, or keyword above to override or extend category filters.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        } else {
            items(filteredRules, key = { it.id }) { rule ->
                val isAllow = rule.action == RuleAction.ALLOW.name
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (isAllow) Icons.Filled.CheckCircle else Icons.Filled.Block,
                            contentDescription = rule.action,
                            tint = if (isAllow) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = rule.pattern,
                                style = MaterialTheme.typography.titleSmall.copy(fontFamily = JetBrainsMonoFontFamily)
                            )
                            Text(
                                text = "${if (isAllow) "ALLOW OVERRIDE" else "BLOCK"} • ${rule.matchType}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isAllow) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                            )
                        }
                        IconButton(
                            onClick = { onDeleteRule(rule.id) },
                            modifier = Modifier.testTag("delete_rule_${rule.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Delete,
                                contentDescription = "Delete domain rule",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}
