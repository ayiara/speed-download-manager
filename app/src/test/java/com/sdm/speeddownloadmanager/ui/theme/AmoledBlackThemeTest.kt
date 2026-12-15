package com.sdm.speeddownloadmanager.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class AmoledBlackThemeTest {

    @Test
    fun darkThemeWithAmoledBlack_appliesPureBlackSurfacesAndPreservesAccents() {
        val standardDark = resolveSdmColorScheme(
            darkTheme = true,
            amoledBlack = false
        )
        val amoledDark = resolveSdmColorScheme(
            darkTheme = true,
            amoledBlack = true
        )

        // Pure black OLED base surfaces
        assertEquals(Color.Black, amoledDark.background)
        assertEquals(Color.Black, amoledDark.surface)
        assertEquals(Color.Black, amoledDark.surfaceDim)
        assertEquals(Color.Black, amoledDark.surfaceContainerLowest)

        // Crisp OLED tonal hierarchy
        assertEquals(Color(0xFF0A0A0A), amoledDark.surfaceContainerLow)
        assertEquals(Color(0xFF111111), amoledDark.surfaceContainer)
        assertEquals(Color(0xFF181818), amoledDark.surfaceContainerHigh)
        assertEquals(Color(0xFF222222), amoledDark.surfaceContainerHighest)
        assertEquals(Color(0xFF161616), amoledDark.surfaceVariant)
        assertEquals(Color(0xFF262626), amoledDark.outlineVariant)

        // Standard dark theme remains unaffected when amoledBlack = false
        assertEquals(DarkBackground, standardDark.background)
        assertEquals(DarkSurface, standardDark.surface)
        assertNotEquals(Color.Black, standardDark.background)

        // Accent and content colors are preserved identically
        assertEquals(standardDark.primary, amoledDark.primary)
        assertEquals(standardDark.onPrimary, amoledDark.onPrimary)
        assertEquals(standardDark.primaryContainer, amoledDark.primaryContainer)
        assertEquals(standardDark.secondary, amoledDark.secondary)
        assertEquals(standardDark.onSecondary, amoledDark.onSecondary)
        assertEquals(standardDark.tertiary, amoledDark.tertiary)
        assertEquals(standardDark.error, amoledDark.error)
        assertEquals(standardDark.onBackground, amoledDark.onBackground)
        assertEquals(standardDark.onSurface, amoledDark.onSurface)
    }

    @Test
    fun dynamicDarkThemeWithAmoledBlack_appliesPureBlackOnTopOfWallpaperAccents() {
        val simulatedDynamicDark = darkColorScheme(
            primary = Color(0xFFFFB74D),
            onPrimary = Color(0xFF3E2723),
            primaryContainer = Color(0xFF5D4037),
            secondary = Color(0xFF81C784),
            tertiary = Color(0xFF64B5F6),
            background = Color(0xFF141218),
            surface = Color(0xFF141218)
        )

        val resolved = resolveSdmColorScheme(
            darkTheme = true,
            amoledBlack = true,
            dynamicDarkColorSchemeProvider = { simulatedDynamicDark }
        )

        assertEquals(Color.Black, resolved.background)
        assertEquals(Color.Black, resolved.surface)
        assertEquals(Color.Black, resolved.surfaceDim)
        assertEquals(Color(0xFF111111), resolved.surfaceContainer)

        // Dynamic wallpaper accent colors must remain intact
        assertEquals(simulatedDynamicDark.primary, resolved.primary)
        assertEquals(simulatedDynamicDark.onPrimary, resolved.onPrimary)
        assertEquals(simulatedDynamicDark.primaryContainer, resolved.primaryContainer)
        assertEquals(simulatedDynamicDark.secondary, resolved.secondary)
        assertEquals(simulatedDynamicDark.tertiary, resolved.tertiary)
    }

    @Test
    fun lightTheme_isNeverAlteredEvenWhenAmoledBlackIsEnabled() {
        val standardLight = resolveSdmColorScheme(
            darkTheme = false,
            amoledBlack = false
        )
        val lightWithAmoledFlag = resolveSdmColorScheme(
            darkTheme = false,
            amoledBlack = true
        )

        assertEquals(standardLight, lightWithAmoledFlag)
        assertEquals(LightBackground, lightWithAmoledFlag.background)
        assertEquals(LightSurface, lightWithAmoledFlag.surface)
        assertNotEquals(Color.Black, lightWithAmoledFlag.background)
        assertNotEquals(Color.Black, lightWithAmoledFlag.surface)
    }

    @Test
    fun dynamicLightTheme_isNeverAlteredEvenWhenAmoledBlackIsEnabled() {
        val simulatedDynamicLight = lightColorScheme(
            primary = Color(0xFF6750A4),
            secondary = Color(0xFF625B71),
            background = Color(0xFFFFFBFE),
            surface = Color(0xFFFFFBFE)
        )

        val resolved = resolveSdmColorScheme(
            darkTheme = false,
            amoledBlack = true,
            dynamicLightColorSchemeProvider = { simulatedDynamicLight }
        )

        assertEquals(simulatedDynamicLight, resolved)
        assertNotEquals(Color.Black, resolved.background)
        assertNotEquals(Color.Black, resolved.surface)
    }
}
