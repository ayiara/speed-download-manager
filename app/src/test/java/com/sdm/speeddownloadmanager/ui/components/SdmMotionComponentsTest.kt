package com.sdm.speeddownloadmanager.ui.components

import com.sdm.speeddownloadmanager.data.settings.AppThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SdmMotionComponentsTest {

    @Test
    fun motionSpringConstants_stayWithinCrispFlagshipRange() {
        val dampings = listOf(
            SdmMotionDefaults.DAMPING_CRISP,
            SdmMotionDefaults.DAMPING_GLIDE_LEADING,
            SdmMotionDefaults.DAMPING_GLIDE_TRAILING,
            SdmMotionDefaults.DAMPING_SETTLE
        )
        for (damping in dampings) {
            assertTrue(
                "Expected damping $damping to be within 0.78f..0.85f",
                damping in 0.78f..0.85f
            )
        }
        assertEquals(520f, SdmMotionDefaults.pillLeadingSpring().stiffness, 0.001f)
        assertEquals(280f, SdmMotionDefaults.pillTrailingSpring().stiffness, 0.001f)
        assertEquals(220, SdmMotionDefaults.SKELETON_HANDOFF_ENTER_MS)
    }

    @Test
    fun glidingPillDirectionAndStiffness_forwardLeadsRightEdgeAndTrailsLeftEdge() {
        val dirByIndex = resolvePillGlideDirection(previousIndex = 0, targetIndex = 2)
        assertEquals(PillGlideDirection.FORWARD, dirByIndex)

        val slot0 = PillBoundsDp(leftDp = 0f, rightDp = 100f)
        val slot2 = PillBoundsDp(leftDp = 204f, rightDp = 304f)
        val dirByBounds = resolvePillGlideDirectionByBounds(slot0, slot2)
        assertEquals(PillGlideDirection.FORWARD, dirByBounds)

        val stiffness = resolvePillEdgeStiffnesses(dirByBounds)
        // Moving right: right edge is leading (520f), left edge is trailing (280f)
        assertEquals(520f, stiffness.rightStiffness, 0.001f)
        assertEquals(280f, stiffness.leftStiffness, 0.001f)
    }

    @Test
    fun glidingPillDirectionAndStiffness_backwardLeadsLeftEdgeAndTrailsRightEdge() {
        val dirByIndex = resolvePillGlideDirection(previousIndex = 2, targetIndex = 1)
        assertEquals(PillGlideDirection.BACKWARD, dirByIndex)

        val privateSlot = PillBoundsDp(leftDp = 72f, rightDp = 152f)
        val normalSlot = PillBoundsDp(leftDp = 4f, rightDp = 68f)
        val dirByBounds = resolvePillGlideDirectionByBounds(privateSlot, normalSlot)
        assertEquals(PillGlideDirection.BACKWARD, dirByBounds)

        val stiffness = resolvePillEdgeStiffnesses(dirByBounds)
        // Moving left: left edge is leading (520f), right edge is trailing (280f)
        assertEquals(520f, stiffness.leftStiffness, 0.001f)
        assertEquals(280f, stiffness.rightStiffness, 0.001f)
    }

    @Test
    fun glidingPillDirectionAndStiffness_idleWhenUnchangedOrWithinEpsilon() {
        assertEquals(PillGlideDirection.IDLE, resolvePillGlideDirection(1, 1))

        val a = PillBoundsDp(leftDp = 64.0f, rightDp = 128.0f)
        val b = PillBoundsDp(leftDp = 64.1f, rightDp = 128.1f)
        assertEquals(PillGlideDirection.IDLE, resolvePillGlideDirectionByBounds(a, b))

        val stiffness = resolvePillEdgeStiffnesses(PillGlideDirection.IDLE)
        assertEquals(stiffness.leftStiffness, stiffness.rightStiffness, 0.001f)
    }

    @Test
    fun computeEqualSlotPillBounds_dividesWidthAccuratelyAndClampsOutOfRangeIndices() {
        // 3 slots + 2 gaps of 2dp = 304dp -> each slot is 100dp wide
        val first = computeEqualSlotPillBounds(
            totalWidthDp = 304f,
            slotCount = 3,
            selectedIndex = 0,
            spacingDp = 2f
        )
        assertEquals(0f, first.leftDp, 0.001f)
        assertEquals(100f, first.rightDp, 0.001f)
        assertEquals(100f, first.widthDp, 0.001f)

        val middle = computeEqualSlotPillBounds(
            totalWidthDp = 304f,
            slotCount = 3,
            selectedIndex = 1,
            spacingDp = 2f
        )
        assertEquals(102f, middle.leftDp, 0.001f)
        assertEquals(202f, middle.rightDp, 0.001f)

        val last = computeEqualSlotPillBounds(
            totalWidthDp = 304f,
            slotCount = 3,
            selectedIndex = 2,
            spacingDp = 2f,
            horizontalInsetDp = 10f
        )
        assertEquals(214f, last.leftDp, 0.001f)
        assertEquals(294f, last.rightDp, 0.001f)
        assertEquals(80f, last.widthDp, 0.001f)

        // Clamping & edge cases
        val clampedLow = computeEqualSlotPillBounds(304f, slotCount = 3, selectedIndex = -5, spacingDp = 2f)
        assertEquals(first, clampedLow)

        val clampedHigh = computeEqualSlotPillBounds(304f, slotCount = 3, selectedIndex = 9, spacingDp = 2f)
        assertEquals(204f, clampedHigh.leftDp, 0.001f)
        assertEquals(304f, clampedHigh.rightDp, 0.001f)

        val empty = computeEqualSlotPillBounds(304f, slotCount = 0, selectedIndex = 0)
        assertEquals(0f, empty.widthDp, 0.001f)
    }

    @Test
    fun morphActionState_mapsPostLoadingOutcomesWithoutFalseFlashOnInitialOpen() {
        // Opening a screen with persisted completed state (wasLoading = false) stays Idle
        val initialOpen = resolvePostLoadingMorphState(
            wasLoading = false,
            isLoading = false,
            hasError = false,
            hasSucceeded = true,
            successLabel = "Updated"
        )
        assertEquals(SdmMorphActionState.Idle, initialOpen)
        assertEquals(MorphPhaseKey.IDLE, initialOpen.phaseKey())
        assertFalse(initialOpen.isLoading)

        // Active loading
        val loading = resolvePostLoadingMorphState(
            wasLoading = false,
            isLoading = true,
            hasError = false,
            hasSucceeded = false,
            loadingLabel = "Testing…"
        )
        assertEquals(SdmMorphActionState.Loading("Testing…"), loading)
        assertEquals(MorphPhaseKey.LOADING, loading.phaseKey())
        assertTrue(loading.isLoading)

        // Loading -> Success transition
        val succeeded = resolvePostLoadingMorphState(
            wasLoading = true,
            isLoading = false,
            hasError = false,
            hasSucceeded = true,
            successLabel = "Save .SRT"
        )
        assertEquals(SdmMorphActionState.Success("Save .SRT"), succeeded)
        assertEquals(MorphPhaseKey.SUCCESS, succeeded.phaseKey())
        assertFalse(succeeded.isLoading)

        // Loading -> Error transition takes precedence over stale success flags
        val errored = resolvePostLoadingMorphState(
            wasLoading = true,
            isLoading = false,
            hasError = true,
            hasSucceeded = true,
            errorLabel = "Failed"
        )
        assertEquals(SdmMorphActionState.Error("Failed"), errored)
        assertEquals(MorphPhaseKey.ERROR, errored.phaseKey())
    }

    @Test
    fun resolveMorphDisplayLabel_supportsSpinnerOnlyAndFallbackLabels() {
        assertEquals(
            "Save .SRT",
            resolveMorphDisplayLabel(SdmMorphActionState.Idle, idleLabel = "Save .SRT")
        )
        assertNull(
            resolveMorphDisplayLabel(SdmMorphActionState.Loading(label = null), idleLabel = "Save .SRT")
        )
        assertEquals(
            "Testing…",
            resolveMorphDisplayLabel(SdmMorphActionState.Loading(label = "Testing…"), idleLabel = "Test Proxy")
        )
        assertEquals(
            "Test Proxy",
            resolveMorphDisplayLabel(SdmMorphActionState.Success(label = null), idleLabel = "Test Proxy")
        )
        assertEquals(
            "Saved",
            resolveMorphDisplayLabel(SdmMorphActionState.Success(label = "Saved"), idleLabel = "Save .SRT")
        )
        assertNull(
            resolveMorphDisplayLabel(SdmMorphActionState.Success(label = null), idleLabel = null)
        )
    }

    @Test
    fun toggleSquashFactor_peaksAtMidAndClampsOutsideRange() {
        assertEquals(0f, computeToggleSquashFactor(0f), 0.0001f)
        assertEquals(0f, computeToggleSquashFactor(1f), 0.0001f)
        assertEquals(1f, computeToggleSquashFactor(0.5f), 0.0001f)
        assertTrue(computeToggleSquashFactor(0.25f) in 0.1f..0.99f)
        assertEquals(0f, computeToggleSquashFactor(-0.4f), 0.0001f)
        assertEquals(0f, computeToggleSquashFactor(1.6f), 0.0001f)
        assertEquals(0f, computeToggleSquashFactor(Float.NaN), 0.0001f)
    }

    @Test
    fun holdProgress_coversStartMiddleEndAndInvalidDuration() {
        assertEquals(0f, computeHoldProgress(0L, 850L), 0.0001f)
        assertEquals(0f, computeHoldProgress(-10L, 850L), 0.0001f)
        assertEquals(0.5f, computeHoldProgress(425L, 850L), 0.0001f)
        assertEquals(1f, computeHoldProgress(850L, 850L), 0.0001f)
        assertEquals(1f, computeHoldProgress(5_000L, 850L), 0.0001f)
        assertEquals(1f, computeHoldProgress(0L, 0L), 0.0001f)
        assertEquals(1f, computeHoldProgress(100L, -5L), 0.0001f)
    }

    @Test
    fun holdConfirmed_requiresFullProgress() {
        assertFalse(isHoldConfirmed(0f))
        assertFalse(isHoldConfirmed(0.999f))
        assertTrue(isHoldConfirmed(1f))
        assertTrue(isHoldConfirmed(1.2f))
        assertEquals(850L, HOLD_TO_CONFIRM_DURATION_MS)
    }

    @Test
    fun velocityTilt_hasDeadzoneSymmetryAndStrictClamp() {
        assertEquals(0f, computeVelocityTiltDegrees(0f), 0f)
        assertEquals(0f, computeVelocityTiltDegrees(30f), 0f)
        assertEquals(0f, computeVelocityTiltDegrees(-30f), 0f)
        val positive = computeVelocityTiltDegrees(800f)
        val negative = computeVelocityTiltDegrees(-800f)
        assertTrue(positive > 0f)
        assertEquals(-positive, negative, 0.0001f)
        assertEquals(2.8f, computeVelocityTiltDegrees(100_000f), 0.0001f)
        assertEquals(-2.8f, computeVelocityTiltDegrees(-100_000f), 0.0001f)
        assertEquals(1.8f, computeVelocityTiltDegrees(100_000f, 1.8f), 0.0001f)
        assertEquals(0f, computeVelocityTiltDegrees(Float.NaN), 0f)
    }

    @Test
    fun themeModeToCelestialStop_mapsModes() {
        assertEquals(0, themeModeToCelestialStop(AppThemeMode.LIGHT))
        assertEquals(1, themeModeToCelestialStop(AppThemeMode.SYSTEM))
        assertEquals(2, themeModeToCelestialStop(AppThemeMode.DARK))
    }

    @Test
    fun celestialStopToThemeMode_mapsAndClamps() {
        assertEquals(AppThemeMode.LIGHT, celestialStopToThemeMode(0))
        assertEquals(AppThemeMode.SYSTEM, celestialStopToThemeMode(1))
        assertEquals(AppThemeMode.DARK, celestialStopToThemeMode(2))
        assertEquals(AppThemeMode.LIGHT, celestialStopToThemeMode(-5))
        assertEquals(AppThemeMode.DARK, celestialStopToThemeMode(9))
    }

    @Test
    fun snapCelestialFractionToStop_snapsToNearest() {
        assertEquals(0, snapCelestialFractionToStop(0f))
        assertEquals(0, snapCelestialFractionToStop(0.24f))
        assertEquals(1, snapCelestialFractionToStop(0.26f))
        assertEquals(1, snapCelestialFractionToStop(0.5f))
        assertEquals(1, snapCelestialFractionToStop(0.74f))
        assertEquals(2, snapCelestialFractionToStop(0.76f))
        assertEquals(2, snapCelestialFractionToStop(1f))
        assertEquals(0, snapCelestialFractionToStop(-0.4f))
        assertEquals(2, snapCelestialFractionToStop(3f))
        assertEquals(1, snapCelestialFractionToStop(Float.NaN))
    }
}