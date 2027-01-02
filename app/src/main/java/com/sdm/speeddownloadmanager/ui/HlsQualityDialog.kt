package com.sdm.speeddownloadmanager.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Hd
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Sd
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.data.settings.AppSettings
import com.sdm.speeddownloadmanager.engine.hls.HlsAudioRendition
import com.sdm.speeddownloadmanager.engine.hls.HlsInspectionResult
import com.sdm.speeddownloadmanager.engine.hls.HlsPlaylistParser
import com.sdm.speeddownloadmanager.engine.hls.HlsVariant
import com.sdm.speeddownloadmanager.ui.components.SdmMotionDefaults
import com.sdm.speeddownloadmanager.ui.components.SdmSkeletonBox
import com.sdm.speeddownloadmanager.ui.components.SdmSkeletonShimmer
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.ui.theme.tabular
import kotlin.math.roundToInt

sealed class HlsDialogState {
    data class Loading(
        val url: String
    ) : HlsDialogState()

    data class Ready(
        val originalUrl: String,
        val inspection: HlsInspectionResult,
        val initialFileName: String,
        val initialThreadCount: Int = 4,
        val cookie: String? = null,
        val referer: String? = null,
        val userAgent: String? = null,
        val customHeadersJson: String = "",
        val sourcePageUrl: String? = null,
        val isConfirming: Boolean = false
    ) : HlsDialogState() {
        val hasSessionHeaders: Boolean
            get() = !cookie.isNullOrBlank() || !referer.isNullOrBlank() || customHeadersJson.isNotBlank()
    }

    data class Error(
        val url: String,
        val message: String,
        val isLiveStream: Boolean = false
    ) : HlsDialogState()
}

@Composable
fun HlsQualityDialog(
    state: HlsDialogState,
    onDismiss: () -> Unit,
    onConfirmDownload: (
        selectedMediaUrl: String,
        selectedAudioUrl: String?,
        fileName: String,
        threadCount: Int,
        knownTotalSegments: Int,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        sourcePageUrl: String?,
        trimStartSec: Double?,
        trimEndSec: Double?
    ) -> Unit
) {
    val isConfirming = (state as? HlsDialogState.Ready)?.isConfirming == true
    var readyConfirmAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var readyIsAudioOnly by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!isConfirming) onDismiss() },
        icon = {
            when (state) {
                is HlsDialogState.Loading -> {
                    Icon(imageVector = Icons.Rounded.Movie, contentDescription = null)
                }
                is HlsDialogState.Error -> {
                    Icon(
                        imageVector = if (state.isLiveStream) {
                            Icons.Rounded.LiveTv
                        } else {
                            Icons.Rounded.ErrorOutline
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                }
                is HlsDialogState.Ready -> {
                    Icon(
                        imageVector = when (state.inspection) {
                            is HlsInspectionResult.MasterPlaylist -> Icons.Rounded.Tune
                            is HlsInspectionResult.MediaPlaylist -> Icons.Rounded.Movie
                        },
                        contentDescription = null
                    )
                }
            }
        },
        title = {
            Text(
                text = when (state) {
                    is HlsDialogState.Loading -> stringResource(R.string.hls_loading_title)
                    is HlsDialogState.Error -> if (state.isLiveStream) {
                        stringResource(R.string.hls_live_unsupported_title)
                    } else {
                        stringResource(R.string.hls_error_title)
                    }
                    is HlsDialogState.Ready -> when (state.inspection) {
                        is HlsInspectionResult.MasterPlaylist -> stringResource(R.string.hls_choose_quality_title)
                        is HlsInspectionResult.MediaPlaylist -> stringResource(R.string.hls_download_mp4_title)
                    }
                }
            )
        },
        text = {
            AnimatedContent(
                targetState = state,
                contentKey = { it::class },
                transitionSpec = { SdmMotionDefaults.skeletonHandoffTransform(animateSize = true) },
                label = "hls_quality_dialog_handoff"
            ) { targetState ->
                when (targetState) {
                    is HlsDialogState.Loading -> {
                        HlsQualityLoadingSkeleton(url = targetState.url)
                    }
                    is HlsDialogState.Error -> {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = targetState.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = targetState.url,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    is HlsDialogState.Ready -> {
                        HlsReadyDialogBody(
                            state = targetState,
                            onConfirmDownload = onConfirmDownload,
                            onUpdateConfirmBinding = { isAudioOnly, confirmFn ->
                                readyIsAudioOnly = isAudioOnly
                                readyConfirmAction = confirmFn
                            }
                        )
                    }
                }
            }
        },
        confirmButton = {
            when (state) {
                is HlsDialogState.Loading -> Unit
                is HlsDialogState.Error -> {
                    Button(onClick = onDismiss) {
                        Text(stringResource(R.string.action_got_it))
                    }
                }
                is HlsDialogState.Ready -> {
                    Button(
                        enabled = !state.isConfirming && readyConfirmAction != null,
                        onClick = { readyConfirmAction?.invoke() }
                    ) {
                        if (state.isConfirming) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.hls_checking))
                        } else {
                            Text(
                                stringResource(
                                    if (readyIsAudioOnly) {
                                        R.string.hls_download_m4a
                                    } else {
                                        R.string.hls_download_mp4
                                    }
                                )
                            )
                        }
                    }
                }
            }
        },
        dismissButton = {
            when (state) {
                is HlsDialogState.Loading -> {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.action_cancel))
                    }
                }
                is HlsDialogState.Error -> Unit
                is HlsDialogState.Ready -> {
                    TextButton(
                        enabled = !state.isConfirming,
                        onClick = onDismiss
                    ) {
                        Text(stringResource(R.string.action_cancel))
                    }
                }
            }
        }
    )
}

@Composable
private fun HlsQualityLoadingSkeleton(url: String) {
    val labelFractions = listOf(0.55f, 0.48f, 0.60f)
    SdmSkeletonShimmer {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.2.dp
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.hls_loading_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = url,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            SdmSkeletonBox(
                modifier = Modifier
                    .fillMaxWidth(0.46f)
                    .height(12.dp),
                shape = RoundedCornerShape(4.dp)
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                labelFractions.forEach { titleFraction ->
                    OutlinedCard(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        border = SdmTheme.cardBorder
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SdmSkeletonBox(
                                modifier = Modifier.size(18.dp),
                                shape = CircleShape
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    SdmSkeletonBox(
                                        modifier = Modifier
                                            .width(42.dp)
                                            .height(16.dp),
                                        shape = RoundedCornerShape(5.dp)
                                    )
                                    SdmSkeletonBox(
                                        modifier = Modifier
                                            .fillMaxWidth(titleFraction)
                                            .height(14.dp),
                                        shape = RoundedCornerShape(5.dp)
                                    )
                                }
                                SdmSkeletonBox(
                                    modifier = Modifier
                                        .fillMaxWidth(0.40f)
                                        .height(10.dp),
                                    shape = RoundedCornerShape(4.dp)
                                )
                            }
                        }
                    }
                }
            }

            SdmSkeletonBox(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(10.dp)
            )
        }
    }
}

@Composable
private fun HlsReadyDialogBody(
    state: HlsDialogState.Ready,
    onConfirmDownload: (
        selectedMediaUrl: String,
        selectedAudioUrl: String?,
        fileName: String,
        threadCount: Int,
        knownTotalSegments: Int,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        sourcePageUrl: String?,
        trimStartSec: Double?,
        trimEndSec: Double?
    ) -> Unit,
    onUpdateConfirmBinding: (isAudioOnly: Boolean, confirmFn: () -> Unit) -> Unit
) {
    val inspection = state.inspection
    var selectedVariantIndex by remember(state.originalUrl) { mutableIntStateOf(0) }
    var selectedAudioOnlyUrl by remember(state.originalUrl) { mutableStateOf<String?>(null) }
    var fileName by remember(state.originalUrl, state.initialFileName) {
        mutableStateOf(state.initialFileName)
    }
    var threadCount by remember(state.originalUrl, state.initialThreadCount) {
        mutableIntStateOf(
            state.initialThreadCount.coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS)
        )
    }

    val audioOnlyOptions: List<HlsAudioRendition> = remember(inspection) {
        if (inspection is HlsInspectionResult.MasterPlaylist) {
            val fromRenditions = inspection.audioRenditions.filter { !it.uri.isNullOrBlank() }
            if (fromRenditions.isNotEmpty()) {
                fromRenditions.distinctBy { it.uri }
            } else {
                inspection.variants
                    .mapNotNull { it.audioPlaylistUrl?.takeIf { url -> url.isNotBlank() } }
                    .distinct()
                    .mapIndexed { idx, url ->
                        HlsAudioRendition(
                            groupId = "audio_$idx",
                            name = if (idx == 0) "" else "Audio ${idx + 1}",
                            uri = url
                        )
                    }
            }
        } else {
            emptyList()
        }
    }

    val selectedVariant: HlsVariant? = when (inspection) {
        is HlsInspectionResult.MasterPlaylist -> inspection.variants.getOrNull(selectedVariantIndex)
            ?: inspection.variants.firstOrNull()
        is HlsInspectionResult.MediaPlaylist -> null
    }

    val totalDurationSec: Double = when (inspection) {
        is HlsInspectionResult.MasterPlaylist ->
            (selectedVariant?.durationSeconds ?: inspection.totalDurationSeconds ?: 0.0).coerceAtLeast(0.0)
        is HlsInspectionResult.MediaPlaylist ->
            inspection.totalDurationSeconds.coerceAtLeast(0.0)
    }
    val isLive = when (inspection) {
        is HlsInspectionResult.MasterPlaylist -> inspection.isLiveStream
        is HlsInspectionResult.MediaPlaylist -> inspection.isLiveStream
    }
    val canTrim = !isLive && totalDurationSec >= 2.0

    val fullEstimatedBytes: Long? = when (inspection) {
        is HlsInspectionResult.MasterPlaylist -> selectedVariant?.estimatedSizeBytes
        is HlsInspectionResult.MediaPlaylist -> inspection.estimatedSizeBytes
    }
    val isEstimatedSize: Boolean = when (inspection) {
        is HlsInspectionResult.MasterPlaylist -> selectedVariant?.isEstimatedSize ?: true
        is HlsInspectionResult.MediaPlaylist -> inspection.isEstimatedSize
    }

    var trimEnabled by remember(state.originalUrl) { mutableStateOf(false) }
    var trimRange by remember(state.originalUrl, totalDurationSec) {
        mutableStateOf(0f..totalDurationSec.toFloat().coerceAtLeast(1f))
    }

    LaunchedEffect(totalDurationSec) {
        if (totalDurationSec >= 2.0) {
            val maxF = totalDurationSec.toFloat()
            val start = trimRange.start.coerceIn(0f, (maxF - 1f).coerceAtLeast(0f))
            val end = trimRange.endInclusive.coerceIn((start + 1f).coerceAtMost(maxF), maxF)
            trimRange = start..end
        } else {
            trimEnabled = false
        }
    }

    SideEffect {
        onUpdateConfirmBinding(selectedAudioOnlyUrl != null) {
            val effectiveName = fileName.trim().ifEmpty { state.initialFileName }
            val effectiveTrimStart = if (canTrim && trimEnabled &&
                (trimRange.start > 0.5f || trimRange.endInclusive < totalDurationSec.toFloat() - 0.5f)
            ) {
                trimRange.start.toDouble()
            } else {
                null
            }
            val effectiveTrimEnd = if (effectiveTrimStart != null) {
                trimRange.endInclusive.toDouble()
            } else {
                null
            }

            when (inspection) {
                is HlsInspectionResult.MasterPlaylist -> {
                    val selection = resolveHlsMasterSelection(
                        master = inspection,
                        selectedVariantIndex = selectedVariantIndex,
                        selectedAudioOnlyUrl = selectedAudioOnlyUrl,
                        requestedFileName = effectiveName
                    )
                    onConfirmDownload(
                        selection.mediaUrl,
                        selection.audioPlaylistUrl,
                        selection.fileName,
                        threadCount,
                        0,
                        state.cookie,
                        state.referer,
                        state.userAgent,
                        state.sourcePageUrl,
                        effectiveTrimStart,
                        effectiveTrimEnd
                    )
                }

                is HlsInspectionResult.MediaPlaylist -> {
                    onConfirmDownload(
                        inspection.playlistUrl,
                        null,
                        effectiveName,
                        threadCount,
                        if (effectiveTrimStart != null) 0 else inspection.segments.size,
                        state.cookie,
                        state.referer,
                        state.userAgent,
                        state.sourcePageUrl,
                        effectiveTrimStart,
                        effectiveTrimEnd
                    )
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
                if (state.hasSessionHeaders) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.VerifiedUser,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                text = stringResource(R.string.hls_session_hint),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                }

                when (inspection) {
                    is HlsInspectionResult.MasterPlaylist -> {
                        val activeLocale = FormatUtils.currentLocale()
                        val durationSuffix = inspection.totalDurationSeconds
                            ?.takeIf { it > 0.0 }
                            ?.let {
                                stringResource(
                                    R.string.hls_duration_suffix,
                                    FormatUtils.formatDuration(it, activeLocale)
                                )
                            }
                            .orEmpty()
                        Text(
                            text = stringResource(R.string.hls_variants_available, inspection.variants.size) + durationSuffix,
                            style = MaterialTheme.typography.labelMedium.tabular(),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 260.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            inspection.variants.forEachIndexed { index, variant ->
                                VariantOptionRow(
                                    variant = variant,
                                    selected = selectedAudioOnlyUrl == null && selectedVariantIndex == index,
                                    enabled = !state.isConfirming,
                                    onSelect = {
                                        selectedVariantIndex = index
                                        if (selectedAudioOnlyUrl != null) {
                                            selectedAudioOnlyUrl = null
                                            if (fileName.endsWith(".m4a", ignoreCase = true)) {
                                                fileName = fileName.dropLast(4) + ".mp4"
                                            }
                                        }
                                    }
                                )
                            }
                            audioOnlyOptions.forEach { audioRendition ->
                                val audioUri = audioRendition.uri ?: return@forEach
                                AudioOnlyOptionRow(
                                    rendition = audioRendition,
                                    selected = selectedAudioOnlyUrl == audioUri,
                                    enabled = !state.isConfirming,
                                    onSelect = {
                                        selectedAudioOnlyUrl = audioUri
                                        if (fileName.endsWith(".mp4", ignoreCase = true)) {
                                            fileName = fileName.dropLast(4) + ".m4a"
                                        }
                                    }
                                )
                            }
                        }
                    }

                    is HlsInspectionResult.MediaPlaylist -> {
                        OutlinedCard(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            border = SdmTheme.cardBorder
                        ) {
                            Column(
                                modifier = Modifier.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.hls_vod_summary_title),
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                                val activeLocale = FormatUtils.currentLocale()
                                val sizePart = inspection.estimatedSizeBytes
                                    ?.takeIf { it > 0L }
                                    ?.let { size ->
                                        val prefix = if (inspection.isEstimatedSize) "~" else ""
                                        " • $prefix${FormatUtils.formatBytes(size, activeLocale)}"
                                    }
                                    .orEmpty()
                                Text(
                                    text = stringResource(
                                        R.string.hls_vod_summary_body,
                                        inspection.segments.size,
                                        FormatUtils.formatDuration(inspection.totalDurationSeconds, activeLocale),
                                        sizePart
                                    ),
                                    style = MaterialTheme.typography.bodyMedium.tabular(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    inspection.resolutionHint?.takeIf { it.isNotBlank() }?.let { res ->
                                        val resHeight = Regex("(\\d+)p", RegexOption.IGNORE_CASE)
                                            .find(res)?.groupValues?.getOrNull(1)?.toIntOrNull()
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.primary
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                                            ) {
                                                Icon(
                                                    imageVector = when {
                                                        resHeight != null && resHeight >= 720 -> Icons.Rounded.Hd
                                                        resHeight != null -> Icons.Rounded.Sd
                                                        else -> Icons.Rounded.Tune
                                                    },
                                                    contentDescription = null,
                                                    modifier = Modifier.size(12.dp),
                                                    tint = MaterialTheme.colorScheme.onPrimary
                                                )
                                                Text(
                                                    text = res,
                                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = MaterialTheme.colorScheme.onPrimary
                                                )
                                            }
                                        }
                                    }
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer
                                    ) {
                                        Text(
                                            text = if (inspection.hasInitSegment) "fMP4 (.m4s)" else "MPEG-TS (.ts)",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                    if (inspection.isEncrypted) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.secondaryContainer
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Lock,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(12.dp),
                                                    tint = MaterialTheme.colorScheme.onSecondaryContainer
                                                )
                                                Text(
                                                    text = "AES-128",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Medium,
                                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Smart Trim Section (VOD only)
                if (canTrim) {
                    SmartTrimCard(
                        enabled = trimEnabled,
                        controlsEnabled = !state.isConfirming,
                        totalDurationSec = totalDurationSec,
                        range = trimRange,
                        fullEstimatedBytes = fullEstimatedBytes,
                        isEstimatedSize = isEstimatedSize,
                        onToggle = { checked ->
                            trimEnabled = checked
                            if (checked && trimRange.endInclusive <= trimRange.start) {
                                trimRange = 0f..totalDurationSec.toFloat()
                            }
                        },
                        onRangeChange = { trimRange = it }
                    )
                }

                OutlinedTextField(
                    value = fileName,
                    onValueChange = { fileName = it },
                    enabled = !state.isConfirming,
                    label = { Text(stringResource(R.string.hls_output_filename_label)) },
                    placeholder = { Text(state.initialFileName) },
                    singleLine = true,
                    colors = SdmTheme.outlinedTextFieldColors(),
                    modifier = Modifier.fillMaxWidth()
                )

                ThreadSelectorControl(
                    threadCount = threadCount,
                    onThreadCountChange = { threadCount = it },
                    enabled = !state.isConfirming,
                    title = stringResource(R.string.dialog_add_threads_label),
                    helperText = stringResource(R.string.hls_threads_helper)
                )
            }
}

@Composable
private fun SmartTrimCard(
    enabled: Boolean,
    controlsEnabled: Boolean,
    totalDurationSec: Double,
    range: ClosedFloatingPointRange<Float>,
    fullEstimatedBytes: Long?,
    isEstimatedSize: Boolean,
    onToggle: (Boolean) -> Unit,
    onRangeChange: (ClosedFloatingPointRange<Float>) -> Unit
) {
    val maxF = totalDurationSec.toFloat().coerceAtLeast(2f)
    val clipDurationSec = (range.endInclusive - range.start).toDouble().coerceAtLeast(1.0)
    val ratio = (clipDurationSec / totalDurationSec).coerceIn(0.0, 1.0)
    val trimmedEstimatedBytes = fullEstimatedBytes?.takeIf { it > 0L }?.let { (it * ratio).toLong() }

    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        border = SdmTheme.cardBorder
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ContentCut,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = stringResource(R.string.hls_trim_title),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = stringResource(R.string.hls_trim_subtitle),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Switch(
                    checked = enabled,
                    enabled = controlsEnabled,
                    onCheckedChange = onToggle,
                    colors = SdmTheme.switchColors()
                )
            }

            AnimatedVisibility(visible = enabled) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    RangeSlider(
                        value = range,
                        onValueChange = { next ->
                            val s = next.start.coerceIn(0f, (maxF - 1f).coerceAtLeast(0f))
                            val e = next.endInclusive.coerceIn((s + 1f).coerceAtMost(maxF), maxF)
                            onRangeChange(s..e)
                        },
                        valueRange = 0f..maxF,
                        enabled = controlsEnabled,
                        modifier = Modifier.fillMaxWidth()
                    )

                    // Start fine adjustment (-5s / +5s)
                    TrimAdjustRow(
                        label = stringResource(R.string.hls_trim_start),
                        timeText = FormatUtils.formatTimestamp(range.start.toDouble()),
                        enabled = controlsEnabled,
                        canMinus = range.start > 0f,
                        canPlus = range.start + 1f < range.endInclusive,
                        onMinus = {
                            val nextStart = (range.start - 5f).coerceAtLeast(0f)
                            onRangeChange(nextStart..range.endInclusive)
                        },
                        onPlus = {
                            val nextStart = (range.start + 5f).coerceAtMost((range.endInclusive - 1f).coerceAtLeast(0f))
                            onRangeChange(nextStart..range.endInclusive)
                        }
                    )

                    // End fine adjustment (-5s / +5s)
                    TrimAdjustRow(
                        label = stringResource(R.string.hls_trim_end),
                        timeText = FormatUtils.formatTimestamp(range.endInclusive.toDouble()),
                        enabled = controlsEnabled,
                        canMinus = range.endInclusive - 1f > range.start,
                        canPlus = range.endInclusive < maxF,
                        onMinus = {
                            val nextEnd = (range.endInclusive - 5f).coerceAtLeast((range.start + 1f).coerceAtMost(maxF))
                            onRangeChange(range.start..nextEnd)
                        },
                        onPlus = {
                            val nextEnd = (range.endInclusive + 5f).coerceAtMost(maxF)
                            onRangeChange(range.start..nextEnd)
                        }
                    )

                    // Clip duration + estimated savings
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.hls_trim_clip_duration,
                                    FormatUtils.formatTimestamp(clipDurationSec)
                                ),
                                style = MaterialTheme.typography.labelMedium.tabular(),
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                            if (trimmedEstimatedBytes != null) {
                                Text(
                                    text = stringResource(
                                        if (isEstimatedSize) R.string.hls_trim_est_size else R.string.hls_trim_est_size_exact,
                                        FormatUtils.formatBytes(trimmedEstimatedBytes),
                                        FormatUtils.formatBytes(fullEstimatedBytes)
                                    ),
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.88f)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TrimAdjustRow(
    label: String,
    timeText: String,
    enabled: Boolean,
    canMinus: Boolean,
    canPlus: Boolean,
    onMinus: () -> Unit,
    onPlus: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = timeText,
                style = MaterialTheme.typography.labelLarge.tabular(),
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(
                onClick = onMinus,
                enabled = enabled && canMinus,
                shape = RoundedCornerShape(10.dp),
                color = if (enabled && canMinus) {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f)
                },
                contentColor = if (enabled && canMinus) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                },
                border = BorderStroke(
                    width = 1.dp,
                    color = if (enabled && canMinus) {
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    }
                ),
                modifier = Modifier.heightIn(min = 44.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "-5s",
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Surface(
                onClick = onPlus,
                enabled = enabled && canPlus,
                shape = RoundedCornerShape(10.dp),
                color = if (enabled && canPlus) {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f)
                },
                contentColor = if (enabled && canPlus) {
                    MaterialTheme.colorScheme.onSurface
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                },
                border = BorderStroke(
                    width = 1.dp,
                    color = if (enabled && canPlus) {
                        MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)
                    } else {
                        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                    }
                ),
                modifier = Modifier.heightIn(min = 44.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "+5s",
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun VariantOptionRow(
    variant: HlsVariant,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onSelect),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        },
        border = if (selected) {
            BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        } else {
            SdmTheme.cardBorder
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RadioButton(
                selected = selected,
                onClick = if (enabled) onSelect else null
            )
            Column(modifier = Modifier.weight(1f)) {
                val activeLocale = FormatUtils.currentLocale()
                val resolutionHeading = variant.formattedResolutionWithDimensions
                    ?: variant.label.ifBlank { stringResource(R.string.hls_standard_quality) }
                val primaryHeadline = buildString {
                    append(resolutionHeading)
                    variant.estimatedSizeBytes?.takeIf { it > 0L }?.let { sizeBytes ->
                        val prefix = if (variant.isEstimatedSize) "~" else ""
                        append(" • ")
                        append(prefix)
                        append(FormatUtils.formatBytes(sizeBytes, activeLocale))
                    }
                }
                Text(
                    text = primaryHeadline,
                    style = MaterialTheme.typography.bodyMedium.tabular(),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val displayBitrate = variant.averageBandwidth?.takeIf { it > 0L } ?: variant.bandwidth
                val details = buildList {
                    if (variant.formattedResolutionWithDimensions != null) {
                        HlsVariant.formatBitrate(displayBitrate)?.let { add(it) }
                    }
                    variant.frameRate?.let { fps ->
                        if (fps > 0.0) add("${fps.roundToInt()} fps")
                    }
                }.joinToString(" • ")
                if (details.isNotEmpty()) {
                    Text(
                        text = details,
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            val height = variant.height
            Icon(
                imageVector = when {
                    height != null && height >= 720 -> Icons.Rounded.Hd
                    height != null && height > 0 -> Icons.Rounded.Sd
                    else -> Icons.Rounded.Tune
                },
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
    }
}

@Composable
private fun AudioOnlyOptionRow(
    rendition: HlsAudioRendition,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onSelect),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        } else {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
        },
        border = if (selected) {
            BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        } else {
            SdmTheme.cardBorder
        }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            RadioButton(
                selected = selected,
                onClick = if (enabled) onSelect else null
            )
            Column(modifier = Modifier.weight(1f)) {
                val trackLabel = listOfNotNull(
                    rendition.name.takeIf { it.isNotBlank() && !it.equals("Default", ignoreCase = true) },
                    rendition.language?.takeIf { it.isNotBlank() }
                ).distinctBy { it.lowercase() }.joinToString(" • ")
                Text(
                    text = stringResource(R.string.hls_audio_only_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (trackLabel.isNotBlank()) {
                        stringResource(R.string.hls_audio_only_subtitle_with_label, trackLabel)
                    } else {
                        stringResource(R.string.hls_audio_only_subtitle)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = Icons.Rounded.Audiotrack,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
    }
}

internal data class HlsMasterSelectionResult(
    val mediaUrl: String,
    val audioPlaylistUrl: String?,
    val fileName: String,
    val isAudioOnly: Boolean
)

internal fun resolveHlsMasterSelection(
    master: HlsInspectionResult.MasterPlaylist,
    selectedVariantIndex: Int,
    selectedAudioOnlyUrl: String?,
    requestedFileName: String
): HlsMasterSelectionResult {
    val cleanAudioOnly = selectedAudioOnlyUrl?.trim()?.takeIf { it.isNotEmpty() }
    if (cleanAudioOnly != null) {
        val audioFileName = if (requestedFileName.endsWith(".mp4", ignoreCase = true)) {
            requestedFileName.dropLast(4) + ".m4a"
        } else {
            requestedFileName
        }
        return HlsMasterSelectionResult(
            mediaUrl = cleanAudioOnly,
            audioPlaylistUrl = null,
            fileName = audioFileName,
            isAudioOnly = true
        )
    }

    val chosen = master.variants.getOrNull(selectedVariantIndex)
        ?: master.variants.first()
    val hasAnyExplicitAudioGroup = master.variants.any { !it.audioGroupId.isNullOrBlank() }
    val resolvedAudioUrl = chosen.audioPlaylistUrl?.trim()?.takeIf { it.isNotEmpty() }
        ?: HlsPlaylistParser.resolveDefaultAudioPlaylistUrl(
            audioGroupId = chosen.audioGroupId,
            audioRenditions = master.audioRenditions,
            variantCodecs = chosen.codecs,
            allowFallbackWhenGroupMissing = !hasAnyExplicitAudioGroup
        )
    val videoFileName = if (requestedFileName.endsWith(".m4a", ignoreCase = true)) {
        requestedFileName.dropLast(4) + ".mp4"
    } else {
        requestedFileName
    }
    return HlsMasterSelectionResult(
        mediaUrl = chosen.url,
        audioPlaylistUrl = resolvedAudioUrl,
        fileName = videoFileName,
        isAudioOnly = false
    )
}


