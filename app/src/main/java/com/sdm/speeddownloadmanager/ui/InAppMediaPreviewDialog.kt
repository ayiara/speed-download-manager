package com.sdm.speeddownloadmanager.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.view.SurfaceView
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.sdm.speeddownloadmanager.R
import com.sdm.speeddownloadmanager.SpeedDownloadApp
import com.sdm.speeddownloadmanager.engine.FileExporter
import com.sdm.speeddownloadmanager.engine.zip.LocalZipErrorReason
import com.sdm.speeddownloadmanager.engine.zip.LocalZipExtractProgress
import com.sdm.speeddownloadmanager.engine.zip.LocalZipExtractionResult
import com.sdm.speeddownloadmanager.engine.zip.LocalZipExtractor
import com.sdm.speeddownloadmanager.ui.theme.tabular
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipInputStream

enum class MediaPreviewKind {
    VIDEO,
    AUDIO,
    IMAGE,
    PDF,
    TEXT,
    ZIP,
    NONE
}

data class TextPreviewPayload(
    val text: String,
    val isTruncated: Boolean,
    val displayedBytes: Long
)

data class LocalZipPreviewEntry(
    val name: String,
    val sizeBytes: Long,
    val isDirectory: Boolean
)

data class LocalZipPreviewPayload(
    val entries: List<LocalZipPreviewEntry>,
    val totalUncompressedBytes: Long,
    val isTruncated: Boolean
)

object InAppMediaPreviewSupport {
    private val VIDEO_EXTENSIONS = setOf("mp4", "m4v", "mkv", "webm", "3gp", "ts", "mov")
    private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "opus", "ogg", "wav", "flac")
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp", "gif", "heic", "heif")
    private val TEXT_EXTENSIONS = setOf(
        "txt", "json", "xml", "csv", "tsv", "log", "md", "markdown",
        "srt", "vtt", "ass", "ssa", "sub", "html", "htm", "css", "js",
        "ts", "kt", "java", "py", "sh", "yaml", "yml", "toml", "ini", "conf", "properties"
    )

    const val MAX_TEXT_PREVIEW_BYTES = 256 * 1024 // 256 KB cap
    const val MAX_ZIP_PREVIEW_ENTRIES = 1_000
    val PLAYBACK_SPEEDS = listOf(0.5f, 1.0f, 1.25f, 1.5f, 2.0f)

    fun classifyPreviewKind(fileName: String, mimeType: String?): MediaPreviewKind {
        val normalizedMime = mimeType?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            normalizedMime.startsWith("video/") || ext in VIDEO_EXTENSIONS -> MediaPreviewKind.VIDEO
            normalizedMime.startsWith("audio/") || ext in AUDIO_EXTENSIONS -> MediaPreviewKind.AUDIO
            normalizedMime.startsWith("image/") || ext in IMAGE_EXTENSIONS -> MediaPreviewKind.IMAGE
            normalizedMime == "application/pdf" || ext == "pdf" -> MediaPreviewKind.PDF
            normalizedMime == "application/zip" ||
                normalizedMime == "application/x-zip-compressed" ||
                ext == "zip" -> MediaPreviewKind.ZIP
            normalizedMime.startsWith("text/") ||
                normalizedMime == "application/json" ||
                normalizedMime == "application/xml" ||
                normalizedMime == "application/javascript" ||
                ext in TEXT_EXTENSIONS -> MediaPreviewKind.TEXT
            else -> MediaPreviewKind.NONE
        }
    }

    fun nextPlaybackSpeed(current: Float): Float {
        val idx = PLAYBACK_SPEEDS.indexOfFirst { kotlin.math.abs(it - current) < 0.05f }
        return if (idx < 0) 1.0f else PLAYBACK_SPEEDS[(idx + 1) % PLAYBACK_SPEEDS.size]
    }

    fun readTruncatedUtf8Text(
        input: InputStream,
        maxBytes: Int = MAX_TEXT_PREVIEW_BYTES
    ): TextPreviewPayload {
        val safeMax = maxBytes.coerceAtLeast(1024)
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        var truncated = false
        while (true) {
            val remaining = safeMax - total
            if (remaining <= 0) {
                if (input.read() != -1) truncated = true
                break
            }
            val read = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (read <= 0) break
            out.write(buffer, 0, read)
            total += read
        }
        return TextPreviewPayload(
            text = out.toString(StandardCharsets.UTF_8.name()),
            isTruncated = truncated,
            displayedBytes = total.toLong()
        )
    }

    fun readLocalZipEntries(
        input: InputStream,
        maxEntries: Int = MAX_ZIP_PREVIEW_ENTRIES
    ): LocalZipPreviewPayload {
        val entries = ArrayList<LocalZipPreviewEntry>()
        var totalBytes = 0L
        var truncated = false
        ZipInputStream(input).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (entries.size >= maxEntries) {
                    truncated = true
                    break
                }
                val entrySize = entry.size.coerceAtLeast(0L)
                totalBytes += entrySize
                entries.add(
                    LocalZipPreviewEntry(
                        name = entry.name,
                        sizeBytes = entrySize,
                        isDirectory = entry.isDirectory
                    )
                )
                zis.closeEntry()
            }
        }
        return LocalZipPreviewPayload(
            entries = entries,
            totalUncompressedBytes = totalBytes,
            isTruncated = truncated
        )
    }
}

@Composable
fun InAppMediaPreviewDialog(
    item: DownloadItemUiModel,
    onDismiss: () -> Unit,
    onOpenExternally: (DownloadItemUiModel) -> Unit
) {
    val exportedUri = item.exportedUri
    if (exportedUri.isNullOrBlank()) {
        onDismiss()
        return
    }
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val previewKind = remember(item.fileName, item.mimeType) {
        InAppMediaPreviewSupport.classifyPreviewKind(item.fileName, item.mimeType)
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = Color(0xFF0E1117)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
            ) {
                // Top bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.action_close),
                            tint = Color.White
                        )
                    }
                    Text(
                        text = item.fileName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = {
                            coroutineScope.launch {
                                sharePreviewedFile(context, item)
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Share,
                            contentDescription = stringResource(R.string.media_preview_share),
                            tint = Color.White
                        )
                    }
                    IconButton(
                        onClick = {
                            onDismiss()
                            onOpenExternally(item)
                        }
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = stringResource(R.string.media_preview_open_external),
                            tint = Color.White
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    when (previewKind) {
                        MediaPreviewKind.IMAGE -> {
                            ZoomableImagePreview(uriString = exportedUri)
                        }

                        MediaPreviewKind.VIDEO,
                        MediaPreviewKind.AUDIO -> {
                            Media3AudioVideoPlayer(
                                uriString = exportedUri,
                                fileName = item.fileName,
                                isAudioOnly = previewKind == MediaPreviewKind.AUDIO
                            )
                        }

                        MediaPreviewKind.PDF -> {
                            NativePdfPreview(uriString = exportedUri)
                        }

                        MediaPreviewKind.TEXT -> {
                            TextFilePreview(uriString = exportedUri)
                        }

                        MediaPreviewKind.ZIP -> {
                            LocalZipArchivePreview(
                                uriString = exportedUri,
                                archiveFileName = item.fileName
                            )
                        }

                        MediaPreviewKind.NONE -> {
                            Text(
                                text = stringResource(R.string.media_preview_load_error),
                                color = Color.White.copy(alpha = 0.8f),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }
        }
    }
}

private sealed interface PdfRenderResult {
    data class Success(val pageCount: Int, val bitmap: Bitmap) : PdfRenderResult
    data object PasswordProtected : PdfRenderResult
    data object Corrupted : PdfRenderResult
    data object GenericError : PdfRenderResult
}

@Composable
private fun NativePdfPreview(uriString: String) {
    val context = LocalContext.current
    var pageIndex by remember(uriString) { mutableIntStateOf(0) }
    var pageCount by remember(uriString) { mutableIntStateOf(0) }
    var renderedBitmap by remember(uriString) { mutableStateOf<Bitmap?>(null) }
    var isLoading by remember(uriString) { mutableStateOf(true) }
    var errorResult by remember(uriString) { mutableStateOf<PdfRenderResult?>(null) }

    var scale by remember(uriString, pageIndex) { mutableFloatStateOf(1f) }
    var offset by remember(uriString, pageIndex) { mutableStateOf(Offset.Zero) }

    DisposableEffect(uriString) {
        onDispose {
            renderedBitmap = null
        }
    }

    LaunchedEffect(uriString, pageIndex) {
        isLoading = true
        errorResult = null
        val result = withContext(Dispatchers.IO) {
            renderPdfPage(context, uriString, pageIndex, maxWidthPx = 1440)
        }
        when (result) {
            is PdfRenderResult.Success -> {
                pageCount = result.pageCount
                renderedBitmap = result.bitmap
                errorResult = null
            }
            else -> {
                errorResult = result
                renderedBitmap = null
            }
        }
        isLoading = false
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center
        ) {
            when {
                isLoading && renderedBitmap == null -> CircularProgressIndicator(color = Color.White)
                errorResult != null || renderedBitmap == null -> {
                    val errorRes = when (errorResult) {
                        PdfRenderResult.PasswordProtected -> R.string.media_preview_pdf_password_protected
                        PdfRenderResult.Corrupted -> R.string.media_preview_pdf_corrupted
                        else -> R.string.media_preview_load_error
                    }
                    Text(
                        text = stringResource(errorRes),
                        color = Color.White.copy(alpha = 0.85f),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(horizontal = 24.dp)
                    )
                }
                else -> {
                    Image(
                        bitmap = renderedBitmap!!.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(uriString, pageIndex) {
                                detectTapGestures(
                                    onDoubleTap = {
                                        if (scale > 1.05f) {
                                            scale = 1f
                                            offset = Offset.Zero
                                        } else {
                                            scale = 2.2f
                                        }
                                    }
                                )
                            }
                            .pointerInput(uriString, pageIndex) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    val nextScale = (scale * zoom).coerceIn(1f, 4f)
                                    scale = nextScale
                                    offset = if (nextScale <= 1.01f) Offset.Zero else offset + pan
                                }
                            }
                            .graphicsLayer(
                                scaleX = scale,
                                scaleY = scale,
                                translationX = offset.x,
                                translationY = offset.y
                            )
                    )
                }
            }
        }

        if (pageCount > 0) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                shape = RoundedCornerShape(20.dp),
                color = Color.White.copy(alpha = 0.1f)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    IconButton(
                        onClick = { if (pageIndex > 0) pageIndex-- },
                        enabled = pageIndex > 0
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                            contentDescription = stringResource(R.string.media_preview_pdf_prev),
                            tint = if (pageIndex > 0) Color.White else Color.White.copy(alpha = 0.3f)
                        )
                    }

                    Text(
                        text = stringResource(R.string.media_preview_pdf_page, pageIndex + 1, pageCount),
                        style = MaterialTheme.typography.labelLarge.tabular(),
                        color = Color.White,
                        fontWeight = FontWeight.SemiBold
                    )

                    IconButton(
                        onClick = { if (pageIndex + 1 < pageCount) pageIndex++ },
                        enabled = pageIndex + 1 < pageCount
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = stringResource(R.string.media_preview_pdf_next),
                            tint = if (pageIndex + 1 < pageCount) Color.White else Color.White.copy(alpha = 0.3f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TextFilePreview(uriString: String) {
    val context = LocalContext.current
    val copiedMsg = stringResource(R.string.media_preview_text_copied)
    val state by produceState<Pair<Boolean, TextPreviewPayload?>>(initialValue = true to null, uriString) {
        val loaded = withContext(Dispatchers.IO) {
            try {
                context.contentResolver.openInputStream(uriString.toUri())?.use { input ->
                    InAppMediaPreviewSupport.readTruncatedUtf8Text(input)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
        }
        value = false to loaded
    }

    val (loading, payload) = state
    when {
        loading -> CircularProgressIndicator(color = Color.White)
        payload == null -> Text(
            text = stringResource(R.string.media_preview_load_error),
            color = Color.White.copy(alpha = 0.85f),
            style = MaterialTheme.typography.bodyMedium
        )
        else -> {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    if (payload.isTruncated) {
                        Text(
                            text = stringResource(
                                R.string.media_preview_text_truncated,
                                FormatUtils.formatBytes(payload.displayedBytes)
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFFFBBF24),
                            modifier = Modifier.weight(1f)
                        )
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                    TextButton(
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("preview", payload.text))
                            Toast.makeText(context, copiedMsg, Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.size(6.dp))
                        Text(
                            text = stringResource(R.string.action_copy),
                            color = Color.White
                        )
                    }
                }

                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = Color(0xFF161B22)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(14.dp)
                    ) {
                        Text(
                            text = payload.text,
                            color = Color(0xFFE6EDF3),
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace
                            )
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LocalZipArchivePreview(
    uriString: String,
    archiveFileName: String
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by produceState<Pair<Boolean, LocalZipPreviewPayload?>>(initialValue = true to null, uriString) {
        val loaded = withContext(Dispatchers.IO) {
            try {
                context.contentResolver.openInputStream(uriString.toUri())?.use { input ->
                    InAppMediaPreviewSupport.readLocalZipEntries(input)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
        }
        value = false to loaded
    }

    var selectedEntries by remember(uriString) { mutableStateOf<Set<String>>(emptySet()) }
    var isExtracting by remember(uriString) { mutableStateOf(false) }
    var extractProgress by remember(uriString) { mutableStateOf<LocalZipExtractProgress?>(null) }
    var extractResult by remember(uriString) { mutableStateOf<LocalZipExtractionResult?>(null) }
    var extractCancelled by remember(uriString) { mutableStateOf(false) }
    var extractJob by remember(uriString) { mutableStateOf<Job?>(null) }

    DisposableEffect(uriString) {
        onDispose {
            extractJob?.cancel()
            extractJob = null
        }
    }

    val (loading, payload) = state
    val extractableEntries = remember(payload) {
        payload?.entries?.filterNot { it.isDirectory }.orEmpty()
    }
    val allSelected = extractableEntries.isNotEmpty() &&
        selectedEntries.size == extractableEntries.size

    fun launchExtraction(selection: Set<String>?) {
        if (isExtracting) return
        val app = context.applicationContext as? SpeedDownloadApp
        extractResult = null
        extractCancelled = false
        extractProgress = null
        isExtracting = true
        val estimatedTotal = selection?.size ?: extractableEntries.size
        extractJob = scope.launch {
            try {
                val result = LocalZipExtractor.extractToPublicStorage(
                    context = context,
                    zipUriString = uriString,
                    archiveFileName = archiveFileName,
                    settingsRepository = app?.settingsRepository,
                    selectedEntries = selection,
                    estimatedTotalFiles = estimatedTotal,
                    onProgress = { progress ->
                        extractProgress = progress
                    }
                )
                extractResult = result
                if (result is LocalZipExtractionResult.Success && selection != null) {
                    selectedEntries = emptySet()
                }
            } catch (_: CancellationException) {
                extractCancelled = true
            } finally {
                isExtracting = false
                extractJob = null
            }
        }
    }

    when {
        loading -> CircularProgressIndicator(color = Color.White)
        payload == null -> Text(
            text = stringResource(R.string.media_preview_load_error),
            color = Color.White.copy(alpha = 0.85f),
            style = MaterialTheme.typography.bodyMedium
        )
        payload.entries.isEmpty() -> Text(
            text = stringResource(R.string.media_preview_zip_empty),
            color = Color.White.copy(alpha = 0.85f),
            style = MaterialTheme.typography.bodyMedium
        )
        else -> {
            Column(modifier = Modifier.fillMaxSize()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = Color.White.copy(alpha = 0.08f)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    R.string.media_preview_zip_summary,
                                    payload.entries.size,
                                    FormatUtils.formatBytes(payload.totalUncompressedBytes)
                                ),
                                style = MaterialTheme.typography.labelLarge.tabular(),
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold
                            )
                            if (payload.isTruncated) {
                                Text(
                                    text = stringResource(
                                        R.string.media_preview_zip_truncated,
                                        InAppMediaPreviewSupport.MAX_ZIP_PREVIEW_ENTRIES
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color(0xFFFBBF24)
                                )
                            }
                        }

                        if (extractableEntries.isNotEmpty() && !isExtracting) {
                            TextButton(
                                onClick = {
                                    selectedEntries = if (allSelected) {
                                        emptySet()
                                    } else {
                                        extractableEntries.map { it.name }.toSet()
                                    }
                                }
                            ) {
                                Text(
                                    text = stringResource(
                                        if (allSelected) {
                                            R.string.media_preview_zip_clear_selection
                                        } else {
                                            R.string.media_preview_zip_select_all
                                        }
                                    ),
                                    color = Color(0xFF93C5FD),
                                    style = MaterialTheme.typography.labelMedium
                                )
                            }
                        }
                    }
                }

                // Extraction progress banner
                if (isExtracting) {
                    val progress = extractProgress
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = Color(0xFF1E3A5F).copy(alpha = 0.85f)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (progress != null && progress.totalFiles > 0) {
                                        stringResource(
                                            R.string.media_preview_zip_extracting_progress,
                                            progress.completedFiles,
                                            progress.totalFiles
                                        )
                                    } else {
                                        stringResource(R.string.media_preview_zip_extracting_starting)
                                    },
                                    style = MaterialTheme.typography.labelMedium.tabular(),
                                    color = Color.White,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(
                                    onClick = { extractJob?.cancel() }
                                ) {
                                    Text(
                                        text = stringResource(R.string.action_cancel),
                                        color = Color(0xFFFCA5A5),
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                            }
                            if (progress != null && progress.totalFiles > 0) {
                                LinearProgressIndicator(
                                    progress = {
                                        (progress.completedFiles.toFloat() / progress.totalFiles.toFloat())
                                            .coerceIn(0f, 1f)
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    color = Color(0xFF60A5FA),
                                    trackColor = Color.White.copy(alpha = 0.15f)
                                )
                            } else {
                                LinearProgressIndicator(
                                    modifier = Modifier.fillMaxWidth(),
                                    color = Color(0xFF60A5FA),
                                    trackColor = Color.White.copy(alpha = 0.15f)
                                )
                            }
                            if (progress != null && progress.currentEntryName.isNotBlank()) {
                                Text(
                                    text = progress.currentEntryName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.75f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                } else if (extractCancelled) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = Color.White.copy(alpha = 0.12f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.media_preview_zip_extract_cancelled),
                                style = MaterialTheme.typography.bodySmall,
                                color = Color.White.copy(alpha = 0.85f),
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = { extractCancelled = false },
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.action_close),
                                    tint = Color.White.copy(alpha = 0.7f),
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                } else {
                    when (val result = extractResult) {
                        is LocalZipExtractionResult.Success -> {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0xFF064E3B).copy(alpha = 0.9f)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = null,
                                        tint = Color(0xFF34D399),
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Text(
                                            text = stringResource(
                                                R.string.media_preview_zip_extract_success,
                                                result.extractedCount,
                                                result.destinationDisplayPath
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = Color.White
                                        )
                                        if (result.skippedUnsafeCount > 0) {
                                            Text(
                                                text = stringResource(
                                                    R.string.media_preview_zip_extract_skipped_unsafe,
                                                    result.skippedUnsafeCount
                                                ),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = Color(0xFFFBBF24)
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = { extractResult = null },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = stringResource(R.string.action_close),
                                            tint = Color.White.copy(alpha = 0.7f),
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }

                        is LocalZipExtractionResult.Error -> {
                            val errorMsg = when (result.reason) {
                                LocalZipErrorReason.ENCRYPTED_OR_UNSUPPORTED ->
                                    stringResource(R.string.media_preview_zip_error_encrypted)
                                LocalZipErrorReason.CORRUPT_OR_INVALID ->
                                    stringResource(R.string.media_preview_zip_error_corrupt)
                                LocalZipErrorReason.ZIP_BOMB_LIMIT_EXCEEDED ->
                                    stringResource(R.string.media_preview_zip_error_bomb_limit)
                                LocalZipErrorReason.NO_EXTRACTABLE_ENTRIES ->
                                    stringResource(R.string.media_preview_zip_error_no_entries)
                                LocalZipErrorReason.STORAGE_FULL ->
                                    stringResource(R.string.media_preview_zip_error_storage_full)
                                LocalZipErrorReason.IO_ERROR ->
                                    stringResource(R.string.media_preview_zip_error_generic)
                            }
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp),
                                shape = RoundedCornerShape(12.dp),
                                color = Color(0xFF7F1D1D).copy(alpha = 0.9f)
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ErrorOutline,
                                        contentDescription = null,
                                        tint = Color(0xFFFCA5A5),
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Text(
                                        text = errorMsg,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.White,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = { extractResult = null },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Close,
                                            contentDescription = stringResource(R.string.action_close),
                                            tint = Color.White.copy(alpha = 0.7f),
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }

                        null -> Unit
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)
                ) {
                    items(payload.entries, key = { it.name }) { entry ->
                        val isSelected = !entry.isDirectory && entry.name in selectedEntries
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !entry.isDirectory && !isExtracting) {
                                    selectedEntries = if (isSelected) {
                                        selectedEntries - entry.name
                                    } else {
                                        selectedEntries + entry.name
                                    }
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (!entry.isDirectory) {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = { checked ->
                                        if (!isExtracting) {
                                            selectedEntries = if (checked) {
                                                selectedEntries + entry.name
                                            } else {
                                                selectedEntries - entry.name
                                            }
                                        }
                                    },
                                    enabled = !isExtracting,
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = Color(0xFF60A5FA),
                                        uncheckedColor = Color.White.copy(alpha = 0.55f),
                                        checkmarkColor = Color.Black
                                    ),
                                    modifier = Modifier.size(24.dp)
                                )
                            } else {
                                Spacer(modifier = Modifier.width(24.dp))
                            }
                            Icon(
                                imageVector = if (entry.isDirectory) Icons.Rounded.Folder else Icons.Rounded.Description,
                                contentDescription = null,
                                tint = if (entry.isDirectory) Color(0xFF60A5FA) else Color.White.copy(alpha = 0.75f),
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = entry.name,
                                color = Color.White,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (!entry.isDirectory) {
                                Text(
                                    text = FormatUtils.formatBytes(entry.sizeBytes),
                                    color = Color.White.copy(alpha = 0.7f),
                                    style = MaterialTheme.typography.labelSmall.tabular()
                                )
                            }
                        }
                        HorizontalDivider(color = Color.White.copy(alpha = 0.08f))
                    }
                }

                if (extractableEntries.isNotEmpty()) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding(),
                        color = Color.Black.copy(alpha = 0.8f)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedButton(
                                onClick = { launchExtraction(selection = null) },
                                enabled = !isExtracting,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.FolderZip,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.media_preview_zip_extract_all),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Button(
                                onClick = { launchExtraction(selection = selectedEntries) },
                                enabled = !isExtracting && selectedEntries.isNotEmpty(),
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.media_preview_zip_extract_selected,
                                        selectedEntries.size
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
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
private fun ZoomableImagePreview(uriString: String) {
    val context = LocalContext.current
    val bitmapState by produceState<Pair<Boolean, Bitmap?>>(initialValue = true to null, uriString) {
        val loaded = withContext(Dispatchers.IO) {
            decodeSampledBitmap(context, uriString, maxDimensionPx = 2048)
        }
        value = false to loaded
    }

    var scale by remember(uriString) { mutableFloatStateOf(1f) }
    var offset by remember(uriString) { mutableStateOf(Offset.Zero) }

    val (loading, bitmap) = bitmapState
    when {
        loading -> CircularProgressIndicator(color = Color.White)
        bitmap == null -> Text(
            text = stringResource(R.string.media_preview_load_error),
            color = Color.White.copy(alpha = 0.8f),
            style = MaterialTheme.typography.bodyMedium
        )
        else -> {
            Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(uriString) {
                        detectTapGestures(
                            onDoubleTap = {
                                if (scale > 1.05f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    scale = 2.5f
                                }
                            }
                        )
                    }
                    .pointerInput(uriString) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val nextScale = (scale * zoom).coerceIn(1f, 5f)
                            scale = nextScale
                            offset = if (nextScale <= 1.01f) {
                                Offset.Zero
                            } else {
                                offset + pan
                            }
                        }
                    }
                    .graphicsLayer(
                        scaleX = scale,
                        scaleY = scale,
                        translationX = offset.x,
                        translationY = offset.y
                    )
            )
        }
    }
}

@Composable
private fun Media3AudioVideoPlayer(
    uriString: String,
    fileName: String,
    isAudioOnly: Boolean
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val exoPlayer = remember(uriString) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(uriString.toUri()))
            prepare()
            playWhenReady = true
        }
    }

    var isPlaying by remember(uriString) { mutableStateOf(true) }
    var positionMs by remember(uriString) { mutableLongStateOf(0L) }
    var durationMs by remember(uriString) { mutableLongStateOf(0L) }
    var playbackSpeed by remember(uriString) { mutableFloatStateOf(1.0f) }
    var isMuted by remember(uriString) { mutableStateOf(false) }
    var hasError by remember(uriString) { mutableStateOf(false) }

    DisposableEffect(exoPlayer, lifecycleOwner) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val dur = exoPlayer.duration
                if (dur > 0L) durationMs = dur
            }

            override fun onPlayerError(error: PlaybackException) {
                hasError = true
            }
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                exoPlayer.pause()
            }
        }
        exoPlayer.addListener(listener)
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            exoPlayer.removeListener(listener)
            runCatching {
                exoPlayer.stop()
                exoPlayer.clearVideoSurface()
            }
            exoPlayer.release()
        }
    }

    LaunchedEffect(exoPlayer) {
        while (true) {
            positionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            val dur = exoPlayer.duration
            if (dur > 0L) durationMs = dur
            delay(250L)
        }
    }

    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            if (hasError) {
                Text(
                    text = stringResource(R.string.media_preview_load_error),
                    color = Color.White.copy(alpha = 0.85f),
                    style = MaterialTheme.typography.bodyMedium
                )
            } else if (isAudioOnly) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.padding(horizontal = 32.dp)
                ) {
                    Surface(
                        modifier = Modifier.size(120.dp),
                        shape = RoundedCornerShape(28.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.MusicNote,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(56.dp)
                            )
                        }
                    }
                    Text(
                        text = fileName,
                        color = Color.White,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(R.string.media_preview_audio_badge),
                        color = Color.White.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            } else {
                AndroidView(
                    factory = { ctx ->
                        SurfaceView(ctx).also { surfaceView ->
                            exoPlayer.setVideoSurfaceView(surfaceView)
                        }
                    },
                    onRelease = { surfaceView ->
                        runCatching { exoPlayer.clearVideoSurfaceView(surfaceView) }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Player controls bar
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            shape = RoundedCornerShape(20.dp),
            color = Color.White.copy(alpha = 0.1f)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val safeDuration = durationMs.coerceAtLeast(1L)
                val progress = (positionMs.toFloat() / safeDuration.toFloat()).coerceIn(0f, 1f)
                Slider(
                    value = progress,
                    onValueChange = { fraction ->
                        val seekTarget = (fraction * safeDuration).toLong()
                        positionMs = seekTarget
                        exoPlayer.seekTo(seekTarget)
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = FormatUtils.formatTimestamp(positionMs / 1000.0),
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = Color.White.copy(alpha = 0.85f)
                    )
                    Text(
                        text = FormatUtils.formatTimestamp(durationMs / 1000.0),
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = Color.White.copy(alpha = 0.85f)
                    )
                }

                Spacer(modifier = Modifier.height(2.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    TextButton(
                        onClick = {
                            val next = InAppMediaPreviewSupport.nextPlaybackSpeed(playbackSpeed)
                            playbackSpeed = next
                            exoPlayer.playbackParameters = PlaybackParameters(next)
                        }
                    ) {
                        Text(
                            text = stringResource(R.string.media_preview_speed_label, playbackSpeed.toString()),
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    IconButton(onClick = { exoPlayer.seekTo((exoPlayer.currentPosition - 10_000L).coerceAtLeast(0L)) }) {
                        Icon(
                            imageVector = Icons.Rounded.Replay10,
                            contentDescription = "-10s",
                            tint = Color.White
                        )
                    }

                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primary
                    ) {
                        IconButton(
                            onClick = {
                                if (exoPlayer.isPlaying) {
                                    exoPlayer.pause()
                                } else {
                                    if (exoPlayer.playbackState == Player.STATE_ENDED) {
                                        exoPlayer.seekTo(0L)
                                    }
                                    exoPlayer.play()
                                }
                            }
                        ) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary
                            )
                        }
                    }

                    IconButton(onClick = {
                        val target = (exoPlayer.currentPosition + 10_000L).coerceAtMost(safeDuration)
                        exoPlayer.seekTo(target)
                    }) {
                        Icon(
                            imageVector = Icons.Rounded.Forward10,
                            contentDescription = "+10s",
                            tint = Color.White
                        )
                    }

                    IconButton(
                        onClick = {
                            val nextMuted = !isMuted
                            isMuted = nextMuted
                            exoPlayer.volume = if (nextMuted) 0f else 1f
                        }
                    ) {
                        Icon(
                            imageVector = if (isMuted) {
                                Icons.AutoMirrored.Rounded.VolumeOff
                            } else {
                                Icons.AutoMirrored.Rounded.VolumeUp
                            },
                            contentDescription = null,
                            tint = Color.White
                        )
                    }
                }
            }
        }
    }
}

private suspend fun sharePreviewedFile(
    context: Context,
    item: DownloadItemUiModel
) {
    val resolved = withContext(Dispatchers.IO) {
        val rawUri = item.exportedUri?.takeIf { it.isNotBlank() } ?: return@withContext null
        val parsed = runCatching { rawUri.toUri() }.getOrNull() ?: return@withContext null
        val authority = "${context.packageName}.fileprovider"
        val shareUri: Uri = when {
            parsed.scheme.equals("file", ignoreCase = true) -> {
                val target = parsed.path?.let(::File)
                    ?.takeIf { it.exists() && it.isFile && it.canRead() }
                    ?: return@withContext null
                runCatching { FileProvider.getUriForFile(context, authority, target) }
                    .getOrNull() ?: return@withContext null
            }
            parsed.scheme.equals("content", ignoreCase = true) -> {
                if (!FileExporter.isExportedFileReadable(context, rawUri)) {
                    return@withContext null
                }
                parsed
            }
            else -> return@withContext null
        }
        val mime = item.mimeType
            .takeIf { it.isNotBlank() && it != "application/octet-stream" }
            ?: runCatching { context.contentResolver.getType(shareUri) }.getOrNull()
            ?: "*/*"
        shareUri to mime
    }

    if (resolved == null) {
        Toast.makeText(context, context.getString(R.string.msg_share_files_missing), Toast.LENGTH_SHORT).show()
        return
    }

    val (shareUri, mime) = resolved
    val shareIntent = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, shareUri)
        clipData = ClipData.newRawUri(null, shareUri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(
        shareIntent,
        context.getString(R.string.share_downloads_chooser_title)
    ).apply {
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    try {
        context.startActivity(chooser)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, context.getString(R.string.msg_no_app_to_share), Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(context, context.getString(R.string.msg_share_permission_denied), Toast.LENGTH_SHORT).show()
    } catch (_: Exception) {
        Toast.makeText(context, context.getString(R.string.msg_share_files_failed), Toast.LENGTH_SHORT).show()
    }
}

private fun renderPdfPage(
    context: Context,
    uriString: String,
    pageIndex: Int,
    maxWidthPx: Int
): PdfRenderResult {
    var pfd: ParcelFileDescriptor? = null
    var renderer: PdfRenderer? = null
    var page: PdfRenderer.Page? = null
    var bitmap: Bitmap? = null
    return try {
        pfd = context.contentResolver.openFileDescriptor(uriString.toUri(), "r")
            ?: return PdfRenderResult.Corrupted
        renderer = PdfRenderer(pfd)
        val count = renderer.pageCount
        if (count <= 0) return PdfRenderResult.Corrupted
        val safeIndex = pageIndex.coerceIn(0, count - 1)
        page = renderer.openPage(safeIndex)
        val pageWidth = page.width.coerceAtLeast(1)
        val pageHeight = page.height.coerceAtLeast(1)
        val scale = (maxWidthPx.toFloat() / pageWidth.toFloat()).coerceIn(1f, 3f)
        val targetWidth = (pageWidth * scale).toInt().coerceIn(1, maxWidthPx)
        val targetHeight = ((pageHeight.toFloat() / pageWidth.toFloat()) * targetWidth)
            .toInt()
            .coerceIn(1, 3200)
        val rendered = Bitmap.createBitmap(targetWidth, targetHeight, Bitmap.Config.ARGB_8888)
        bitmap = rendered
        val canvas = Canvas(rendered)
        canvas.drawColor(android.graphics.Color.WHITE)
        page.render(rendered, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        bitmap = null // ownership transferred to result
        PdfRenderResult.Success(pageCount = count, bitmap = rendered)
    } catch (_: SecurityException) {
        PdfRenderResult.PasswordProtected
    } catch (_: IOException) {
        PdfRenderResult.Corrupted
    } catch (_: OutOfMemoryError) {
        PdfRenderResult.GenericError
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        PdfRenderResult.GenericError
    } finally {
        runCatching { bitmap?.recycle() }
        runCatching { page?.close() }
        runCatching { renderer?.close() }
        runCatching { pfd?.close() }
    }
}

private const val MAX_PREVIEW_BITMAP_PIXELS = 4_194_304L // ~4 MP (~16 MB ARGB_8888)

internal fun computeSafeImageSampleSize(
    outWidth: Int,
    outHeight: Int,
    maxDimensionPx: Int,
    maxPixels: Long = MAX_PREVIEW_BITMAP_PIXELS
): Int {
    if (outWidth <= 0 || outHeight <= 0 || maxDimensionPx <= 0) return 1
    var sampleSize = 1L
    val w = outWidth.toLong()
    val h = outHeight.toLong()
    val maxDim = maxDimensionPx.toLong()
    while (sampleSize < Int.MAX_VALUE / 2) {
        val scaledW = (w / sampleSize).coerceAtLeast(1L)
        val scaledH = (h / sampleSize).coerceAtLeast(1L)
        val fitsDimension = scaledW <= maxDim && scaledH <= maxDim
        val fitsPixels = scaledW <= maxPixels / scaledH
        if (fitsDimension && fitsPixels) break
        sampleSize *= 2L
    }
    return sampleSize.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
}

private fun decodeSampledBitmap(
    context: Context,
    uriString: String,
    maxDimensionPx: Int
): Bitmap? {
    val uri = uriString.toUri()
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    try {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        return null
    }

    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val baseSampleSize = computeSafeImageSampleSize(bounds.outWidth, bounds.outHeight, maxDimensionPx)

    fun attemptDecode(sampleSize: Int, config: Bitmap.Config): Bitmap? {
        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = config
        }
        return context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        }
    }

    return try {
        attemptDecode(baseSampleSize, Bitmap.Config.ARGB_8888)
    } catch (_: OutOfMemoryError) {
        val fallbackSample = (baseSampleSize.toLong() * 2L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        try {
            attemptDecode(fallbackSample, Bitmap.Config.RGB_565)
        } catch (_: Throwable) {
            null
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }
}
