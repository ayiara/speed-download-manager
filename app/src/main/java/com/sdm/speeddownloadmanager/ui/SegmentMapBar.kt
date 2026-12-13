package com.sdm.speeddownloadmanager.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.ui.theme.tabular

/**
 * Modern IDM-style Visual Segment Map showing per-chunk / per-segment internal fill progress.
 * - Completed / downloaded portion fills in Electric Cyan (`primary`).
 * - Actively downloading blocks display a subtle pulsing leading-edge highlight.
 * - Remaining area renders in `surfaceContainerHighest`.
 * - Downsamples gracefully to [maxVisibleBlocks] so blocks remain crisp on narrow screens
 *   even when Dynamic Work Stealing spawns extra chunks.
 */
@Composable
fun SegmentMapBar(
    segmentProgresses: List<Float>,
    modifier: Modifier = Modifier,
    barHeight: Dp = 7.dp,
    cornerRadius: Dp = 3.dp,
    gapWidth: Dp = 2.dp,
    maxVisibleBlocks: Int = 20,
    isActive: Boolean = true
) {
    if (segmentProgresses.isEmpty()) return

    val displaySegments = remember(segmentProgresses, maxVisibleBlocks) {
        downsampleSegments(segmentProgresses, maxVisibleBlocks)
    }

    val hasActiveSegment = remember(displaySegments, isActive) {
        isActive && displaySegments.any { it > 0.001f && it < 0.999f }
    }

    // Only run infinite transition when active; defer reading .value to Canvas draw phase
    val pulseAlphaState: State<Float>? = if (hasActiveSegment) {
        val transition = rememberInfiniteTransition(label = "segment_pulse")
        transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 0.95f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "segment_pulse_alpha"
        )
    } else {
        null
    }

    val colorScheme = MaterialTheme.colorScheme
    val isDarkTheme = colorScheme.surface.luminance() < 0.5f
    val primaryColor = colorScheme.primary
    val onSurfaceColor = colorScheme.onSurface
    val activeEdgeColor = remember(primaryColor, onSurfaceColor, isDarkTheme) {
        if (isDarkTheme) {
            lerp(primaryColor, Color.White, 0.55f)
        } else {
            lerp(primaryColor, onSurfaceColor, 0.25f)
        }
    }
    val trackColor = colorScheme.surfaceContainerHighest

    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(barHeight)
    ) {
        val count = displaySegments.size
        if (count == 0 || size.width <= 0f || size.height <= 0f) return@Canvas

        val pulseAlpha = pulseAlphaState?.value ?: 0f
        val gapPx = gapWidth.toPx()
        val totalGapsPx = gapPx * (count - 1).coerceAtLeast(0)
        val cellWidth = ((size.width - totalGapsPx) / count).coerceAtLeast(1.5f)
        val radiusPx = cornerRadius.toPx().coerceAtMost(size.height * 0.5f)
        val corner = CornerRadius(radiusPx, radiusPx)

        for (i in 0 until count) {
            val left = i * (cellWidth + gapPx)
            val progress = displaySegments[i].coerceIn(0f, 1f)

            // Remaining track background
            drawRoundRect(
                color = trackColor,
                topLeft = Offset(left, 0f),
                size = Size(cellWidth, size.height),
                cornerRadius = corner
            )

            if (progress > 0.001f) {
                val filledWidth = (cellWidth * progress).coerceIn(2f.coerceAtMost(cellWidth), cellWidth)
                drawRoundRect(
                    color = primaryColor,
                    topLeft = Offset(left, 0f),
                    size = Size(filledWidth, size.height),
                    cornerRadius = corner
                )

                // Subtle active pulse tip on the leading edge of partially-filled active blocks
                if (isActive && progress < 0.999f && pulseAlpha > 0f) {
                    val tipWidth = (cellWidth * 0.24f).coerceIn(2.dp.toPx(), 6.dp.toPx())
                        .coerceAtMost(filledWidth)
                    val tipLeft = (left + filledWidth - tipWidth).coerceAtLeast(left)
                    drawRoundRect(
                        color = activeEdgeColor.copy(alpha = pulseAlpha),
                        topLeft = Offset(tipLeft, 0f),
                        size = Size(tipWidth, size.height),
                        cornerRadius = corner
                    )
                }
            }
        }
    }
}

/**
 * Detailed Visual Segment Map section for DownloadDetailSheet (16.dp bar height)
 * with active-thread count and Completed / Active / Remaining color legend.
 */
@Composable
fun DetailedSegmentMapCard(
    segmentProgresses: List<Float>,
    activeThreads: Int,
    modifier: Modifier = Modifier,
    isActive: Boolean = activeThreads > 0
) {
    if (segmentProgresses.isEmpty()) return

    val colorScheme = MaterialTheme.colorScheme
    val isDarkTheme = colorScheme.surface.luminance() < 0.5f
    val primaryColor = colorScheme.primary
    val onSurfaceColor = colorScheme.onSurface
    val activeLegendColor = remember(primaryColor, onSurfaceColor, isDarkTheme) {
        if (isDarkTheme) {
            lerp(primaryColor, Color.White, 0.45f)
        } else {
            lerp(primaryColor, onSurfaceColor, 0.25f)
        }
    }
    val remainingColor = colorScheme.surfaceContainerHighest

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
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = if (activeThreads > 0) {
                    stringResource(
                        R.string.segment_map_legend_active,
                        segmentProgresses.size,
                        activeThreads
                    )
                } else {
                    stringResource(R.string.segment_map_legend_blocks, segmentProgresses.size)
                },
                style = MaterialTheme.typography.labelSmall.tabular(),
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold
            )
        }

        SegmentMapBar(
            segmentProgresses = segmentProgresses,
            barHeight = 16.dp,
            cornerRadius = 4.dp,
            gapWidth = 2.dp,
            maxVisibleBlocks = 28,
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
                label = stringResource(R.string.segment_legend_active)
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
    label: String
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Box(
            modifier = Modifier
                .size(width = 10.dp, height = 7.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(color)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun downsampleSegments(
    segments: List<Float>,
    maxBlocks: Int
): List<Float> {
    val limit = maxBlocks.coerceAtLeast(1)
    if (segments.size <= limit) return segments

    val result = ArrayList<Float>(limit)
    val total = segments.size
    for (bucket in 0 until limit) {
        val start = (bucket * total) / limit
        val end = (((bucket + 1) * total) / limit).coerceAtLeast(start + 1).coerceAtMost(total)
        var sum = 0f
        for (i in start until end) {
            sum += segments[i].coerceIn(0f, 1f)
        }
        result.add(sum / (end - start))
    }
    return result
}
