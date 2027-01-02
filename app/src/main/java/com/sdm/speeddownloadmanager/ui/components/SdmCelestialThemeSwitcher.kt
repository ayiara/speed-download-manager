package com.sdm.speeddownloadmanager.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.data.settings.AppThemeMode
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Maps a theme mode to its stop index on the celestial switcher (Light, System, Dark). */
fun themeModeToCelestialStop(mode: AppThemeMode): Int = when (mode) {
    AppThemeMode.LIGHT -> 0
    AppThemeMode.SYSTEM -> 1
    AppThemeMode.DARK -> 2
}

/** Maps a stop index back to a theme mode; indices are clamped to `0..2`. */
fun celestialStopToThemeMode(stopIndex: Int): AppThemeMode = when (stopIndex.coerceIn(0, 2)) {
    0 -> AppThemeMode.LIGHT
    1 -> AppThemeMode.SYSTEM
    else -> AppThemeMode.DARK
}

/** Snaps a drag fraction (`0f..1f`) to the nearest stop; NaN and out-of-range values are safe. */
fun snapCelestialFractionToStop(fraction: Float): Int {
    if (fraction.isNaN()) return 1
    return when {
        fraction < 0.25f -> 0
        fraction <= 0.75f -> 1
        else -> 2
    }
}

private val CelestialKnobSize = 44.dp
private val CelestialKnobInset = 4.dp
private val CelestialTrackHeight = 52.dp

@Composable
fun SdmCelestialThemeSwitcher(
    selectedMode: AppThemeMode,
    amoledBlack: Boolean,
    onSelectMode: (AppThemeMode) -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val selectedStop = themeModeToCelestialStop(selectedMode)
    var dragFraction by remember { mutableStateOf<Float?>(null) }

    val select: (Int) -> Unit = { stop ->
        if (stop != selectedStop) {
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
            onSelectMode(celestialStopToThemeMode(stop))
        }
    }

    val dragging = dragFraction != null
    val target = dragFraction ?: (selectedStop / 2f)
    val fraction by animateFloatAsState(
        targetValue = target,
        animationSpec = if (dragging) snap() else SdmMotionDefaults.crispSpring(),
        label = "celestialFraction"
    )
    val visualStop = snapCelestialFractionToStop(fraction)
    val knobColor by animateColorAsState(
        targetValue = when (visualStop) {
            0 -> Color(0xFFFFFFFF)
            1 -> Color(0xFF2B4C7E)
            else -> Color(0xFF1E293B)
        },
        animationSpec = SdmMotionDefaults.crispSpring(),
        label = "celestialKnob"
    )

    val skyTopStops = listOf(
        Color(0xFF38BDF8),
        Color(0xFF1E3A5F),
        if (amoledBlack) Color(0xFF000000) else Color(0xFF0B0F14)
    )
    val skyBottomStops = listOf(
        Color(0xFF7DD3FC),
        Color(0xFF38BDF8),
        if (amoledBlack) Color(0xFF111827) else Color(0xFF162238)
    )
    val skyTop = lerpStops(skyTopStops, fraction)
    val skyBottom = lerpStops(skyBottomStops, fraction)
    val borderColor = MaterialTheme.colorScheme.outlineVariant

    Column(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 320.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(CelestialTrackHeight)
                .clip(CircleShape)
                .border(BorderStroke(1.dp, borderColor), CircleShape)
        ) {
            val density = androidx.compose.ui.platform.LocalDensity.current
            val widthPx = with(density) { maxWidth.toPx() }
            val knobPx = with(density) { CelestialKnobSize.toPx() }
            val insetPx = with(density) { CelestialKnobInset.toPx() }
            val travelPx = (widthPx - knobPx - insetPx * 2f).coerceAtLeast(1f)
            val fractionAt: (Float) -> Float = { x ->
                ((x - insetPx - knobPx / 2f) / travelPx).coerceIn(0f, 1f)
            }

            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(widthPx, selectedStop) {
                        detectTapGestures { offset ->
                            val stop = (offset.x / size.width * 3f).toInt().coerceIn(0, 2)
                            select(stop)
                        }
                    }
                    .pointerInput(widthPx, selectedStop) {
                        detectHorizontalDragGestures(
                            onDragStart = { offset -> dragFraction = fractionAt(offset.x) },
                            onDragEnd = {
                                val f = dragFraction
                                dragFraction = null
                                if (f != null) select(snapCelestialFractionToStop(f))
                            },
                            onDragCancel = { dragFraction = null },
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                dragFraction = fractionAt(change.position.x)
                            }
                        )
                    }
            ) {
                drawSky(skyTop, skyBottom, fraction)
            }

            Canvas(
                modifier = Modifier
                    .size(CelestialKnobSize)
                    .offset {
                        IntOffset((insetPx + travelPx * fraction).roundToInt(), 4.dp.roundToPx())
                    }
            ) {
                drawCircle(color = knobColor)
                drawKnobIcon(fraction)
            }
        }

        Row(modifier = Modifier.fillMaxWidth()) {
            listOf(
                R.string.theme_light to 0,
                R.string.theme_system to 1,
                R.string.theme_dark to 2
            ).forEach { (labelRes, stop) ->
                val active = stop == selectedStop
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .selectable(
                            selected = active,
                            role = Role.RadioButton,
                            onClick = { select(stop) }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(labelRes),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                        color = if (active) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        textAlign = TextAlign.Center,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

private fun lerpStops(stops: List<Color>, fraction: Float): Color {
    val f = fraction.coerceIn(0f, 1f) * (stops.size - 1)
    val i = f.toInt().coerceAtMost(stops.size - 2)
    return lerp(stops[i], stops[i + 1], f - i)
}

private fun DrawScope.drawSky(top: Color, bottom: Color, fraction: Float) {
    drawRect(brush = Brush.verticalGradient(listOf(top, bottom)))

    // Soft clouds (fade out toward night).
    val cloudAlpha = (1f - fraction * 2f).coerceIn(0f, 1f) * 0.35f
    if (cloudAlpha > 0f) {
        val c = Color.White.copy(alpha = cloudAlpha)
        val y = size.height * 0.62f
        drawCircle(c, size.height * 0.16f, Offset(size.width * 0.62f, y))
        drawCircle(c, size.height * 0.22f, Offset(size.width * 0.70f, y - size.height * 0.05f))
        drawCircle(c, size.height * 0.16f, Offset(size.width * 0.79f, y))
    }

    // Soft horizon line around the middle stop.
    val horizonAlpha = (1f - abs(fraction - 0.5f) * 4f).coerceIn(0f, 1f) * 0.45f
    if (horizonAlpha > 0f) {
        val y = size.height * 0.72f
        drawLine(
            color = Color.White.copy(alpha = horizonAlpha),
            start = Offset(size.width * 0.15f, y),
            end = Offset(size.width * 0.85f, y),
            strokeWidth = 1.5.dp.toPx()
        )
    }

    // Faint stars on the left side for night.
    val starAlpha = ((fraction - 0.5f) * 2f).coerceIn(0f, 1f) * 0.6f
    if (starAlpha > 0f) {
        val s = Color.White.copy(alpha = starAlpha)
        drawCircle(s, 1.6.dp.toPx(), Offset(size.width * 0.14f, size.height * 0.30f))
        drawCircle(s, 1.2.dp.toPx(), Offset(size.width * 0.24f, size.height * 0.68f))
        drawCircle(s, 1.4.dp.toPx(), Offset(size.width * 0.34f, size.height * 0.36f))
    }
}

private fun DrawScope.drawKnobIcon(fraction: Float) {
    val center = Offset(size.width / 2f, size.height / 2f)
    val r = size.minDimension * 0.22f
    val sunColor = Color(0xFFF59E0B)
    val moonColor = Color(0xFFE2E8F0)
    val sunAlpha = (1f - fraction * 4f).coerceIn(0f, 1f)
    val midAlpha = (1f - abs(fraction - 0.5f) * 4f).coerceIn(0f, 1f)
    val moonAlpha = ((fraction - 0.5f) * 4f).coerceIn(0f, 1f)

    if (sunAlpha > 0f) {
        drawCircle(sunColor.copy(alpha = sunAlpha), r, center)
        for (i in 0 until 8) {
            val a = i * (Math.PI / 4.0)
            val dx = cos(a).toFloat()
            val dy = sin(a).toFloat()
            drawLine(
                color = sunColor.copy(alpha = sunAlpha * 0.8f),
                start = Offset(center.x + dx * r * 1.5f, center.y + dy * r * 1.5f),
                end = Offset(center.x + dx * r * 1.9f, center.y + dy * r * 1.9f),
                strokeWidth = 1.6.dp.toPx()
            )
        }
    }

    if (midAlpha > 0f) {
        // Left half: sun, right half: moon (auto / horizon).
        clipRect(right = center.x) {
            drawCircle(sunColor.copy(alpha = midAlpha), r * 1.1f, center)
        }
        clipRect(left = center.x) {
            drawCircle(moonColor.copy(alpha = midAlpha), r * 1.1f, center)
        }
        drawLine(
            color = Color.White.copy(alpha = midAlpha * 0.9f),
            start = Offset(center.x - r * 1.6f, center.y + r * 1.25f),
            end = Offset(center.x + r * 1.6f, center.y + r * 1.25f),
            strokeWidth = 1.5.dp.toPx()
        )
        drawCircle(
            color = Color(0xFF2B4C7E).copy(alpha = midAlpha),
            radius = r * 1.1f,
            center = center,
            style = Stroke(width = 0.8.dp.toPx())
        )
    }

    if (moonAlpha > 0f) {
        // Crescent: moon disc with an offset bite in the knob color.
        drawCircle(moonColor.copy(alpha = moonAlpha), r * 1.15f, center)
        drawCircle(
            color = Color(0xFF1E293B),
            radius = r * 0.95f,
            center = Offset(center.x + r * 0.6f, center.y - r * 0.4f),
            alpha = moonAlpha
        )
        drawCircle(
            Color(0xFFFDE68A).copy(alpha = moonAlpha),
            1.5.dp.toPx(),
            Offset(center.x + r * 1.0f, center.y - r * 0.9f)
        )
    }
}
