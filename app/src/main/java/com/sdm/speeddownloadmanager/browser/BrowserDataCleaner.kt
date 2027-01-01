package com.sdm.speeddownloadmanager.browser

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.data.local.BrowserDao
import com.sdm.speeddownloadmanager.data.settings.SettingsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Granular selection for Clear Browsing Data.
 * Default checked: History, Cache, Cookies & Site Data.
 * Default unchecked: Saved Open Tabs (Session Restore), Per-Site Settings.
 */
data class ClearBrowsingDataOptions(
    val clearHistory: Boolean = true,
    val clearCache: Boolean = true,
    val clearCookiesAndSiteData: Boolean = true,
    val clearSavedSession: Boolean = false,
    val clearPerSiteSettings: Boolean = false
) {
    val hasAnySelection: Boolean
        get() = clearHistory ||
            clearCache ||
            clearCookiesAndSiteData ||
            clearSavedSession ||
            clearPerSiteSettings
}

/**
 * Executes granular Speed Browser data cleanup across Room, WebView, CookieManager, WebStorage,
 * and DataStore preferences.
 */
object BrowserDataCleaner {

    private val WEBVIEW_CACHE_DIR_NAMES = setOf(
        "WebView",
        "org.chromium.android_webview",
        "webview"
    )

    suspend fun clear(
        context: Context,
        browserDao: BrowserDao,
        settingsRepository: SettingsRepository,
        options: ClearBrowsingDataOptions,
        activeWebViews: List<WebView> = emptyList()
    ) {
        if (!options.hasAnySelection) return

        if (options.clearHistory) {
            withContext(Dispatchers.IO) {
                runCatching { browserDao.clearHistory() }
            }
        }

        if (options.clearCache) {
            if (activeWebViews.isNotEmpty()) {
                withContext(Dispatchers.Main) {
                    activeWebViews.forEach { wv ->
                        runCatching { wv.clearCache(true) }
                    }
                }
            }
            withContext(Dispatchers.IO) {
                clearWebViewCacheDirs(context.applicationContext)
            }
        }

        if (options.clearCookiesAndSiteData) {
            withContext(Dispatchers.Main) {
                runCatching {
                    val cookieManager = CookieManager.getInstance()
                    cookieManager.removeAllCookies(null)
                    cookieManager.flush()
                }
                runCatching {
                    WebStorage.getInstance().deleteAllData()
                }
            }
        }

        if (options.clearSavedSession) {
            withContext(Dispatchers.IO) {
                runCatching { settingsRepository.clearSavedBrowserSession() }
            }
        }

        if (options.clearPerSiteSettings) {
            withContext(Dispatchers.IO) {
                runCatching { settingsRepository.clearPerSiteBrowserSettings() }
            }
        }
    }

    private fun clearWebViewCacheDirs(appContext: Context) {
        val cacheRoot = appContext.cacheDir ?: return
        WEBVIEW_CACHE_DIR_NAMES.forEach { dirName ->
            val dir = File(cacheRoot, dirName)
            if (dir.exists() && dir.isDirectory) {
                runCatching { deleteChildrenRecursively(dir) }
            }
        }
    }

    private fun deleteChildrenRecursively(directory: File) {
        directory.listFiles()?.forEach { child ->
            if (child.isDirectory) {
                deleteChildrenRecursively(child)
            }
            runCatching { child.delete() }
        }
    }
}

@Composable
fun ClearBrowsingDataDialog(
    onConfirm: (ClearBrowsingDataOptions) -> Unit,
    onDismiss: () -> Unit
) {
    var options by remember { mutableStateOf(ClearBrowsingDataOptions()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Rounded.DeleteSweep,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error
            )
        },
        title = {
            Text(
                text = stringResource(R.string.clear_browsing_data_dialog_title),
                fontWeight = FontWeight.SemiBold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ClearDataCheckboxRow(
                    title = stringResource(R.string.clear_browsing_data_history),
                    subtitle = stringResource(R.string.clear_browsing_data_history_desc),
                    checked = options.clearHistory,
                    onCheckedChange = { options = options.copy(clearHistory = it) }
                )
                ClearDataCheckboxRow(
                    title = stringResource(R.string.clear_browsing_data_cache),
                    subtitle = stringResource(R.string.clear_browsing_data_cache_desc),
                    checked = options.clearCache,
                    onCheckedChange = { options = options.copy(clearCache = it) }
                )
                ClearDataCheckboxRow(
                    title = stringResource(R.string.clear_browsing_data_cookies),
                    subtitle = stringResource(R.string.clear_browsing_data_cookies_desc),
                    checked = options.clearCookiesAndSiteData,
                    onCheckedChange = { options = options.copy(clearCookiesAndSiteData = it) }
                )
                ClearDataCheckboxRow(
                    title = stringResource(R.string.clear_browsing_data_session),
                    subtitle = stringResource(R.string.clear_browsing_data_session_desc),
                    checked = options.clearSavedSession,
                    onCheckedChange = { options = options.copy(clearSavedSession = it) }
                )
                ClearDataCheckboxRow(
                    title = stringResource(R.string.clear_browsing_data_site_settings),
                    subtitle = stringResource(R.string.clear_browsing_data_site_settings_desc),
                    checked = options.clearPerSiteSettings,
                    onCheckedChange = { options = options.copy(clearPerSiteSettings = it) }
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(options) },
                enabled = options.hasAnySelection,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                )
            ) {
                Text(stringResource(R.string.clear_browsing_data_confirm))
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
private fun ClearDataCheckboxRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 6.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
