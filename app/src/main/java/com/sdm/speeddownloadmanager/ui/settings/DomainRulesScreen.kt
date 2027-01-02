package com.sdm.speeddownloadmanager.ui.settings

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.browser.BrowserUrlInputSanitizer
import com.sdm.speeddownloadmanager.data.local.DomainRuleEntity
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.util.CustomHeadersParser

@Composable
fun DomainRulesScreen(
    rules: List<DomainRuleEntity>,
    onNavigateBack: () -> Unit,
    onSaveRule: (DomainRuleEntity) -> Unit,
    onToggleRule: (Long, Boolean) -> Unit,
    onDeleteRule: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    var editingRule by remember { mutableStateOf<DomainRuleEntity?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }

    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_hub_domain_rules_title),
        onNavigateBack = onNavigateBack,
        modifier = modifier
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "add_rule_cta") {
                FilledTonalButton(
                    onClick = { showCreateDialog = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(text = stringResource(R.string.settings_domain_rules_add))
                }
            }

            if (rules.isEmpty()) {
                item(key = "empty_domain_rules") {
                    SettingsGroupCard(contentPadding = PaddingValues(20.dp)) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Language,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(32.dp)
                            )
                            Text(
                                text = stringResource(R.string.settings_domain_rules_empty_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = stringResource(R.string.settings_domain_rules_empty_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(rules, key = { it.id }) { rule ->
                    SettingsGroupCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { editingRule = rule },
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = rule.hostPattern,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = buildRuleSummary(rule),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Switch(
                                checked = rule.enabled,
                                onCheckedChange = { onToggleRule(rule.id, it) }
                            )
                            IconButton(onClick = { onDeleteRule(rule.id) }) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = stringResource(R.string.action_delete),
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val activeEdit = editingRule
    if (showCreateDialog || activeEdit != null) {
        DomainRuleEditorDialog(
            initialRule = activeEdit,
            onDismiss = {
                showCreateDialog = false
                editingRule = null
            },
            onSave = { updated ->
                onSaveRule(updated)
                showCreateDialog = false
                editingRule = null
            }
        )
    }
}

@Composable
private fun buildRuleSummary(rule: DomainRuleEntity): String {
    val parts = mutableListOf<String>()
    if (rule.threadCount > 0) {
        parts.add(stringResource(R.string.settings_domain_rules_summary_connections, rule.threadCount))
    }
    if (rule.speedLimitKbps > 0) parts.add("${rule.speedLimitKbps} KB/s")
    if (rule.targetSubdir.isNotBlank()) parts.add(rule.targetSubdir)
    if (rule.useBrowserCookies) {
        parts.add(stringResource(R.string.settings_domain_rules_summary_login))
    }
    val headerCount = CustomHeadersParser.parseJson(rule.customHeadersJson).size
    if (headerCount > 0) {
        parts.add(stringResource(R.string.settings_domain_rules_summary_headers, headerCount))
    }
    return if (parts.isEmpty()) {
        stringResource(R.string.settings_domain_rules_summary_default)
    } else {
        parts.joinToString(" • ")
    }
}

@Composable
private fun DomainRuleEditorDialog(
    initialRule: DomainRuleEntity?,
    onDismiss: () -> Unit,
    onSave: (DomainRuleEntity) -> Unit
) {
    var hostInput by remember(initialRule) { mutableStateOf(initialRule?.hostPattern.orEmpty()) }
    var threadsInput by remember(initialRule) {
        mutableStateOf(initialRule?.threadCount?.takeIf { it > 0 }?.toString().orEmpty())
    }
    var speedInput by remember(initialRule) {
        mutableStateOf(initialRule?.speedLimitKbps?.takeIf { it > 0 }?.toString().orEmpty())
    }
    var subdirInput by remember(initialRule) { mutableStateOf(initialRule?.targetSubdir.orEmpty()) }
    var headersInput by remember(initialRule) {
        val formatted = CustomHeadersParser.parseJson(initialRule?.customHeadersJson)
            .entries.joinToString("\n") { (k, v) -> "$k: $v" }
        mutableStateOf(formatted)
    }
    var useCookies by remember(initialRule) { mutableStateOf(initialRule?.useBrowserCookies ?: false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(
                    if (initialRule == null) R.string.settings_domain_rules_add
                    else R.string.settings_domain_rules_edit
                )
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = hostInput,
                    onValueChange = {
                        hostInput = BrowserUrlInputSanitizer.stripStrayDotSpaces(it)
                    },
                    label = { Text(stringResource(R.string.settings_domain_rules_host_label)) },
                    placeholder = { Text(stringResource(R.string.settings_domain_rules_host_hint)) },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        autoCorrectEnabled = false,
                        capitalization = KeyboardCapitalization.None,
                        imeAction = ImeAction.Next
                    ),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = threadsInput,
                    onValueChange = { threadsInput = it.filter(Char::isDigit).take(2) },
                    label = { Text(stringResource(R.string.settings_domain_rules_threads_label)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = speedInput,
                    onValueChange = { speedInput = it.filter(Char::isDigit).take(6) },
                    label = { Text(stringResource(R.string.settings_domain_rules_speed_label)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = subdirInput,
                    onValueChange = { subdirInput = it },
                    label = { Text(stringResource(R.string.settings_domain_rules_subdir_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = headersInput,
                    onValueChange = { headersInput = it },
                    label = { Text(stringResource(R.string.settings_domain_rules_headers_label)) },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = stringResource(R.string.settings_domain_rules_use_cookies),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = useCookies,
                        onCheckedChange = { useCookies = it }
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val threads = (threadsInput.toIntOrNull() ?: 0).coerceIn(0, AppSettings.MAX_THREADS)
                    val speed = (speedInput.toIntOrNull() ?: 0).coerceIn(0, AppSettings.MAX_SPEED_LIMIT_KBPS)
                    val headersJson = CustomHeadersParser.serializeToJson(
                        CustomHeadersParser.parseLines(headersInput)
                    )
                    onSave(
                        DomainRuleEntity(
                            id = initialRule?.id ?: 0L,
                            hostPattern = BrowserUrlInputSanitizer.stripStrayDotSpaces(hostInput).trim(),
                            threadCount = threads,
                            speedLimitKbps = speed,
                            targetSubdir = subdirInput.trim(),
                            customHeadersJson = headersJson,
                            useBrowserCookies = useCookies,
                            enabled = initialRule?.enabled ?: true
                        )
                    )
                }
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
