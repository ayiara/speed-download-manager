package com.sdm.speeddownloadmanager.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Hd
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Sd
import androidx.compose.material.icons.rounded.Subtitles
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import com.sdm.speeddownloadmanager.engine.dash.DashManifest
import com.sdm.speeddownloadmanager.ui.components.SdmMotionDefaults
import com.sdm.speeddownloadmanager.ui.components.SdmSkeletonBox
import com.sdm.speeddownloadmanager.ui.components.SdmSkeletonShimmer
import com.sdm.speeddownloadmanager.ui.theme.SdmTheme
import com.sdm.speeddownloadmanager.ui.theme.tabular

sealed class DashDialogState {
    data class Loading(
        val url: String
    ) : DashDialogState()

    data class Ready(
        val originalUrl: String,
        val manifest: DashManifest,
        val initialFileName: String,
        val initialThreadCount: Int = 4,
        val cookie: String? = null,
        val referer: String? = null,
        val userAgent: String? = null,
        val customHeadersJson: String = "",
        val sourcePageUrl: String? = null,
        val isConfirming: Boolean = false
    ) : DashDialogState() {
        val hasSessionHeaders: Boolean
            get() = !cookie.isNullOrBlank() || !referer.isNullOrBlank() || customHeadersJson.isNotBlank()
    }

    data class Error(
        val url: String,
        val message: String,
        val isLiveStream: Boolean = false,
        val isDrmProtected: Boolean = false
    ) : DashDialogState()
}

@Composable
fun DashQualityDialog(
    state: DashDialogState,
    onDismiss: () -> Unit,
    onConfirmDownload: (
        manifestUrl: String,
        selectedVideoTrackId: String?,
        selectedAudioTrackId: String?,
        fileName: String,
        threadCount: Int,
        knownTotalSegments: Int,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        sourcePageUrl: String?
    ) -> Unit
) {
    val isConfirming = (state as? DashDialogState.Ready)?.isConfirming == true
    var readyCanConfirm by remember { mutableStateOf(false) }
    var readyConfirmAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    AlertDialog(
        onDismissRequest = { if (!isConfirming) onDismiss() },
        icon = {
            when (state) {
                is DashDialogState.Loading -> {
                    Icon(imageVector = Icons.Rounded.Movie, contentDescription = null)
                }
                is DashDialogState.Error -> {
                    Icon(
                        imageVector = when {
                            state.isDrmProtected -> Icons.Rounded.Lock
                            state.isLiveStream -> Icons.Rounded.LiveTv
                            else -> Icons.Rounded.ErrorOutline
                        },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                }
                is DashDialogState.Ready -> {
                    Icon(imageVector = Icons.Rounded.Tune, contentDescription = null)
                }
            }
        },
        title = {
            Text(
                text = when (state) {
                    is DashDialogState.Loading -> stringResource(R.string.dash_loading_title)
                    is DashDialogState.Error -> when {
                        state.isDrmProtected -> stringResource(R.string.dash_drm_unsupported_title)
                        state.isLiveStream -> stringResource(R.string.dash_live_unsupported_title)
                        else -> stringResource(R.string.dash_error_title)
                    }
                    is DashDialogState.Ready -> stringResource(R.string.dash_choose_quality_title)
                }
            )
        },
        text = {
            AnimatedContent(
                targetState = state,
                contentKey = { it::class },
                transitionSpec = { SdmMotionDefaults.skeletonHandoffTransform(animateSize = true) },
                label = "dash_quality_dialog_handoff"
            ) { targetState ->
                when (targetState) {
                    is DashDialogState.Loading -> {
                        DashQualityLoadingSkeleton(url = targetState.url)
                    }
                    is DashDialogState.Error -> {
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
                    is DashDialogState.Ready -> {
                        DashReadyDialogBody(
                            state = targetState,
                            onConfirmDownload = onConfirmDownload,
                            onUpdateConfirmBinding = { canConfirm, confirmFn ->
                                readyCanConfirm = canConfirm
                                readyConfirmAction = confirmFn
                            }
                        )
                    }
                }
            }
        },
        confirmButton = {
            when (state) {
                is DashDialogState.Loading -> Unit
                is DashDialogState.Error -> {
                    Button(onClick = onDismiss) {
                        Text(stringResource(R.string.action_got_it))
                    }
                }
                is DashDialogState.Ready -> {
                    Button(
                        enabled = !state.isConfirming && readyCanConfirm && readyConfirmAction != null,
                        onClick = { readyConfirmAction?.invoke() }
                    ) {
                        if (state.isConfirming) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(R.string.dash_preparing_button))
                        } else {
                            Text(stringResource(R.string.dash_download_button))
                        }
                    }
                }
            }
        },
        dismissButton = {
            when (state) {
                is DashDialogState.Loading -> {
                    TextButton(onClick = onDismiss) {
                        Text(stringResource(R.string.action_cancel))
                    }
                }
                is DashDialogState.Error -> Unit
                is DashDialogState.Ready -> {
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
private fun DashQualityLoadingSkeleton(url: String) {
    val labelFractions = listOf(0.56f, 0.48f, 0.52f)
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
                        text = stringResource(R.string.dash_loading_body),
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
                    .fillMaxWidth(0.42f)
                    .height(12.dp),
                shape = RoundedCornerShape(4.dp)
            )

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                labelFractions.forEach { titleFraction ->
                    OutlinedCard(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        border = SdmTheme.cardBorder
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 9.dp),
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
                                            .height(13.dp),
                                        shape = RoundedCornerShape(5.dp)
                                    )
                                }
                                SdmSkeletonBox(
                                    modifier = Modifier
                                        .fillMaxWidth(0.38f)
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
private fun DashReadyDialogBody(
    state: DashDialogState.Ready,
    onConfirmDownload: (
        manifestUrl: String,
        selectedVideoTrackId: String?,
        selectedAudioTrackId: String?,
        fileName: String,
        threadCount: Int,
        knownTotalSegments: Int,
        cookie: String?,
        referer: String?,
        userAgent: String?,
        sourcePageUrl: String?
    ) -> Unit,
    onUpdateConfirmBinding: (canConfirm: Boolean, confirmFn: () -> Unit) -> Unit
) {
    val manifest = state.manifest
    val videoTracks = remember(manifest) { manifest.playableVideoTracks }
    val audioTracks = remember(manifest) { manifest.playableAudioTracks }

    // -1 represents Audio Only mode
    var selectedVideoIndex by remember(state.originalUrl) {
        mutableIntStateOf(if (videoTracks.isNotEmpty()) 0 else -1)
    }
    var selectedAudioIndex by remember(state.originalUrl) {
        mutableIntStateOf(if (audioTracks.isNotEmpty()) 0 else -1)
    }
    var fileName by remember(state.originalUrl, state.initialFileName) {
        mutableStateOf(
            if (videoTracks.isEmpty() && audioTracks.isNotEmpty()) {
                swapExtension(state.initialFileName, "m4a")
            } else {
                state.initialFileName
            }
        )
    }
    var threadCount by remember(state.originalUrl, state.initialThreadCount) {
        mutableIntStateOf(
            state.initialThreadCount.coerceIn(AppSettings.MIN_THREADS, AppSettings.MAX_THREADS)
        )
    }

    val isAudioOnly = selectedVideoIndex < 0
    val selectedVideo = videoTracks.getOrNull(selectedVideoIndex)
    val selectedAudio = audioTracks.getOrNull(selectedAudioIndex)

    val canConfirm = !state.isConfirming && (selectedVideo != null || selectedAudio != null)
    SideEffect {
        onUpdateConfirmBinding(canConfirm) {
            val totalSegments = (selectedVideo?.segments?.size ?: 0) +
                (selectedAudio?.segments?.size ?: 0)
            val targetExt = if (selectedVideo == null) "m4a" else "mp4"
            val resolvedName = swapExtension(
                fileName.trim().ifBlank { state.initialFileName },
                targetExt
            )
            onConfirmDownload(
                manifest.manifestUrl,
                selectedVideo?.id,
                selectedAudio?.id,
                resolvedName,
                threadCount,
                totalSegments,
                state.cookie,
                state.referer,
                state.userAgent,
                state.sourcePageUrl
            )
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

                if (manifest.subtitleTracks.isNotEmpty()) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Subtitles,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                text = stringResource(
                                    R.string.dash_subtitles_available,
                                    manifest.subtitleTracks.size
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                        }
                    }
                }

                // Video Quality Picker
                if (videoTracks.isNotEmpty()) {
                    val activeLocale = FormatUtils.currentLocale()
                    val durationSuffix = manifest.mediaPresentationDurationSeconds
                        ?.takeIf { it > 0.0 }
                        ?.let {
                            stringResource(
                                R.string.hls_duration_suffix,
                                FormatUtils.formatDuration(it, activeLocale)
                            )
                        }
                        .orEmpty()

                    Text(
                        text = stringResource(R.string.dash_video_section, videoTracks.size) + durationSuffix,
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        videoTracks.forEachIndexed { index, track ->
                            val isSelected = selectedVideoIndex == index
                            OutlinedCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !state.isConfirming) {
                                        selectedVideoIndex = index
                                        fileName = swapExtension(fileName, "mp4")
                                    },
                                shape = RoundedCornerShape(12.dp),
                                border = if (isSelected) {
                                    BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                                } else {
                                    SdmTheme.cardBorder
                                }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = isSelected,
                                        onClick = {
                                            if (!state.isConfirming) {
                                                selectedVideoIndex = index
                                                fileName = swapExtension(fileName, "mp4")
                                            }
                                        }
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            val isHd = (track.height ?: 0) >= 720
                                            Icon(
                                                imageVector = if (isHd) Icons.Rounded.Hd else Icons.Rounded.Sd,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                                tint = if (isSelected) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                }
                                            )
                                            Text(
                                                text = track.formattedResolutionWithDimensions ?: track.label,
                                                style = MaterialTheme.typography.bodyMedium.tabular(),
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        val details = buildList {
                                            track.codecShortLabel?.let { add(it) }
                                            track.bitrateLabel?.let { add(it) }
                                            track.estimatedSizeBytes?.let { add("~${FormatUtils.formatBytes(it)}") }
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
                                }
                            }
                        }

                        // Audio-Only Option Card
                        if (audioTracks.isNotEmpty()) {
                            OutlinedCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !state.isConfirming) {
                                        selectedVideoIndex = -1
                                        fileName = swapExtension(fileName, "m4a")
                                    },
                                shape = RoundedCornerShape(12.dp),
                                border = if (isAudioOnly) {
                                    BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                                } else {
                                    SdmTheme.cardBorder
                                }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = isAudioOnly,
                                        onClick = {
                                            if (!state.isConfirming) {
                                                selectedVideoIndex = -1
                                                fileName = swapExtension(fileName, "m4a")
                                            }
                                        }
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.AudioFile,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                                tint = if (isAudioOnly) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                }
                                            )
                                            Text(
                                                text = stringResource(R.string.dash_audio_only_title),
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                        Text(
                                            text = stringResource(R.string.dash_audio_only_subtitle),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        text = stringResource(R.string.dash_no_video_tracks),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                // Audio Track Picker
                if (audioTracks.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.dash_audio_section, audioTracks.size),
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        audioTracks.forEachIndexed { index, audio ->
                            val isSelected = selectedAudioIndex == index
                            OutlinedCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !state.isConfirming) {
                                        selectedAudioIndex = index
                                    },
                                shape = RoundedCornerShape(12.dp),
                                border = if (isSelected) {
                                    BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                                } else {
                                    SdmTheme.cardBorder
                                }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    RadioButton(
                                        selected = isSelected,
                                        onClick = {
                                            if (!state.isConfirming) {
                                                selectedAudioIndex = index
                                            }
                                        }
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            audio.displayLanguageBadge?.let { badge ->
                                                Surface(
                                                    shape = RoundedCornerShape(5.dp),
                                                    color = MaterialTheme.colorScheme.secondaryContainer
                                                ) {
                                                    Text(
                                                        text = badge,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        fontWeight = FontWeight.Bold,
                                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                    )
                                                }
                                            }
                                            Text(
                                                text = audio.displayTitle,
                                                style = MaterialTheme.typography.bodySmall.tabular(),
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        audio.estimatedSizeBytes?.let { bytes ->
                                            Text(
                                                text = "~${FormatUtils.formatBytes(bytes)}",
                                                style = MaterialTheme.typography.labelSmall.tabular(),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Output File Name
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

                // Parallel Threads Selector
                ThreadSelectorControl(
                    threadCount = threadCount,
                    onThreadCountChange = { threadCount = it },
                    enabled = !state.isConfirming,
                    title = stringResource(R.string.dialog_add_threads_label)
                )
            }
}

private fun swapExtension(name: String, targetExt: String): String {
    val trimmed = name.trim()
    if (trimmed.isEmpty()) return "dash_stream.$targetExt"
    val lower = trimmed.lowercase()
    return when {
        lower.endsWith(".$targetExt") -> trimmed
        lower.endsWith(".mp4") || lower.endsWith(".m4a") || lower.endsWith(".mpd") ->
            trimmed.substringBeforeLast('.') + ".$targetExt"
        else -> "$trimmed.$targetExt"
    }
}
