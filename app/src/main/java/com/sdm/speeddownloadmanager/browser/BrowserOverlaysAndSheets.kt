package com.sdm.speeddownloadmanager.browser

import androidx.compose.ui.graphics.TransformOrigin
import com.sdm.speeddownloadmanager.ui.components.SdmOriginMenuContent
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
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Code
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
import androidx.compose.material.icons.rounded.NorthWest
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tab
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.data.local.BookmarkEntity
import com.sdm.speeddownloadmanager.data.local.BrowserHistoryEntity
import com.sdm.speeddownloadmanager.data.settings.BrowserSearchEngine
import com.sdm.speeddownloadmanager.ui.FormatUtils
import com.sdm.speeddownloadmanager.ui.readHttpUrlFromClipboard
import com.sdm.speeddownloadmanager.ui.components.SdmSquashSwitch
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.ui.theme.tabular

data class BrowserHitTestTarget(
    val linkUrl: String?,
    val imageUrl: String?,
    val isImage: Boolean,
    val videoUrl: String? = null,
    val isVideo: Boolean = false
) {
    val primaryUrl: String
        get() = (videoUrl ?: linkUrl ?: imageUrl).orEmpty()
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
    searchEngine: BrowserSearchEngine = BrowserSearchEngine.GOOGLE,
    customSearchEngineUrl: String = "",
    isExtractorPlatform: Boolean = false,
    isAtBottom: Boolean = false,
    bottomInsetPadding: Dp = 0.dp,
    onSelectSearchEngine: (BrowserSearchEngine) -> Unit = {},
    onOpenSearchSettings: (() -> Unit)? = null,
    onSwipeTab: (Int) -> Boolean = { false },
    onAddressBarClick: () -> Unit,
    onShieldClick: () -> Unit,
    onReloadOrStopClick: () -> Unit,
    onMediaGrabberClick: () -> Unit,
    onOpenTabSwitcher: () -> Unit,
    onOpenGridMenu: () -> Unit
) {
    val isHttps = url.startsWith("https://", ignoreCase = true)
    val extractedSearchQuery = remember(url, isNewTabPage, customSearchEngineUrl) {
        if (isNewTabPage || url.isBlank()) {
            null
        } else {
            BrowserSearchEngine.extractSearchQuery(url, customSearchEngineUrl)
        }
    }
    val displayDomain = remember(url, isNewTabPage, extractedSearchQuery) {
        when {
            isNewTabPage || url.isBlank() -> ""
            extractedSearchQuery != null -> extractedSearchQuery
            else -> formatDisplayUrl(url)
        }
    }
    val adBlockActiveHere = isAdBlockerEnabled && !isCurrentSiteWhitelisted
    val privateAccent = SdmTheme.colors.privateAccent
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val swipeThresholdPx = remember(density) { with(density) { 72.dp.toPx() } }
    var horizontalDragOffsetPx by remember { mutableFloatStateOf(0f) }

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
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (isAtBottom) {
                        if (isNewTabPage) {
                            Modifier
                                .navigationBarsPadding()
                                .padding(bottom = bottomInsetPadding)
                        } else {
                            Modifier
                        }
                    } else {
                        Modifier.statusBarsPadding()
                    }
                )
        ) {
            if (isAtBottom) {
                // Thin 2.dp Loading Progress Indicator at top edge when Address Bar is at the bottom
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
                        thickness = 1.dp,
                        color = SdmTheme.dividerColor
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                // Slim Chrome/Firefox-style Address Pill (40.dp): [Shield / Engine Picker] [Domain / URL] [Reload/Stop]
                // Supports horizontal swipe (>= 72.dp) to switch neighbor tabs in the same privacy segment.
                Surface(
                    onClick = onAddressBarClick,
                    modifier = Modifier
                        .weight(1f)
                        .height(40.dp)
                        .graphicsLayer {
                            translationX = (horizontalDragOffsetPx * 0.25f).coerceIn(-28f, 28f)
                        }
                        .pointerInput(tabCount, swipeThresholdPx) {
                            var accumulatedDrag = 0f
                            detectHorizontalDragGestures(
                                onDragStart = {
                                    accumulatedDrag = 0f
                                    horizontalDragOffsetPx = 0f
                                },
                                onHorizontalDrag = { change, dragAmount ->
                                    accumulatedDrag += dragAmount
                                    horizontalDragOffsetPx = accumulatedDrag
                                    if (kotlin.math.abs(accumulatedDrag) > 16f) {
                                        change.consume()
                                    }
                                },
                                onDragCancel = {
                                    accumulatedDrag = 0f
                                    horizontalDragOffsetPx = 0f
                                },
                                onDragEnd = {
                                    val totalDrag = accumulatedDrag
                                    accumulatedDrag = 0f
                                    horizontalDragOffsetPx = 0f
                                    val direction = when {
                                        totalDrag <= -swipeThresholdPx -> 1
                                        totalDrag >= swipeThresholdPx -> -1
                                        else -> 0
                                    }
                                    if (direction != 0 && onSwipeTab(direction)) {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                }
                            )
                        },
                    shape = RoundedCornerShape(20.dp),
                    color = if (isPrivate) {
                        SdmTheme.colors.privateContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    border = if (isPrivate) {
                        BorderStroke(1.dp, privateAccent.copy(alpha = 0.42f))
                    } else {
                        SdmTheme.cardBorder
                    }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        if (!isNewTabPage) {
                            // HTTPS / AdBlock Shield Button (slim 38.dp inside 40.dp pill)
                            IconButton(
                                onClick = onShieldClick,
                                modifier = Modifier.size(38.dp)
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
                            // Firefox-style Quick Search Engine Switcher on New Tab Page
                            SearchEnginePickerChip(
                                activeEngine = searchEngine,
                                customSearchEngineUrl = customSearchEngineUrl,
                                isPrivate = isPrivate,
                                onSelectEngine = onSelectSearchEngine,
                                onOpenSearchSettings = onOpenSearchSettings,
                                menuFromBottom = isAtBottom,
                                modifier = Modifier.padding(start = 2.dp)
                            )
                        }

                        if (isPrivate) {
                            Icon(
                                imageVector = Icons.Rounded.VisibilityOff,
                                contentDescription = stringResource(R.string.browser_private_badge),
                                modifier = Modifier
                                    .padding(end = 3.dp)
                                    .size(14.dp),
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
                                modifier = Modifier.size(38.dp)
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
                    // Dedicated Media & Files Grabber Button (aligned 40.dp + primary badge + subtle pulse)
                    val hasDetectedMedia = detectedMediaCount > 0
                    val highlightGrabber = hasDetectedMedia || isExtractorPlatform
                    Surface(
                        onClick = onMediaGrabberClick,
                        modifier = Modifier
                            .size(40.dp)
                            .graphicsLayer {
                                scaleX = mediaPulseScale.value
                                scaleY = mediaPulseScale.value
                            },
                        shape = RoundedCornerShape(12.dp),
                        color = if (highlightGrabber) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f)
                        } else {
                            Color.Transparent
                        },
                        border = if (highlightGrabber) {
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
                                    modifier = Modifier.size(20.dp),
                                    tint = if (highlightGrabber) {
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
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.MoreVert,
                            contentDescription = stringResource(R.string.cd_browser_more),
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            if (!isAtBottom) {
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
                        thickness = 1.dp,
                        color = SdmTheme.dividerColor
                    )
                }
            }
        }
    }
}

@Composable
private fun searchEngineLabelRes(engine: BrowserSearchEngine): Int = when (engine) {
    BrowserSearchEngine.GOOGLE -> R.string.settings_search_engine_google
    BrowserSearchEngine.DUCKDUCKGO -> R.string.settings_search_engine_duckduckgo
    BrowserSearchEngine.BING -> R.string.settings_search_engine_bing
    BrowserSearchEngine.BRAVE -> R.string.settings_search_engine_brave
    BrowserSearchEngine.STARTPAGE -> R.string.settings_search_engine_startpage
    BrowserSearchEngine.ECOSIA -> R.string.settings_search_engine_ecosia
    BrowserSearchEngine.CUSTOM -> R.string.settings_search_engine_custom
}

/**
 * Renders the colored VectorDrawable logo for the 6 built-in search engine presets,
 * or `Icons.Rounded.Language` for [BrowserSearchEngine.CUSTOM].
 */
@Composable
fun SearchEngineIcon(
    engine: BrowserSearchEngine,
    modifier: Modifier = Modifier,
    iconSize: Dp = 20.dp,
    customTint: Color = MaterialTheme.colorScheme.onSurfaceVariant
) {
    val iconRes = BrowserSearchEngineQuickSwitcher.iconRes(engine)
    if (iconRes != null) {
        androidx.compose.foundation.Image(
            painter = painterResource(id = iconRes),
            contentDescription = null,
            modifier = modifier.size(iconSize)
        )
    } else {
        Surface(
            modifier = modifier.size(iconSize),
            shape = CircleShape,
            color = customTint.copy(alpha = 0.14f),
            border = BorderStroke(0.8.dp, customTint.copy(alpha = 0.35f))
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Language,
                    contentDescription = null,
                    modifier = Modifier.size(iconSize * 0.65f),
                    tint = customTint
                )
            }
        }
    }
}

/**
 * Compact Firefox-style search engine quick switcher chip with crisp colored logos,
 * `"Search with:"` header, active checkmark, and `"Search settings"` shortcut.
 */
@Composable
fun SearchEnginePickerChip(
    activeEngine: BrowserSearchEngine,
    customSearchEngineUrl: String,
    isPrivate: Boolean,
    onSelectEngine: (BrowserSearchEngine) -> Unit,
    modifier: Modifier = Modifier,
    onOpenSearchSettings: (() -> Unit)? = null,
    menuFromBottom: Boolean = false
) {
    var expanded by remember { mutableStateOf(false) }
    val effectiveEngine = remember(activeEngine, customSearchEngineUrl) {
        BrowserSearchEngineQuickSwitcher.resolveEffectiveEngine(activeEngine, customSearchEngineUrl)
    }
    val options = remember(customSearchEngineUrl) {
        BrowserSearchEngineQuickSwitcher.availableOptions(customSearchEngineUrl)
    }
    val currentLabel = stringResource(searchEngineLabelRes(effectiveEngine))
    val chipDescription = stringResource(R.string.cd_browser_switch_search_engine, currentLabel)
    val privateAccent = SdmTheme.colors.privateAccent
    val activeAccent = if (isPrivate) privateAccent else MaterialTheme.colorScheme.primary

    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .height(34.dp)
                .clip(RoundedCornerShape(17.dp))
                .clickable { expanded = true }
                .semantics { contentDescription = chipDescription }
                .padding(start = 6.dp, end = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            SearchEngineIcon(
                engine = effectiveEngine,
                iconSize = 21.dp,
                customTint = activeAccent
            )
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = if (isPrivate) privateAccent else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            shape = RoundedCornerShape(14.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            border = SdmTheme.cardBorder,
            modifier = Modifier.widthIn(min = 216.dp)
        ) {
            SdmOriginMenuContent(transformOrigin = if (menuFromBottom) TransformOrigin(0f, 1f) else TransformOrigin(0f, 0f)) {
                // Non-clickable Firefox-style header
                Text(
                    text = stringResource(R.string.browser_search_with_header),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 6.dp)
                )

                options.forEach { option ->
                    val isSelected = option == effectiveEngine
                    DropdownMenuItem(
                        leadingIcon = {
                            SearchEngineIcon(
                                engine = option,
                                iconSize = 20.dp,
                                customTint = if (isSelected) {
                                    activeAccent
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        },
                        text = {
                            Text(
                                text = stringResource(searchEngineLabelRes(option)),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isSelected) {
                                    activeAccent
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            )
                        },
                        trailingIcon = if (isSelected) {
                            {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                    tint = activeAccent
                                )
                            }
                        } else {
                            null
                        },
                        modifier = if (isSelected) {
                            Modifier.background(
                                (if (isPrivate) SdmTheme.colors.privateContainer else MaterialTheme.colorScheme.primaryContainer)
                                    .copy(alpha = if (isPrivate) 0.45f else 0.30f)
                            )
                        } else {
                            Modifier
                        },
                        onClick = {
                            expanded = false
                            onSelectEngine(option)
                        }
                    )
                }

                if (onOpenSearchSettings != null) {
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        thickness = 0.8.dp,
                        color = SdmTheme.dividerColor
                    )
                    DropdownMenuItem(
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.Settings,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        text = {
                            Text(
                                text = stringResource(R.string.browser_search_settings_action),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        },
                        onClick = {
                            expanded = false
                            onOpenSearchSettings()
                        }
                    )
                }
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
    val accentColor = if (isPrivate) SdmTheme.colors.privateAccent else MaterialTheme.colorScheme.onSurface
    val containerColor = if (isPrivate) {
        SdmTheme.colors.privateContainer
    } else {
        Color.Transparent
    }
    val tabsDescription = stringResource(R.string.cd_browser_tabs, tabCount)
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .semantics { contentDescription = tabsDescription },
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.size(20.dp),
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
                    fontSize = 10.5.sp
                )
            }
        }
    }
}

// =============================================================================
// 2. Focused Address Overlay (Smart Omnibox: Local Bookmarks/History + Live Suggestions)
// =============================================================================

@Composable
fun FocusedAddressOverlay(
    initialUrl: String,
    isPrivate: Boolean,
    bookmarks: List<BookmarkEntity>,
    history: List<BrowserHistoryEntity>,
    liveSearchSuggestions: List<OmniboxSuggestion> = emptyList(),
    searchEngine: BrowserSearchEngine = BrowserSearchEngine.GOOGLE,
    customSearchEngineUrl: String = "",
    onSelectSearchEngine: (BrowserSearchEngine) -> Unit = {},
    onOpenSearchSettings: (() -> Unit)? = null,
    onQueryChanged: (String) -> Unit = {},
    onSubmit: (String) -> Unit,
    onCopyUrl: (String) -> Unit,
    onShareUrl: (String) -> Unit,
    onDeleteHistoryItem: (Long) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val focusRequester = remember { FocusRequester() }
    val extractedSearchQuery = remember(initialUrl, customSearchEngineUrl) {
        BrowserSearchEngine.extractSearchQuery(initialUrl, customSearchEngineUrl)
    }
    val initialInputText = extractedSearchQuery ?: initialUrl
    var textFieldValue by remember(initialUrl, customSearchEngineUrl) {
        mutableStateOf(
            TextFieldValue(
                text = initialInputText,
                selection = TextRange(0, initialInputText.length)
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
    LaunchedEffect(query) {
        onQueryChanged(query)
    }
    DisposableEffect(Unit) {
        onDispose {
            onQueryChanged("")
        }
    }

    val effectiveSearchEngine = remember(searchEngine, customSearchEngineUrl) {
        BrowserSearchEngineQuickSwitcher.resolveEffectiveEngine(searchEngine, customSearchEngineUrl)
    }
    val activeEngineDisplayName = remember(effectiveSearchEngine) {
        BrowserSearchEngineQuickSwitcher.presetDisplayName(effectiveSearchEngine)
    }

    val localSuggestions = remember(query, bookmarks, history) {
        OmniboxSuggestionEngine.buildLocalSuggestions(
            query = query,
            bookmarks = bookmarks,
            history = history
        )
    }
    val activeLiveSuggestions = remember(query, liveSearchSuggestions) {
        if (query.isEmpty()) emptyList() else liveSearchSuggestions
    }
    val normalizedQuery = remember(query) {
        BrowserUrlInputSanitizer.normalizeBeforeNavigation(query)
    }
    val isDirectUrlLike = remember(normalizedQuery) {
        OmniboxSuggestionEngine.looksLikeUrlOrDomain(normalizedQuery)
    }
    val normalizedQueryForMatch = normalizedQuery.trimEnd('/')
    val firstSuggestionUrl = localSuggestions.firstOrNull()?.queryOrUrl?.trim()?.trimEnd('/')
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
            // Top Input Bar (slim 44.dp capsule aligned with top address bar + quick search engine switcher)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(42.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.cd_browser_address_close)
                    )
                }

                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(
                        width = 1.2.dp,
                        color = if (isPrivate) SdmTheme.colors.privateAccent else MaterialTheme.colorScheme.primary
                    )
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 4.dp, end = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        SearchEnginePickerChip(
                            activeEngine = effectiveSearchEngine,
                            customSearchEngineUrl = customSearchEngineUrl,
                            isPrivate = isPrivate,
                            onSelectEngine = { selectedEngine ->
                                val queryFromCurrentInput = BrowserSearchEngine.extractSearchQuery(
                                    url = textFieldValue.text,
                                    customSearchEngineUrl = customSearchEngineUrl
                                )
                                if (queryFromCurrentInput != null) {
                                    textFieldValue = TextFieldValue(
                                        text = queryFromCurrentInput,
                                        selection = TextRange(0, queryFromCurrentInput.length)
                                    )
                                }
                                onSelectSearchEngine(selectedEngine)
                            },
                            onOpenSearchSettings = onOpenSearchSettings
                        )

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
                                onValueChange = { newValue ->
                                    val sanitizedText = BrowserUrlInputSanitizer.sanitizeLiveOmniboxInput(
                                        previous = textFieldValue.text,
                                        current = newValue.text
                                    )
                                    textFieldValue = if (sanitizedText != newValue.text) {
                                        val delta = newValue.text.length - sanitizedText.length
                                        val adjustedCursor = (newValue.selection.end - delta)
                                            .coerceIn(0, sanitizedText.length)
                                        newValue.copy(
                                            text = sanitizedText,
                                            selection = TextRange(adjustedCursor)
                                        )
                                    } else {
                                        newValue
                                    }
                                },
                                singleLine = true,
                                textStyle = TextStyle(
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = MaterialTheme.typography.bodyMedium.fontSize
                                ),
                                cursorBrush = SolidColor(
                                    if (isPrivate) SdmTheme.colors.privateAccent else MaterialTheme.colorScheme.primary
                                ),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Uri,
                                    autoCorrectEnabled = false,
                                    capitalization = KeyboardCapitalization.None,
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
                                modifier = Modifier.size(40.dp)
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
                                text = when {
                                    isDirectUrlLike -> stringResource(R.string.browser_go_to_url, normalizedQuery)
                                    activeEngineDisplayName != null -> stringResource(
                                        R.string.browser_search_engine_for,
                                        activeEngineDisplayName,
                                        query
                                    )
                                    else -> stringResource(R.string.browser_search_generic_for, query)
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
                } else if (query.isEmpty() && localSuggestions.isNotEmpty()) {
                    item(key = "recent_header") {
                        Text(
                            text = stringResource(R.string.browser_suggestions_recent),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                        )
                    }
                }

                if (query.isNotEmpty() && localSuggestions.isNotEmpty()) {
                    item(key = "local_header") {
                        Text(
                            text = stringResource(R.string.browser_suggestions_local_header),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }
                }

                items(
                    items = localSuggestions,
                    key = { "${it.type.name}_${it.historyId ?: 0L}_${it.queryOrUrl}" }
                ) { suggestion ->
                    val isBookmark = suggestion.type == OmniboxSuggestionType.BOOKMARK
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSubmit(suggestion.queryOrUrl) }
                            .padding(
                                start = 16.dp,
                                end = 8.dp,
                                top = 10.dp,
                                bottom = 10.dp
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (isBookmark) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            }
                        ) {
                            Icon(
                                imageVector = if (isBookmark) Icons.Rounded.Bookmark else Icons.Rounded.History,
                                contentDescription = null,
                                tint = if (isBookmark) {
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
                                text = suggestion.subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (query.isEmpty() && !isBookmark && suggestion.historyId != null) {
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
                        } else {
                            IconButton(
                                onClick = {
                                    val inserted = suggestion.queryOrUrl
                                    textFieldValue = TextFieldValue(
                                        text = inserted,
                                        selection = TextRange(inserted.length)
                                    )
                                },
                                modifier = Modifier.size(44.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.NorthWest,
                                    contentDescription = stringResource(R.string.cd_browser_insert_suggestion),
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                if (activeLiveSuggestions.isNotEmpty()) {
                    item(key = "live_search_header") {
                        Text(
                            text = stringResource(R.string.browser_suggestions_search_header),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )
                    }
                    items(
                        items = activeLiveSuggestions,
                        key = { "live_${it.queryOrUrl}" }
                    ) { suggestion ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSubmit(suggestion.queryOrUrl) }
                                .padding(
                                    start = 16.dp,
                                    end = 8.dp,
                                    top = 9.dp,
                                    bottom = 9.dp
                                ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.75f)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Search,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier
                                        .padding(8.dp)
                                        .size(18.dp)
                                )
                            }
                            Text(
                                text = suggestion.title,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = {
                                    val inserted = suggestion.queryOrUrl
                                    textFieldValue = TextFieldValue(
                                        text = inserted,
                                        selection = TextRange(inserted.length)
                                    )
                                },
                                modifier = Modifier.size(44.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.NorthWest,
                                    contentDescription = stringResource(R.string.cd_browser_insert_suggestion),
                                    modifier = Modifier.size(18.dp),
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

// =============================================================================
// 3. Thumb-Friendly Bottom Browser Toolbar (48.dp, 5 Proportional Buttons, 1DM+ Style)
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
    val privateAccent = SdmTheme.colors.privateAccent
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
                color = SdmTheme.dividerColor
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .height(48.dp)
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
                        modifier = Modifier.size(21.dp),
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
                        modifier = Modifier.size(21.dp),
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
                            modifier = Modifier.size(21.dp),
                            tint = if (activeDownloadsCount > 0) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            }
                        )
                    }
                }

                // 4. Tabs Counter Box (distinct Purple accent on Private/Incognito Tab)
                BottomBarIconSlot(
                    enabled = true,
                    onClick = onTabsClick,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { contentDescription = tabsDescription }
                ) {
                    val tabColor = if (isPrivateTab) privateAccent else MaterialTheme.colorScheme.onSurface
                    val tabBg = if (isPrivateTab) SdmTheme.colors.privateContainer else Color.Transparent
                    Surface(
                        modifier = Modifier.size(21.dp),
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
                                fontSize = 10.5.sp
                            )
                        }
                    }
                }

                // 5. Menu Grid (â‹®)
                BottomBarIconSlot(
                    enabled = true,
                    onClick = onMenuClick,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = stringResource(R.string.cd_browser_more),
                        modifier = Modifier.size(21.dp),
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
        tonalElevation = 0.dp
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
                    modifier = Modifier.size(44.dp)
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
                    modifier = Modifier.size(44.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.cd_browser_find_next),
                        modifier = Modifier.size(21.dp)
                    )
                }

                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(44.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.cd_browser_find_close),
                        modifier = Modifier.size(19.dp)
                    )
                }
            }
            HorizontalDivider(thickness = 1.dp, color = SdmTheme.dividerColor)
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
    isCurrentSiteDesktopModePinned: Boolean,
    isCurrentSiteJsEnabled: Boolean,
    blockedAdsCount: Int,
    onToggleAdBlocker: () -> Unit,
    onToggleWhitelist: () -> Unit,
    onToggleSiteDesktopMode: (Boolean) -> Unit,
    onToggleSiteJavaScript: (Boolean) -> Unit,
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
                    SdmSquashSwitch(
                        checked = isAdBlockerEnabled,
                        onCheckedChange = { onToggleAdBlocker() }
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
                        SdmSquashSwitch(
                            checked = isCurrentSiteWhitelisted,
                            onCheckedChange = { onToggleWhitelist() }
                        )
                    }
                }

                // Per-Site Desktop Mode Toggle
                OutlinedCard(
                    shape = RoundedCornerShape(14.dp),
                    border = if (isCurrentSiteDesktopModePinned) {
                        BorderStroke(1.2.dp, MaterialTheme.colorScheme.primary)
                    } else {
                        SdmTheme.cardBorder
                    }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggleSiteDesktopMode(!isCurrentSiteDesktopModePinned) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DesktopWindows,
                            contentDescription = null,
                            tint = if (isCurrentSiteDesktopModePinned) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.browser_shield_site_desktop_title),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (isCurrentSiteDesktopModePinned) {
                                    stringResource(R.string.browser_shield_site_desktop_on_desc, hostDomain)
                                } else {
                                    stringResource(R.string.browser_shield_site_desktop_off_desc)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        SdmSquashSwitch(
                            checked = isCurrentSiteDesktopModePinned,
                            onCheckedChange = onToggleSiteDesktopMode
                        )
                    }
                }

                // Per-Site JavaScript Toggle
                OutlinedCard(
                    shape = RoundedCornerShape(14.dp),
                    border = if (!isCurrentSiteJsEnabled) {
                        BorderStroke(1.2.dp, SdmTheme.colors.warning)
                    } else {
                        SdmTheme.cardBorder
                    }
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggleSiteJavaScript(!isCurrentSiteJsEnabled) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Code,
                            contentDescription = null,
                            tint = if (isCurrentSiteJsEnabled) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                SdmTheme.colors.warning
                            }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.browser_shield_site_js_title),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = if (isCurrentSiteJsEnabled) {
                                    stringResource(R.string.browser_shield_site_js_on_desc)
                                } else {
                                    stringResource(R.string.browser_shield_site_js_off_desc, hostDomain)
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        SdmSquashSwitch(
                            checked = isCurrentSiteJsEnabled,
                            onCheckedChange = onToggleSiteJavaScript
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
                        imageVector = when {
                            target.isVideo -> Icons.Rounded.SmartDisplay
                            target.isImage && target.linkUrl == null -> Icons.Rounded.Image
                            else -> Icons.Rounded.Link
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
                        text = when {
                            target.isVideo -> stringResource(R.string.browser_ctx_video_title)
                            target.isImage && target.linkUrl == null -> stringResource(R.string.browser_ctx_image_title)
                            else -> stringResource(R.string.browser_ctx_link_title)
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
                label = if (target.isVideo) {
                    stringResource(R.string.browser_ctx_download_video_sdm)
                } else {
                    stringResource(R.string.browser_ctx_download_sdm)
                },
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
                label = if (target.isVideo) {
                    stringResource(R.string.browser_ctx_copy_video_link)
                } else {
                    stringResource(R.string.browser_ctx_copy_link)
                },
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
    textZoomPercent: Int = BrowserTextZoomHelper.DEFAULT_PERCENT,
    onNewTab: () -> Unit,
    onGoHome: () -> Unit,
    onNewPrivateTab: () -> Unit,
    onToggleBookmark: () -> Unit,
    onSharePage: () -> Unit,
    onToggleAdBlocker: () -> Unit,
    onToggleWhitelist: () -> Unit,
    onToggleDesktopMode: () -> Unit,
    onToggleWebDarkMode: () -> Unit,
    onDecreaseTextZoom: () -> Unit = {},
    onResetTextZoom: () -> Unit = {},
    onIncreaseTextZoom: () -> Unit = {},
    onOpenFindInPage: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenSettings: () -> Unit,
    onSavePageAsPdf: () -> Unit = {},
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
                    accentColor = SdmTheme.colors.privateAccent,
                    accentContainer = SdmTheme.colors.privateContainer,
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

                // Compact Text Zoom Row (- Â· 100% Â· +), tap percentage to reset to 100%
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = SdmTheme.cardBorder
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.TextFields,
                            contentDescription = null,
                            modifier = Modifier.size(19.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = stringResource(R.string.browser_grid_text_zoom),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f)
                        )
                        val canZoomOut = textZoomPercent > BrowserTextZoomHelper.MIN_PERCENT
                        val canZoomIn = textZoomPercent < BrowserTextZoomHelper.MAX_PERCENT
                        val isDefaultZoom = textZoomPercent == BrowserTextZoomHelper.DEFAULT_PERCENT
                        IconButton(
                            onClick = onDecreaseTextZoom,
                            enabled = canZoomOut,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Remove,
                                contentDescription = stringResource(R.string.cd_browser_zoom_out),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        val resetZoomCd = stringResource(R.string.cd_browser_zoom_reset)
                        Surface(
                            onClick = onResetTextZoom,
                            enabled = !isDefaultZoom,
                            shape = RoundedCornerShape(10.dp),
                            color = if (isDefaultZoom) {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            } else {
                                MaterialTheme.colorScheme.primaryContainer
                            },
                            modifier = Modifier.semantics { contentDescription = resetZoomCd }
                        ) {
                            Text(
                                text = "$textZoomPercent%",
                                style = MaterialTheme.typography.labelLarge.tabular(),
                                fontWeight = FontWeight.SemiBold,
                                color = if (isDefaultZoom) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onPrimaryContainer
                                },
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                        IconButton(
                            onClick = onIncreaseTextZoom,
                            enabled = canZoomIn,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = stringResource(R.string.cd_browser_zoom_in),
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }

                // Row 5 (hidden on New Tab Page): Save / Print Page as PDF
                if (!isNewTabPage) {
                    GridFeatureTile(
                        icon = Icons.Rounded.PictureAsPdf,
                        title = stringResource(R.string.browser_grid_save_pdf),
                        subtitle = stringResource(R.string.browser_grid_save_pdf_desc),
                        onClick = {
                            onDismiss()
                            onSavePageAsPdf()
                        },
                        modifier = Modifier.fillMaxWidth()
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
