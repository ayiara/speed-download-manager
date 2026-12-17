package com.sdm.speeddownloadmanager.browser

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import android.webkit.WebView
import androidx.core.graphics.createBitmap
import androidx.core.graphics.scale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Strictly in-memory LRU cache for Speed Browser tab thumbnails and favicons.
 *
 * - Thumbnails are downscaled RGB_565 bitmaps (~250–300 KB each) and capped at [maxThumbnails].
 * - Favicons are downscaled to <= 64x64 and capped at [maxFavicons].
 * - Private tab entries are tracked in memory only, never persisted to disk, and removed
 *   immediately when closed or when the private session ends.
 */
class TabPreviewCache(
    maxThumbnails: Int = DEFAULT_MAX_THUMBNAILS,
    maxFavicons: Int = DEFAULT_MAX_FAVICONS
) {
    private val lock = Any()
    private val thumbnails = LruCache<String, Bitmap>(maxThumbnails.coerceAtLeast(1))
    private val favicons = LruCache<String, Bitmap>(maxFavicons.coerceAtLeast(1))
    private val privateTabIds = HashSet<String>()

    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()

    fun putThumbnail(tabId: String, bitmap: Bitmap, isPrivate: Boolean = false) {
        if (tabId.isBlank() || bitmap.isRecycled) return
        synchronized(lock) {
            thumbnails.put(tabId, bitmap)
            if (isPrivate) {
                privateTabIds.add(tabId)
            } else {
                privateTabIds.remove(tabId)
            }
            _version.value = _version.value + 1L
        }
    }

    fun getThumbnail(tabId: String): Bitmap? {
        if (tabId.isBlank()) return null
        return synchronized(lock) {
            thumbnails.get(tabId)?.takeUnless { it.isRecycled }
        }
    }

    fun putFavicon(tabId: String, bitmap: Bitmap, isPrivate: Boolean = false) {
        if (tabId.isBlank() || bitmap.isRecycled) return
        synchronized(lock) {
            favicons.put(tabId, bitmap)
            if (isPrivate) {
                privateTabIds.add(tabId)
            } else {
                privateTabIds.remove(tabId)
            }
            _version.value = _version.value + 1L
        }
    }

    fun getFavicon(tabId: String): Bitmap? {
        if (tabId.isBlank()) return null
        return synchronized(lock) {
            favicons.get(tabId)?.takeUnless { it.isRecycled }
        }
    }

    fun remove(tabId: String) {
        if (tabId.isBlank()) return
        synchronized(lock) {
            val removedThumb = thumbnails.remove(tabId) != null
            val removedFav = favicons.remove(tabId) != null
            val removedPriv = privateTabIds.remove(tabId)
            if (removedThumb || removedFav || removedPriv) {
                _version.value = _version.value + 1L
            }
        }
    }

    fun clearPrivateTabs(extraPrivateTabIds: Collection<String> = emptyList()) {
        synchronized(lock) {
            var changed = false
            val toClear = HashSet<String>(privateTabIds.size + extraPrivateTabIds.size)
            toClear.addAll(privateTabIds)
            toClear.addAll(extraPrivateTabIds)
            for (tabId in toClear) {
                if (thumbnails.remove(tabId) != null) changed = true
                if (favicons.remove(tabId) != null) changed = true
            }
            if (privateTabIds.isNotEmpty()) {
                privateTabIds.clear()
                changed = true
            }
            if (changed) {
                _version.value = _version.value + 1L
            }
        }
    }

    fun clearAll() {
        synchronized(lock) {
            val hadEntries = thumbnails.size() > 0 || favicons.size() > 0 || privateTabIds.isNotEmpty()
            thumbnails.evictAll()
            favicons.evictAll()
            privateTabIds.clear()
            if (hadEntries) {
                _version.value = _version.value + 1L
            }
        }
    }

    fun thumbnailCount(): Int = synchronized(lock) { thumbnails.size() }

    fun faviconCount(): Int = synchronized(lock) { favicons.size() }

    companion object {
        const val DEFAULT_MAX_THUMBNAILS = 16
        const val DEFAULT_MAX_FAVICONS = 32
        const val THUMBNAIL_TARGET_WIDTH_PX = 320
        const val THUMBNAIL_MAX_HEIGHT_PX = 440
        const val FAVICON_MAX_SIZE_PX = 64

        /**
         * Computes compact thumbnail dimensions preserving aspect ratio up to [targetWidthPx]
         * wide and capped at [maxHeightPx] tall.
         */
        fun computeThumbnailDimensions(
            sourceWidth: Int,
            sourceHeight: Int,
            targetWidthPx: Int = THUMBNAIL_TARGET_WIDTH_PX,
            maxHeightPx: Int = THUMBNAIL_MAX_HEIGHT_PX
        ): Pair<Int, Int>? {
            if (sourceWidth <= 0 || sourceHeight <= 0 || targetWidthPx <= 0 || maxHeightPx <= 0) {
                return null
            }
            val scale = minOf(1f, targetWidthPx.toFloat() / sourceWidth.toFloat())
            val outWidth = (sourceWidth * scale).roundToInt().coerceAtLeast(1)
            val outHeight = (sourceHeight * scale).roundToInt().coerceIn(1, maxHeightPx)
            return outWidth to outHeight
        }

        /**
         * Safely captures a downscaled RGB_565 viewport thumbnail of [webView].
         * Skips capture if the WebView is null, unattached, 0-sized, or showing about:blank.
         */
        fun captureWebViewThumbnail(
            webView: WebView?,
            targetWidthPx: Int = THUMBNAIL_TARGET_WIDTH_PX,
            maxHeightPx: Int = THUMBNAIL_MAX_HEIGHT_PX
        ): Bitmap? {
            if (webView == null || !webView.isAttachedToWindow) return null
            val width = webView.width
            val height = webView.height
            if (width <= 0 || height <= 0) return null

            val currentUrl = webView.url?.trim()
            if (currentUrl.isNullOrBlank() || currentUrl.equals("about:blank", ignoreCase = true)) {
                return null
            }

            val (outWidth, outHeight) = computeThumbnailDimensions(
                sourceWidth = width,
                sourceHeight = height,
                targetWidthPx = targetWidthPx,
                maxHeightPx = maxHeightPx
            ) ?: return null

            val scale = outWidth.toFloat() / width.toFloat()
            var bitmap: Bitmap? = null
            return runCatching {
                val created = createBitmap(outWidth, outHeight, Bitmap.Config.RGB_565)
                bitmap = created
                val canvas = Canvas(created)
                canvas.scale(scale, scale)
                canvas.translate(-webView.scrollX.toFloat(), -webView.scrollY.toFloat())
                webView.draw(canvas)
                created
            }.onFailure {
                runCatching { bitmap?.recycle() }
            }.getOrNull()
        }

        /**
         * Safely copies and downscales a WebView favicon bitmap to at most [maxSizePx] x [maxSizePx]
         * so WebView recycling its internal bitmap cannot invalidate our cache entry.
         */
        fun downscaleFavicon(
            icon: Bitmap?,
            maxSizePx: Int = FAVICON_MAX_SIZE_PX
        ): Bitmap? {
            if (icon == null || icon.isRecycled || icon.width <= 0 || icon.height <= 0 || maxSizePx <= 0) {
                return null
            }
            return runCatching {
                val longestEdge = max(icon.width, icon.height)
                if (longestEdge <= maxSizePx) {
                    icon.copy(Bitmap.Config.ARGB_8888, false)
                        ?: Bitmap.createBitmap(icon)
                } else {
                    val scale = maxSizePx.toFloat() / longestEdge.toFloat()
                    val targetWidth = (icon.width * scale).roundToInt().coerceAtLeast(1)
                    val targetHeight = (icon.height * scale).roundToInt().coerceAtLeast(1)
                    icon.scale(targetWidth, targetHeight)
                }
            }.getOrNull()
        }
    }
}

data class TabSegmentPartition(
    val normalTabs: List<BrowserTabState>,
    val privateTabs: List<BrowserTabState>
)

fun partitionTabsByPrivacy(tabs: List<BrowserTabState>): TabSegmentPartition {
    val normal = ArrayList<BrowserTabState>(tabs.size)
    val priv = ArrayList<BrowserTabState>()
    for (tab in tabs) {
        if (tab.isPrivate) {
            priv.add(tab)
        } else {
            normal.add(tab)
        }
    }
    return TabSegmentPartition(normalTabs = normal, privateTabs = priv)
}

fun filterTabsBySearchQuery(
    tabs: List<BrowserTabState>,
    query: String
): List<BrowserTabState> {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return tabs
    return tabs.filter { tab ->
        tab.title.contains(trimmed, ignoreCase = true) ||
            tab.url.contains(trimmed, ignoreCase = true) ||
            (AdBlocker.extractHost(tab.url)?.contains(trimmed, ignoreCase = true) == true)
    }
}

/**
 * Pure helper that moves the tab with [fromId] to the position of [toId].
 *
 * Enforces strict privacy-segment safety: reordering only occurs when both IDs exist,
 * are distinct, and share the exact same [BrowserTabState.isPrivate] flag.
 * Returns the original [tabs] instance unchanged on any no-op.
 */
fun reorderTabsById(
    tabs: List<BrowserTabState>,
    fromId: String,
    toId: String
): List<BrowserTabState> {
    if (fromId == toId) return tabs
    val fromIndex = tabs.indexOfFirst { it.tabId == fromId }
    val toIndex = tabs.indexOfFirst { it.tabId == toId }
    if (fromIndex == -1 || toIndex == -1) return tabs
    if (tabs[fromIndex].isPrivate != tabs[toIndex].isPrivate) return tabs

    val updated = tabs.toMutableList()
    val moved = updated.removeAt(fromIndex)
    updated.add(toIndex, moved)
    return updated
}
