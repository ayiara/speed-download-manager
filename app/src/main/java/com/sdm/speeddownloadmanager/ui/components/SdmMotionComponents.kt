package com.sdm.speeddownloadmanager.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.TabIndicatorScope
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.Job
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Shared motion tokens tuned for a crisp, responsive flagship feel:
 * medium-high stiffness with subtle, controlled overshoot (`0.78f..0.85f` damping).
 */
object SdmMotionDefaults {
    const val DAMPING_CRISP = 0.82f
    const val DAMPING_GLIDE_LEADING = 0.80f
    const val DAMPING_GLIDE_TRAILING = 0.84f
    const val DAMPING_SETTLE = 0.85f

    const val STIFFNESS_PILL_LEADING = 520f
    const val STIFFNESS_PILL_TRAILING = 280f
    const val STIFFNESS_SNAPPY = 460f
    const val STIFFNESS_SMOOTH = 360f

    const val SKELETON_HANDOFF_ENTER_MS = 220
    const val SKELETON_HANDOFF_EXIT_MS = 160
    const val SHIMMER_CYCLE_MS = 1_150
    const val MORPH_RESULT_HOLD_MS = 1_500L

    fun <T> crispSpring(visibilityThreshold: T? = null): SpringSpec<T> = spring(
        dampingRatio = DAMPING_CRISP,
        stiffness = STIFFNESS_SNAPPY,
        visibilityThreshold = visibilityThreshold
    )

    fun <T> smoothSpring(visibilityThreshold: T? = null): SpringSpec<T> = spring(
        dampingRatio = DAMPING_SETTLE,
        stiffness = STIFFNESS_SMOOTH,
        visibilityThreshold = visibilityThreshold
    )

    fun pillLeadingSpring(): SpringSpec<Dp> = spring(
        dampingRatio = DAMPING_GLIDE_LEADING,
        stiffness = STIFFNESS_PILL_LEADING
    )

    fun pillTrailingSpring(): SpringSpec<Dp> = spring(
        dampingRatio = DAMPING_GLIDE_TRAILING,
        stiffness = STIFFNESS_PILL_TRAILING
    )

    fun skeletonHandoffTransform(animateSize: Boolean = true): ContentTransform =
        ContentTransform(
            targetContentEnter = fadeIn(
                animationSpec = tween(
                    durationMillis = SKELETON_HANDOFF_ENTER_MS,
                    easing = FastOutSlowInEasing
                )
            ),
            initialContentExit = fadeOut(
                animationSpec = tween(
                    durationMillis = SKELETON_HANDOFF_EXIT_MS,
                    easing = FastOutLinearInEasing
                )
            ),
            sizeTransform = if (animateSize) {
                SizeTransform(
                    clip = false,
                    sizeAnimationSpec = { _, _ -> smoothSpring(IntSize(1, 1)) }
                )
            } else {
                null
            }
        )
}

// =============================================================================
// 1. Elastic Gliding Pill Indicator Math & Composables
// =============================================================================

enum class PillGlideDirection {
    IDLE,
    FORWARD,
    BACKWARD
}

@Immutable
data class PillBoundsDp(
    val leftDp: Float,
    val rightDp: Float
) {
    val widthDp: Float
        get() = (rightDp - leftDp).coerceAtLeast(0f)
}

@Immutable
data class PillEdgeStiffness(
    val leftStiffness: Float,
    val rightStiffness: Float
)

fun resolvePillGlideDirection(
    previousIndex: Int,
    targetIndex: Int
): PillGlideDirection = when {
    targetIndex > previousIndex -> PillGlideDirection.FORWARD
    targetIndex < previousIndex -> PillGlideDirection.BACKWARD
    else -> PillGlideDirection.IDLE
}

fun resolvePillGlideDirectionByBounds(
    previousBounds: PillBoundsDp,
    targetBounds: PillBoundsDp,
    epsilonDp: Float = 0.25f
): PillGlideDirection {
    val prevCenter = (previousBounds.leftDp + previousBounds.rightDp) * 0.5f
    val targetCenter = (targetBounds.leftDp + targetBounds.rightDp) * 0.5f
    val delta = targetCenter - prevCenter
    return when {
        delta > epsilonDp -> PillGlideDirection.FORWARD
        delta < -epsilonDp -> PillGlideDirection.BACKWARD
        else -> PillGlideDirection.IDLE
    }
}

/**
 * Returns asymmetric edge stiffnesses so the leading edge glides ahead (`520f`)
 * while the trailing edge catches up (`280f`), producing a natural elastic stretch.
 */
fun resolvePillEdgeStiffnesses(direction: PillGlideDirection): PillEdgeStiffness =
    when (direction) {
        PillGlideDirection.FORWARD -> PillEdgeStiffness(
            leftStiffness = SdmMotionDefaults.STIFFNESS_PILL_TRAILING,
            rightStiffness = SdmMotionDefaults.STIFFNESS_PILL_LEADING
        )
        PillGlideDirection.BACKWARD -> PillEdgeStiffness(
            leftStiffness = SdmMotionDefaults.STIFFNESS_PILL_LEADING,
            rightStiffness = SdmMotionDefaults.STIFFNESS_PILL_TRAILING
        )
        PillGlideDirection.IDLE -> PillEdgeStiffness(
            leftStiffness = SdmMotionDefaults.STIFFNESS_SNAPPY,
            rightStiffness = SdmMotionDefaults.STIFFNESS_SNAPPY
        )
    }

/**
 * Pure slot bounds calculator for equal-width segmented capsules and navigation docks.
 */
fun computeEqualSlotPillBounds(
    totalWidthDp: Float,
    slotCount: Int,
    selectedIndex: Int,
    spacingDp: Float = 0f,
    horizontalInsetDp: Float = 0f
): PillBoundsDp {
    if (slotCount <= 0 || totalWidthDp <= 0f) {
        return PillBoundsDp(0f, 0f)
    }
    val clampedIndex = selectedIndex.coerceIn(0, slotCount - 1)
    val safeSpacing = spacingDp.coerceAtLeast(0f)
    val totalSpacing = safeSpacing * (slotCount - 1)
    val slotWidth = ((totalWidthDp - totalSpacing) / slotCount.toFloat()).coerceAtLeast(0f)
    val inset = horizontalInsetDp.coerceAtLeast(0f).coerceAtMost(slotWidth * 0.5f)
    val left = clampedIndex * (slotWidth + safeSpacing) + inset
    val right = (left + (slotWidth - inset * 2f).coerceAtLeast(0f))
    return PillBoundsDp(leftDp = left, rightDp = right)
}

private class PillBoundsTracker(
    var target: PillBoundsDp,
    var direction: PillGlideDirection = PillGlideDirection.IDLE
)

/**
 * Animates [targetBounds] with leading-edge (`520f`) / trailing-edge (`280f`) spring physics
 * via [animateDpAsState], updating direction synchronously on the exact frame the target moves.
 */
@Composable
fun rememberGlidingPillBounds(
    targetBounds: PillBoundsDp,
    label: String = "sdm_gliding_pill"
): PillBoundsDp {
    val tracker = remember { PillBoundsTracker(target = targetBounds) }
    if (
        abs(targetBounds.leftDp - tracker.target.leftDp) > 0.25f ||
        abs(targetBounds.rightDp - tracker.target.rightDp) > 0.25f
    ) {
        val nextDirection = resolvePillGlideDirectionByBounds(tracker.target, targetBounds)
        if (nextDirection != PillGlideDirection.IDLE) {
            tracker.direction = nextDirection
        }
        tracker.target = targetBounds
    }

    val stiffnesses = resolvePillEdgeStiffnesses(tracker.direction)
    val leftDamping = if (stiffnesses.leftStiffness >= SdmMotionDefaults.STIFFNESS_PILL_LEADING) {
        SdmMotionDefaults.DAMPING_GLIDE_LEADING
    } else {
        SdmMotionDefaults.DAMPING_GLIDE_TRAILING
    }
    val rightDamping = if (stiffnesses.rightStiffness >= SdmMotionDefaults.STIFFNESS_PILL_LEADING) {
        SdmMotionDefaults.DAMPING_GLIDE_LEADING
    } else {
        SdmMotionDefaults.DAMPING_GLIDE_TRAILING
    }

    val animatedLeft by animateDpAsState(
        targetValue = targetBounds.leftDp.dp,
        animationSpec = spring(
            dampingRatio = leftDamping,
            stiffness = stiffnesses.leftStiffness
        ),
        label = "${label}_left"
    )
    val animatedRight by animateDpAsState(
        targetValue = targetBounds.rightDp.dp,
        animationSpec = spring(
            dampingRatio = rightDamping,
            stiffness = stiffnesses.rightStiffness
        ),
        label = "${label}_right"
    )

    val safeLeft = animatedLeft.value
    val safeRight = maxOf(safeLeft, animatedRight.value)
    return PillBoundsDp(leftDp = safeLeft, rightDp = safeRight)
}

/**
 * Equal-slot gliding pill container (ideal for 3-tab bottom navigation docks).
 */
@Composable
fun SdmGlidingPillTrack(
    itemCount: Int,
    selectedIndex: Int,
    pillColor: Color,
    modifier: Modifier = Modifier,
    contentPadding: Dp = 4.dp,
    itemSpacing: Dp = 2.dp,
    pillShape: Shape = CircleShape,
    pillBorder: BorderStroke? = null,
    content: @Composable RowScope.() -> Unit
) {
    val animatedPillColor by animateColorAsState(
        targetValue = pillColor,
        animationSpec = SdmMotionDefaults.smoothSpring(),
        label = "sdm_gliding_pill_color"
    )

    BoxWithConstraints(
        modifier = modifier.padding(contentPadding)
    ) {
        val targetBounds = computeEqualSlotPillBounds(
            totalWidthDp = maxWidth.value,
            slotCount = itemCount,
            selectedIndex = selectedIndex,
            spacingDp = itemSpacing.value
        )
        val pillBounds = rememberGlidingPillBounds(targetBounds = targetBounds)

        if (itemCount > 0 && pillBounds.widthDp > 0f) {
            Box(
                modifier = Modifier
                    .offset(x = pillBounds.leftDp.dp)
                    .width(pillBounds.widthDp.dp)
                    .fillMaxHeight()
                    .clip(pillShape)
                    .background(animatedPillColor)
                    .then(
                        if (pillBorder != null) {
                            Modifier.border(pillBorder, pillShape)
                        } else {
                            Modifier
                        }
                    )
            )
        }

        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(itemSpacing),
            verticalAlignment = Alignment.CenterVertically,
            content = content
        )
    }
}

/**
 * Variable-width gliding pill row (ideal for segmented controls whose tabs have intrinsic widths,
 * such as Browser Normal / Private capsules). Uses physical parent coordinates so both LTR and RTL
 * align without initial fly-in jumps.
 */
@Composable
fun SdmMeasuredGlidingPillRow(
    itemCount: Int,
    selectedIndex: Int,
    pillColor: Color,
    modifier: Modifier = Modifier,
    contentPadding: Dp = 4.dp,
    itemSpacing: Dp = 4.dp,
    pillShape: Shape = CircleShape,
    pillBorder: BorderStroke? = null,
    content: @Composable RowScope.(registerSlotModifier: (index: Int) -> Modifier) -> Unit
) {
    val density = LocalDensity.current
    val slotRangesPx = remember(itemCount) { mutableStateMapOf<Int, IntRange>() }
    val clampedIndex = selectedIndex.coerceIn(0, (itemCount - 1).coerceAtLeast(0))
    val activeRange = slotRangesPx[clampedIndex]

    val animatedPillColor by animateColorAsState(
        targetValue = pillColor,
        animationSpec = SdmMotionDefaults.smoothSpring(),
        label = "sdm_measured_pill_color"
    )

    Box(
        modifier = modifier.padding(contentPadding),
        contentAlignment = AbsoluteAlignment.TopLeft
    ) {
        if (activeRange != null) {
            val targetBounds = with(density) {
                PillBoundsDp(
                    leftDp = activeRange.first.toDp().value,
                    rightDp = activeRange.last.toDp().value
                )
            }
            val pillBounds = rememberGlidingPillBounds(
                targetBounds = targetBounds,
                label = "sdm_measured_pill"
            )
            if (pillBounds.widthDp > 0f) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                ) {
                    Box(
                        modifier = Modifier
                            .absoluteOffset(x = pillBounds.leftDp.dp)
                            .width(pillBounds.widthDp.dp)
                            .fillMaxHeight()
                            .clip(pillShape)
                            .background(animatedPillColor)
                            .then(
                                if (pillBorder != null) {
                                    Modifier.border(pillBorder, pillShape)
                                } else {
                                    Modifier
                                }
                            )
                    )
                }
            }
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(itemSpacing)
        ) {
            content { index ->
                Modifier.onPlaced { coordinates ->
                    val leftPx = coordinates.positionInParent().x.roundToInt()
                    val rightPx = leftPx + coordinates.size.width
                    val nextRange = leftPx..rightPx
                    if (slotRangesPx[index] != nextRange) {
                        slotRangesPx[index] = nextRange
                    }
                }
            }
        }
    }
}

private class TabRowGlideAnimatableHolder {
    var leftAnim: Animatable<Dp, AnimationVector1D>? = null
    var rightAnim: Animatable<Dp, AnimationVector1D>? = null
    var lastTarget: PillBoundsDp? = null
}

/**
 * Elastic gliding indicator for Material 3 [androidx.compose.material3.PrimaryTabRow].
 * Stretches along the direction of motion (`520f` leading, `280f` trailing) while adapting
 * smoothly to each tab's intrinsic content width and active accent color.
 */
@Composable
fun TabIndicatorScope.SdmGlidingTabIndicator(
    selectedTabIndex: Int,
    color: Color = MaterialTheme.colorScheme.primary,
    height: Dp = 3.dp,
    minIndicatorWidth: Dp = 28.dp,
    horizontalMargin: Dp = 12.dp,
    shape: Shape = RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp)
) {
    val coroutineScope = rememberCoroutineScope()
    val holder = remember { TabRowGlideAnimatableHolder() }
    val animatedColor by animateColorAsState(
        targetValue = color,
        animationSpec = SdmMotionDefaults.smoothSpring(),
        label = "sdm_tab_indicator_color"
    )

    Spacer(
        modifier = Modifier
            .tabIndicatorLayout { measurable, constraints, tabPositions ->
                if (tabPositions.isEmpty()) {
                    return@tabIndicatorLayout layout(0, 0) {}
                }
                val safeIndex = selectedTabIndex.coerceIn(0, tabPositions.lastIndex)
                val tabPos = tabPositions[safeIndex]
                val maxAllowedWidth = (tabPos.width - horizontalMargin * 2)
                    .coerceAtLeast(minIndicatorWidth.coerceAtMost(tabPos.width))
                val targetWidth = (tabPos.contentWidth + 6.dp)
                    .coerceIn(minIndicatorWidth.coerceAtMost(maxAllowedWidth), maxAllowedWidth)
                val targetLeft = tabPos.left + (tabPos.width - targetWidth) / 2
                val newTarget = PillBoundsDp(
                    leftDp = targetLeft.value,
                    rightDp = (targetLeft + targetWidth).value
                )

                val previousTarget = holder.lastTarget
                if (previousTarget == null) {
                    holder.lastTarget = newTarget
                } else if (
                    abs(newTarget.leftDp - previousTarget.leftDp) > 0.25f ||
                    abs(newTarget.rightDp - previousTarget.rightDp) > 0.25f
                ) {
                    val direction = resolvePillGlideDirectionByBounds(previousTarget, newTarget)
                    val stiffnesses = resolvePillEdgeStiffnesses(direction)
                    holder.lastTarget = newTarget

                    val leftAnim = holder.leftAnim
                        ?: Animatable(previousTarget.leftDp.dp, Dp.VectorConverter).also {
                            holder.leftAnim = it
                        }
                    val rightAnim = holder.rightAnim
                        ?: Animatable(previousTarget.rightDp.dp, Dp.VectorConverter).also {
                            holder.rightAnim = it
                        }

                    val leftDamping =
                        if (stiffnesses.leftStiffness >= SdmMotionDefaults.STIFFNESS_PILL_LEADING) {
                            SdmMotionDefaults.DAMPING_GLIDE_LEADING
                        } else {
                            SdmMotionDefaults.DAMPING_GLIDE_TRAILING
                        }
                    val rightDamping =
                        if (stiffnesses.rightStiffness >= SdmMotionDefaults.STIFFNESS_PILL_LEADING) {
                            SdmMotionDefaults.DAMPING_GLIDE_LEADING
                        } else {
                            SdmMotionDefaults.DAMPING_GLIDE_TRAILING
                        }

                    coroutineScope.launch {
                        leftAnim.animateTo(
                            targetValue = newTarget.leftDp.dp,
                            animationSpec = spring(
                                dampingRatio = leftDamping,
                                stiffness = stiffnesses.leftStiffness
                            )
                        )
                    }
                    coroutineScope.launch {
                        rightAnim.animateTo(
                            targetValue = newTarget.rightDp.dp,
                            animationSpec = spring(
                                dampingRatio = rightDamping,
                                stiffness = stiffnesses.rightStiffness
                            )
                        )
                    }
                }

                val currentLeft = holder.leftAnim?.value ?: newTarget.leftDp.dp
                val currentRight = (holder.rightAnim?.value ?: newTarget.rightDp.dp)
                    .coerceAtLeast(currentLeft)
                val pillWidthPx = (currentRight - currentLeft).roundToPx().coerceAtLeast(1)
                val pillHeightPx = height.roundToPx().coerceAtLeast(1)

                val placeable = measurable.measure(
                    Constraints.fixed(width = pillWidthPx, height = pillHeightPx)
                )
                layout(constraints.maxWidth, placeable.height) {
                    placeable.placeRelative(currentLeft.roundToPx(), 0)
                }
            }
            .clip(shape)
            .background(animatedColor)
    )
}

// =============================================================================
// 2. Morphing Async Action Button (Idle -> Loading -> Success âœ“ / Error)
// =============================================================================

@Immutable
sealed interface SdmMorphActionState {
    data object Idle : SdmMorphActionState
    data class Loading(val label: String? = null) : SdmMorphActionState
    data class Success(val label: String? = null) : SdmMorphActionState
    data class Error(val label: String? = null) : SdmMorphActionState

    val isLoading: Boolean
        get() = this is Loading
}

enum class MorphPhaseKey {
    IDLE,
    LOADING,
    SUCCESS,
    ERROR
}

enum class SdmMorphButtonStyle {
    Filled,
    FilledTonal,
    Outlined
}

fun SdmMorphActionState.phaseKey(): MorphPhaseKey = when (this) {
    SdmMorphActionState.Idle -> MorphPhaseKey.IDLE
    is SdmMorphActionState.Loading -> MorphPhaseKey.LOADING
    is SdmMorphActionState.Success -> MorphPhaseKey.SUCCESS
    is SdmMorphActionState.Error -> MorphPhaseKey.ERROR
}

/**
 * Pure mapper resolving the post-loading morph state when an async operation completes.
 */
fun resolvePostLoadingMorphState(
    wasLoading: Boolean,
    isLoading: Boolean,
    hasError: Boolean,
    hasSucceeded: Boolean,
    loadingLabel: String? = null,
    successLabel: String? = null,
    errorLabel: String? = null
): SdmMorphActionState = when {
    isLoading -> SdmMorphActionState.Loading(loadingLabel)
    wasLoading && hasError -> SdmMorphActionState.Error(errorLabel)
    wasLoading && hasSucceeded -> SdmMorphActionState.Success(successLabel)
    else -> SdmMorphActionState.Idle
}

/**
 * Resolves the text label to render for a given [SdmMorphActionState].
 * Returning `null` renders a compact icon/spinner-only pill.
 */
fun resolveMorphDisplayLabel(
    state: SdmMorphActionState,
    idleLabel: String?,
    fallbackSuccessLabel: String? = idleLabel,
    fallbackErrorLabel: String? = idleLabel
): String? = when (state) {
    SdmMorphActionState.Idle -> idleLabel
    is SdmMorphActionState.Loading -> state.label
    is SdmMorphActionState.Success -> state.label ?: fallbackSuccessLabel
    is SdmMorphActionState.Error -> state.label ?: fallbackErrorLabel
}

private class MorphOutcomeTracker(
    var wasLoading: Boolean,
    var resetKeySnapshot: Any?
) {
    var transientState by mutableStateOf<SdmMorphActionState?>(null)
    var outcomeGeneration by mutableIntStateOf(0)
}

/**
 * Tracks `isLoading -> finished` transitions without a 1-frame `Idle` flicker:
 * - Never flashes `Success` when a screen opens with persisted completed data.
 * - Immediately morphs from `Loading` into `Success âœ“` (or `Error`) on completion,
 *   holds for [holdDurationMs], then settles back to `Idle`.
 */
@Composable
fun rememberTransientMorphState(
    isLoading: Boolean,
    hasSucceeded: Boolean,
    hasError: Boolean = false,
    loadingLabel: String? = null,
    successLabel: String? = null,
    errorLabel: String? = null,
    resetKey: Any? = Unit,
    holdDurationMs: Long = SdmMotionDefaults.MORPH_RESULT_HOLD_MS
): SdmMorphActionState {
    val tracker = remember {
        MorphOutcomeTracker(wasLoading = isLoading, resetKeySnapshot = resetKey)
    }

    if (tracker.resetKeySnapshot != resetKey) {
        tracker.resetKeySnapshot = resetKey
        tracker.wasLoading = isLoading
        tracker.transientState = null
    }

    if (isLoading) {
        tracker.wasLoading = true
        if (tracker.transientState != null) {
            tracker.transientState = null
        }
        return SdmMorphActionState.Loading(loadingLabel)
    }

    if (tracker.wasLoading) {
        tracker.wasLoading = false
        val postState = resolvePostLoadingMorphState(
            wasLoading = true,
            isLoading = false,
            hasError = hasError,
            hasSucceeded = hasSucceeded,
            loadingLabel = loadingLabel,
            successLabel = successLabel,
            errorLabel = errorLabel
        )
        if (postState !is SdmMorphActionState.Idle) {
            tracker.transientState = postState
            tracker.outcomeGeneration++
        }
    }

    val activeTransient = tracker.transientState
    LaunchedEffect(tracker.outcomeGeneration, activeTransient) {
        if (activeTransient != null) {
            delay(holdDurationMs)
            if (tracker.transientState == activeTransient) {
                tracker.transientState = null
            }
        }
    }

    return activeTransient ?: SdmMorphActionState.Idle
}

@Composable
fun SdmMorphActionButton(
    state: SdmMorphActionState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    idleLabel: String? = null,
    idleIcon: ImageVector? = null,
    idleIconContentDescription: String? = null,
    fallbackSuccessLabel: String? = idleLabel,
    fallbackErrorLabel: String? = idleLabel,
    enabled: Boolean = true,
    style: SdmMorphButtonStyle = SdmMorphButtonStyle.Filled,
    shape: Shape = RoundedCornerShape(12.dp),
    minHeight: Dp = 40.dp,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    iconSize: Dp = 18.dp,
    textStyle: TextStyle = MaterialTheme.typography.labelLarge
) {
    val isInteractive = enabled && !state.isLoading
    val scheme = MaterialTheme.colorScheme
    val ext = SdmTheme.colors

    val targetContainerColor = when (state) {
        is SdmMorphActionState.Success -> when (style) {
            SdmMorphButtonStyle.Filled -> ext.success
            SdmMorphButtonStyle.FilledTonal,
            SdmMorphButtonStyle.Outlined -> ext.successContainer
        }
        is SdmMorphActionState.Error -> when (style) {
            SdmMorphButtonStyle.Filled -> scheme.error
            SdmMorphButtonStyle.FilledTonal,
            SdmMorphButtonStyle.Outlined -> scheme.errorContainer
        }
        SdmMorphActionState.Idle,
        is SdmMorphActionState.Loading -> when (style) {
            SdmMorphButtonStyle.Filled -> if (enabled || state.isLoading) {
                scheme.primary
            } else {
                scheme.onSurface.copy(alpha = 0.12f)
            }
            SdmMorphButtonStyle.FilledTonal -> if (enabled || state.isLoading) {
                scheme.secondaryContainer
            } else {
                scheme.onSurface.copy(alpha = 0.12f)
            }
            SdmMorphButtonStyle.Outlined -> Color.Transparent
        }
    }

    val targetContentColor = when (state) {
        is SdmMorphActionState.Success -> when (style) {
            SdmMorphButtonStyle.Filled -> if (ext.success.luminance() > 0.4f) {
                Color(0xFF052E16)
            } else {
                Color.White
            }
            SdmMorphButtonStyle.FilledTonal,
            SdmMorphButtonStyle.Outlined -> ext.onSuccessContainer
        }
        is SdmMorphActionState.Error -> when (style) {
            SdmMorphButtonStyle.Filled -> scheme.onError
            SdmMorphButtonStyle.FilledTonal,
            SdmMorphButtonStyle.Outlined -> scheme.onErrorContainer
        }
        SdmMorphActionState.Idle,
        is SdmMorphActionState.Loading -> when (style) {
            SdmMorphButtonStyle.Filled -> if (enabled || state.isLoading) {
                scheme.onPrimary
            } else {
                scheme.onSurface.copy(alpha = 0.38f)
            }
            SdmMorphButtonStyle.FilledTonal -> if (enabled || state.isLoading) {
                scheme.onSecondaryContainer
            } else {
                scheme.onSurface.copy(alpha = 0.38f)
            }
            SdmMorphButtonStyle.Outlined -> if (enabled || state.isLoading) {
                scheme.primary
            } else {
                scheme.onSurface.copy(alpha = 0.38f)
            }
        }
    }

    val targetBorderColor = when {
        state is SdmMorphActionState.Success && style == SdmMorphButtonStyle.Outlined ->
            ext.success.copy(alpha = 0.65f)
        state is SdmMorphActionState.Error && style == SdmMorphButtonStyle.Outlined ->
            scheme.error.copy(alpha = 0.65f)
        style == SdmMorphButtonStyle.Outlined ->
            if (enabled || state.isLoading) scheme.outline else scheme.onSurface.copy(alpha = 0.12f)
        else -> Color.Transparent
    }

    val containerColor by animateColorAsState(
        targetValue = targetContainerColor,
        animationSpec = SdmMotionDefaults.smoothSpring(),
        label = "sdm_morph_btn_bg"
    )
    val contentColor by animateColorAsState(
        targetValue = targetContentColor,
        animationSpec = SdmMotionDefaults.smoothSpring(),
        label = "sdm_morph_btn_fg"
    )
    val borderColor by animateColorAsState(
        targetValue = targetBorderColor,
        animationSpec = SdmMotionDefaults.smoothSpring(),
        label = "sdm_morph_btn_border"
    )

    val borderStroke = if (style == SdmMorphButtonStyle.Outlined) {
        BorderStroke(1.dp, borderColor)
    } else {
        null
    }

    Surface(
        onClick = onClick,
        enabled = isInteractive,
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
        border = borderStroke,
        modifier = modifier
            .defaultMinSize(minHeight = minHeight)
            .animateContentSize(animationSpec = SdmMotionDefaults.crispSpring())
    ) {
        Box(
            modifier = Modifier.padding(contentPadding),
            contentAlignment = Alignment.Center
        ) {
            AnimatedContent(
                targetState = state,
                contentKey = { it.phaseKey() to resolveMorphDisplayLabel(it, idleLabel, fallbackSuccessLabel, fallbackErrorLabel) },
                transitionSpec = {
                    (fadeIn(tween(170, easing = FastOutSlowInEasing)) +
                        scaleIn(initialScale = 0.88f, animationSpec = SdmMotionDefaults.crispSpring())) togetherWith
                        (fadeOut(tween(120, easing = FastOutLinearInEasing)) +
                            scaleOut(targetScale = 0.88f, animationSpec = tween(120)))
                },
                label = "sdm_morph_btn_content"
            ) { targetState ->
                val resolvedLabel = resolveMorphDisplayLabel(
                    state = targetState,
                    idleLabel = idleLabel,
                    fallbackSuccessLabel = fallbackSuccessLabel,
                    fallbackErrorLabel = fallbackErrorLabel
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    when (targetState) {
                        is SdmMorphActionState.Loading -> {
                            CircularProgressIndicator(
                                modifier = Modifier.size(iconSize - 2.dp),
                                strokeWidth = 2.dp,
                                color = LocalContentColor.current
                            )
                        }
                        is SdmMorphActionState.Success -> {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = idleIconContentDescription,
                                modifier = Modifier.size(iconSize),
                                tint = if (style == SdmMorphButtonStyle.Filled) {
                                    LocalContentColor.current
                                } else {
                                    ext.success
                                }
                            )
                        }
                        is SdmMorphActionState.Error -> {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = idleIconContentDescription,
                                modifier = Modifier.size(iconSize),
                                tint = if (style == SdmMorphButtonStyle.Filled) {
                                    LocalContentColor.current
                                } else {
                                    scheme.error
                                }
                            )
                        }
                        SdmMorphActionState.Idle -> {
                            if (idleIcon != null) {
                                Icon(
                                    imageVector = idleIcon,
                                    contentDescription = if (resolvedLabel == null) {
                                        idleIconContentDescription
                                    } else {
                                        null
                                    },
                                    modifier = Modifier.size(iconSize)
                                )
                            }
                        }
                    }

                    val hasLeadingGraphic = targetState !is SdmMorphActionState.Idle || idleIcon != null
                    if (!resolvedLabel.isNullOrBlank()) {
                        if (hasLeadingGraphic) {
                            Spacer(modifier = Modifier.width(6.dp))
                        }
                        Text(
                            text = resolvedLabel,
                            style = textStyle,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

// =============================================================================
// 3. Single-Pass GPU-Friendly Skeleton Shimmer (Light, Dark, & AMOLED Black)
// =============================================================================

private val LocalSdmShimmerProgress = compositionLocalOf<State<Float>?> { null }

/**
 * Provides a single shared shimmer clock across all child [SdmSkeletonBox] elements
 * so skeleton screens animate in locked phase with minimal GPU & CPU overhead.
 */
@Composable
fun SdmSkeletonShimmer(
    content: @Composable () -> Unit
) {
    val transition = rememberInfiniteTransition(label = "sdm_skeleton_shimmer")
    val progressState = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = SdmMotionDefaults.SHIMMER_CYCLE_MS,
                easing = LinearEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "sdm_shimmer_progress"
    )

    CompositionLocalProvider(
        LocalSdmShimmerProgress provides progressState,
        content = content
    )
}

/**
 * Lightweight single-pass skeleton placeholder supporting Light, Dark Slate, and AMOLED Pure Black.
 * Reads shimmer progress strictly inside [drawBehind] to avoid per-frame recomposition.
 */
@Composable
fun SdmSkeletonBox(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(8.dp)
) {
    val sharedProgress = LocalSdmShimmerProgress.current
    val progressState = sharedProgress ?: run {
        val fallbackTransition = rememberInfiniteTransition(label = "sdm_skeleton_fallback")
        fallbackTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(
                    durationMillis = SdmMotionDefaults.SHIMMER_CYCLE_MS,
                    easing = LinearEasing
                ),
                repeatMode = RepeatMode.Restart
            ),
            label = "sdm_shimmer_fallback_progress"
        )
    }

    val scheme = MaterialTheme.colorScheme
    val isLightSurface = scheme.surface.luminance() > 0.5f
    val baseColor = if (isLightSurface) {
        scheme.surfaceContainerHigh
    } else {
        scheme.surfaceContainerHigh
    }
    val highlightOverlayAlpha = if (isLightSurface) 0.55f else 0.14f
    val highlightTarget = if (isLightSurface) Color.White else scheme.onSurface
    val highlightColor = Color(
        red = baseColor.red * (1f - highlightOverlayAlpha) + highlightTarget.red * highlightOverlayAlpha,
        green = baseColor.green * (1f - highlightOverlayAlpha) + highlightTarget.green * highlightOverlayAlpha,
        blue = baseColor.blue * (1f - highlightOverlayAlpha) + highlightTarget.blue * highlightOverlayAlpha,
        alpha = 1f
    )

    Box(
        modifier = modifier
            .clip(shape)
            .drawBehind {
                val p = progressState.value
                val bandWidth = size.width.coerceAtLeast(120f) * 0.9f
                val startX = -bandWidth + (size.width + bandWidth * 2f) * p
                val brush = Brush.linearGradient(
                    colors = listOf(baseColor, highlightColor, baseColor),
                    start = Offset(startX, 0f),
                    end = Offset(startX + bandWidth, size.height * 0.35f)
                )
                drawRect(brush = brush)
            }
    )
}

// =============================================================================
// 2. Toggle Squash Switch
// =============================================================================

/** Peaks at `1f` when [progress] is `0.5f`, returns `0f` at `0f`/`1f` and outside `0f..1f`. */
fun computeToggleSquashFactor(progress: Float): Float {
    if (progress.isNaN()) return 0f
    val p = progress.coerceIn(0f, 1f)
    return sin(PI * p).toFloat().coerceIn(0f, 1f)
}

private const val SQUASH_SWITCH_MAX_STRETCH = 0.26f

/**
 * Material-3-equivalent switch whose thumb stretches horizontally (squash & stretch)
 * while travelling, then lands with a subtle springy bounce.
 */
@Composable
fun SdmSquashSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val scheme = MaterialTheme.colorScheme
    val ext = SdmTheme.colors
    val progress by animateFloatAsState(
        targetValue = if (checked) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 480f),
        label = "sdmSquashSwitchProgress"
    )
    val colorFraction = progress.coerceIn(0f, 1f)
    val trackColor = lerp(ext.switchUncheckedTrack, scheme.primary, colorFraction)
    val borderColor = lerp(ext.switchUncheckedBorder, scheme.primary, colorFraction)
    val thumbColor = lerp(ext.switchUncheckedThumb, scheme.onPrimary, colorFraction)
    val alpha = if (enabled) 1f else 0.38f
    val density = LocalDensity.current
    val travelPx = with(density) { (50.dp - 30.dp).toPx() }
    val thumbInsetPx = with(density) { 4.dp.toPx() }

    val toggleModifier = if (onCheckedChange != null) {
        Modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange
        )
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .minimumInteractiveComponentSize()
            .then(toggleModifier)
            .graphicsLayer { this.alpha = alpha },
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(width = 50.dp, height = 30.dp)
                .clip(CircleShape)
                .background(trackColor)
                .border(2.dp, borderColor, CircleShape),
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                modifier = Modifier
                    .offset { IntOffset((thumbInsetPx - 2.dp.roundToPx() + travelPx * progress).roundToInt(), 0) }
                    .size(22.dp)
                    .graphicsLayer {
                        scaleX = 1f + SQUASH_SWITCH_MAX_STRETCH * computeToggleSquashFactor(progress)
                    }
                    .background(thumbColor, CircleShape)
            )
        }
    }
}

// =============================================================================
// 3. Hold To Confirm Button
// =============================================================================

const val HOLD_TO_CONFIRM_DURATION_MS = 850L

fun computeHoldProgress(elapsedMs: Long, holdDurationMs: Long): Float {
    if (holdDurationMs <= 0L) return 1f
    if (elapsedMs <= 0L) return 0f
    return (elapsedMs.toFloat() / holdDurationMs.toFloat()).coerceIn(0f, 1f)
}

fun isHoldConfirmed(progress: Float): Boolean = progress >= 1f

@Composable
fun SdmHoldToConfirmButton(
    text: String,
    onConfirmed: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    holdDurationMs: Long = HOLD_TO_CONFIRM_DURATION_MS
) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(20.dp)
    val progress = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val currentOnConfirmed by rememberUpdatedState(onConfirmed)
    val currentHaptics by rememberUpdatedState(haptics)
    val baseColor = scheme.error.copy(alpha = if (enabled) 0.18f else 0.08f)
    val fillColor = scheme.error.copy(alpha = if (enabled) 1f else 0.38f)
    val fillProgress = progress.value
    val contentColor = if (fillProgress > 0.55f) scheme.onError else scheme.error

    Box(
        modifier = modifier
            .heightIn(min = 40.dp)
            .widthIn(min = 64.dp)
            .clip(shape)
            .background(baseColor)
            .drawBehind {
                val w = size.width * progress.value
                if (w > 0f) drawRect(color = fillColor, size = androidx.compose.ui.geometry.Size(w, size.height))
            }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                if (!enabled) disabled()
                onClick(label = text) {
                    if (enabled) {
                        currentOnConfirmed()
                        true
                    } else {
                        false
                    }
                }
            }
            .pointerInput(enabled, holdDurationMs) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown()
                    var confirmed = false
                    val holdJob: Job = scope.launch {
                        progress.snapTo(0f)
                        var startNanos = -1L
                        while (true) {
                            val now = withFrameNanos { it }
                            if (startNanos < 0L) startNanos = now
                            val elapsedMs = (now - startNanos) / 1_000_000L
                            val p = computeHoldProgress(elapsedMs, holdDurationMs)
                            progress.snapTo(p)
                            if (isHoldConfirmed(p)) {
                                confirmed = true
                                currentHaptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                currentOnConfirmed()
                                break
                            }
                        }
                    }
                    waitForUpOrCancellation()
                    holdJob.cancel()
                    scope.launch {
                        if (!confirmed) {
                            progress.animateTo(0f, SdmMotionDefaults.crispSpring())
                        }
                    }
                }
            }
            .padding(horizontal = 24.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = contentColor.copy(alpha = if (enabled) 1f else 0.5f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

// =============================================================================
// 4. Velocity Tilt
// =============================================================================

private const val VELOCITY_TILT_DEADZONE_PX_PER_SEC = 40f
private const val VELOCITY_TILT_FULL_SCALE_PX_PER_SEC = 2_500f

/**
 * Maps a horizontal velocity to a small, symmetric rotation in degrees.
 * Has a small deadzone and is strictly clamped to `±maxTiltDegrees`.
 */
fun computeVelocityTiltDegrees(
    velocityPxPerSec: Float,
    maxTiltDegrees: Float = 2.8f
): Float {
    if (velocityPxPerSec.isNaN() || maxTiltDegrees <= 0f) return 0f
    val magnitude = abs(velocityPxPerSec)
    if (magnitude <= VELOCITY_TILT_DEADZONE_PX_PER_SEC) return 0f
    val fraction = ((magnitude - VELOCITY_TILT_DEADZONE_PX_PER_SEC) /
        (VELOCITY_TILT_FULL_SCALE_PX_PER_SEC - VELOCITY_TILT_DEADZONE_PX_PER_SEC)).coerceIn(0f, 1f)
    val degrees = fraction * maxTiltDegrees
    return if (velocityPxPerSec < 0f) -degrees else degrees
}

// =============================================================================
// 5. Origin Aware Menu
// =============================================================================

@Composable
fun SdmOriginMenuContent(
    transformOrigin: TransformOrigin,
    content: @Composable ColumnScope.() -> Unit
) {
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val scale by animateFloatAsState(
        targetValue = if (entered) 1f else 0.90f,
        animationSpec = SdmMotionDefaults.crispSpring(),
        label = "sdmOriginMenuScale"
    )
    val alpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(durationMillis = 150, easing = LinearEasing),
        label = "sdmOriginMenuAlpha"
    )
    Column(
        modifier = Modifier.graphicsLayer {
            this.transformOrigin = transformOrigin
            scaleX = scale
            scaleY = scale
            this.alpha = alpha
        },
        content = content
    )
}

private const val SWIPE_TILT_MAX_DEGREES = 1.8f

/** Subtle visual-only tilt that follows the swipe-to-dismiss progress and settles back to `0f`. */
fun Modifier.sdmSwipeTilt(
    state: SwipeToDismissBoxState,
    maxDegrees: Float = SWIPE_TILT_MAX_DEGREES
): Modifier = graphicsLayer {
    val width = size.width
    if (width > 0f) {
        val offset = runCatching { state.requireOffset() }.getOrDefault(0f)
        val fraction = (offset / width * 4f).coerceIn(-1f, 1f)
        rotationZ = fraction * maxDegrees
    }
}