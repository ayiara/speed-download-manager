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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import android.text.format.DateUtils
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.browser.AdBlocker
import com.sdm.speeddownloadmanager.browser.BrowserUrlInputSanitizer
import com.sdm.speeddownloadmanager.browser.adblock.AdBlockFilterListCatalog
import com.sdm.speeddownloadmanager.browser.adblock.AdBlockSubscription
import com.sdm.speeddownloadmanager.browser.adblock.AdBlockSubscriptionCodec
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.ui.SettingsUiState
import com.sdm.speeddownloadmanager.ui.components.SdmMorphActionButton
import com.sdm.speeddownloadmanager.ui.components.SdmMorphButtonStyle
import com.sdm.speeddownloadmanager.ui.components.rememberTransientMorphState
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.ui.theme.tabular
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

@Composable
fun AdBlockManagementScreen(
    uiState: SettingsUiState,
    highlightKey: String?,
    onClearHighlight: () -> Unit,
    onNavigateBack: () -> Unit,
    onAddSubscription: (name: String, url: String) -> Unit,
    onToggleSubscription: (id: String, enabled: Boolean) -> Unit,
    onRefreshSubscription: (id: String) -> Unit,
    onRefreshAllSubscriptions: () -> Unit,
    onDeleteSubscription: (id: String) -> Unit,
    onToggleFilterList: (id: String, enabled: Boolean) -> Unit,
    onUpdateFilterLists: () -> Unit,
    onAddManualRule: (String) -> Unit,
    onRemoveManualRule: (String) -> Unit,
    onAddWhitelistDomain: (String) -> Unit,
    onRemoveWhitelistDomain: (String) -> Unit,
    onClearWhitelist: () -> Unit,
    modifier: Modifier = Modifier
) {
    val settings = uiState.settings
    val listState = rememberLazyListState()
    var activeHighlight by remember { mutableStateOf(highlightKey) }
    var showAddSubDialog by remember { mutableStateOf(false) }
    var manualRuleInput by remember { mutableStateOf("") }
    var whitelistInput by remember { mutableStateOf("") }

    LaunchedEffect(highlightKey) {
        if (highlightKey != null) {
            activeHighlight = highlightKey
            val targetIndex = when (highlightKey) {
                SettingsHighlightKeys.ADBLOCK_FILTERS -> 1
                SettingsHighlightKeys.ADBLOCK_WHITELIST -> 4
                else -> -1
            }
            if (targetIndex >= 0) {
                listState.animateScrollToItem(targetIndex)
            }
            delay(1_600L)
            activeHighlight = null
            onClearHighlight()
        }
    }

    val builtInCount = remember { AdBlocker.builtInRuleCount() }
    val sortedWhitelist = remember(settings.adBlockerWhitelistedDomains) {
        settings.adBlockerWhitelistedDomains.sorted()
    }

    SettingsSubPageScaffold(
        title = stringResource(R.string.settings_adblock_manage_title),
        onNavigateBack = onNavigateBack,
        modifier = modifier
    ) { innerPadding ->
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // 1. Built-in Filter List Status Card
            item(key = "adblock_builtin") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    SettingsSectionLabel(text = stringResource(R.string.settings_adblock_builtin_section))
                    SettingsGroupCard(contentPadding = PaddingValues(16.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Shield,
                                contentDescription = null,
                                tint = if (settings.adBlockerDefaultEnabled) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(22.dp)
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_adblock_builtin_title),
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = if (settings.adBlockerDefaultEnabled) {
                                        stringResource(
                                            R.string.settings_adblock_builtin_status_active,
                                            builtInCount
                                        )
                                    } else {
                                        stringResource(
                                            R.string.settings_adblock_builtin_status_paused,
                                            builtInCount
                                        )
                                    },
                                    style = MaterialTheme.typography.bodySmall.tabular(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = stringResource(
                                        R.string.settings_adblock_custom_active_summary,
                                        uiState.adBlockCustomBlockedCount,
                                        uiState.adBlockCustomAllowedCount
                                    ),
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }

            // 2. Curated Updatable Filter Lists Card (AdGuard DNS & OISD Small)
            item(key = "adblock_curated_filter_lists") {
                AdBlockFilterListsCard(
                    settings = settings,
                    activeDomainCount = uiState.subscribedBlockedDomainCount,
                    isSyncing = uiState.isFilterListsSyncing,
                    isHighlighted = activeHighlight == SettingsHighlightKeys.ADBLOCK_FILTERS,
                    onToggleList = onToggleFilterList,
                    onUpdateLists = onUpdateFilterLists
                )
            }

            // 3. Custom Filter Subscriptions Card
            item(key = SettingsHighlightKeys.ADBLOCK_FILTERS) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    SettingsSectionLabel(text = stringResource(R.string.settings_adblock_subscriptions_section))
                    SettingsGroupCard(
                        isHighlighted = activeHighlight == SettingsHighlightKeys.ADBLOCK_FILTERS
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            FilledTonalButton(
                                onClick = { showAddSubDialog = true },
                                enabled = !uiState.isAdBlockBusy,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.settings_adblock_add_list),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            OutlinedButton(
                                onClick = onRefreshAllSubscriptions,
                                enabled = !uiState.isAdBlockBusy && settings.adBlockerSubscriptions.isNotEmpty(),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                if (uiState.isAdBlockBusy) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(15.dp),
                                        strokeWidth = 2.dp
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.Rounded.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.settings_adblock_refresh_all),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }

                        if (settings.adBlockerSubscriptions.isEmpty()) {
                            Text(
                                text = stringResource(R.string.settings_adblock_subscriptions_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                            )
                        } else {
                            settings.adBlockerSubscriptions.forEachIndexed { index, sub ->
                                if (index == 0) {
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                    )
                                } else {
                                    SettingsGroupDivider()
                                }
                                SubscriptionRow(
                                    subscription = sub,
                                    isBusy = uiState.isAdBlockBusy || sub.id in uiState.adBlockBusyListIds,
                                    onToggleEnabled = { enabled -> onToggleSubscription(sub.id, enabled) },
                                    onRefresh = { onRefreshSubscription(sub.id) },
                                    onDelete = { onDeleteSubscription(sub.id) }
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                        }
                    }
                }
            }

            // 3. Manual Custom Rules Card
            item(key = "adblock_manual_rules") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    SettingsSectionLabel(text = stringResource(R.string.settings_adblock_manual_section))
                    SettingsGroupCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.settings_adblock_manual_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = manualRuleInput,
                                    onValueChange = { manualRuleInput = it },
                                    placeholder = {
                                        Text(
                                            text = stringResource(R.string.settings_adblock_manual_placeholder),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Uri,
                                        autoCorrectEnabled = false,
                                        capitalization = KeyboardCapitalization.None,
                                        imeAction = ImeAction.Done
                                    ),
                                    colors = SdmTheme.outlinedTextFieldColors(),
                                    modifier = Modifier.weight(1f)
                                )
                                FilledTonalButton(
                                    onClick = {
                                        val input = manualRuleInput.trim()
                                        if (input.isNotEmpty()) {
                                            onAddManualRule(input)
                                            manualRuleInput = ""
                                        }
                                    },
                                    enabled = manualRuleInput.isNotBlank()
                                ) {
                                    Text(stringResource(R.string.action_add))
                                }
                            }
                        }

                        if (settings.adBlockerManualRules.isEmpty()) {
                            Text(
                                text = stringResource(R.string.settings_adblock_manual_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                            )
                        } else {
                            settings.adBlockerManualRules.forEachIndexed { index, rule ->
                                if (index == 0) {
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                    )
                                } else {
                                    SettingsGroupDivider()
                                }
                                val isAllowRule = rule.startsWith("@@")
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = if (isAllowRule) {
                                            SdmTheme.colors.successContainer
                                        } else {
                                            MaterialTheme.colorScheme.errorContainer
                                        }
                                    ) {
                                        Text(
                                            text = if (isAllowRule) {
                                                stringResource(R.string.settings_adblock_manual_badge_allow)
                                            } else {
                                                stringResource(R.string.settings_adblock_manual_badge_block)
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isAllowRule) {
                                                SdmTheme.colors.onSuccessContainer
                                            } else {
                                                MaterialTheme.colorScheme.onErrorContainer
                                            },
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                    Text(
                                        text = rule,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(onClick = { onRemoveManualRule(rule) }) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = stringResource(R.string.cd_remove_manual_rule),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                        }
                    }
                }
            }

            // 4. Per-Site Whitelist Card
            item(key = SettingsHighlightKeys.ADBLOCK_WHITELIST) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    SettingsSectionLabel(text = stringResource(R.string.settings_whitelist_title))
                    SettingsGroupCard(
                        isHighlighted = activeHighlight == SettingsHighlightKeys.ADBLOCK_WHITELIST
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (sortedWhitelist.isEmpty()) {
                                        stringResource(R.string.settings_whitelist_empty)
                                    } else {
                                        stringResource(
                                            R.string.settings_whitelist_subtitle_count,
                                            sortedWhitelist.size
                                        )
                                    },
                                    style = MaterialTheme.typography.bodySmall.tabular(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                                if (sortedWhitelist.isNotEmpty()) {
                                    TextButton(
                                        onClick = onClearWhitelist,
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text(stringResource(R.string.settings_whitelist_clear_all))
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = whitelistInput,
                                    onValueChange = {
                                        whitelistInput = BrowserUrlInputSanitizer.stripStrayDotSpaces(it)
                                    },
                                    placeholder = {
                                        Text(stringResource(R.string.settings_adblock_whitelist_input_placeholder))
                                    },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Uri,
                                        autoCorrectEnabled = false,
                                        capitalization = KeyboardCapitalization.None,
                                        imeAction = ImeAction.Done
                                    ),
                                    colors = SdmTheme.outlinedTextFieldColors(),
                                    modifier = Modifier.weight(1f)
                                )
                                FilledTonalButton(
                                    onClick = {
                                        val input = BrowserUrlInputSanitizer.stripStrayDotSpaces(whitelistInput).trim()
                                        if (input.isNotEmpty()) {
                                            onAddWhitelistDomain(input)
                                            whitelistInput = ""
                                        }
                                    },
                                    enabled = whitelistInput.isNotBlank()
                                ) {
                                    Text(stringResource(R.string.action_add))
                                }
                            }
                        }

                        if (sortedWhitelist.isNotEmpty()) {
                            sortedWhitelist.forEachIndexed { index, domain ->
                                if (index == 0) {
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                    )
                                } else {
                                    SettingsGroupDivider()
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Public,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = domain,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(onClick = { onRemoveWhitelistDomain(domain) }) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = stringResource(
                                                R.string.cd_remove_whitelist_domain,
                                                domain
                                            ),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(16.dp)) }
        }
    }

    if (showAddSubDialog) {
        AddFilterSubscriptionDialog(
            onDismiss = { showAddSubDialog = false },
            onConfirm = { name, url ->
                showAddSubDialog = false
                onAddSubscription(name, url)
            }
        )
    }
}

@Composable
private fun SubscriptionRow(
    subscription: AdBlockSubscription,
    isBusy: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onRefresh: () -> Unit,
    onDelete: () -> Unit
) {
    val updatedLabel = remember(subscription.lastUpdatedEpochMs) {
        if (subscription.lastUpdatedEpochMs > 0L) {
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                .format(Date(subscription.lastUpdatedEpochMs))
        } else {
            null
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = subscription.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subscription.url,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Switch(
                checked = subscription.enabled,
                onCheckedChange = onToggleEnabled,
                colors = SdmTheme.switchColors()
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = if (updatedLabel != null) {
                    stringResource(
                        R.string.settings_adblock_sub_meta,
                        subscription.ruleCount,
                        updatedLabel
                    )
                } else {
                    stringResource(R.string.settings_adblock_sub_not_updated)
                },
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onRefresh,
                    enabled = !isBusy
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.cd_refresh_filter_list),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
                IconButton(
                    onClick = onDelete,
                    enabled = !isBusy
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = stringResource(R.string.cd_delete_filter_list),
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun AddFilterSubscriptionDialog(
    onDismiss: () -> Unit,
    onConfirm: (name: String, url: String) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var urlError by remember { mutableStateOf<String?>(null) }
    val invalidUrlError = stringResource(R.string.settings_adblock_add_dialog_url_error)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_adblock_add_dialog_title)) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(stringResource(R.string.settings_adblock_add_dialog_name_label)) },
                    placeholder = { Text(stringResource(R.string.settings_adblock_add_dialog_name_placeholder)) },
                    singleLine = true,
                    colors = SdmTheme.outlinedTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = {
                        url = BrowserUrlInputSanitizer.stripStrayDotSpaces(it)
                        urlError = null
                    },
                    label = { Text(stringResource(R.string.settings_adblock_add_dialog_url_label)) },
                    placeholder = { Text(stringResource(R.string.settings_adblock_add_dialog_url_placeholder)) },
                    singleLine = true,
                    isError = urlError != null,
                    supportingText = urlError?.let { err -> { Text(err) } },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        autoCorrectEnabled = false,
                        capitalization = KeyboardCapitalization.None,
                        imeAction = ImeAction.Done
                    ),
                    colors = SdmTheme.outlinedTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmedUrl = BrowserUrlInputSanitizer.stripStrayDotSpaces(url).trim()
                    if (!AdBlockSubscriptionCodec.isValidSubscriptionUrl(trimmedUrl)) {
                        urlError = invalidUrlError
                    } else {
                        onConfirm(name.trim(), trimmedUrl)
                    }
                }
            ) {
                Text(stringResource(R.string.action_add))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}

@Composable
private fun AdBlockFilterListsCard(
    settings: AppSettings,
    activeDomainCount: Int,
    isSyncing: Boolean,
    isHighlighted: Boolean,
    onToggleList: (id: String, enabled: Boolean) -> Unit,
    onUpdateLists: () -> Unit,
    modifier: Modifier = Modifier
) {
    val numberFormatter = remember { NumberFormat.getIntegerInstance() }
    val enabledCachedCount = remember(settings.enabledFilterLists, settings.filterListMetadata) {
        settings.enabledFilterLists.sumOf { id ->
            settings.filterListMetadata[id]?.ruleCount ?: 0
        }
    }
    val displayedDomainCount = if (activeDomainCount > 0) activeDomainCount else enabledCachedCount
    val latestUpdatedMs = remember(settings.enabledFilterLists, settings.filterListMetadata) {
        val enabledLatest = settings.enabledFilterLists
            .mapNotNull { settings.filterListMetadata[it]?.lastUpdatedEpochMs }
            .filter { it > 0L }
            .maxOrNull()
        enabledLatest
            ?: settings.filterListMetadata.values
                .map { it.lastUpdatedEpochMs }
                .filter { it > 0L }
                .maxOrNull()
            ?: 0L
    }

    val summaryText = if (displayedDomainCount > 0) {
        val domainsLabel = stringResource(
            R.string.settings_adblock_filter_lists_active_domains,
            numberFormatter.format(displayedDomainCount)
        )
        if (latestUpdatedMs > 0L) {
            val relativeTime = remember(latestUpdatedMs) {
                DateUtils.getRelativeTimeSpanString(
                    latestUpdatedMs,
                    System.currentTimeMillis(),
                    DateUtils.MINUTE_IN_MILLIS,
                    DateUtils.FORMAT_ABBREV_RELATIVE
                ).toString()
            }
            stringResource(
                R.string.settings_adblock_filter_lists_summary_with_time,
                domainsLabel,
                relativeTime
            )
        } else {
            domainsLabel
        }
    } else {
        stringResource(R.string.settings_adblock_filter_lists_not_downloaded)
    }

    SettingsGroupCard(
        modifier = modifier,
        isHighlighted = isHighlighted
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Shield,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = stringResource(R.string.settings_adblock_filter_lists_title),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        SettingsGroupDivider()

        AdBlockFilterListCatalog.ALL.forEachIndexed { index, preset ->
            if (index > 0) {
                SettingsGroupDivider()
            }
            val isEnabled = preset.id in settings.enabledFilterLists
            val meta = settings.filterListMetadata[preset.id]
            val descriptionRes = when (preset.id) {
                AdBlockFilterListCatalog.ID_ADGUARD_DNS ->
                    R.string.settings_adblock_filter_lists_adguard_desc
                AdBlockFilterListCatalog.ID_OISD_SMALL ->
                    R.string.settings_adblock_filter_lists_oisd_desc
                else -> R.string.settings_adblock_filter_lists_adguard_desc
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable(
                        role = Role.Switch,
                        onClick = { onToggleList(preset.id, !isEnabled) }
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = preset.name,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (meta != null && meta.ruleCount > 0) {
                            Text(
                                text = stringResource(
                                    R.string.settings_adblock_filter_lists_active_domains,
                                    numberFormatter.format(meta.ruleCount)
                                ),
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    }
                    Text(
                        text = stringResource(descriptionRes),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(modifier = Modifier.width(4.dp))

                Switch(
                    checked = isEnabled,
                    onCheckedChange = { checked -> onToggleList(preset.id, checked) },
                    colors = SdmTheme.switchColors()
                )
            }
        }

        SettingsGroupDivider()

        var syncBaselineMs by remember { mutableStateOf(latestUpdatedMs) }
        if (isSyncing && syncBaselineMs != latestUpdatedMs) {
            syncBaselineMs = latestUpdatedMs
        }
        val updateListsLabel = stringResource(R.string.settings_adblock_filter_lists_update_button)
        val updateListsMorphState = rememberTransientMorphState(
            isLoading = isSyncing,
            hasSucceeded = latestUpdatedMs > syncBaselineMs || displayedDomainCount > 0,
            hasError = latestUpdatedMs <= syncBaselineMs && displayedDomainCount == 0,
            loadingLabel = stringResource(R.string.settings_adblock_filter_lists_updating),
            successLabel = updateListsLabel,
            errorLabel = updateListsLabel
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SdmMorphActionButton(
                state = updateListsMorphState,
                onClick = onUpdateLists,
                idleLabel = updateListsLabel,
                idleIcon = Icons.Rounded.Refresh,
                enabled = !isSyncing && settings.enabledFilterLists.isNotEmpty(),
                style = SdmMorphButtonStyle.FilledTonal,
                shape = RoundedCornerShape(12.dp),
                minHeight = 48.dp,
                iconSize = 16.dp,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
