package com.sdm.speeddownloadmanager.browser

import com.sdm.speeddownloadmanager.ui.components.computeVelocityTiltDegrees
import com.sdm.speeddownloadmanager.ui.components.sdmSwipeTilt
import androidx.compose.ui.graphics.TransformOrigin
import com.sdm.speeddownloadmanager.ui.components.SdmOriginMenuContent
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameMillis
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.ui.components.SdmMeasuredGlidingPillRow
import com.sdm.speeddownloadmanager.ui.components.SdmMotionDefaults
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.ui.theme.tabular
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val BROWSER_TAB_SWITCHER_OVERLAY_TEST_TAG = "browser_tab_switcher_overlay"
internal const val BROWSER_TAB_SWITCHER_GRID_TEST_TAG = "browser_tab_switcher_grid"
internal const val BROWSER_TAB_SWITCHER_SEGMENT_NORMAL_TEST_TAG = "browser_tab_switcher_segment_normal"
internal const val BROWSER_TAB_SWITCHER_SEGMENT_PRIVATE_TEST_TAG = "browser_tab_switcher_segment_private"
internal const val BROWSER_TAB_SWITCHER_SEARCH_BAR_TEST_TAG = "browser_tab_switcher_search_bar"
internal const val BROWSER_TAB_SWITCHER_SEARCH_BUTTON_TEST_TAG = "browser_tab_switcher_search_button"
internal const val BROWSER_TAB_SWITCHER_MORE_BUTTON_TEST_TAG = "browser_tab_switcher_more_button"
internal const val BROWSER_TAB_SWITCHER_NEW_TAB_BUTTON_TEST_TAG = "browser_tab_switcher_new_tab_button"

internal fun browserTabCardTestTag(tabId: String): String = "browser_tab_card_$tabId"
internal fun browserTabCloseTestTag(tabId: String): String = "browser_tab_close_$tabId"

private const val ADBLOCK_STATUS_PILL_KEY = "adblock_status_pill"
private val SwitcherDockHeight = 60.dp
private val SwitcherDockHorizontalPadding = 16.dp
private val SwitcherDockBottomPadding = 12.dp
private val SwitcherDockMaxRowWidth = 408.dp

private class DragTranslationCache {
    var lastTranslation: Offset = Offset.Zero
}

/**
 * Full-screen Chrome/Firefox-style AMOLED 2-Column Visual Tab Switcher for Speed Browser.
 */
@Composable
fun BrowserTabSwitcherOverlay(
    tabs: List<BrowserTabState>,
    activeTabId: String,
    previewCache: TabPreviewCache,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onCreateNewTab: (isPrivate: Boolean) -> Unit,
    onCloseAllTabsInSegment: (onlyPrivate: Boolean) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    onReorderTab: (fromTabId: String, toTabId: String) -> Unit = { _, _ -> },
    canUndoCloseTab: Boolean = false,
    onReopenLastClosedTab: () -> Unit = {},
    initialShowPrivate: Boolean = tabs.firstOrNull { it.tabId == activeTabId }?.isPrivate == true
) {
    var showingPrivateTabs by remember { mutableStateOf(initialShowPrivate) }
    var isSearchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var isOverflowMenuExpanded by remember { mutableStateOf(false) }

    val cacheVersion by previewCache.version.collectAsStateWithLifecycle()
    val partition = remember(tabs) { partitionTabsByPrivacy(tabs) }
    val segmentTabs = if (showingPrivateTabs) partition.privateTabs else partition.normalTabs
    val displayedTabs = remember(segmentTabs, searchQuery) {
        filterTabsBySearchQuery(segmentTabs, searchQuery)
    }
    val totalBlockedAds = remember(segmentTabs) {
        segmentTabs.sumOf { it.blockedAdsCount }
    }

    val privateAccent = SdmTheme.colors.privateAccent
    val activeAccent = if (showingPrivateTabs) privateAccent else MaterialTheme.colorScheme.primary

    BackHandler(enabled = true) {
        if (isSearchOpen) {
            isSearchOpen = false
            searchQuery = ""
        } else {
            onDismiss()
        }
    }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .testTag(BROWSER_TAB_SWITCHER_OVERLAY_TEST_TAG),
        color = MaterialTheme.colorScheme.background
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
            ) {
                // 1. Top Bar: Back Button + Centered Segmented Normal / Private Capsule
                TabSwitcherTopBar(
                    normalCount = partition.normalTabs.size,
                    privateCount = partition.privateTabs.size,
                    showingPrivateTabs = showingPrivateTabs,
                    onSelectSegment = { isPrivate ->
                        showingPrivateTabs = isPrivate
                    },
                    onDismiss = onDismiss
                )

                // 2. Collapsible "Search your tabs" Pill Bar with elastic capsule expansion
                AnimatedVisibility(
                    visible = isSearchOpen,
                    enter = expandVertically(
                        expandFrom = Alignment.Top,
                        animationSpec = SdmMotionDefaults.crispSpring()
                    ) + scaleIn(
                        initialScale = 0.92f,
                        animationSpec = SdmMotionDefaults.crispSpring()
                    ) + fadeIn(
                        animationSpec = tween(durationMillis = 180, easing = FastOutSlowInEasing)
                    ),
                    exit = shrinkVertically(
                        shrinkTowards = Alignment.Top,
                        animationSpec = SdmMotionDefaults.smoothSpring()
                    ) + scaleOut(
                        targetScale = 0.92f,
                        animationSpec = tween(durationMillis = 150)
                    ) + fadeOut(
                        animationSpec = tween(durationMillis = 140)
                    )
                ) {
                    TabSwitcherSearchBar(
                        query = searchQuery,
                        accentColor = activeAccent,
                        onQueryChange = { searchQuery = it },
                        onClearOrClose = {
                            if (searchQuery.isNotEmpty()) {
                                searchQuery = ""
                            } else {
                                isSearchOpen = false
                            }
                        }
                    )
                }

                // 3. 2-Column Visual Tab Grid (or Clean Empty State)
                if (displayedTabs.isEmpty()) {
                    TabSwitcherEmptyState(
                        showingPrivateTabs = showingPrivateTabs,
                        activeSearchQuery = searchQuery.trim().takeIf { isSearchOpen && it.isNotEmpty() },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(bottom = 96.dp)
                    )
                } else {
                    val gridState = rememberLazyGridState()
                    val haptic = LocalHapticFeedback.current
                    val density = LocalDensity.current
                    val layoutDirection = LocalLayoutDirection.current
                    val coroutineScope = rememberCoroutineScope()

                    val gridContentPadding = PaddingValues(
                        start = 16.dp,
                        end = 16.dp,
                        top = 8.dp,
                        bottom = 104.dp
                    )

                    val gridSpacing = 12.dp
                    val gridSpacingPx = with(density) { gridSpacing.toPx() }
                    val closeButtonHitSizePx = with(density) { 40.dp.toPx() }
                    val cardCornerShape = remember { RoundedCornerShape(16.dp) }

                    var draggedTabId by remember { mutableStateOf<String?>(null) }
    var dragVelocityX by remember { mutableFloatStateOf(0f) }
                    var settlingTabId by remember { mutableStateOf<String?>(null) }
                    var settleJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
                    var draggedItemSize by remember { mutableStateOf(IntSize.Zero) }
                    var draggedCardViewportPos by remember { mutableStateOf(Offset.Zero) }
                    var pointerYInViewport by remember { mutableFloatStateOf(0f) }
                    var lastSwappedTargetId by remember { mutableStateOf<String?>(null) }
                    var lastSwappedTargetOffset by remember { mutableStateOf<IntOffset?>(null) }
                    val dragTranslationCache = remember { DragTranslationCache() }
                    val settleTranslation = remember { Animatable(Offset.Zero, Offset.VectorConverter) }

                    val currentOnReorderTab by rememberUpdatedState(onReorderTab)
                    val currentDisplayedTabs by rememberUpdatedState(displayedTabs)
                    val currentCanReorder by rememberUpdatedState(
                        searchQuery.isBlank() && displayedTabs.size > 1
                    )
                    val currentDisplayedTabIds by rememberUpdatedState(
                        displayedTabs.mapTo(HashSet(displayedTabs.size)) { it.tabId }
                    )
                    val currentLeftPaddingPx by rememberUpdatedState(
                        with(density) { gridContentPadding.calculateLeftPadding(layoutDirection).toPx() }
                    )

                    fun resetDragState() {
                        draggedTabId = null
                        draggedItemSize = IntSize.Zero
                        draggedCardViewportPos = Offset.Zero
                        lastSwappedTargetId = null
                        lastSwappedTargetOffset = null
                        dragTranslationCache.lastTranslation = Offset.Zero
                    }

                    LaunchedEffect(showingPrivateTabs, searchQuery) {
                        if (draggedTabId != null) {
                            resetDragState()
                        }
                    }

                    LaunchedEffect(displayedTabs) {
                        val activeDrag = draggedTabId
                        if (activeDrag != null && displayedTabs.none { it.tabId == activeDrag }) {
                            resetDragState()
                        }
                    }

                    fun toGridContentOffset(pointerInGrid: Offset): Offset {
                        val layoutInfo = gridState.layoutInfo
                        return Offset(
                            x = pointerInGrid.x - currentLeftPaddingPx,
                            y = pointerInGrid.y - layoutInfo.beforeContentPadding.toFloat()
                        )
                    }

                    fun checkAndTriggerReorder() {
                        val activeId = draggedTabId ?: return
                        if (draggedItemSize == IntSize.Zero) return
                        val visibleItems = gridState.layoutInfo.visibleItemsInfo
                        val modelIndex = currentDisplayedTabs.indexOfFirst { it.tabId == activeId }
                        val draggedLayoutItem = visibleItems.firstOrNull { it.key == activeId }
                        if (draggedLayoutItem != null && modelIndex != -1 && draggedLayoutItem.index != modelIndex) {
                            return
                        }

                        val draggedCenter = Offset(
                            x = draggedCardViewportPos.x + draggedItemSize.width / 2f,
                            y = draggedCardViewportPos.y + draggedItemSize.height / 2f
                        )

                        // Zero dead-zone hit testing: expand every slot by half the grid gap and pick
                        // the closest slot center so diagonal and cross-row drags feel immediate like Chrome.
                        val halfGap = gridSpacingPx / 2f
                        var bestItem: androidx.compose.foundation.lazy.grid.LazyGridItemInfo? = null
                        var bestDistanceSq = Float.MAX_VALUE
                        var lastTabItem: androidx.compose.foundation.lazy.grid.LazyGridItemInfo? = null

                        for (item in visibleItems) {
                            val key = item.key as? String ?: continue
                            if (key == ADBLOCK_STATUS_PILL_KEY || key !in currentDisplayedTabIds) continue
                            if (lastTabItem == null || item.index > lastTabItem.index) {
                                lastTabItem = item
                            }
                            if (key == activeId) continue

                            val width = item.size.width.toFloat()
                            val height = item.size.height.toFloat()
                            val left = item.offset.x.toFloat() - halfGap
                            val right = item.offset.x.toFloat() + width + halfGap
                            val top = item.offset.y.toFloat() - halfGap
                            val bottom = item.offset.y.toFloat() + height + halfGap
                            if (draggedCenter.x in left..right && draggedCenter.y in top..bottom) {
                                val cx = item.offset.x.toFloat() + width / 2f
                                val cy = item.offset.y.toFloat() + height / 2f
                                val dx = draggedCenter.x - cx
                                val dy = draggedCenter.y - cy
                                val distSq = dx * dx + dy * dy
                                if (distSq < bestDistanceSq) {
                                    bestDistanceSq = distSq
                                    bestItem = item
                                }
                            }
                        }

                        // Support dragging into the trailing empty space of an odd last row (e.g. moving
                        // any tab to the very end just like Chrome's tab grid).
                        val targetItem = bestItem ?: lastTabItem?.takeIf { last ->
                            val lastKey = last.key as? String ?: return@takeIf false
                            if (lastKey == activeId) return@takeIf false
                            val isPastLastRow = draggedCenter.y >= last.offset.y.toFloat() - halfGap
                            val isRightOfLast = draggedCenter.x > last.offset.x.toFloat() + last.size.width
                            val isBelowLast = draggedCenter.y > last.offset.y.toFloat() + last.size.height
                            isPastLastRow && (isRightOfLast || isBelowLast)
                        }

                        if (targetItem == null) {
                            lastSwappedTargetId = null
                            lastSwappedTargetOffset = null
                            return
                        }

                        val targetTabId = targetItem.key as String
                        if (targetTabId == lastSwappedTargetId && targetItem.offset == lastSwappedTargetOffset) {
                            return
                        }

                        val firstVisibleIndex = gridState.firstVisibleItemIndex
                        val firstVisibleOffset = gridState.firstVisibleItemScrollOffset
                        lastSwappedTargetId = targetTabId
                        lastSwappedTargetOffset = targetItem.offset
                        currentOnReorderTab(activeId, targetTabId)
                        // Pin the scroll position so LazyVerticalGrid does not jump to follow
                        // lastKnownFirstItemKey when item 0 (or the top visible item) moves rows.
                        gridState.requestScrollToItem(firstVisibleIndex, firstVisibleOffset)
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }

                    fun finishDrag(animateSettle: Boolean) {
                        val finishedId = draggedTabId ?: return
                        val currentItem = gridState.layoutInfo.visibleItemsInfo
                            .firstOrNull { it.key == finishedId }
                        val finalTranslation = if (currentItem != null) {
                            Offset(
                                x = draggedCardViewportPos.x - currentItem.offset.x,
                                y = draggedCardViewportPos.y - currentItem.offset.y
                            )
                        } else {
                            dragTranslationCache.lastTranslation
                        }
                        resetDragState()
                        settleJob?.cancel()
                        if (animateSettle && finalTranslation != Offset.Zero) {
                            settlingTabId = finishedId
                            settleJob = coroutineScope.launch {
                                settleTranslation.snapTo(finalTranslation)
                                settleTranslation.animateTo(
                                    targetValue = Offset.Zero,
                                    animationSpec = spring(
                                        dampingRatio = Spring.DampingRatioLowBouncy,
                                        stiffness = Spring.StiffnessMedium
                                    )
                                )
                                if (settlingTabId == finishedId) {
                                    settlingTabId = null
                                }
                            }
                        } else {
                            settlingTabId = null
                        }
                    }

                    // Smooth edge auto-scroll while dragging near the top or bottom of the grid
                    LaunchedEffect(dragVelocityX, draggedTabId) {
                        if (dragVelocityX != 0f) {
                            delay(90)
                            dragVelocityX = 0f
                        }
                    }

                    LaunchedEffect(draggedTabId) {
                        if (draggedTabId == null) return@LaunchedEffect
                        val topEdgeThresholdPx = with(density) { 72.dp.toPx() }
                        val bottomEdgeThresholdPx = with(density) { 112.dp.toPx() }
                        val maxScrollPerFramePx = with(density) { 16.dp.toPx() }
                        while (draggedTabId != null) {
                            withFrameMillis { }
                            if (draggedTabId == null) break
                            val viewportHeight = gridState.layoutInfo.viewportSize.height.toFloat()
                            if (viewportHeight <= 0f) continue
                            val scrollDelta = when {
                                pointerYInViewport < topEdgeThresholdPx && gridState.canScrollBackward -> {
                                    val factor = ((topEdgeThresholdPx - pointerYInViewport) / topEdgeThresholdPx)
                                        .coerceIn(0f, 1f)
                                    -maxScrollPerFramePx * factor
                                }
                                pointerYInViewport > viewportHeight - bottomEdgeThresholdPx && gridState.canScrollForward -> {
                                    val factor = ((pointerYInViewport - (viewportHeight - bottomEdgeThresholdPx)) / bottomEdgeThresholdPx)
                                        .coerceIn(0f, 1f)
                                    maxScrollPerFramePx * factor
                                }
                                else -> 0f
                            }
                            if (scrollDelta != 0f) {
                                val consumed = gridState.scrollBy(scrollDelta)
                                if (consumed != 0f) {
                                    checkAndTriggerReorder()
                                }
                            }
                        }
                    }

                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Fixed(2),
                        userScrollEnabled = draggedTabId == null,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .pointerInput(Unit) {
                                detectDragGesturesAfterLongPress(
                                    onDragStart = { downPosition ->
                                        if (!currentCanReorder) return@detectDragGesturesAfterLongPress
                                        val contentPos = toGridContentOffset(downPosition)
                                        val hitItem = gridState.layoutInfo.visibleItemsInfo.firstOrNull { item ->
                                            val key = item.key as? String ?: return@firstOrNull false
                                            if (key == ADBLOCK_STATUS_PILL_KEY || key !in currentDisplayedTabIds) {
                                                return@firstOrNull false
                                            }
                                            val left = item.offset.x.toFloat()
                                            val top = item.offset.y.toFloat()
                                            contentPos.x in left..(left + item.size.width) &&
                                                contentPos.y in top..(top + item.size.height)
                                        } ?: return@detectDragGesturesAfterLongPress

                                        // Ignore long-press starting directly on the top-right 'Ã—' close button
                                        val hitLocalX = contentPos.x - hitItem.offset.x.toFloat()
                                        val hitLocalY = contentPos.y - hitItem.offset.y.toFloat()
                                        val isOnCloseButton = hitLocalY <= closeButtonHitSizePx &&
                                            hitLocalX >= hitItem.size.width - closeButtonHitSizePx
                                        if (isOnCloseButton) return@detectDragGesturesAfterLongPress

                                        val tabId = hitItem.key as String
                                        settleJob?.cancel()
                                        settlingTabId = null
                                        draggedTabId = tabId
                                        draggedItemSize = hitItem.size
                                        draggedCardViewportPos = Offset(
                                            x = hitItem.offset.x.toFloat(),
                                            y = hitItem.offset.y.toFloat()
                                        )
                                        pointerYInViewport = downPosition.y
                                        lastSwappedTargetId = null
                                        lastSwappedTargetOffset = null
                                        dragTranslationCache.lastTranslation = Offset.Zero
                                        Snapshot.sendApplyNotifications()
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    },
                                    onDrag = { change, dragAmount ->
                                        if (draggedTabId == null) return@detectDragGesturesAfterLongPress
                                        change.consume()
                                        draggedCardViewportPos += dragAmount
                                        pointerYInViewport = change.position.y
                                        val dtMs = (change.uptimeMillis - change.previousUptimeMillis).coerceAtLeast(1L)
                                        val instantVelocity = dragAmount.x / dtMs * 1000f
                                        dragVelocityX = dragVelocityX * 0.6f + instantVelocity * 0.4f
                                        checkAndTriggerReorder()
                                    },
                                    onDragEnd = {
                                        finishDrag(animateSettle = true)
                                    },
                                    onDragCancel = {
                                        finishDrag(animateSettle = false)
                                    }
                                )
                            }
                            .testTag(BROWSER_TAB_SWITCHER_GRID_TEST_TAG),
                        contentPadding = gridContentPadding,
                        horizontalArrangement = Arrangement.spacedBy(gridSpacing),
                        verticalArrangement = Arrangement.spacedBy(gridSpacing)
                    ) {
                        items(
                            items = displayedTabs,
                            key = { it.tabId },
                            contentType = { "tab_card" }
                        ) { tab ->
                            val isActive = tab.tabId == activeTabId
                            val isDragged = draggedTabId == tab.tabId
                            val isSettling = settlingTabId == tab.tabId
                            val isAnyDragActive = draggedTabId != null
                            val thumbnail = remember(tab.tabId, cacheVersion) {
                                previewCache.getThumbnail(tab.tabId)
                            }
                            val favicon = remember(tab.tabId, cacheVersion) {
                                previewCache.getFavicon(tab.tabId)
                            }
                            val swipeState = rememberSwipeToDismissBoxState()
                            val dragScale by animateFloatAsState(
                                targetValue = if (isDragged) 1.06f else 1f,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioLowBouncy,
                                    stiffness = Spring.StiffnessMedium
                                ),
                                label = "tabCardDragScale"
                            )
                            val dragTilt by animateFloatAsState(
                                targetValue = if (isDragged) computeVelocityTiltDegrees(dragVelocityX) else 0f,
                                animationSpec = SdmMotionDefaults.crispSpring(),
                                label = "tabCardDragTilt"
                            )
                            val dragAlpha by animateFloatAsState(
                                targetValue = when {
                                    isDragged -> 0.98f
                                    isAnyDragActive -> 0.88f
                                    else -> 1f
                                },
                                label = "tabCardDragAlpha"
                            )
                            val dragShadowElevation by animateDpAsState(
                                targetValue = if (isDragged) 18.dp else 0.dp,
                                label = "tabCardDragShadow"
                            )

                            val placementModifier = if (isDragged || isSettling) {
                                Modifier
                            } else {
                                Modifier.animateItem(
                                    placementSpec = spring(
                                        dampingRatio = Spring.DampingRatioLowBouncy,
                                        stiffness = Spring.StiffnessMedium
                                    )
                                )
                            }

                            Box(
                                modifier = placementModifier
                                    .zIndex(if (isDragged) 10f else if (isSettling) 5f else 0f)
                                    .graphicsLayer {
                                        val translation = when {
                                            isDragged -> {
                                                val currentLayoutOffset = gridState.layoutInfo.visibleItemsInfo
                                                    .firstOrNull { it.key == tab.tabId }
                                                    ?.offset
                                                if (currentLayoutOffset != null) {
                                                    Offset(
                                                        x = draggedCardViewportPos.x - currentLayoutOffset.x,
                                                        y = draggedCardViewportPos.y - currentLayoutOffset.y
                                                    ).also { dragTranslationCache.lastTranslation = it }
                                                } else {
                                                    dragTranslationCache.lastTranslation
                                                }
                                            }
                                            isSettling -> settleTranslation.value
                                            else -> Offset.Zero
                                        }
                                        translationX = translation.x
                                        translationY = translation.y
                                        scaleX = dragScale
                                        scaleY = dragScale
                                        rotationZ = dragTilt
                                        alpha = dragAlpha
                                        shape = cardCornerShape
                                        clip = false
                                        shadowElevation = dragShadowElevation.toPx()
                                    }
                            ) {
                                SwipeToDismissBox(
                                    state = swipeState,
                                    enableDismissFromStartToEnd = draggedTabId == null,
                                    enableDismissFromEndToStart = draggedTabId == null,
                                    gesturesEnabled = draggedTabId == null,
                                    onDismiss = { direction ->
                                        if (!isAnyDragActive && direction != SwipeToDismissBoxValue.Settled) {
                                            onCloseTab(tab.tabId)
                                        }
                                    },
                                    backgroundContent = {
                                        val direction = swipeState.dismissDirection
                                        val bgColor by animateColorAsState(
                                            targetValue = if (direction != SwipeToDismissBoxValue.Settled) {
                                                MaterialTheme.colorScheme.errorContainer
                                            } else {
                                                Color.Transparent
                                            },
                                            label = "tab_swipe_bg_color"
                                        )
                                        val iconAlignment = when (direction) {
                                            SwipeToDismissBoxValue.StartToEnd -> Alignment.CenterStart
                                            SwipeToDismissBoxValue.EndToStart -> Alignment.CenterEnd
                                            SwipeToDismissBoxValue.Settled -> Alignment.Center
                                        }
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .clip(RoundedCornerShape(16.dp))
                                                .background(bgColor)
                                                .padding(horizontal = 20.dp),
                                            contentAlignment = iconAlignment
                                        ) {
                                            if (direction != SwipeToDismissBoxValue.Settled) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Close,
                                                    contentDescription = stringResource(R.string.cd_close_tab),
                                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                                    modifier = Modifier.size(24.dp)
                                                )
                                            }
                                        }
                                    }
                                ) {
                                    Box(modifier = Modifier.sdmSwipeTilt(swipeState)) {
                                        VisualTabPreviewCard(
                                            tab = tab,
                                            isActive = isActive,
                                            isDragged = isDragged,
                                            shadowElevation = 0.dp,
                                            thumbnail = thumbnail,
                                            favicon = favicon,
                                            onSelect = {
                                                if (!isAnyDragActive) {
                                                    onSelectTab(tab.tabId)
                                                }
                                            },
                                            onClose = {
                                                if (!isAnyDragActive) {
                                                    onCloseTab(tab.tabId)
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        }

                        if (totalBlockedAds > 0) {
                            item(
                                key = ADBLOCK_STATUS_PILL_KEY,
                                contentType = ADBLOCK_STATUS_PILL_KEY,
                                span = { GridItemSpan(maxLineSpan) }
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                                        border = SdmTheme.cardBorder
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(
                                                horizontal = 12.dp,
                                                vertical = 6.dp
                                            ),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Shield,
                                                contentDescription = null,
                                                modifier = Modifier.size(14.dp),
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                            Text(
                                                text = stringResource(
                                                    R.string.browser_tabs_ads_blocked,
                                                    totalBlockedAds
                                                ),
                                                style = MaterialTheme.typography.labelSmall.tabular(),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 4. Floating Bottom Action Dock (Left Capsule: Search + More | Right Detached Circular '+')
            TabSwitcherBottomDock(
                showingPrivateTabs = showingPrivateTabs,
                isSearchOpen = isSearchOpen,
                canCreateNewTab = tabs.size < BrowserViewModel.MAX_TABS,
                hasTabsInCurrentSegment = segmentTabs.isNotEmpty(),
                canReopenClosedTab = !showingPrivateTabs && canUndoCloseTab,
                isOverflowMenuExpanded = isOverflowMenuExpanded,
                onToggleSearch = {
                    if (isSearchOpen) {
                        isSearchOpen = false
                        searchQuery = ""
                    } else {
                        isSearchOpen = true
                    }
                },
                onOverflowMenuChange = { isOverflowMenuExpanded = it },
                onCreateTabInCurrentSegment = { onCreateNewTab(showingPrivateTabs) },
                onCreateTabInOppositeSegment = {
                    isOverflowMenuExpanded = false
                    onCreateNewTab(!showingPrivateTabs)
                },
                onReopenLastClosedTab = {
                    isOverflowMenuExpanded = false
                    onReopenLastClosedTab()
                },
                onCloseAllInCurrentSegment = {
                    isOverflowMenuExpanded = false
                    onCloseAllTabsInSegment(showingPrivateTabs)
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(
                        start = SwitcherDockHorizontalPadding,
                        end = SwitcherDockHorizontalPadding,
                        bottom = SwitcherDockBottomPadding
                    )
            )
        }
    }
}

@Composable
private fun TabSwitcherTopBar(
    normalCount: Int,
    privateCount: Int,
    showingPrivateTabs: Boolean,
    onSelectSegment: (isPrivate: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val privateAccent = SdmTheme.colors.privateAccent
    val normalSegmentCd = stringResource(R.string.browser_tabs_segment_normal, normalCount)
    val privateSegmentCd = stringResource(R.string.browser_tabs_segment_private, privateCount)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = onDismiss,
            modifier = Modifier.size(48.dp)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = stringResource(R.string.cd_browser_tabs_back),
                tint = MaterialTheme.colorScheme.onBackground
            )
        }

        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = SdmTheme.cardBorder,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
                modifier = Modifier.height(44.dp)
            ) {
                val activeSegmentPillColor = if (showingPrivateTabs) {
                    SdmTheme.colors.privateContainer
                } else {
                    MaterialTheme.colorScheme.primaryContainer
                }
                val activeSegmentPillBorder = if (showingPrivateTabs) {
                    BorderStroke(1.dp, privateAccent.copy(alpha = 0.30f))
                } else {
                    null
                }

                SdmMeasuredGlidingPillRow(
                    itemCount = 2,
                    selectedIndex = if (showingPrivateTabs) 1 else 0,
                    pillColor = activeSegmentPillColor,
                    pillBorder = activeSegmentPillBorder,
                    contentPadding = 4.dp,
                    itemSpacing = 4.dp,
                    pillShape = CircleShape
                ) { registerSlotModifier ->
                    val normalSelected = !showingPrivateTabs
                    val normalTint by animateColorAsState(
                        targetValue = if (normalSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        animationSpec = SdmMotionDefaults.smoothSpring(),
                        label = "normalSegmentTint"
                    )

                    // Normal tabs segment: [N] badge icon
                    Box(
                        modifier = registerSlotModifier(0)
                            .fillMaxHeight()
                            .widthIn(min = 64.dp)
                            .clip(CircleShape)
                            .clickable { onSelectSegment(false) }
                            .semantics {
                                role = Role.Tab
                                selected = normalSelected
                                contentDescription = normalSegmentCd
                            }
                            .testTag(BROWSER_TAB_SWITCHER_SEGMENT_NORMAL_TEST_TAG)
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            modifier = Modifier.size(22.dp),
                            shape = RoundedCornerShape(6.dp),
                            color = Color.Transparent,
                            border = BorderStroke(1.6.dp, normalTint)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = if (normalCount > 99) "99" else normalCount.toString(),
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    fontWeight = FontWeight.Bold,
                                    color = normalTint,
                                    fontSize = 11.sp
                                )
                            }
                        }
                    }

                    val privateTint by animateColorAsState(
                        targetValue = if (showingPrivateTabs) {
                            privateAccent
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        animationSpec = SdmMotionDefaults.smoothSpring(),
                        label = "privateSegmentTint"
                    )

                    // Private tabs segment: purple eye/mask icon + count when > 0
                    Row(
                        modifier = registerSlotModifier(1)
                            .fillMaxHeight()
                            .widthIn(min = 64.dp)
                            .clip(CircleShape)
                            .clickable { onSelectSegment(true) }
                            .semantics {
                                role = Role.Tab
                                selected = showingPrivateTabs
                                contentDescription = privateSegmentCd
                            }
                            .testTag(BROWSER_TAB_SWITCHER_SEGMENT_PRIVATE_TEST_TAG)
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.VisibilityOff,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = privateTint
                        )
                        if (privateCount > 0) {
                            Text(
                                text = if (privateCount > 99) "99" else privateCount.toString(),
                                style = MaterialTheme.typography.labelMedium.tabular(),
                                fontWeight = FontWeight.Bold,
                                color = privateTint
                            )
                        }
                    }
                }
            }
        }

        // Right spacer balances the left back button so the segmented capsule stays dead-center
        Spacer(modifier = Modifier.size(48.dp))
    }
}

@Composable
private fun TabSwitcherSearchBar(
    query: String,
    accentColor: Color,
    onQueryChange: (String) -> Unit,
    onClearOrClose: () -> Unit
) {
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val pillBorderColor by animateColorAsState(
        targetValue = if (query.isNotEmpty()) {
            accentColor.copy(alpha = 0.55f)
        } else {
            accentColor.copy(alpha = 0.28f)
        },
        animationSpec = SdmMotionDefaults.smoothSpring(),
        label = "tab_switcher_search_border"
    )

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 10.dp)
            .height(46.dp)
            .testTag(BROWSER_TAB_SWITCHER_SEARCH_BAR_TEST_TAG),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, pillBorderColor)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = 14.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.CenterStart
            ) {
                if (query.isEmpty()) {
                    Text(
                        text = stringResource(R.string.browser_tabs_search_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = MaterialTheme.colorScheme.onSurface
                    ),
                    cursorBrush = SolidColor(accentColor),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(
                        onSearch = { focusManager.clearFocus() }
                    )
                )
            }

            IconButton(
                onClick = onClearOrClose,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.cd_browser_tabs_clear_search),
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun VisualTabPreviewCard(
    tab: BrowserTabState,
    isActive: Boolean,
    thumbnail: Bitmap?,
    favicon: Bitmap?,
    onSelect: () -> Unit,
    onClose: () -> Unit,
    isDragged: Boolean = false,
    shadowElevation: Dp = 0.dp
) {
    val accentColor = if (tab.isPrivate) {
        SdmTheme.colors.privateAccent
    } else {
        MaterialTheme.colorScheme.primary
    }
    val cardBorder = if (isActive || isDragged) {
        BorderStroke(2.dp, accentColor)
    } else {
        SdmTheme.cardBorder
    }
    val host = remember(tab.url) {
        AdBlocker.extractHost(tab.url)?.removePrefix("www.")
    }
    val displayTitle = when {
        tab.isNewTabPage && tab.isPrivate -> stringResource(R.string.browser_private_new_tab_title)
        tab.isNewTabPage -> stringResource(R.string.browser_menu_new_tab)
        tab.title.isNotBlank() -> tab.title
        !host.isNullOrBlank() -> host
        else -> tab.url.ifBlank { stringResource(R.string.browser_menu_new_tab) }
    }
    val closeTabCd = stringResource(R.string.cd_close_tab)

    Surface(
        onClick = onSelect,
        modifier = Modifier
            .fillMaxWidth()
            .testTag(browserTabCardTestTag(tab.tabId)),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = cardBorder,
        tonalElevation = 0.dp,
        shadowElevation = shadowElevation
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Card Header (40.dp): Favicon + 1-line title + 'Ã—' close button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .padding(start = 10.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                val safeFavicon = favicon?.takeUnless { it.isRecycled }
                if (safeFavicon != null && !tab.isNewTabPage) {
                    Image(
                        bitmap = safeFavicon.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(18.dp)
                            .clip(RoundedCornerShape(4.dp))
                    )
                } else {
                    Icon(
                        imageVector = when {
                            tab.isPrivate -> Icons.Rounded.VisibilityOff
                            tab.isNewTabPage -> Icons.Rounded.Home
                            else -> Icons.Rounded.Public
                        },
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = if (tab.isPrivate || isActive) {
                            accentColor
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }

                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = 13.sp,
                        lineHeight = 16.sp
                    ),
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onClose)
                        .semantics {
                            role = Role.Button
                            contentDescription = closeTabCd
                        }
                        .testTag(browserTabCloseTestTag(tab.tabId)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Card Preview Area (aspectRatio 0.78f, inner 12.dp clipping)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 4.dp, end = 4.dp, bottom = 4.dp)
                    .aspectRatio(0.78f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow),
                contentAlignment = Alignment.Center
            ) {
                val safeThumb = thumbnail?.takeUnless { it.isRecycled }
                if (safeThumb != null && !tab.isNewTabPage && !tab.isRendererCrashed && tab.pageError == null) {
                    Image(
                        bitmap = safeThumb.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        alignment = Alignment.TopCenter,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    TabPreviewPlaceholder(
                        tab = tab,
                        host = host,
                        accentColor = accentColor
                    )
                }

                if (tab.detectedLinks.isNotEmpty() && !tab.isNewTabPage) {
                    Surface(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp),
                        shape = RoundedCornerShape(8.dp),
                        color = Color.Black.copy(alpha = 0.72f),
                        border = BorderStroke(
                            1.dp,
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
                        )
                    ) {
                        Text(
                            text = stringResource(
                                R.string.browser_tabs_media_count,
                                tab.detectedLinks.size
                            ),
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TabPreviewPlaceholder(
    tab: BrowserTabState,
    host: String?,
    accentColor: Color
) {
    val badgeBg = if (tab.isPrivate) {
        SdmTheme.colors.privateContainer.copy(alpha = 0.75f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val placeholderIcon = when {
        tab.isRendererCrashed || tab.pageError != null -> Icons.Rounded.WarningAmber
        tab.isPrivate -> Icons.Rounded.VisibilityOff
        tab.isNewTabPage -> Icons.Rounded.Public
        else -> Icons.Rounded.Public
    }
    val placeholderLabel = when {
        !tab.isNewTabPage && !host.isNullOrBlank() -> host
        tab.isPrivate -> stringResource(R.string.browser_private_new_tab_title)
        else -> stringResource(R.string.browser_brand_title)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(badgeBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = placeholderIcon,
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = if (tab.isRendererCrashed || tab.pageError != null) {
                    MaterialTheme.colorScheme.error
                } else {
                    accentColor
                }
            )
        }

        Text(
            text = placeholderLabel,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun TabSwitcherEmptyState(
    showingPrivateTabs: Boolean,
    activeSearchQuery: String?,
    modifier: Modifier = Modifier
) {
    val privateAccent = SdmTheme.colors.privateAccent

    Box(
        modifier = modifier.padding(horizontal = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(
                        if (activeSearchQuery != null) {
                            MaterialTheme.colorScheme.surfaceContainer
                        } else if (showingPrivateTabs) {
                            SdmTheme.colors.privateContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = when {
                        activeSearchQuery != null -> Icons.Rounded.SearchOff
                        showingPrivateTabs -> Icons.Rounded.VisibilityOff
                        else -> Icons.Rounded.Public
                    },
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = when {
                        activeSearchQuery != null -> MaterialTheme.colorScheme.onSurfaceVariant
                        showingPrivateTabs -> privateAccent
                        else -> MaterialTheme.colorScheme.primary
                    }
                )
            }

            Text(
                text = when {
                    activeSearchQuery != null -> stringResource(R.string.browser_tabs_search_empty_title)
                    showingPrivateTabs -> stringResource(R.string.browser_no_private_tabs)
                    else -> stringResource(R.string.browser_no_normal_tabs)
                },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center
            )

            Text(
                text = when {
                    activeSearchQuery != null ->
                        stringResource(R.string.browser_tabs_search_empty_subtitle, activeSearchQuery)
                    showingPrivateTabs -> stringResource(R.string.browser_tabs_private_empty_subtitle)
                    else -> stringResource(R.string.browser_tabs_normal_empty_subtitle)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun TabSwitcherBottomDock(
    showingPrivateTabs: Boolean,
    isSearchOpen: Boolean,
    canCreateNewTab: Boolean,
    hasTabsInCurrentSegment: Boolean,
    canReopenClosedTab: Boolean,
    isOverflowMenuExpanded: Boolean,
    onToggleSearch: () -> Unit,
    onOverflowMenuChange: (Boolean) -> Unit,
    onCreateTabInCurrentSegment: () -> Unit,
    onCreateTabInOppositeSegment: () -> Unit,
    onReopenLastClosedTab: () -> Unit,
    onCloseAllInCurrentSegment: () -> Unit,
    modifier: Modifier = Modifier
) {
    val privateAccent = SdmTheme.colors.privateAccent
    val fabContainerColor = if (showingPrivateTabs) {
        privateAccent
    } else {
        MaterialTheme.colorScheme.primary
    }
    val fabContentColor = if (showingPrivateTabs) {
        if (privateAccent.luminance() > 0.30f) Color(0xFF1E0938) else Color.White
    } else {
        MaterialTheme.colorScheme.onPrimary
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        Row(
            modifier = Modifier
                .widthIn(max = SwitcherDockMaxRowWidth)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Left Floating Capsule: Search Tabs + Overflow Menu (â‹®)
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = SdmTheme.cardBorder,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
                modifier = Modifier.height(SwitcherDockHeight)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    val searchBtnBg by animateColorAsState(
                        targetValue = if (isSearchOpen) {
                            (if (showingPrivateTabs) privateAccent else MaterialTheme.colorScheme.primary)
                                .copy(alpha = 0.16f)
                        } else {
                            Color.Transparent
                        },
                        animationSpec = SdmMotionDefaults.smoothSpring(),
                        label = "tab_switcher_search_btn_bg"
                    )
                    val searchBtnTint by animateColorAsState(
                        targetValue = if (isSearchOpen) {
                            if (showingPrivateTabs) privateAccent else MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurface
                        },
                        animationSpec = SdmMotionDefaults.smoothSpring(),
                        label = "tab_switcher_search_btn_tint"
                    )
                    IconButton(
                        onClick = onToggleSearch,
                        modifier = Modifier
                            .size(48.dp)
                            .padding(4.dp)
                            .clip(CircleShape)
                            .background(searchBtnBg)
                            .testTag(BROWSER_TAB_SWITCHER_SEARCH_BUTTON_TEST_TAG)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = stringResource(R.string.cd_browser_tabs_search),
                            tint = searchBtnTint
                        )
                    }

                    Box {
                        IconButton(
                            onClick = { onOverflowMenuChange(true) },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag(BROWSER_TAB_SWITCHER_MORE_BUTTON_TEST_TAG)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = stringResource(R.string.cd_browser_more),
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        DropdownMenu(
                            expanded = isOverflowMenuExpanded,
                            onDismissRequest = { onOverflowMenuChange(false) }
                        ) {
                            SdmOriginMenuContent(transformOrigin = TransformOrigin(0f, 1f)) {
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (showingPrivateTabs) {
                                                stringResource(R.string.browser_tabs_new_normal)
                                            } else {
                                                stringResource(R.string.browser_tabs_new_private)
                                            }
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = if (showingPrivateTabs) {
                                                Icons.Rounded.Public
                                            } else {
                                                Icons.Rounded.VisibilityOff
                                            },
                                            contentDescription = null,
                                            tint = if (showingPrivateTabs) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                privateAccent
                                            }
                                        )
                                    },
                                    enabled = canCreateNewTab,
                                    onClick = onCreateTabInOppositeSegment
                                )

                                if (canReopenClosedTab) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(text = stringResource(R.string.browser_tabs_reopen_closed))
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Rounded.Restore,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        },
                                        onClick = onReopenLastClosedTab
                                    )
                                }

                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = stringResource(R.string.browser_tabs_close_all_tabs),
                                            color = if (hasTabsInCurrentSegment) {
                                                MaterialTheme.colorScheme.error
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            }
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Rounded.DeleteSweep,
                                            contentDescription = null,
                                            tint = if (hasTabsInCurrentSegment) {
                                                MaterialTheme.colorScheme.error
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            }
                                        )
                                    },
                                    enabled = hasTabsInCurrentSegment,
                                    onClick = onCloseAllInCurrentSegment
                                )
                            }
                        }
                    }
                }
            }

            // Right Detached Circular '+' New Tab Button
            Surface(
                onClick = onCreateTabInCurrentSegment,
                enabled = canCreateNewTab,
                modifier = Modifier
                    .size(SwitcherDockHeight)
                    .semantics { role = Role.Button }
                    .testTag(BROWSER_TAB_SWITCHER_NEW_TAB_BUTTON_TEST_TAG),
                shape = CircleShape,
                color = if (canCreateNewTab) {
                    fabContainerColor
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                },
                contentColor = if (canCreateNewTab) {
                    fabContentColor
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                tonalElevation = 0.dp,
                shadowElevation = 0.dp
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = if (showingPrivateTabs) {
                            stringResource(R.string.cd_browser_tabs_new_private_tab)
                        } else {
                            stringResource(R.string.cd_browser_tabs_new_tab)
                        },
                        tint = if (canCreateNewTab) {
                            fabContentColor
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(26.dp)
                    )
                }
            }
        }
    }
}
