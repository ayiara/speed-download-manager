package com.sdm.speeddownloadmanager.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SegmentedButtonColors
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

@Immutable
data class SdmExtendedColors(
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val success: Color,
    val successContainer: Color,
    val onSuccessContainer: Color,
    val segmentTrack: Color,
    val switchUncheckedTrack: Color,
    val switchUncheckedThumb: Color,
    val switchUncheckedBorder: Color,
    val hairlineBorder: Color,
    val subtleDivider: Color
)

private val DarkExtendedColors = SdmExtendedColors(
    warning = DarkWarning,
    warningContainer = DarkWarningContainer,
    onWarningContainer = DarkOnWarningContainer,
    success = DarkSuccess,
    successContainer = DarkSuccessContainer,
    onSuccessContainer = DarkOnSuccessContainer,
    segmentTrack = DarkSegmentTrack,
    switchUncheckedTrack = DarkSwitchUncheckedTrack,
    switchUncheckedThumb = DarkSwitchUncheckedThumb,
    switchUncheckedBorder = DarkSwitchUncheckedBorder,
    hairlineBorder = Color.White.copy(alpha = 0.11f),
    subtleDivider = Color.White.copy(alpha = 0.08f)
)

private val AmoledExtendedColors = DarkExtendedColors.copy(
    segmentTrack = AmoledSegmentTrack,
    switchUncheckedTrack = AmoledSwitchUncheckedTrack,
    switchUncheckedThumb = AmoledSwitchUncheckedThumb,
    switchUncheckedBorder = AmoledSwitchUncheckedBorder,
    hairlineBorder = Color.White.copy(alpha = 0.12f),
    subtleDivider = Color.White.copy(alpha = 0.09f)
)

private val LightExtendedColors = SdmExtendedColors(
    warning = LightWarning,
    warningContainer = LightWarningContainer,
    onWarningContainer = LightOnWarningContainer,
    success = LightSuccess,
    successContainer = LightSuccessContainer,
    onSuccessContainer = LightOnSuccessContainer,
    segmentTrack = LightSegmentTrack,
    switchUncheckedTrack = LightSwitchUncheckedTrack,
    switchUncheckedThumb = LightSwitchUncheckedThumb,
    switchUncheckedBorder = LightSwitchUncheckedBorder,
    hairlineBorder = LightOutlineVariant.copy(alpha = 0.85f),
    subtleDivider = LightOutlineVariant.copy(alpha = 0.65f)
)

val LocalSdmColors = staticCompositionLocalOf { LightExtendedColors }

object SdmTheme {
    val colors: SdmExtendedColors
        @Composable
        @ReadOnlyComposable
        get() = LocalSdmColors.current

    val cardBorder: BorderStroke
        @Composable
        get() = BorderStroke(
            width = 1.dp,
            color = colors.hairlineBorder
        )

    val dividerColor: Color
        @Composable
        @ReadOnlyComposable
        get() = colors.subtleDivider

    @Composable
    fun switchColors(): SwitchColors {
        val ext = colors
        return SwitchDefaults.colors(
            checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
            checkedTrackColor = MaterialTheme.colorScheme.primary,
            checkedBorderColor = MaterialTheme.colorScheme.primary,
            uncheckedThumbColor = ext.switchUncheckedThumb,
            uncheckedTrackColor = ext.switchUncheckedTrack,
            uncheckedBorderColor = ext.switchUncheckedBorder
        )
    }

    @Composable
    fun segmentedButtonColors(): SegmentedButtonColors = SegmentedButtonDefaults.colors(
        activeContainerColor = MaterialTheme.colorScheme.primaryContainer,
        activeContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        activeBorderColor = MaterialTheme.colorScheme.primary,
        inactiveContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        inactiveBorderColor = MaterialTheme.colorScheme.outline
    )

    @Composable
    fun outlinedTextFieldColors(): TextFieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = MaterialTheme.colorScheme.primary,
        unfocusedBorderColor = MaterialTheme.colorScheme.outline,
        focusedLabelColor = MaterialTheme.colorScheme.primary,
        unfocusedLabelColor = MaterialTheme.colorScheme.onSurfaceVariant,
        cursorColor = MaterialTheme.colorScheme.primary
    )
}

private val DarkColorScheme = darkColorScheme(
    primary = DarkPrimary,
    onPrimary = DarkOnPrimary,
    primaryContainer = DarkPrimaryContainer,
    onPrimaryContainer = DarkOnPrimaryContainer,
    secondary = DarkSecondary,
    onSecondary = DarkOnSecondary,
    secondaryContainer = DarkSecondaryContainer,
    onSecondaryContainer = DarkOnSecondaryContainer,
    tertiary = DarkTertiary,
    onTertiary = DarkOnTertiary,
    tertiaryContainer = DarkTertiaryContainer,
    onTertiaryContainer = DarkOnTertiaryContainer,
    background = DarkBackground,
    onBackground = DarkOnBackground,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceVariant,
    surfaceContainerLowest = DarkSurfaceContainerLowest,
    surfaceContainerLow = DarkSurfaceContainerLow,
    surfaceContainer = DarkSurfaceContainer,
    surfaceContainerHigh = DarkSurfaceContainerHigh,
    surfaceContainerHighest = DarkSurfaceContainerHighest,
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant,
    error = DarkError,
    onError = DarkOnError,
    errorContainer = DarkErrorContainer,
    onErrorContainer = DarkOnErrorContainer
)

private val LightColorScheme = lightColorScheme(
    primary = LightPrimary,
    onPrimary = LightOnPrimary,
    primaryContainer = LightPrimaryContainer,
    onPrimaryContainer = LightOnPrimaryContainer,
    secondary = LightSecondary,
    onSecondary = LightOnSecondary,
    secondaryContainer = LightSecondaryContainer,
    onSecondaryContainer = LightOnSecondaryContainer,
    tertiary = LightTertiary,
    onTertiary = LightOnTertiary,
    tertiaryContainer = LightTertiaryContainer,
    onTertiaryContainer = LightOnTertiaryContainer,
    background = LightBackground,
    onBackground = LightOnBackground,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
    surfaceContainerLowest = LightSurfaceContainerLowest,
    surfaceContainerLow = LightSurfaceContainerLow,
    surfaceContainer = LightSurfaceContainer,
    surfaceContainerHigh = LightSurfaceContainerHigh,
    surfaceContainerHighest = LightSurfaceContainerHighest,
    outline = LightOutline,
    outlineVariant = LightOutlineVariant,
    error = LightError,
    onError = LightOnError,
    errorContainer = LightErrorContainer,
    onErrorContainer = LightOnErrorContainer
)

internal fun ColorScheme.withAmoledBlackOverride(): ColorScheme = copy(
    background = AmoledBackground,
    surface = AmoledSurface,
    surfaceDim = AmoledSurfaceDim,
    surfaceContainerLowest = AmoledSurfaceContainerLowest,
    surfaceContainerLow = AmoledSurfaceContainerLow,
    surfaceContainer = AmoledSurfaceContainer,
    surfaceContainerHigh = AmoledSurfaceContainerHigh,
    surfaceContainerHighest = AmoledSurfaceContainerHighest,
    surfaceVariant = AmoledSurfaceVariant,
    outlineVariant = AmoledOutlineVariant
)

internal fun resolveSdmColorScheme(
    darkTheme: Boolean,
    amoledBlack: Boolean,
    dynamicDarkColorSchemeProvider: (() -> ColorScheme)? = null,
    dynamicLightColorSchemeProvider: (() -> ColorScheme)? = null
): ColorScheme {
    val baseScheme = when {
        darkTheme && dynamicDarkColorSchemeProvider != null -> dynamicDarkColorSchemeProvider()
        !darkTheme && dynamicLightColorSchemeProvider != null -> dynamicLightColorSchemeProvider()
        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }
    return if (darkTheme && amoledBlack) {
        baseScheme.withAmoledBlackOverride()
    } else {
        baseScheme
    }
}

@Composable
fun SpeedDownloadManagerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    amoledBlack: Boolean = false,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val useDynamic = dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val colorScheme = resolveSdmColorScheme(
        darkTheme = darkTheme,
        amoledBlack = amoledBlack,
        dynamicDarkColorSchemeProvider = if (useDynamic) {
            { dynamicDarkColorScheme(context) }
        } else {
            null
        },
        dynamicLightColorSchemeProvider = if (useDynamic) {
            { dynamicLightColorScheme(context) }
        } else {
            null
        }
    )

    val extendedColors = when {
        darkTheme && amoledBlack -> AmoledExtendedColors
        darkTheme -> DarkExtendedColors
        else -> LightExtendedColors
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !darkTheme
            controller.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    CompositionLocalProvider(LocalSdmColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content
        )
    }
}
