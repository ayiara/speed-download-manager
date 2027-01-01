package com.sdm.speeddownloadmanager.ui

import android.content.Context
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.engine.DownloadStatus
import com.sdm.speeddownloadmanager.engine.DownloadType
import com.sdm.speeddownloadmanager.engine.ThreadBlockProgress
import com.sdm.speeddownloadmanager.ui.theme.tabular

/**
 * Formats the Segment Map metadata label accurately for both segmented streams (HLS / MPEG-DASH)
 * and multi-part HTTP downloads.
 */
object SegmentMapLabelFormatter {
    fun formatSummary(
        context: Context,
        downloadType: DownloadType,
        status: DownloadStatus,
        completedSegments: Int,
        totalSegments: Int,
        configuredThreads: Int,
        activeThreads: Int,
        supportsRange: Boolean,
        chunkCount: Int = 0
    ): String {
        val isSegmentStream = downloadType == DownloadType.HLS || downloadType == DownloadType.DASH
        if (isSegmentStream) {
            val safeTotal = totalSegments.coerceAtLeast(completedSegments).coerceAtLeast(0)
            val safeCompleted = completedSegments.coerceIn(0, safeTotal)
            return when {
                status == DownloadStatus.MERGING ->
                    context.getString(R.string.segment_map_hls_merging, safeCompleted, safeTotal)
                activeThreads > 0 ->
                    context.getString(R.string.segment_map_hls_active, safeCompleted, safeTotal, activeThreads)
                else ->
                    context.getString(R.string.segment_map_hls_idle, safeCompleted, safeTotal)
            }
        }

        val effectiveParts = when {
            downloadType == DownloadType.REMOTE_ZIP_ENTRY -> 1
            !supportsRange && chunkCount <= 1 -> 1
            else -> configuredThreads.coerceAtLeast(1)
        }
        return when {
            effectiveParts <= 1 ->
                context.getString(R.string.segment_map_single_part)
            activeThreads > 0 ->
                context.getString(R.string.segment_map_parts_active, effectiveParts, activeThreads)
            else ->
                context.getString(R.string.segment_map_parts_idle, effectiveParts)
        }
    }
}

/**
 * Number of 1DM+-style progress blocks the Segment Map should render for [item].
 *
 * Engines that report their own `threadBlocks`/`chunkProgresses` always win (see
 * [resolveDisplayThreadBlocks]); this only decides the block count for the derived fallback and
 * for distributing segment work across blocks.
 */
internal fun segmentBlockCount(item: DownloadItemUiModel): Int {
    if (item.threadBlocks.isNotEmpty()) return item.threadBlocks.size
    if (item.chunkProgresses.isNotEmpty()) return item.chunkProgresses.size
    val configured = item.configuredThreads.coerceAtLeast(1)
    return when {
        item.downloadType == DownloadType.REMOTE_ZIP_ENTRY -> 1
        item.hasSegmentMetadata -> configured.coerceAtMost(item.totalSegments)
        item.supportsRange || item.progressFraction != null -> configured
        else -> 0
    }
}

/** True when the task reports real segment counts (`totalSegments`/`completedSegments`). */
internal val DownloadItemUiModel.hasSegmentMetadata: Boolean
    get() = totalSegments > 0

/**
 * True when a block may still be transferring for this status.
 *
 * `PAUSED`/`QUEUED` keep their block structure (the blocks stay visible in the Segment Map) but the
 * bar is rendered with `isActive = false`, so nothing pulses while the task is stopped.
 */
internal fun isBlockActiveStatus(status: DownloadStatus): Boolean =
    status == DownloadStatus.DOWNLOADING

/**
 * How many leading blocks may be drawn as "actively transferring" for this snapshot.
 *
 * Derived blocks cannot know which exact thread owns which byte range, so the leading
 * `activeThreads` unfinished blocks are treated as in flight — matching the engine-reported map
 * where only the threads that actually have a connection show the active pulse.
 */
internal fun activeBlockBudget(item: DownloadItemUiModel): Int =
    if (isBlockActiveStatus(item.status)) item.activeThreads.coerceAtLeast(0) else 0

/**
 * Splits [total] segment indices across [blockCount] contiguous partitions, returning the size
 * (number of segments) of each block. Mirrors the partition math used by the HLS/DASH engines so
 * derived bars line up with engine-reported ones.
 */
internal fun partitionSegmentSizes(total: Int, blockCount: Int): List<Int> {
    if (total <= 0 || blockCount <= 0) return emptyList()
    val count = blockCount.coerceAtMost(total)
    return List(count) { p ->
        val start = (p * total) / count
        val endExclusive = (((p + 1) * total) / count).coerceAtLeast(start + 1)
        endExclusive - start
    }
}

/**
 * Resolves the canonical 1DM+-style per-thread progress blocks for a [DownloadItemUiModel],
 * guaranteeing identical N-block counts across both [DownloadListScreen] cards and
 * [DownloadDetailSheet].
 *
 * The Segment Map must never come back empty while the task is transferring: engines that publish
 * `threadBlocks`/`chunkProgresses` are used verbatim, and every other shape (paired streams, HLS,
 * DASH, multi-part HTTP, single stream) derives N blocks from the segment counters or from the
 * published byte progress instead of collapsing to `emptyList()` (which previously rendered a row
 * of blank pills / no bar at all).
 */
fun resolveDisplayThreadBlocks(item: DownloadItemUiModel): List<ThreadBlockProgress> {
    if (item.threadBlocks.isNotEmpty()) {
        return item.threadBlocks
    }
    if (item.chunkProgresses.isNotEmpty()) {
        val activeBudget = activeBlockBudget(item)
        return item.chunkProgresses.mapIndexed { idx, raw ->
            val progress = raw.coerceIn(0f, 1f)
            val completed = progress >= 0.999f
            ThreadBlockProgress(
                index = idx,
                progress = progress,
                isActive = !completed && idx < activeBudget,
                isCompleted = completed
            )
        }
    }

    if (item.status == DownloadStatus.COMPLETED) {
        val count = segmentBlockCount(item)
        if (count <= 0) return emptyList()
        return List(count) { idx ->
            ThreadBlockProgress(index = idx, progress = 1f, isActive = false, isCompleted = true)
        }
    }

    if (item.status == DownloadStatus.MERGING) {
        val count = segmentBlockCount(item)
        if (count <= 0) return emptyList()
        return List(count) { idx ->
            ThreadBlockProgress(index = idx, progress = 1f, isActive = false, isCompleted = true)
        }
    }

    val count = segmentBlockCount(item)
    if (count <= 0) return emptyList()

    // Segment-structured tasks: fill blocks from the real completed/total segment counters so the
    // map shows finished blocks, in-flight blocks, and pending blocks instead of an all-empty row.
    if (item.hasSegmentMetadata) {
        val total = item.totalSegments.coerceAtLeast(1)
        val completed = item.completedSegments.coerceIn(0, total)
        val activeBudget = activeBlockBudget(item)
        val sizes = partitionSegmentSizes(total, count)
        var consumed = 0
        var activeUsed = 0
        return sizes.mapIndexed { idx, size ->
            val blockCompleted = (completed - consumed).coerceIn(0, size)
            consumed += size
            val progress = (blockCompleted.toFloat() / size.toFloat()).coerceIn(0f, 1f)
            val done = blockCompleted >= size
            val isActiveBlock = !done && activeUsed < activeBudget
            if (isActiveBlock) activeUsed++
            ThreadBlockProgress(
                index = idx,
                progress = progress,
                isActive = isActiveBlock,
                isCompleted = done
            )
        }
    }

    // Byte-structured tasks (paired stream, HLS/DASH before the manifest is parsed, multi-part HTTP,
    // single stream): project the published byte fraction onto the same N blocks, left-to-right.
    val fraction = item.progressFraction
    val activeBudget = activeBlockBudget(item)
    if (fraction == null) {
        // Size still unknown: every block stays empty, the first `activeThreads` pulse.
        return List(count) { idx ->
            ThreadBlockProgress(
                index = idx,
                progress = 0f,
                isActive = idx < activeBudget,
                isCompleted = false
            )
        }
    }
    val coveredBlocks = fraction.coerceIn(0f, 1f) * count.toFloat()
    var activeUsed = 0
    return List(count) { idx ->
        val blockProgress = (coveredBlocks - idx).coerceIn(0f, 1f)
        val done = blockProgress >= 0.999f
        val isActiveBlock = !done && activeUsed < activeBudget
        if (isActiveBlock) activeUsed++
        ThreadBlockProgress(
            index = idx,
            progress = blockProgress,
            isActive = isActiveBlock,
            isCompleted = done
        )
    }
}

/**
 * 1DM+/IDM-style Per-Thread Progress Blocks.
 *
 * Renders exactly `threadBlocks.size` evenly spaced rounded pill tracks (e.g., 8 threads = 8 blocks,
 * 4 threads = 4 blocks, 1 thread = 1 block). Inside each clipped pill track, the filled region grows
 * cleanly left-to-right proportional to `block.progress` (`0f..1f`), eliminating any collapsed
 * vertical sliver or thin white-line artifacts on partially-filled blocks.
 */
@Composable
fun SegmentMapBar(
    threadBlocks: List<ThreadBlockProgress>,
    modifier: Modifier = Modifier,
    barHeight: Dp = 8.dp,
    cornerRadius: Dp = 4.dp,
    gapWidth: Dp = 4.dp,
    isActive: Boolean = true
) {
    if (threadBlocks.isEmpty()) return

    val hasActiveBlock = remember(threadBlocks, isActive) {
        isActive && threadBlocks.any { it.isActive && !it.isCompleted }
    }

    // Only run infinite transition while at least one block is actively transferring;
    // defer reading .value to drawBehind phase so recomposition never fires per animation frame.
    val pulseState: State<Float>? = if (hasActiveBlock) {
        val transition = rememberInfiniteTransition(label = "thread_block_pulse")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1000, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "thread_block_pulse_fraction"
        )
    } else {
        null
    }

    val colorScheme = MaterialTheme.colorScheme
    val isDarkTheme = colorScheme.surface.luminance() < 0.5f
    val primaryColor = colorScheme.primary
    val onPrimaryContainerColor = colorScheme.onPrimaryContainer
    val trackColor = colorScheme.surfaceContainerHighest
    val activeAccentColor = remember(primaryColor, onPrimaryContainerColor, isDarkTheme) {
        if (isDarkTheme) {
            lerp(primaryColor, Color.White, 0.28f)
        } else {
            lerp(primaryColor, onPrimaryContainerColor, 0.18f)
        }
    }
    val activeBorderColor = remember(primaryColor, isDarkTheme) {
        primaryColor.copy(alpha = if (isDarkTheme) 0.55f else 0.45f)
    }
    val pillShape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag(SEGMENT_MAP_BAR_TEST_TAG),
        horizontalArrangement = Arrangement.spacedBy(gapWidth),
        verticalAlignment = Alignment.CenterVertically
    ) {
        threadBlocks.forEach { block ->
            val blockIsActive = isActive && block.isActive && !block.isCompleted
            val clampedProgress = block.progress.coerceIn(0f, 1f)

            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(barHeight)
                    .clip(pillShape)
                    .then(
                        if (blockIsActive) {
                            Modifier.border(
                                width = 1.dp,
                                color = activeBorderColor,
                                shape = pillShape
                            )
                        } else {
                            Modifier
                        }
                    )
                    .drawBehind {
                        // Full muted pill track background
                        drawRect(color = trackColor)

                        if (clampedProgress > 0f) {
                            val filledWidth = computeVisibleBlockFillWidthPx(
                                totalWidthPx = size.width,
                                progress = clampedProgress,
                                minVisibleFillPx = MIN_VISIBLE_BLOCK_FILL_DP.toPx()
                            )
                            drawRect(
                                color = primaryColor,
                                topLeft = Offset.Zero,
                                size = Size(filledWidth, size.height)
                            )
                            if (blockIsActive) {
                                val pulse = pulseState?.value ?: 0.5f
                                val highlightAlpha = 0.22f + 0.48f * pulse
                                val tipWidth = (filledWidth * 0.45f).coerceAtLeast(
                                    minOf(filledWidth, size.height * 1.5f)
                                )
                                drawRect(
                                    color = activeAccentColor.copy(alpha = highlightAlpha),
                                    topLeft = Offset(filledWidth - tipWidth, 0f),
                                    size = Size(tipWidth, size.height)
                                )
                            }
                        }
                    }
                    .testTag("$THREAD_BLOCK_TEST_TAG_PREFIX${block.index}")
            )
        }
    }
}

/**
 * Detailed 1DM+-style Per-Thread Progress Block section for DownloadDetailSheet
 * with accurate segment/part metadata and Completed / Active / Remaining color legend.
 */
@Composable
fun DetailedSegmentMapCard(
    threadBlocks: List<ThreadBlockProgress>,
    activeThreads: Int,
    modifier: Modifier = Modifier,
    isActive: Boolean = activeThreads > 0,
    downloadType: DownloadType = DownloadType.DIRECT,
    status: DownloadStatus = DownloadStatus.DOWNLOADING,
    completedSegments: Int = 0,
    totalSegments: Int = 0,
    configuredThreads: Int = threadBlocks.size.coerceAtLeast(1),
    supportsRange: Boolean = configuredThreads > 1
) {
    if (threadBlocks.isEmpty()) return

    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    val isDarkTheme = colorScheme.surface.luminance() < 0.5f
    val primaryColor = colorScheme.primary
    val onPrimaryContainerColor = colorScheme.onPrimaryContainer
    val activeLegendColor = remember(primaryColor, onPrimaryContainerColor, isDarkTheme) {
        if (isDarkTheme) {
            lerp(primaryColor, Color.White, 0.28f)
        } else {
            lerp(primaryColor, onPrimaryContainerColor, 0.18f)
        }
    }
    val remainingColor = colorScheme.surfaceContainerHighest

    val summaryLabel = remember(
        context,
        downloadType,
        status,
        completedSegments,
        totalSegments,
        configuredThreads,
        activeThreads,
        supportsRange,
        threadBlocks.size
    ) {
        SegmentMapLabelFormatter.formatSummary(
            context = context,
            downloadType = downloadType,
            status = status,
            completedSegments = completedSegments,
            totalSegments = totalSegments,
            configuredThreads = configuredThreads,
            activeThreads = activeThreads,
            supportsRange = supportsRange,
            chunkCount = threadBlocks.size
        )
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.segment_map_title),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = summaryLabel,
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }

        SegmentMapBar(
            threadBlocks = threadBlocks,
            barHeight = 14.dp,
            cornerRadius = 5.dp,
            gapWidth = 4.dp,
            isActive = isActive
        )

        // Color Legend: Completed / Active / Remaining
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SegmentLegendItem(
                color = primaryColor,
                label = stringResource(R.string.segment_legend_completed)
            )
            SegmentLegendItem(
                color = activeLegendColor,
                label = stringResource(R.string.segment_legend_active),
                borderColor = primaryColor.copy(alpha = if (isDarkTheme) 0.55f else 0.45f)
            )
            SegmentLegendItem(
                color = remainingColor,
                label = stringResource(R.string.segment_legend_remaining)
            )
        }
    }
}

@Composable
private fun SegmentLegendItem(
    color: Color,
    label: String,
    borderColor: Color? = null
) {
    val shape = RoundedCornerShape(2.dp)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(width = 10.dp, height = 7.dp)
                .clip(shape)
                .background(color)
                .then(
                    if (borderColor != null) {
                        Modifier.border(width = 0.75.dp, color = borderColor, shape = shape)
                    } else {
                        Modifier
                    }
                )
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

internal val MIN_VISIBLE_BLOCK_FILL_DP: Dp = 3.5.dp

/**
 * Computes the horizontal fill width for a single Progress Map capsule block.
 * Ensures tiny non-zero progress (e.g. 1–3% on 1,000+ segment HLS/DASH streams)
 * renders with a subtle minimum fill ([minVisibleFillPx]) so activity is immediately visible.
 */
internal fun computeVisibleBlockFillWidthPx(
    totalWidthPx: Float,
    progress: Float,
    minVisibleFillPx: Float
): Float {
    if (totalWidthPx <= 0f) return 0f
    val clamped = progress.coerceIn(0f, 1f)
    if (clamped <= 0f) return 0f
    val rawWidth = totalWidthPx * clamped
    val floorPx = minVisibleFillPx.coerceIn(0f, totalWidthPx)
    return rawWidth.coerceAtLeast(floorPx).coerceAtMost(totalWidthPx)
}

const val SEGMENT_MAP_BAR_TEST_TAG = "segment_map_bar"
const val THREAD_BLOCK_TEST_TAG_PREFIX = "thread_block_"
