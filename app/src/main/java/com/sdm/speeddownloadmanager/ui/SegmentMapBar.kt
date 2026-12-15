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
 * Resolves the canonical 1DM+-style per-thread progress blocks for a [DownloadItemUiModel],
 * guaranteeing identical N-block counts across both [DownloadListScreen] cards and
 * [DownloadDetailSheet].
 */
fun resolveDisplayThreadBlocks(item: DownloadItemUiModel): List<ThreadBlockProgress> {
    if (item.threadBlocks.isNotEmpty()) {
        return item.threadBlocks
    }
    if (item.chunkProgresses.isNotEmpty()) {
        val isDownloading = item.status == DownloadStatus.DOWNLOADING
        return item.chunkProgresses.mapIndexed { idx, raw ->
            val progress = raw.coerceIn(0f, 1f)
            val completed = progress >= 0.999f
            ThreadBlockProgress(
                index = idx,
                progress = progress,
                isActive = isDownloading && item.activeThreads > 0 && !completed,
                isCompleted = completed
            )
        }
    }
    if (item.status == DownloadStatus.MERGING &&
        (item.downloadType == DownloadType.HLS || item.downloadType == DownloadType.DASH)
    ) {
        val count = item.configuredThreads.coerceAtLeast(1)
            .let { if (item.totalSegments > 0) minOf(it, item.totalSegments) else it }
        return List(count) { idx ->
            ThreadBlockProgress(
                index = idx,
                progress = 1f,
                isActive = false,
                isCompleted = true
            )
        }
    }
    if (item.status == DownloadStatus.DOWNLOADING) {
        val isSegmentStream = item.downloadType == DownloadType.HLS || item.downloadType == DownloadType.DASH
        val targetCount = when {
            item.downloadType == DownloadType.REMOTE_ZIP_ENTRY -> 1
            isSegmentStream -> item.configuredThreads.coerceAtLeast(1)
                .let { if (item.totalSegments > 0) minOf(it, item.totalSegments) else it }
            item.supportsRange -> item.configuredThreads.coerceAtLeast(1)
            item.progressFraction != null -> 1
            else -> 0
        }
        if (targetCount > 0) {
            val baseProgress = if (targetCount == 1) (item.progressFraction ?: 0f) else 0f
            return List(targetCount) { idx ->
                ThreadBlockProgress(
                    index = idx,
                    progress = baseProgress,
                    isActive = item.activeThreads > 0 && baseProgress < 0.999f,
                    isCompleted = baseProgress >= 0.999f
                )
            }
        }
    }
    return emptyList()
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
                            val filledWidth = (size.width * clampedProgress).coerceIn(0f, size.width)
                            if (blockIsActive) {
                                val pulse = pulseState?.value ?: 0.5f
                                val leadingColor = lerp(primaryColor, activeAccentColor, 0.35f + 0.65f * pulse)
                                drawRect(
                                    brush = Brush.horizontalGradient(
                                        colors = listOf(primaryColor, leadingColor),
                                        startX = 0f,
                                        endX = filledWidth.coerceAtLeast(1f)
                                    ),
                                    topLeft = Offset.Zero,
                                    size = Size(filledWidth, size.height)
                                )
                            } else {
                                drawRect(
                                    color = primaryColor,
                                    topLeft = Offset.Zero,
                                    size = Size(filledWidth, size.height)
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

const val SEGMENT_MAP_BAR_TEST_TAG = "segment_map_bar"
const val THREAD_BLOCK_TEST_TAG_PREFIX = "thread_block_"
