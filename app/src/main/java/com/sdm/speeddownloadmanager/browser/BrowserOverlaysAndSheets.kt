package com.sdm.speeddownloadmanager.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPasteGo
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FindInPage
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.GppBad
import androidx.compose.material.icons.rounded.GppGood
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.data.local.BookmarkEntity
import com.sdm.speeddownloadmanager.data.local.BrowserHistoryEntity
import com.sdm.speeddownloadmanager.ui.FormatUtils
import com.sdm.speeddownloadmanager.ui.readHttpUrlFromClipboard
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.ui.theme.tabular

data class BrowserHitTestTarget(
    val linkUrl: String?,
    val imageUrl: String?,
    val isImage: Boolean
) {
    val primaryUrl: String
        get() = (linkUrl ?: imageUrl).orEmpty()
}

// =============================================================================
// 1. Clean Top Address Bar (Spacious Domain, Never Truncated by Clutter)
// =============================================================================

@Composable
fun BrowserTopAddressBar(
    url: String,
    isNewTabPage: Boolean,
    isPrivate: Boolean,
    isLoading: Boolean,
    progress: Float,
    isAdBlockerEnabled: Boolean,
    isCurrentSiteWhitelisted: Boolean,
    blockedAdsCount: Int,
    detectedMediaCount: Int,
    tabCount: Int,
    onAddressBarClick: () -> Unit,
    onShieldClick: () -> Unit,
    onReloadOrStopClick: () -> Unit,
    onMediaGrabberClick: () -> Unit,
    onOpenTabSwitcher: () -> Unit,
    onOpenGridMenu: () -> Unit
) {
    val isHttps = url.startsWith("https://", ignoreCase = true)
    val displayDomain = remember(url, isNewTabPage) {
        if (isNewTabPage || url.isBlank()) {
            ""
        } else {
            formatDisplayUrl(url)
        }
    }
    val adBlockActiveHere = isAdBlockerEnabled && !isCurrentSiteWhitelisted
    val privateAccent = SdmTheme.colors.warning

    // Brief scale pulse animation on the Media Grabber button whenever new media links are detected
    val mediaPulseScale = remember { Animatable(1f) }
    var previousMediaCount by remember { mutableIntStateOf(detectedMediaCount) }
    LaunchedEffect(detectedMediaCount) {
        if (detectedMediaCount > previousMediaCount && detectedMediaCount > 0) {
            mediaPulseScale.animateTo(1.26f, animationSpec = tween(durationMillis = 140))
            mediaPulseScale.animateTo(
                1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium
                )
            )
        }
        previousMediaCount = detectedMediaCount
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Spacious Address Pill: [AdBlock Shield] [Domain / URL] [Reload/Stop]
                Surface(
                    onClick = onAddressBarClick,
                    modifier = Modifier
                        .weight(1f)
                        .height(42.dp),
                    shape = RoundedCornerShape(21.dp),
                    color = if (isPrivate) {
                        SdmTheme.colors.warningContainer.copy(alpha = 0.45f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    border = if (isPrivate) {
                        BorderStroke(1.dp, privateAccent.copy(alpha = 0.55f))
                    } else {
                        BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 4.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        if (!isNewTabPage) {
                            // Compact HTTPS / AdBlock Shield Button (Tap for Quick Site Shield & Whitelist)
                            IconButton(
                                onClick = onShieldClick,
                                modifier = Modifier.size(34.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    val shieldIcon = when {
                                        isCurrentSiteWhitelisted -> Icons.Rounded.GppBad
                                        adBlockActiveHere && isHttps -> Icons.Rounded.Shield
                                        isHttps -> Icons.Rounded.Lock
                                        else -> Icons.Rounded.LockOpen
                                    }
                                    val shieldTint = when {
                                        isCurrentSiteWhitelisted -> SdmTheme.colors.warning
                                        adBlockActiveHere -> MaterialTheme.colorScheme.primary
                                        isHttps -> MaterialTheme.colorScheme.onSurfaceVariant
                                        else -> MaterialTheme.colorScheme.error
                                    }
                                    Icon(
                                        imageVector = shieldIcon,
                                        contentDescription = stringResource(R.string.cd_browser_site_shield),
                                        modifier = Modifier.size(18.dp),
                                        tint = shieldTint
                                    )
                                    if (adBlockActiveHere && blockedAdsCount > 0) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primary)
                                        )
                                    }
                                }
                            }
                        } else {
                            Box(
                                modifier = Modifier.size(34.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (isPrivate) Icons.Rounded.VisibilityOff else Icons.Rounded.Search,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = if (isPrivate) privateAccent else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        if (isPrivate && !isNewTabPage) {
                            Icon(
                                imageVector = Icons.Rounded.VisibilityOff,
                                contentDescription = stringResource(R.string.browser_private_badge),
                                modifier = Modifier
                                    .padding(end = 3.dp)
                                    .size(15.dp),
                                tint = privateAccent
                            )
                        }

                        Text(
                            text = if (isNewTabPage) {
                                stringResource(R.string.browser_address_hint)
                            } else {
                                displayDomain
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (isNewTabPage) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                            fontWeight = if (isNewTabPage) FontWeight.Normal else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )

                        if (!isNewTabPage) {
                            IconButton(
                                onClick = onReloadOrStopClick,
                                modifier = Modifier.size(34.dp)
                            ) {
                                Icon(
                                    imageVector = if (isLoading) Icons.Rounded.Close else Icons.Rounded.Refresh,
                                    contentDescription = if (isLoading) {
                                        stringResource(R.string.cd_browser_stop)
                                    } else {
                                        stringResource(R.string.cd_browser_reload)
                                    },
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            Spacer(modifier = Modifier.width(8.dp))
                        }
                    }
                }

                if (!isNewTabPage) {
                    // Dedicated Media & Files Grabber Button (CloudDownload icon + Electric Cyan badge + pulse)
                    val hasDetectedMedia = detectedMediaCount > 0
                    Surface(
                        onClick = onMediaGrabberClick,
                        modifier = Modifier
                            .size(42.dp)
                            .graphicsLayer {
                                scaleX = mediaPulseScale.value
                                scaleY = mediaPulseScale.value
                            },
                        shape = RoundedCornerShape(12.dp),
                        color = if (hasDetectedMedia) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
                        } else {
                            Color.Transparent
                        },
                        border = if (hasDetectedMedia) {
                            BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f))
                        } else {
                            null
                        }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            BadgedBox(
                                badge = {
                                    if (hasDetectedMedia) {
                                        Badge(
                                            containerColor = MaterialTheme.colorScheme.primary,
                                            contentColor = MaterialTheme.colorScheme.onPrimary
                                        ) {
                                            Text(
                                                text = if (detectedMediaCount > 99) "99+" else detectedMediaCount.toString(),
                                                style = MaterialTheme.typography.labelSmall.tabular(),
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 10.sp
                                            )
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CloudDownload,
                                    contentDescription = stringResource(R.string.cd_browser_grabber, detectedMediaCount),
                                    modifier = Modifier.size(21.dp),
                                    tint = if (hasDetectedMedia) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                        }
                    }
                } else {
                    // On New Tab page, Bottom Browser Toolbar is hidden in favor of Main NavigationBar,
                    // so expose clean Tab Counter & Menu buttons right next to the empty address bar.
                    TabCounterChip(
                        tabCount = tabCount,
                        isPrivate = isPrivate,
                        onClick = onOpenTabSwitcher
                    )
                    IconButton(
                        onClick = onOpenGridMenu,
                        modifier = Modifier.size(38.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = stringResource(R.string.cd_browser_more),
                            modifier = Modifier.size(21.dp)
                        )
                    }
                }
            }

            // Thin 2.dp Loading Progress Indicator at bottom edge of Top Address Bar
            if (isLoading && !isNewTabPage) {
                LinearProgressIndicator(
                    progress = { progress.coerceIn(0.05f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp),
                    color = if (isPrivate) privateAccent else MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                )
            } else {
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                )
            }
        }
    }
}

@Composable
private fun TabCounterChip(
    tabCount: Int,
    isPrivate: Boolean,
    onClick: () -> Unit
) {
    val accentColor = if (isPrivate) SdmTheme.colors.warning else MaterialTheme.colorScheme.onSurface
    val containerColor = if (isPrivate) {
        SdmTheme.colors.warningContainer
    } else {
        Color.Transparent
    }
    Box(
        modifier = Modifier
            .size(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.size(22.dp),
            shape = RoundedCornerShape(6.dp),
            color = containerColor,
            border = BorderStroke(1.6.dp, accentColor)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = if (tabCount > 99) "99" else tabCount.toString(),
                    style = MaterialTheme.typography.labelSmall.tabular(),
                    fontWeight = FontWeight.Bold,
                    color = accentColor,
                    fontSize = 11.sp
                )
            }
        }
    }
}

// =============================================================================
// 2. Focused Address Overlay (Auto-Select All, Paste & Go, Copy, Share, Autocomplete)
// =============================================================================

private data class AddressSuggestionItem(
    val title: String,
    val url: String,
    val isBookmark: Boolean,
    val historyId: Long? = null
)

@Composable
fun FocusedAddressOverlay(
    initialUrl: String,
    isPrivate: Boolean,
    bookmarks: List<BookmarkEntity>,
    history: List<BrowserHistoryEntity>,
    onSubmit: (String) -> Unit,
    onCopyUrl: (String) -> Unit,
    onShareUrl: (String) -> Unit,
    onDeleteHistoryItem: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val focusRequester = remember { FocusRequester() }
    var textFieldValue by remember(initialUrl) {
        mutableStateOf(
            TextFieldValue(
                text = initialUrl,
                selection = TextRange(0, initialUrl.length)
            )
        )
    }
    val clipboardUrl = remember {
        runCatching { readHttpUrlFromClipboard(context) }.getOrNull()
    }

    BackHandler(enabled = true) {
        onDismiss()
    }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    val query = textFieldValue.text.trim()
    val suggestions = remember(query, bookmarks, history) {
        buildAddressSuggestions(query = query, bookmarks = bookmarks, history = history)
    }
    val isDirectUrlLike = query.startsWith("http://", ignoreCase = true) ||
        query.startsWith("https://", ignoreCase = true) ||
        (!query.contains(' ') && query.contains('.'))
    val normalizedQueryForMatch = query.trimEnd('/')
    val firstSuggestionUrl = suggestions.firstOrNull()?.url?.trim()?.trimEnd('/')
    val isDuplicateOfFirstSuggestion = query.isNotEmpty() &&
        isDirectUrlLike &&
        firstSuggestionUrl != null &&
        normalizedQueryForMatch.equals(firstSuggestionUrl, ignoreCase = true)

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            // Top Input Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.cd_browser_address_close)
                    )
                }

                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(
                        width = 1.2.dp,
                        color = if (isPrivate) SdmTheme.colors.warning else MaterialTheme.colorScheme.primary
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 16.dp, end = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = if (textFieldValue.text.isNotEmpty()) 4.dp else 12.dp),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            if (textFieldValue.text.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.browser_address_hint),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            BasicTextField(
                                value = textFieldValue,
                                onValueChange = { textFieldValue = it },
                                singleLine = true,
                                textStyle = TextStyle(
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = MaterialTheme.typography.bodyMedium.fontSize
                                ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Uri,
                                    imeAction = ImeAction.Go
                                ),
                                keyboardActions = KeyboardActions(
                                    onGo = {
                                        if (textFieldValue.text.isNotBlank()) {
                                            onSubmit(textFieldValue.text)
                                        }
                                    }
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(focusRequester)
                            )
                        }

                        if (textFieldValue.text.isNotEmpty()) {
                            IconButton(
                                onClick = { textFieldValue = TextFieldValue("") },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.cd_browser_clear_url),
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            // Quick Actions Row: Paste & Go, Copy URL, Share
            val hasValidCurrentUrl = FormatUtils.isValidHttpUrl(initialUrl)
            if (clipboardUrl != null || hasValidCurrentUrl) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (clipboardUrl != null) {
                        AssistChip(
                            onClick = { onSubmit(clipboardUrl) },
                            label = {
                                Text(
                                    text = stringResource(R.string.browser_paste_and_go),
                                    maxLines = 1
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.ContentPasteGo,
                                    contentDescription = null,
                                    modifier = Modifier.size(17.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        )
                    }
                    if (hasValidCurrentUrl) {
                        AssistChip(
                            onClick = {
                                onCopyUrl(initialUrl)
                                onDismiss()
                            },
                            label = {
                                Text(
                                    text = stringResource(R.string.browser_copy_url),
                                    maxLines = 1
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        )
                        AssistChip(
                            onClick = {
                                onShareUrl(initialUrl)
                                onDismiss()
                            },
                            label = {
                                Text(
                                    text = stringResource(R.string.browser_share_page),
                                    maxLines = 1
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Share,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        )
                    }
                }
            }

            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )

            // Real-Time Autocomplete List (Bookmarks + History + Search/Navigate)
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(vertical = 6.dp)
            ) {
                if (query.isNotEmpty() && !isDuplicateOfFirstSuggestion) {
                    item(key = "direct_action") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSubmit(query) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Icon(
                                    imageVector = if (isDirectUrlLike) Icons.Rounded.Language else Icons.Rounded.Search,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier
                                        .padding(8.dp)
                                        .size(18.dp)
                                )
                            }
                            Text(
                                text = if (isDirectUrlLike) {
                                    stringResource(R.string.browser_go_to_url, query)
                                } else {
                                    stringResource(R.string.browser_search_google_for, query)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                } else if (suggestions.isNotEmpty()) {
                    item(key = "recent_header") {
                        Text(
                            text = stringResource(R.string.browser_suggestions_recent),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                }

                items(
                    items = suggestions,
                    key = { "${if (it.isBookmark) "b" else "h_${it.historyId}"}_${it.url}" }
                ) { suggestion ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSubmit(suggestion.url) }
                            .padding(
                                start = 16.dp,
                                end = if (!suggestion.isBookmark && suggestion.historyId != null) 8.dp else 16.dp,
                                top = 10.dp,
                                bottom = 10.dp
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (suggestion.isBookmark) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            }
                        ) {
                            Icon(
                                imageVector = if (suggestion.isBookmark) Icons.Rounded.Bookmark else Icons.Rounded.History,
                                contentDescription = null,
                                tint = if (suggestion.isBookmark) {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier
                                    .padding(8.dp)
                                    .size(18.dp)
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = suggestion.title,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = suggestion.url,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (!suggestion.isBookmark && suggestion.historyId != null) {
                            IconButton(
                                onClick = { onDeleteHistoryItem(suggestion.historyId) },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.cd_delete_history),
                                    modifier = Modifier.size(17.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun buildAddressSuggestions(
    query: String,
    bookmarks: List<BookmarkEntity>,
    history: List<BrowserHistoryEntity>
): List<AddressSuggestionItem> {
    val results = ArrayList<AddressSuggestionItem>(24)
    val seenUrls = HashSet<String>()

    fun addIfNew(title: String, url: String, isBookmark: Boolean, historyId: Long? = null) {
        val key = BrowserUiState.normalizeUrlKey(url).lowercase()
        if (seenUrls.add(key)) {
            results.add(
                AddressSuggestionItem(
                    title = title,
                    url = url,
                    isBookmark = isBookmark,
                    historyId = historyId
                )
            )
        }
    }

    if (query.isEmpty()) {
        bookmarks.take(6).forEach { addIfNew(it.title, it.url, isBookmark = true) }
        history.take(12).forEach { addIfNew(it.title, it.url, isBookmark = false, historyId = it.id) }
        return results
    }

    val normalizedQuery = query.trimEnd('/')
    fun matches(title: String, url: String): Boolean {
        return title.contains(query, ignoreCase = true) ||
            url.contains(query, ignoreCase = true) ||
            (normalizedQuery.isNotEmpty() &&
                url.trimEnd('/').contains(normalizedQuery, ignoreCase = true))
    }

    bookmarks.forEach { bookmark ->
        if (matches(bookmark.title, bookmark.url)) {
            addIfNew(bookmark.title, bookmark.url, isBookmark = true)
        }
    }
    history.forEach { entry ->
        if (matches(entry.title, entry.url)) {
            addIfNew(entry.title, entry.url, isBookmark = false, historyId = entry.id)
        }
    }
    return results.take(20)
}

// =============================================================================
// 3. Thumb-Friendly Bottom Browser Toolbar (56.dp, 5 Proportional Buttons, 1DM+ Style)
// =============================================================================

@Composable
fun BrowserBottomToolbar(
    canGoBack: Boolean,
    canGoForward: Boolean,
    activeDownloadsCount: Int,
    tabCount: Int,
    isPrivateTab: Boolean,
    onBackClick: () -> Unit,
    onBackLongClick: () -> Unit,
    onForwardClick: () -> Unit,
    onDownloadsClick: () -> Unit,
    onTabsClick: () -> Unit,
    onMenuClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val privateAccent = SdmTheme.colors.warning
    val backLongPressLabel = stringResource(R.string.cd_browser_back_long_press)
    val tabsDescription = stringResource(R.string.cd_browser_tabs, tabCount)
    val downloadsDescription = if (activeDownloadsCount > 0) {
        stringResource(R.string.cd_browser_downloads_active, activeDownloadsCount)
    } else {
        stringResource(R.string.cd_browser_downloads)
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainer
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(
                thickness = 1.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .height(56.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 1. Back (Tap: goBack(), Long-Press: Return to New Tab / Speed Dial)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(12.dp))
                        .combinedClickable(
                            onClick = {
                                if (canGoBack) onBackClick()
                            },
                            onLongClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onBackLongClick()
                            },
                            onLongClickLabel = backLongPressLabel
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.cd_browser_back),
                        modifier = Modifier.size(22.dp),
                        tint = if (canGoBack) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                        }
                    )
                }

                // 2. Forward
                BottomBarIconSlot(
                    enabled = canGoForward,
                    onClick = onForwardClick,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = stringResource(R.string.cd_browser_forward),
                        modifier = Modifier.size(22.dp),
                        tint = if (canGoForward) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                        }
                    )
                }

                // 3. Downloads (1-Tap jump to MainNavigationTab.DOWNLOADS with active count badge)
                BottomBarIconSlot(
                    enabled = true,
                    onClick = onDownloadsClick,
                    modifier = Modifier.weight(1f)
                ) {
                    BadgedBox(
                        badge = {
                            if (activeDownloadsCount > 0) {
                                Badge(
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                ) {
                                    Text(
                                        text = if (activeDownloadsCount > 99) "99+" else activeDownloadsCount.toString(),
                                        style = MaterialTheme.typography.labelSmall.tabular(),
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 10.sp
                                    )
                                }
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Download,
                            contentDescription = downloadsDescription,
                            modifier = Modifier.size(23.dp),
                            tint = if (activeDownloadsCount > 0) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }
                }

                // 4. Tabs Counter Box (distinct Amber accent on Private/Incognito Tab)
                BottomBarIconSlot(
                    enabled = true,
                    onClick = onTabsClick,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { contentDescription = tabsDescription }
                ) {
                    val tabColor = if (isPrivateTab) privateAccent else MaterialTheme.colorScheme.onSurface
                    val tabBg = if (isPrivateTab) SdmTheme.colors.warningContainer else Color.Transparent
                    Surface(
                        modifier = Modifier.size(23.dp),
                        shape = RoundedCornerShape(6.dp),
                        color = tabBg,
                        border = BorderStroke(1.6.dp, tabColor)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = if (tabCount > 99) "99" else tabCount.toString(),
                                style = MaterialTheme.typography.labelSmall.tabular(),
                                fontWeight = FontWeight.Bold,
                                color = tabColor,
                                fontSize = 11.sp
                            )
                        }
                    }
                }

                // 5. Menu Grid (⋮)
                BottomBarIconSlot(
                    enabled = true,
                    onClick = onMenuClick,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = stringResource(R.string.cd_browser_more),
                        modifier = Modifier.size(22.dp),
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

@Composable
private fun BottomBarIconSlot(
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .fillMaxHeight()
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        content()
    }
}

// =============================================================================
// 4. Find in Page Bar (Above WebView)
// =============================================================================

@Composable
fun FindInPageBar(
    query: String,
    activeMatchIndex: Int,
    totalMatches: Int,
    onQueryChange: (String) -> Unit,
    onFindPrev: () -> Unit,
    onFindNext: () -> Unit,
    onClose: () -> Unit
) {
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 2.dp
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (query.isEmpty()) {
                        Text(
                            text = stringResource(R.string.browser_find_hint),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = TextStyle(
                            color = MaterialTheme.colorScheme.onSurface,
                            fontSize = MaterialTheme.typography.bodyMedium.fontSize
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { onFindNext() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusRequester)
                    )
                }

                if (query.isNotEmpty()) {
                    val displayCurrent = if (totalMatches > 0) activeMatchIndex + 1 else 0
                    Text(
                        text = "$displayCurrent/$totalMatches",
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        color = if (totalMatches > 0) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }

                IconButton(
                    onClick = onFindPrev,
                    enabled = totalMatches > 0,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowUp,
                        contentDescription = stringResource(R.string.cd_browser_find_prev),
                        modifier = Modifier.size(21.dp)
                    )
                }

                IconButton(
                    onClick = onFindNext,
                    enabled = totalMatches > 0,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.cd_browser_find_next),
                        modifier = Modifier.size(21.dp)
                    )
                }

                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.cd_browser_find_close),
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
            HorizontalDivider(thickness = 0.5.dp)
        }
    }
}

// =============================================================================
// 5. Site Shield & Security Quick Sheet (HTTPS Info + AdBlock + Whitelist Toggle)
// =============================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SiteShieldBottomSheet(
    url: String,
    hostDomain: String?,
    isAdBlockerEnabled: Boolean,
    isCurrentSiteWhitelisted: Boolean,
    blockedAdsCount: Int,
    onToggleAdBlocker: () -> Unit,
    onToggleWhitelist: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isHttps = url.startsWith("https://", ignoreCase = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (isHttps) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.errorContainer
                    }
                ) {
                    Icon(
                        imageVector = if (isHttps) Icons.Rounded.VerifiedUser else Icons.Rounded.LockOpen,
                        contentDescription = null,
                        tint = if (isHttps) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onErrorContainer
                        },
                        modifier = Modifier
                            .padding(10.dp)
                            .size(22.dp)
                    )
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = hostDomain ?: stringResource(R.string.browser_shield_title),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (isHttps) {
                            stringResource(R.string.browser_shield_secure)
                        } else {
                            stringResource(R.string.browser_shield_insecure)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isHttps) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        }
                    )
                }
            }

            HorizontalDivider()

            // Global AdBlocker Toggle
            OutlinedCard(
                shape = RoundedCornerShape(14.dp),
                border = SdmTheme.cardBorder
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onToggleAdBlocker)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = if (isAdBlockerEnabled) Icons.Rounded.Shield else Icons.Rounded.GppBad,
                        contentDescription = null,
                        tint = if (isAdBlockerEnabled) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.browser_grid_adblocker),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = stringResource(R.string.browser_shield_blocked_on_tab, blockedAdsCount),
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = isAdBlockerEnabled,
                        onCheckedChange = { onToggleAdBlocker() },
                        colors = SdmTheme.switchColors()
                    )
                }
            }

            // Whitelist Current Site Toggle
            if (hostDomain != null) {
                OutlinedCard(
                    shape = RoundedCornerShape(14.dp),
                    border = if (isCurrentSiteWhitelisted) {
                        BorderStroke(1.2.dp, SdmTheme.colors.warning)
                    } else {
                        SdmTheme.cardBorder
                    }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onToggleWhitelist)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GppGood,
                            contentDescription = null,
                            tint = if (isCurrentSiteWhitelisted) {
                                SdmTheme.colors.warning
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (isCurrentSiteWhitelisted) {
                                    stringResource(R.string.browser_resume_adblock_site)
                                } else {
                                    stringResource(R.string.browser_pause_adblock_site)
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (isCurrentSiteWhitelisted) {
                                    stringResource(R.string.browser_adblock_paused_site_desc, hostDomain)
                                } else {
                                    stringResource(R.string.browser_adblock_active_site_desc)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = isCurrentSiteWhitelisted,
                            onCheckedChange = { onToggleWhitelist() },
                            colors = SdmTheme.switchColors()
                        )
                    }
                }
            }
        }
    }
}

// =============================================================================
// 6. Long-Press Link / Image Context BottomSheet (WebView.HitTestResult)
// =============================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserLongPressContextSheet(
    target: BrowserHitTestTarget,
    onDownloadWithSdm: (String) -> Unit,
    onPeekZip: (String) -> Unit,
    onOpenInNewTab: (String) -> Unit,
    onOpenInBackgroundTab: (String) -> Unit,
    onSaveImage: (String) -> Unit,
    onCopyLink: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val primaryUrl = target.primaryUrl
    val isZipTarget = FormatUtils.isZipUrl(primaryUrl)
    val host = AdBlocker.extractHost(primaryUrl) ?: primaryUrl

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
            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer
                ) {
                    Icon(
                        imageVector = if (target.isImage && target.linkUrl == null) {
                            Icons.Rounded.Image
                        } else {
                            Icons.Rounded.Link
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier
                            .padding(8.dp)
                            .size(20.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (target.isImage && target.linkUrl == null) {
                            stringResource(R.string.browser_ctx_image_title)
                        } else {
                            stringResource(R.string.browser_ctx_link_title)
                        },
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = host,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = primaryUrl,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(4.dp))

            ContextSheetActionRow(
                icon = Icons.Rounded.Download,
                label = stringResource(R.string.browser_ctx_download_sdm),
                highlight = true,
                onClick = {
                    onDismiss()
                    onDownloadWithSdm(primaryUrl)
                }
            )

            if (isZipTarget) {
                ContextSheetActionRow(
                    icon = Icons.Rounded.FolderZip,
                    label = stringResource(R.string.action_peek_zip),
                    highlight = true,
                    onClick = {
                        onDismiss()
                        onPeekZip(primaryUrl)
                    }
                )
            }

            ContextSheetActionRow(
                icon = Icons.AutoMirrored.Rounded.OpenInNew,
                label = stringResource(R.string.browser_ctx_open_new_tab),
                onClick = {
                    onDismiss()
                    onOpenInNewTab(primaryUrl)
                }
            )

            ContextSheetActionRow(
                icon = Icons.Rounded.Tab,
                label = stringResource(R.string.browser_ctx_open_bg_tab),
                onClick = {
                    onDismiss()
                    onOpenInBackgroundTab(primaryUrl)
                }
            )

            if (target.isImage && !target.imageUrl.isNullOrBlank()) {
                ContextSheetActionRow(
                    icon = Icons.Rounded.Image,
                    label = stringResource(R.string.browser_ctx_save_image),
                    onClick = {
                        onDismiss()
                        onSaveImage(target.imageUrl)
                    }
                )
            }

            ContextSheetActionRow(
                icon = Icons.Rounded.ContentCopy,
                label = stringResource(R.string.browser_ctx_copy_link),
                onClick = {
                    onDismiss()
                    onCopyLink(primaryUrl)
                }
            )
        }
    }
}

@Composable
private fun ContextSheetActionRow(
    icon: ImageVector,
    label: String,
    highlight: Boolean = false,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(21.dp),
            tint = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (highlight) FontWeight.SemiBold else FontWeight.Medium,
            color = if (highlight) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
        )
    }
}

// =============================================================================
// 7. Power-User Browser Grid Menu BottomSheet (5 Quick Actions + 8 Feature Grid)
// =============================================================================

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserGridMenuBottomSheet(
    isNewTabPage: Boolean,
    isBookmarked: Boolean,
    isAdBlockerEnabled: Boolean,
    blockedAdsCount: Int,
    currentHostDomain: String?,
    isCurrentSiteWhitelisted: Boolean,
    isDesktopMode: Boolean,
    isWebDarkModeEnabled: Boolean,
    onNewTab: () -> Unit,
    onGoHome: () -> Unit,
    onNewPrivateTab: () -> Unit,
    onToggleBookmark: () -> Unit,
    onSharePage: () -> Unit,
    onToggleAdBlocker: () -> Unit,
    onToggleWhitelist: () -> Unit,
    onToggleDesktopMode: () -> Unit,
    onToggleWebDarkMode: () -> Unit,
    onOpenFindInPage: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Top Quick Actions Row (5 circular icon buttons: New Tab, Home, Private, Bookmark, Share)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                QuickCircleAction(
                    icon = Icons.Rounded.Add,
                    label = stringResource(R.string.browser_grid_new_tab),
                    onClick = {
                        onDismiss()
                        onNewTab()
                    },
                    modifier = Modifier.weight(1f)
                )
                QuickCircleAction(
                    icon = Icons.Rounded.Home,
                    label = stringResource(R.string.browser_grid_home),
                    enabled = !isNewTabPage,
                    onClick = {
                        onDismiss()
                        onGoHome()
                    },
                    modifier = Modifier.weight(1f)
                )
                QuickCircleAction(
                    icon = Icons.Rounded.VisibilityOff,
                    label = stringResource(R.string.browser_grid_private_tab),
                    accentColor = SdmTheme.colors.warning,
                    accentContainer = SdmTheme.colors.warningContainer,
                    onClick = {
                        onDismiss()
                        onNewPrivateTab()
                    },
                    modifier = Modifier.weight(1f)
                )
                QuickCircleAction(
                    icon = if (isBookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                    label = if (isBookmarked) {
                        stringResource(R.string.browser_grid_bookmarked)
                    } else {
                        stringResource(R.string.browser_grid_bookmark)
                    },
                    enabled = !isNewTabPage,
                    isActive = isBookmarked,
                    onClick = {
                        onDismiss()
                        onToggleBookmark()
                    },
                    modifier = Modifier.weight(1f)
                )
                QuickCircleAction(
                    icon = Icons.Rounded.Share,
                    label = stringResource(R.string.browser_grid_share),
                    enabled = !isNewTabPage,
                    onClick = {
                        onDismiss()
                        onSharePage()
                    },
                    modifier = Modifier.weight(1f)
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            // 2-Column Feature Grid (4 balanced rows = 8 power-user controls)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                // Row 1: AdBlocker & Whitelist Site
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GridFeatureTile(
                        icon = if (isAdBlockerEnabled) Icons.Rounded.Shield else Icons.Rounded.GppBad,
                        title = stringResource(R.string.browser_grid_adblocker),
                        subtitle = if (isAdBlockerEnabled && blockedAdsCount > 0) {
                            stringResource(R.string.browser_grid_adblocker_blocked, blockedAdsCount)
                        } else if (isAdBlockerEnabled) {
                            stringResource(R.string.browser_state_on)
                        } else {
                            stringResource(R.string.browser_state_off)
                        },
                        isToggle = true,
                        isActive = isAdBlockerEnabled,
                        onClick = onToggleAdBlocker,
                        modifier = Modifier.weight(1f)
                    )
                    GridFeatureTile(
                        icon = Icons.Rounded.GppGood,
                        title = stringResource(R.string.browser_pause_adblock_tile),
                        subtitle = when {
                            currentHostDomain == null -> stringResource(R.string.browser_state_off)
                            isCurrentSiteWhitelisted -> currentHostDomain
                            else -> stringResource(R.string.browser_state_off)
                        },
                        isToggle = true,
                        isActive = isCurrentSiteWhitelisted,
                        activeColor = SdmTheme.colors.warning,
                        activeContainerColor = SdmTheme.colors.warningContainer,
                        enabled = currentHostDomain != null,
                        onClick = {
                            onDismiss()
                            onToggleWhitelist()
                        },
                        modifier = Modifier.weight(1f)
                    )
                }

                // Row 2: Desktop Mode & Web Dark Mode
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GridFeatureTile(
                        icon = Icons.Rounded.DesktopWindows,
                        title = stringResource(R.string.browser_grid_desktop),
                        subtitle = if (isDesktopMode) {
                            stringResource(R.string.browser_state_on)
                        } else {
                            stringResource(R.string.browser_state_off)
                        },
                        isToggle = true,
                        isActive = isDesktopMode,
                        onClick = {
                            onDismiss()
                            onToggleDesktopMode()
                        },
                        modifier = Modifier.weight(1f)
                    )
                    GridFeatureTile(
                        icon = Icons.Rounded.DarkMode,
                        title = stringResource(R.string.browser_grid_web_dark),
                        subtitle = if (isWebDarkModeEnabled) {
                            stringResource(R.string.browser_state_on)
                        } else {
                            stringResource(R.string.browser_state_off)
                        },
                        isToggle = true,
                        isActive = isWebDarkModeEnabled,
                        onClick = onToggleWebDarkMode,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Row 3: Find in Page & Bookmarks
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GridFeatureTile(
                        icon = Icons.Rounded.FindInPage,
                        title = stringResource(R.string.browser_grid_find),
                        enabled = !isNewTabPage,
                        onClick = {
                            onDismiss()
                            onOpenFindInPage()
                        },
                        modifier = Modifier.weight(1f)
                    )
                    GridFeatureTile(
                        icon = Icons.Rounded.Bookmarks,
                        title = stringResource(R.string.browser_grid_bookmarks),
                        onClick = {
                            onDismiss()
                            onOpenBookmarks()
                        },
                        modifier = Modifier.weight(1f)
                    )
                }

                // Row 4: History & Settings
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    GridFeatureTile(
                        icon = Icons.Rounded.History,
                        title = stringResource(R.string.browser_grid_history),
                        onClick = {
                            onDismiss()
                            onOpenHistory()
                        },
                        modifier = Modifier.weight(1f)
                    )
                    GridFeatureTile(
                        icon = Icons.Rounded.Settings,
                        title = stringResource(R.string.browser_grid_settings),
                        onClick = {
                            onDismiss()
                            onOpenSettings()
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickCircleAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isActive: Boolean = false,
    badgeCount: Int = 0,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    accentContainer: Color = MaterialTheme.colorScheme.primaryContainer
) {
    val containerColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceContainerLow
        isActive -> accentContainer
        accentContainer != MaterialTheme.colorScheme.primaryContainer -> accentContainer.copy(alpha = 0.7f)
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val iconTint = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
        isActive -> accentColor
        accentColor != MaterialTheme.colorScheme.primary -> accentColor
        else -> MaterialTheme.colorScheme.onSurface
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        BadgedBox(
            badge = {
                if (badgeCount > 0) {
                    Badge(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ) {
                        Text(
                            text = if (badgeCount > 99) "99+" else badgeCount.toString(),
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            fontSize = 10.sp
                        )
                    }
                }
            }
        ) {
            Surface(
                modifier = Modifier.size(46.dp),
                shape = CircleShape,
                color = containerColor
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = label,
                        modifier = Modifier.size(22.dp),
                        tint = iconTint
                    )
                }
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun GridFeatureTile(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    isToggle: Boolean = false,
    isActive: Boolean = false,
    enabled: Boolean = true,
    activeColor: Color = MaterialTheme.colorScheme.primary,
    activeContainerColor: Color = MaterialTheme.colorScheme.primaryContainer
) {
    val containerColor = when {
        !enabled -> MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.65f)
        isToggle && isActive -> activeContainerColor.copy(alpha = 0.65f)
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val borderStroke = when {
        isToggle && isActive && enabled -> BorderStroke(1.dp, activeColor.copy(alpha = 0.6f))
        else -> SdmTheme.cardBorder
    }
    val contentAlpha = if (enabled) 1f else 0.42f

    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = 60.dp),
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        border = borderStroke
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = if (isToggle && isActive && enabled) {
                    activeColor
                } else {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha)
                }
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = if (isToggle && isActive && enabled) {
                            activeColor
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha)
                        },
                        fontWeight = if (isToggle && isActive) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

// =============================================================================
// 8. Visual Card Tab Switcher BottomSheet (Normal | Private Segments + Rich Cards)
// =============================================================================

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun VisualTabSwitcherBottomSheet(
    tabs: List<BrowserTabState>,
    activeTabId: String,
    initialShowPrivate: Boolean = tabs.firstOrNull { it.tabId == activeTabId }?.isPrivate == true,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onCreateNewTab: (isPrivate: Boolean) -> Unit,
    onCloseAllTabsInSegment: (onlyPrivate: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showingPrivateTabs by remember {
        mutableStateOf(initialShowPrivate)
    }

    val normalTabs = remember(tabs) { tabs.filter { !it.isPrivate } }
    val privateTabs = remember(tabs) { tabs.filter { it.isPrivate } }
    val displayedTabs = if (showingPrivateTabs) privateTabs else normalTabs

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.browser_tabs_title, tabs.size, BrowserViewModel.MAX_TABS),
                    style = MaterialTheme.typography.titleMedium.tabular(),
                    fontWeight = FontWeight.Bold
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Normal (N) | Private (P) Segment Control
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = !showingPrivateTabs,
                    onClick = { showingPrivateTabs = false },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    colors = SdmTheme.segmentedButtonColors(),
                    icon = {
                        Icon(
                            imageVector = Icons.Rounded.Public,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                ) {
                    Text(
                        text = stringResource(R.string.browser_tabs_segment_normal, normalTabs.size),
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        maxLines = 1
                    )
                }

                SegmentedButton(
                    selected = showingPrivateTabs,
                    onClick = { showingPrivateTabs = true },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    colors = SdmTheme.segmentedButtonColors(),
                    icon = {
                        Icon(
                            imageVector = Icons.Rounded.VisibilityOff,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                ) {
                    Text(
                        text = stringResource(R.string.browser_tabs_segment_private, privateTabs.size),
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        maxLines = 1
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (displayedTabs.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (showingPrivateTabs) {
                            Icon(
                                imageVector = Icons.Rounded.VisibilityOff,
                                contentDescription = null,
                                modifier = Modifier.size(40.dp),
                                tint = SdmTheme.colors.warning.copy(alpha = 0.85f)
                            )
                            Text(
                                text = stringResource(R.string.browser_no_private_tabs),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                text = stringResource(R.string.browser_tabs_private_empty_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Public,
                                contentDescription = null,
                                modifier = Modifier.size(40.dp),
                                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                            )
                            Text(
                                text = stringResource(R.string.browser_no_normal_tabs),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                textAlign = TextAlign.Center
                            )
                            Text(
                                text = stringResource(R.string.browser_tabs_normal_empty_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 370.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 8.dp)
                ) {
                    items(items = displayedTabs, key = { it.tabId }) { tab ->
                        val isActive = tab.tabId == activeTabId
                        val accentColor = if (tab.isPrivate) {
                            SdmTheme.colors.warning
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                        val iconContainer = when {
                            tab.isPrivate -> SdmTheme.colors.warningContainer
                            isActive -> MaterialTheme.colorScheme.primaryContainer
                            else -> MaterialTheme.colorScheme.surfaceContainerHigh
                        }
                        val title = if (tab.isNewTabPage) {
                            if (tab.isPrivate) {
                                stringResource(R.string.browser_private_new_tab_title)
                            } else {
                                stringResource(R.string.browser_new_tab_title)
                            }
                        } else {
                            tab.title.ifBlank { AdBlocker.extractHost(tab.url) ?: tab.url }
                        }
                        val domain = if (tab.isNewTabPage) {
                            stringResource(R.string.browser_tabs_new_page)
                        } else {
                            AdBlocker.extractHost(tab.url) ?: tab.url
                        }

                        OutlinedCard(
                            onClick = { onSelectTab(tab.tabId) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            border = if (isActive) {
                                BorderStroke(1.6.dp, accentColor)
                            } else {
                                SdmTheme.cardBorder
                            }
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Surface(
                                        modifier = Modifier.size(36.dp),
                                        shape = RoundedCornerShape(10.dp),
                                        color = iconContainer
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = when {
                                                    tab.isPrivate -> Icons.Rounded.VisibilityOff
                                                    tab.isNewTabPage -> Icons.Rounded.Public
                                                    else -> Icons.Rounded.Language
                                                },
                                                contentDescription = null,
                                                modifier = Modifier.size(19.dp),
                                                tint = if (isActive || tab.isPrivate) {
                                                    accentColor
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                }
                                            )
                                        }
                                    }

                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (isActive) FontWeight.Bold else FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = domain,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (isActive) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    IconButton(
                                        onClick = { onCloseTab(tab.tabId) },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = stringResource(R.string.cd_close_tab),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }

                                if (tab.detectedLinks.isNotEmpty() || tab.blockedAdsCount > 0 || tab.isDesktopMode) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        if (tab.detectedLinks.isNotEmpty()) {
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = MaterialTheme.colorScheme.primaryContainer
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Download,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(13.dp),
                                                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                                                    )
                                                    Text(
                                                        text = stringResource(
                                                            R.string.browser_tabs_media_count,
                                                            tab.detectedLinks.size
                                                        ),
                                                        style = MaterialTheme.typography.labelSmall.tabular(),
                                                        fontWeight = FontWeight.SemiBold,
                                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                                    )
                                                }
                                            }
                                        }
                                        if (tab.blockedAdsCount > 0) {
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = MaterialTheme.colorScheme.surfaceContainerHigh
                                            ) {
                                                Text(
                                                    text = stringResource(
                                                        R.string.browser_tabs_ads_blocked,
                                                        tab.blockedAdsCount
                                                    ),
                                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                                )
                                            }
                                        }
                                        if (tab.isDesktopMode) {
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = MaterialTheme.colorScheme.surfaceContainerHigh
                                            ) {
                                                Text(
                                                    text = stringResource(R.string.browser_tabs_desktop_chip),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Bottom Action Bar: + New Tab / + New Private Tab & Close All
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilledTonalButton(
                    onClick = { onCreateNewTab(showingPrivateTabs) },
                    enabled = tabs.size < BrowserViewModel.MAX_TABS,
                    colors = if (showingPrivateTabs) {
                        ButtonDefaults.filledTonalButtonColors(
                            containerColor = SdmTheme.colors.warningContainer,
                            contentColor = SdmTheme.colors.onWarningContainer
                        )
                    } else {
                        ButtonDefaults.filledTonalButtonColors()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (showingPrivateTabs) {
                            stringResource(R.string.browser_tabs_new_private)
                        } else {
                            stringResource(R.string.browser_menu_new_tab)
                        },
                        maxLines = 1
                    )
                }

                if (displayedTabs.isNotEmpty()) {
                    TextButton(
                        onClick = { onCloseAllTabsInSegment(showingPrivateTabs) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.error
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = stringResource(R.string.browser_tabs_close_all),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }
        }
    }
}

// =============================================================================
// Helpers
// =============================================================================

private fun formatDisplayUrl(rawUrl: String): String {
    val host = AdBlocker.extractHost(rawUrl) ?: return rawUrl
    val cleanHost = host.removePrefix("www.")
    val path = rawUrl.substringAfter("://", "")
        .substringAfter('/', "")
        .substringBefore('#')
        .trimEnd('/')
    return if (path.isBlank()) {
        cleanHost
    } else {
        "$cleanHost/$path"
    }
}

internal fun copyTextToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}

internal fun sharePageUrl(context: Context, url: String, title: String? = null) {
    val sendIntent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, url)
        if (!title.isNullOrBlank()) {
            putExtra(Intent.EXTRA_SUBJECT, title)
        }
    }
    val chooser = Intent.createChooser(
        sendIntent,
        context.getString(R.string.browser_share_chooser_title)
    ).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(chooser) }
}
