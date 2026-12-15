package com.sdm.speeddownloadmanager.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.ui.theme.tabular

/**
 * Reusable draw-object cache that retains Path native buffers (`rewind()`), Stroke,
 * and vertical gradient Brush across redraws and 500ms telemetry ticks.
 */
private class SparklineDrawCache {
    val linePath = Path()
    val fillPath = Path()

    private var cachedBrushColor: Color = Color.Unspecified
    private var cachedStartY: Float = Float.NaN
    private var cachedEndY: Float = Float.NaN
    private var cachedBrush: Brush? = null

    private var cachedStrokePx: Float = Float.NaN
    private var cachedStroke: Stroke? = null

    fun getOrCreateBrush(color: Color, startY: Float, endY: Float): Brush {
        val existing = cachedBrush
        if (existing != null &&
            cachedBrushColor == color &&
            cachedStartY == startY &&
            cachedEndY == endY
        ) {
            return existing
        }
        return Brush.verticalGradient(
            colors = listOf(
                color.copy(alpha = 0.35f),
                color.copy(alpha = 0.0f)
            ),
            startY = startY,
            endY = endY
        ).also {
            cachedBrush = it
            cachedBrushColor = color
            cachedStartY = startY
            cachedEndY = endY
        }
    }

    fun getOrCreateStroke(strokePx: Float): Stroke {
        val existing = cachedStroke
        if (existing != null && cachedStrokePx == strokePx) {
            return existing
        }
        return Stroke(
            width = strokePx,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round
        ).also {
            cachedStroke = it
            cachedStrokePx = strokePx
        }
    }
}

/**
 * Compact live speed sparkline for the Live Telemetry Strip (default 24.dp)
 * and active download cards (e.g., 52.dp x 16.dp).
 * Draws a smooth cubic curve with a soft gradient fill below the line using cached draw objects.
 */
@Composable
fun CompactSpeedSparkline(
    samplesBps: List<Long>,
    modifier: Modifier = Modifier,
    height: Dp = 24.dp,
    lineColor: Color = MaterialTheme.colorScheme.primary,
    strokeWidth: Dp = 1.75.dp,
    showLiveDot: Boolean = true
) {
    val baselineColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val cache = remember { SparklineDrawCache() }

    Spacer(
        modifier = modifier
            .height(height)
            .drawWithCache {
                val w = size.width
                val h = size.height
                if (w <= 0f || h <= 0f) {
                    return@drawWithCache onDrawBehind {}
                }

                val strokePx = strokeWidth.toPx()
                val topPad = strokePx * 1.4f
                val bottomPad = strokePx
                val usableHeight = (h - topPad - bottomPad).coerceAtLeast(1f)
                val baselineY = h - bottomPad

                if (samplesBps.size < 2) {
                    val flatWidth = (strokePx * 0.7f).coerceAtLeast(1f)
                    return@drawWithCache onDrawBehind {
                        drawLine(
                            color = baselineColor,
                            start = Offset(0f, baselineY),
                            end = Offset(w, baselineY),
                            strokeWidth = flatWidth,
                            cap = StrokeCap.Round
                        )
                    }
                }

                val maxRaw = samplesBps.maxOrNull()?.coerceAtLeast(0L) ?: 0L
                if (maxRaw <= 0L) {
                    val idleColor = lineColor.copy(alpha = 0.35f)
                    return@drawWithCache onDrawBehind {
                        drawLine(
                            color = idleColor,
                            start = Offset(0f, baselineY),
                            end = Offset(w, baselineY),
                            strokeWidth = strokePx,
                            cap = StrokeCap.Round
                        )
                    }
                }

                // Add subtle headroom so peaks stay crisp and unclipped
                val ceiling = (maxRaw * 1.12f).coerceAtLeast(1024f)
                val count = samplesBps.size
                val stepX = w / (count - 1).coerceAtLeast(1)

                val linePath = cache.linePath
                val fillPath = cache.fillPath
                linePath.rewind()
                fillPath.rewind()

                var prevX = 0f
                var prevY = baselineY - ((samplesBps[0].coerceAtLeast(0L).toFloat() / ceiling) * usableHeight)
                linePath.moveTo(prevX, prevY)
                fillPath.moveTo(0f, h)
                fillPath.lineTo(prevX, prevY)

                for (i in 1 until count) {
                    val currX = i * stepX
                    val normalized = (samplesBps[i].coerceAtLeast(0L).toFloat() / ceiling).coerceIn(0f, 1f)
                    val currY = baselineY - (normalized * usableHeight)
                    val midX = (prevX + currX) * 0.5f

                    linePath.cubicTo(midX, prevY, midX, currY, currX, currY)
                    fillPath.cubicTo(midX, prevY, midX, currY, currX, currY)

                    prevX = currX
                    prevY = currY
                }

                fillPath.lineTo(prevX, h)
                fillPath.close()

                val fillBrush = cache.getOrCreateBrush(lineColor, topPad, h)
                val stroke = cache.getOrCreateStroke(strokePx)
                val drawLiveDot = showLiveDot && samplesBps.last() > 0L
                val dotCenter = Offset(prevX, prevY)
                val dotRadius = (strokePx * 1.25f).coerceIn(2f, 4.5f)
                val dotHaloColor = lineColor.copy(alpha = 0.28f)

                onDrawBehind {
                    drawPath(path = fillPath, brush = fillBrush)
                    drawPath(path = linePath, color = lineColor, style = stroke)

                    if (drawLiveDot) {
                        drawCircle(
                            color = dotHaloColor,
                            radius = dotRadius * 1.9f,
                            center = dotCenter
                        )
                        drawCircle(
                            color = lineColor,
                            radius = dotRadius,
                            center = dotCenter
                        )
                    }
                }
            }
    )
}

/**
 * Detailed live speed sparkline for DownloadDetailSheet (88.dp chart height)
 * with Current, Peak, Average, and optional ETA telemetry readouts in tabular numerals.
 */
@Composable
fun DetailedSpeedSparkline(
    samplesBps: List<Long>,
    currentSpeedBps: Long,
    etaSeconds: Long?,
    modifier: Modifier = Modifier,
    peakSpeedBps: Long = 0L,
    chartHeight: Dp = 88.dp
) {
    val lineColor = MaterialTheme.colorScheme.primary
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
    val baseGridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.22f)
    val cache = remember { SparklineDrawCache() }
    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f) }

    val stats = remember(samplesBps, currentSpeedBps, peakSpeedBps) {
        val nonZero = samplesBps.filter { it > 0L }
        val peak = maxOf(peakSpeedBps, samplesBps.maxOrNull() ?: 0L, currentSpeedBps)
        val avg = if (nonZero.isNotEmpty()) {
            nonZero.sum() / nonZero.size
        } else {
            currentSpeedBps
        }
        peak to avg
    }
    val (resolvedPeakBps, avgBps) = stats

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Key numeric telemetry header row (fixed-width columns + single-line tabular numerals to prevent relayout jitter)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TelemetryStatColumn(
                label = stringResource(R.string.sparkline_current),
                value = FormatUtils.formatSpeed(currentSpeedBps),
                valueColor = MaterialTheme.colorScheme.primary,
                emphasize = true,
                modifier = Modifier.weight(1.15f)
            )
            TelemetryStatColumn(
                label = stringResource(R.string.sparkline_peak),
                value = FormatUtils.formatSpeed(resolvedPeakBps),
                valueColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            TelemetryStatColumn(
                label = stringResource(R.string.sparkline_avg),
                value = FormatUtils.formatSpeed(avgBps),
                valueColor = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            TelemetryStatColumn(
                label = stringResource(R.string.sparkline_eta),
                value = FormatUtils.formatEta(etaSeconds, FormatUtils.currentLocale()),
                valueColor = MaterialTheme.colorScheme.onSurface,
                horizontalAlignment = Alignment.End,
                modifier = Modifier.weight(0.85f)
            )
        }

        // Smooth sparkline canvas inside a subtle chart well
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(chartHeight),
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.45f)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                Spacer(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawWithCache {
                            val w = size.width
                            val h = size.height
                            if (w <= 0f || h <= 0f) {
                                return@drawWithCache onDrawBehind {}
                            }

                            val strokePx = 2.25.dp.toPx()
                            val gridStrokePx = 1.dp.toPx()
                            val topPad = strokePx * 2f
                            val bottomPad = strokePx * 1.5f
                            val usableHeight = (h - topPad - bottomPad).coerceAtLeast(1f)
                            val baselineY = h - bottomPad
                            val midY = topPad + usableHeight * 0.5f

                            val maxRaw = if (samplesBps.size >= 2) {
                                samplesBps.maxOrNull()?.coerceAtLeast(0L) ?: 0L
                            } else {
                                0L
                            }

                            if (samplesBps.size < 2 || maxRaw <= 0L) {
                                return@drawWithCache onDrawBehind {
                                    drawLine(
                                        color = gridColor,
                                        start = Offset(0f, midY),
                                        end = Offset(w, midY),
                                        strokeWidth = gridStrokePx,
                                        pathEffect = dashEffect
                                    )
                                    drawLine(
                                        color = baseGridColor,
                                        start = Offset(0f, baselineY),
                                        end = Offset(w, baselineY),
                                        strokeWidth = gridStrokePx
                                    )
                                }
                            }

                            val ceiling = (maxRaw * 1.15f).coerceAtLeast(1024f)
                            val count = samplesBps.size
                            val stepX = w / (count - 1).coerceAtLeast(1)

                            val linePath = cache.linePath
                            val fillPath = cache.fillPath
                            linePath.rewind()
                            fillPath.rewind()

                            var prevX = 0f
                            var prevY = baselineY - ((samplesBps[0].coerceAtLeast(0L).toFloat() / ceiling) * usableHeight)
                            linePath.moveTo(prevX, prevY)
                            fillPath.moveTo(0f, baselineY)
                            fillPath.lineTo(prevX, prevY)

                            for (i in 1 until count) {
                                val currX = i * stepX
                                val normalized = (samplesBps[i].coerceAtLeast(0L).toFloat() / ceiling).coerceIn(0f, 1f)
                                val currY = baselineY - (normalized * usableHeight)
                                val midX = (prevX + currX) * 0.5f

                                linePath.cubicTo(midX, prevY, midX, currY, currX, currY)
                                fillPath.cubicTo(midX, prevY, midX, currY, currX, currY)

                                prevX = currX
                                prevY = currY
                            }

                            fillPath.lineTo(prevX, baselineY)
                            fillPath.close()

                            val fillBrush = cache.getOrCreateBrush(lineColor, topPad, baselineY)
                            val stroke = cache.getOrCreateStroke(strokePx)
                            val drawLiveDot = samplesBps.last() > 0L
                            val dotCenter = Offset(prevX, prevY)
                            val dotRadius = 3.5.dp.toPx()
                            val dotHaloColor = lineColor.copy(alpha = 0.25f)

                            onDrawBehind {
                                drawLine(
                                    color = gridColor,
                                    start = Offset(0f, midY),
                                    end = Offset(w, midY),
                                    strokeWidth = gridStrokePx,
                                    pathEffect = dashEffect
                                )
                                drawLine(
                                    color = baseGridColor,
                                    start = Offset(0f, baselineY),
                                    end = Offset(w, baselineY),
                                    strokeWidth = gridStrokePx
                                )
                                drawPath(path = fillPath, brush = fillBrush)
                                drawPath(path = linePath, color = lineColor, style = stroke)

                                if (drawLiveDot) {
                                    drawCircle(
                                        color = dotHaloColor,
                                        radius = dotRadius * 2f,
                                        center = dotCenter
                                    )
                                    drawCircle(
                                        color = lineColor,
                                        radius = dotRadius,
                                        center = dotCenter
                                    )
                                }
                            }
                        }
                )

                if (samplesBps.size < 2) {
                    Text(
                        text = stringResource(R.string.sparkline_collecting),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
            }
        }
    }
}

@Composable
private fun TelemetryStatColumn(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier,
    emphasize: Boolean = false,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start
) {
    Column(
        modifier = modifier,
        horizontalAlignment = horizontalAlignment,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = value,
            style = if (emphasize) {
                MaterialTheme.typography.titleSmall.tabular()
            } else {
                MaterialTheme.typography.labelLarge.tabular()
            },
            fontWeight = if (emphasize) FontWeight.Bold else FontWeight.SemiBold,
            color = valueColor,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}
