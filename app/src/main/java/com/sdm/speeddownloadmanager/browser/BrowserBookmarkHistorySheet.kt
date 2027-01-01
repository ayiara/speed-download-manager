package com.sdm.speeddownloadmanager.browser

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.data.local.BookmarkEntity
import com.sdm.speeddownloadmanager.data.local.BrowserHistoryEntity
import com.sdm.speeddownloadmanager.ui.FormatUtils
import java.text.SimpleDateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserBookmarkHistorySheet(
    activeTab: BookmarkHistoryTab,
    bookmarks: List<BookmarkEntity>,
    history: List<BrowserHistoryEntity>,
    historySearchQuery: String,
    onSelectTab: (BookmarkHistoryTab) -> Unit,
    onHistorySearchQueryChange: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onDeleteBookmark: (Long) -> Unit,
    onDeleteHistoryEntry: (Long) -> Unit,
    onClearHistory: () -> Unit,
    onDismiss: () -> Unit,
    onUpdateBookmarkFolder: ((Long, String) -> Unit)? = null,
    onClearBrowsingData: ((ClearBrowsingDataOptions) -> Unit)? = null
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showClearHistoryConfirm by remember { mutableStateOf(false) }
    var showClearBrowsingDataDialog by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 16.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.browser_bh_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                if (activeTab == BookmarkHistoryTab.HISTORY) {
                    if (onClearBrowsingData != null) {
                        TextButton(onClick = { showClearBrowsingDataDialog = true }) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteSweep,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.error
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.browser_bh_clear_data_action),
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    } else if (history.isNotEmpty()) {
                        TextButton(onClick = { showClearHistoryConfirm = true }) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteSweep,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.error
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.browser_bh_clear_all),
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            val tabs = BookmarkHistoryTab.entries
            val selectedIndex = tabs.indexOf(activeTab).coerceAtLeast(0)
            PrimaryTabRow(selectedTabIndex = selectedIndex) {
                tabs.forEach { tab ->
                    val count = when (tab) {
                        BookmarkHistoryTab.BOOKMARKS -> bookmarks.size
                        BookmarkHistoryTab.HISTORY -> history.size
                    }
                    val tabLabel = stringResource(tab.labelRes)
                    Tab(
                        selected = activeTab == tab,
                        onClick = { onSelectTab(tab) },
                        text = {
                            Text(
                                text = if (count > 0) "$tabLabel ($count)" else tabLabel,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                }
            }

            when (activeTab) {
                BookmarkHistoryTab.BOOKMARKS -> {
                    BookmarksTabContent(
                        bookmarks = bookmarks,
                        onOpenUrl = onOpenUrl,
                        onDeleteBookmark = onDeleteBookmark,
                        onUpdateBookmarkFolder = onUpdateBookmarkFolder
                    )
                }

                BookmarkHistoryTab.HISTORY -> {
                    HistoryTabContent(
                        history = history,
                        searchQuery = historySearchQuery,
                        onSearchQueryChange = onHistorySearchQueryChange,
                        onOpenUrl = onOpenUrl,
                        onDeleteHistoryEntry = onDeleteHistoryEntry
                    )
                }
            }
        }
    }

    if (showClearHistoryConfirm) {
        AlertDialog(
            onDismissRequest = { showClearHistoryConfirm = false },
            icon = {
                Icon(
                    imageVector = Icons.Rounded.DeleteSweep,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error
                )
            },
            title = {
                Text(
                    text = stringResource(R.string.browser_bh_clear_history_title),
                    fontWeight = FontWeight.SemiBold
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.browser_bh_clear_history_body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearHistoryConfirm = false
                        onClearHistory()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearHistoryConfirm = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showClearBrowsingDataDialog && onClearBrowsingData != null) {
        ClearBrowsingDataDialog(
            onConfirm = { options ->
                showClearBrowsingDataDialog = false
                onClearBrowsingData(options)
            },
            onDismiss = { showClearBrowsingDataDialog = false }
        )
    }
}

@Composable
private fun BookmarksTabContent(
    bookmarks: List<BookmarkEntity>,
    onOpenUrl: (String) -> Unit,
    onDeleteBookmark: (Long) -> Unit,
    onUpdateBookmarkFolder: ((Long, String) -> Unit)? = null
) {
    if (bookmarks.isEmpty()) {
        EmptyBrowserSheetState(
            icon = Icons.Rounded.BookmarkBorder,
            title = stringResource(R.string.browser_bh_bookmarks_empty_title),
            subtitle = stringResource(R.string.browser_bh_bookmarks_empty_subtitle)
        )
        return
    }

    var searchQuery by remember { mutableStateOf("") }
    // null = All, "" = Unfiled, non-empty = specific folder
    var selectedFolder by remember { mutableStateOf<String?>(null) }
    var movingBookmark by remember { mutableStateOf<BookmarkEntity?>(null) }

    val availableFolders = remember(bookmarks) {
        bookmarks.mapNotNull { it.folder.trim().takeIf { f -> f.isNotEmpty() } }
            .distinct()
            .sortedBy { it.lowercase() }
    }
    val hasUnfiled = remember(bookmarks) { bookmarks.any { it.folder.isBlank() } }

    val filteredBookmarks = remember(bookmarks, searchQuery, selectedFolder) {
        val q = searchQuery.trim().lowercase()
        bookmarks.filter { bm ->
            val folderMatches = when (selectedFolder) {
                null -> true
                "" -> bm.folder.isBlank()
                else -> bm.folder.equals(selectedFolder, ignoreCase = true)
            }
            val queryMatches = q.isEmpty() ||
                bm.title.lowercase().contains(q) ||
                bm.url.lowercase().contains(q) ||
                bm.folder.lowercase().contains(q)
            folderMatches && queryMatches
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            placeholder = { Text(stringResource(R.string.browser_bh_bookmarks_search_hint)) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null
                )
            },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.action_clear)
                        )
                    }
                }
            }
        )

        if (availableFolders.isNotEmpty()) {
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "folder_all") {
                    FilterChip(
                        selected = selectedFolder == null,
                        onClick = { selectedFolder = null },
                        label = { Text(stringResource(R.string.browser_bookmark_folder_all)) }
                    )
                }
                if (hasUnfiled) {
                    item(key = "folder_unfiled") {
                        FilterChip(
                            selected = selectedFolder == "",
                            onClick = { selectedFolder = "" },
                            label = { Text(stringResource(R.string.browser_bookmark_folder_unfiled)) }
                        )
                    }
                }
                items(availableFolders, key = { "folder_$it" }) { folderName ->
                    FilterChip(
                        selected = selectedFolder == folderName,
                        onClick = { selectedFolder = folderName },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Folder,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        },
                        label = { Text(folderName) }
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 380.dp),
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            items(items = filteredBookmarks, key = { it.id }) { bookmark ->
                val domain = AdBlocker.extractHost(bookmark.url) ?: bookmark.url
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenUrl(bookmark.url) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bookmark,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier
                                .padding(8.dp)
                                .size(18.dp)
                        )
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = bookmark.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (bookmark.folder.isNotBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(6.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer
                                ) {
                                    Text(
                                        text = bookmark.folder,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        maxLines = 1,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                            }
                        }
                        Text(
                            text = domain,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = bookmark.url,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (onUpdateBookmarkFolder != null) {
                        IconButton(onClick = { movingBookmark = bookmark }) {
                            Icon(
                                imageVector = Icons.Rounded.CreateNewFolder,
                                contentDescription = stringResource(R.string.cd_move_bookmark_folder),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    IconButton(onClick = { onDeleteBookmark(bookmark.id) }) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = stringResource(R.string.cd_delete_bookmark),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    thickness = 0.5.dp
                )
            }
        }
    }

    val targetBookmark = movingBookmark
    if (targetBookmark != null && onUpdateBookmarkFolder != null) {
        var folderInput by remember(targetBookmark.id) { mutableStateOf(targetBookmark.folder) }
        AlertDialog(
            onDismissRequest = { movingBookmark = null },
            title = { Text(stringResource(R.string.browser_bookmark_move_folder_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = folderInput,
                        onValueChange = { folderInput = it.take(48) },
                        label = { Text(stringResource(R.string.browser_bookmark_folder_input_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (availableFolders.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            item {
                                FilterChip(
                                    selected = folderInput.isBlank(),
                                    onClick = { folderInput = "" },
                                    label = { Text(stringResource(R.string.browser_bookmark_folder_unfiled)) }
                                )
                            }
                            items(availableFolders) { existing ->
                                FilterChip(
                                    selected = folderInput.equals(existing, ignoreCase = true),
                                    onClick = { folderInput = existing },
                                    label = { Text(existing) }
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onUpdateBookmarkFolder(targetBookmark.id, folderInput.trim())
                        movingBookmark = null
                    }
                ) {
                    Text(stringResource(R.string.action_save))
                }
            },
            dismissButton = {
                TextButton(onClick = { movingBookmark = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }
}

@Composable
private fun HistoryTabContent(
    history: List<BrowserHistoryEntity>,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onDeleteHistoryEntry: (Long) -> Unit
) {
    val activeLocale = FormatUtils.currentLocale()
    val timeFormatter = remember(activeLocale) {
        SimpleDateFormat("dd MMM, HH:mm", activeLocale)
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            placeholder = { Text(stringResource(R.string.browser_bh_history_search_hint)) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null
                )
            },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { onSearchQueryChange("") }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.cd_close_search)
                        )
                    }
                }
            }
        )

        if (history.isEmpty()) {
            EmptyBrowserSheetState(
                icon = Icons.Rounded.History,
                title = if (searchQuery.isBlank()) {
                    stringResource(R.string.browser_bh_history_empty_title)
                } else {
                    stringResource(R.string.browser_bh_history_no_match_title)
                },
                subtitle = if (searchQuery.isBlank()) {
                    stringResource(R.string.browser_bh_history_empty_subtitle)
                } else {
                    stringResource(R.string.browser_bh_history_no_match_subtitle, searchQuery)
                }
            )
            return
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 380.dp),
            contentPadding = PaddingValues(bottom = 8.dp)
        ) {
            items(items = history, key = { it.id }) { entry ->
                val domain = AdBlocker.extractHost(entry.url) ?: entry.url
                val visitedLabel = remember(entry.visitedAt) {
                    timeFormatter.format(Date(entry.visitedAt))
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenUrl(entry.url) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Public,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier
                                .padding(8.dp)
                                .size(18.dp)
                        )
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = entry.title,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "$domain • $visitedLabel",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    IconButton(onClick = { onDeleteHistoryEntry(entry.id) }) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.cd_delete_history),
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    thickness = 0.5.dp
                )
            }
        }
    }
}

@Composable
private fun EmptyBrowserSheetState(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 36.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(44.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
            )
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}
