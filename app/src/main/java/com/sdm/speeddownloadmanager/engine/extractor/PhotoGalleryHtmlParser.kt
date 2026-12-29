package com.sdm.speeddownloadmanager.engine.extractor

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URI
import java.util.Locale

/**
 * Immutable representation of a single slide (photo, or mixed carousel video) extracted from a
 * TikTok Photo Mode slideshow or Instagram photo/carousel post.
 */
data class ExtractedPhotoItem(
    val id: String,
    val imageUrl: String,
    val thumbnailUrl: String? = null,
    val width: Int? = null,
    val height: Int? = null,
    val extension: String = "jpg",
    val isVideo: Boolean = false
)

/**
 * Optional background music track attached to a TikTok Photo Mode slideshow.
 */
data class ExtractedAudioItem(
    val url: String,
    val title: String? = null,
    val extension: String = "mp3",
    val httpHeaders: Map<String, String> = emptyMap()
)

/**
 * Extracted photo or multi-slide carousel gallery returned alongside video/playlist results.
 */
data class PhotoGalleryResult(
    val id: String,
    val platform: String,
    val title: String,
    val author: String?,
    val webpageUrl: String,
    val items: List<ExtractedPhotoItem>,
    val backgroundAudio: ExtractedAudioItem? = null,
    val httpHeaders: Map<String, String> = emptyMap(),
    val extractionSource: String? = null,
    val hasCarouselHint: Boolean = false,
    val parsedScopeKey: String? = null
)

enum class ExtractorAccessErrorKind {
    LOGIN_REQUIRED,
    PRIVATE_POST,
    UNSUPPORTED_URL
}

/**
 * Structured access failure returned when an extractor target is genuinely private, login-walled,
 * or unsupported (rather than surfacing raw `yt-dlp` developer/bug-report boilerplate).
 */
class ExtractorAccessException(
    val kind: ExtractorAccessErrorKind,
    val platform: String? = null,
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)

/**
 * Pure-Kotlin (`org.json`) parser for TikTok Photo Mode (`__UNIVERSAL_DATA_FOR_REHYDRATION__` /
 * `SIGI_STATE`) and Instagram Photo/Carousel (GraphQL `edge_sidecar_to_children`, REST
 * `carousel_media`/`image_versions2`, embed HTML, and `og:image`) payloads.
 *
 * Shared by the Kotlin extractor, silent offscreen WebView fallback, and JVM unit tests.
 */
object PhotoGalleryHtmlParser {

    const val PLATFORM_TIKTOK = "tiktok"
    const val PLATFORM_INSTAGRAM = "instagram"
    const val PLATFORM_PINTEREST = "pinterest"
    const val PLATFORM_X = "x"

    const val SOURCE_EMBED_GQL = "embed_gql"
    const val SOURCE_WEB_JSON = "web_json"
    const val SOURCE_WEBVIEW_JSON = "webview_json"
    const val SOURCE_WEBVIEW_DOM = "webview_dom"
    const val SOURCE_OG_IMAGE_FALLBACK = "og_image_fallback"
    const val SOURCE_TIKTOK_HTTP_JSON = "tiktok_http_json"
    const val SOURCE_TIKTOK_PYTHON_JSON = "tiktok_python_json"
    const val SOURCE_PINTEREST_HTTP_HTML = "pinterest_http_html"
    const val SOURCE_X_SYNDICATION_JSON = "x_syndication_json"
    const val SOURCE_X_FXTWITTER_JSON = "x_fxtwitter_json"
    const val SOURCE_X_VXTWITTER_JSON = "x_vxtwitter_json"
    const val SOURCE_X_HTML = "x_html"

    private val TIKTOK_UNIVERSAL_SCRIPT_REGEX = Regex(
        pattern = """<script[^>]*id=["']__UNIVERSAL_DATA_FOR_REHYDRATION__["'][^>]*>(.*?)</script>""",
        options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val TIKTOK_SIGI_SCRIPT_REGEX = Regex(
        pattern = """<script[^>]*id=["']SIGI_STATE["'][^>]*>(.*?)</script>""",
        options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val INSTAGRAM_SHORTCODE_REGEX = Regex(
        pattern = """/(?:p|reel|reels|tv)/([A-Za-z0-9_-]+)""",
        option = RegexOption.IGNORE_CASE
    )
    private val INSTAGRAM_ADDITIONAL_DATA_START_REGEX = Regex(
        pattern = """window\.__additionalDataLoaded\s*\(\s*['"][^'"]*['"]\s*,\s*""",
        options = setOf(RegexOption.DOT_MATCHES_ALL)
    )
    private val INSTAGRAM_CONTEXT_JSON_KEY_REGEX = Regex(
        pattern = """["']contextJSON["']\s*:\s*"""
    )
    private val INSTAGRAM_EMBEDDED_JSON_KEY_REGEX = Regex(
        pattern = """"(gql_data|xdt_api__v1__media__shortcode__web_info|xdt_shortcode_media|shortcode_media)"\s*:\s*"""
    )
    private val INSTAGRAM_CAROUSEL_COUNT_REGEX = Regex(
        pattern = """\\?"carousel_media_count\\?"\s*:\s*([2-9]|\d{2,})"""
    )
    private val INSTAGRAM_MEDIA_TYPE_CAROUSEL_REGEX = Regex(
        pattern = """\\?"media_type\\?"\s*:\s*8\b"""
    )
    private val SCRIPT_JSON_TAG_REGEX = Regex(
        pattern = """<script[^>]*type=["']application/json["'][^>]*>(.*?)</script>""",
        options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val EMBED_MEDIA_IMG_REGEX = Regex(
        pattern = """<img[^>]*class=["'][^"']*EmbeddedMediaImage[^"']*["'][^>]*src=["']([^"']+)["']""",
        option = RegexOption.IGNORE_CASE
    )
    private val EMBED_MEDIA_IMG_SRC_FIRST_REGEX = Regex(
        pattern = """<img[^>]*src=["']([^"']+)["'][^>]*class=["'][^"']*EmbeddedMediaImage[^"']*["']""",
        option = RegexOption.IGNORE_CASE
    )
    private val OG_IMAGE_REGEX = Regex(
        pattern = """<meta[^>]*property=["']og:image["'][^>]*content=["']([^"']+)["']""",
        option = RegexOption.IGNORE_CASE
    )
    private val OG_IMAGE_CONTENT_FIRST_REGEX = Regex(
        pattern = """<meta[^>]*content=["']([^"']+)["'][^>]*property=["']og:image["']""",
        option = RegexOption.IGNORE_CASE
    )
    private val OG_TITLE_REGEX = Regex(
        pattern = """<meta[^>]*property=["']og:title["'][^>]*content=["']([^"']+)["']""",
        option = RegexOption.IGNORE_CASE
    )
    private val EMBED_USERNAME_REGEX = Regex(
        pattern = """class=["'][^"']*UsernameText[^"']*["'][^>]*>([^<]+)<""",
        option = RegexOption.IGNORE_CASE
    )

    fun extractInstagramShortcode(url: String): String? =
        INSTAGRAM_SHORTCODE_REGEX.find(url)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }

    /**
     * Builds a clean numbered filename for a gallery item, e.g. `creator_734567_01.jpg` or
     * `instagram_CxYz123_02.jpg`.
     */
    fun buildGalleryItemFileName(
        gallery: PhotoGalleryResult,
        item: ExtractedPhotoItem,
        oneBasedIndex: Int
    ): String {
        val rawPrefix = gallery.author
            ?.trim()
            ?.removePrefix("@")
            ?.takeIf { it.isNotEmpty() }
            ?: gallery.platform.ifBlank { "media" }
        val safePrefix = sanitizeToken(rawPrefix, maxLen = 28).ifEmpty { "media" }
        val safeId = sanitizeToken(gallery.id, maxLen = 24).ifEmpty { "post" }
        val indexStr = String.format(Locale.US, "%02d", oneBasedIndex.coerceAtLeast(1))
        val ext = item.extension
            .trim()
            .lowercase(Locale.ROOT)
            .removePrefix(".")
            .takeIf { it.isNotEmpty() && it.all(Char::isLetterOrDigit) }
            ?: if (item.isVideo) "mp4" else "jpg"
        return MediaQualityPresetSelector.buildSafeFilename("${safePrefix}_${safeId}_$indexStr", ext)
    }

    /**
     * Builds a clean filename for a TikTok slideshow background audio track.
     */
    fun buildGalleryAudioFileName(
        gallery: PhotoGalleryResult,
        audio: ExtractedAudioItem
    ): String {
        val rawBase = audio.title?.trim()?.takeIf { it.isNotEmpty() }
            ?: gallery.author?.trim()?.removePrefix("@")?.takeIf { it.isNotEmpty() }?.let { "${it}_${gallery.id}_audio" }
            ?: "${gallery.platform}_${gallery.id}_audio"
        val ext = audio.extension
            .trim()
            .lowercase(Locale.ROOT)
            .removePrefix(".")
            .takeIf { it.isNotEmpty() && it.all(Char::isLetterOrDigit) }
            ?: "mp3"
        return MediaQualityPresetSelector.buildSafeFilename(rawBase, ext)
    }

    fun parseTikTokPhotoGalleryFromHtml(
        html: String,
        pageUrl: String,
        headers: Map<String, String> = emptyMap(),
        extractionSource: String = SOURCE_TIKTOK_HTTP_JSON
    ): PhotoGalleryResult? {
        if (html.isBlank()) return null
        val universalMatch = TIKTOK_UNIVERSAL_SCRIPT_REGEX.find(html)?.groupValues?.getOrNull(1)
        if (!universalMatch.isNullOrBlank()) {
            parseTikTokPhotoGalleryFromJson(
                jsonText = universalMatch,
                pageUrl = pageUrl,
                headers = headers,
                extractionSource = extractionSource
            )?.let { return it }
        }
        val sigiMatch = TIKTOK_SIGI_SCRIPT_REGEX.find(html)?.groupValues?.getOrNull(1)
        if (!sigiMatch.isNullOrBlank()) {
            parseTikTokPhotoGalleryFromJson(
                jsonText = sigiMatch,
                pageUrl = pageUrl,
                headers = headers,
                extractionSource = extractionSource
            )?.let { return it }
        }
        return null
    }

    fun parseTikTokPhotoGalleryFromJson(
        jsonText: String,
        pageUrl: String,
        headers: Map<String, String> = emptyMap(),
        extractionSource: String = SOURCE_TIKTOK_HTTP_JSON
    ): PhotoGalleryResult? {
        val root = runCatching { JSONObject(jsonText.trim()) }.getOrNull() ?: return null
        val expectedPostId = TikTokPhotoModeDetector.photoPostId(pageUrl)
        val found = findTikTokImagePostOwnerWithScope(root, expectedPostId) ?: return null
        val itemStruct = found.first
        val scopeKey = found.second
        val imagePost = itemStruct.optJSONObject("imagePost") ?: return null
        val rawImages = imagePost.optJSONArray("images") ?: return null
        if (rawImages.length() == 0) return null

        val postId = itemStruct.optString("id", "").trim()
            .ifEmpty { expectedPostId.orEmpty() }
            .ifEmpty { "tiktok" }

        val authorObj = itemStruct.optJSONObject("author")
        val authorKey = if (authorObj == null) {
            itemStruct.optString("author", "").trim().takeIf { it.isNotEmpty() && !it.startsWith("{") }
        } else {
            null
        }
        val authorFromUserModule = if (authorKey != null) {
            val userEntry = root.optJSONObject("UserModule")?.optJSONObject("users")?.optJSONObject(authorKey)
            userEntry?.optString("uniqueId", "")?.trim()?.takeIf { it.isNotEmpty() }
                ?: userEntry?.optString("nickname", "")?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }
        val author = authorObj?.optString("uniqueId", "")?.trim()?.takeIf { it.isNotEmpty() }
            ?: authorObj?.optString("nickname", "")?.trim()?.takeIf { it.isNotEmpty() }
            ?: authorFromUserModule
            ?: authorKey

        val title = imagePost.optString("title", "").trim().takeIf { it.isNotEmpty() }
            ?: itemStruct.optString("desc", "").trim().takeIf { it.isNotEmpty() }
            ?: author?.let { "@$it" }
            ?: "TikTok Photos"

        val items = mutableListOf<ExtractedPhotoItem>()
        val seenUrls = LinkedHashSet<String>()
        for (i in 0 until rawImages.length()) {
            val imgObj = rawImages.optJSONObject(i) ?: continue
            val bestUrl = selectBestTikTokImageUrl(imgObj) ?: continue
            if (!seenUrls.add(bestUrl)) continue
            val width = imgObj.optInt("imageWidth", 0).takeIf { it > 0 }
            val height = imgObj.optInt("imageHeight", 0).takeIf { it > 0 }
            val ext = inferImageExtension(bestUrl)
            items.add(
                ExtractedPhotoItem(
                    id = "${postId}_slide_${items.size + 1}",
                    imageUrl = bestUrl,
                    thumbnailUrl = bestUrl,
                    width = width,
                    height = height,
                    extension = ext,
                    isVideo = false
                )
            )
        }
        if (items.isEmpty()) return null

        val musicObj = itemStruct.optJSONObject("music")
        val playUrl = extractTikTokMusicPlayUrl(musicObj)
        val backgroundAudio = playUrl?.let { audioUrl ->
            val musicTitle = musicObj?.optString("title", "")?.trim()?.takeIf { it.isNotEmpty() }
            ExtractedAudioItem(
                url = audioUrl,
                title = musicTitle,
                extension = inferAudioExtension(audioUrl),
                httpHeaders = ensureDefaultReferer(headers, "https://www.tiktok.com/")
            )
        }

        return PhotoGalleryResult(
            id = postId,
            platform = PLATFORM_TIKTOK,
            title = title,
            author = author,
            webpageUrl = pageUrl.trim(),
            items = items,
            backgroundAudio = backgroundAudio,
            httpHeaders = ensureDefaultReferer(headers, "https://www.tiktok.com/"),
            extractionSource = extractionSource,
            parsedScopeKey = scopeKey
        )
    }

    fun hasInstagramCarouselHint(html: String): Boolean {
        if (html.isBlank()) return false
        if (html.contains("GraphSidecar") ||
            html.contains("edge_sidecar_to_children") ||
            html.contains("carousel_media") ||
            html.contains("SidecarMedia") ||
            html.contains("EmbedSidecar") ||
            html.contains("coreSpriteRightChevron") ||
            html.contains("RightChevron")
        ) {
            return true
        }
        if (INSTAGRAM_CAROUSEL_COUNT_REGEX.containsMatchIn(html) ||
            INSTAGRAM_MEDIA_TYPE_CAROUSEL_REGEX.containsMatchIn(html)
        ) {
            return true
        }
        val lower = html.lowercase(Locale.ROOT)
        return lower.contains("aria-label=\"next\"") ||
            lower.contains("aria-label='next'") ||
            lower.contains("aria-label=\"berikutnya\"") ||
            lower.contains("aria-label='berikutnya'")
    }

    fun parseInstagramPhotoGalleryFromHtml(
        html: String,
        pageUrl: String,
        headers: Map<String, String> = emptyMap(),
        structuredSourceOverride: String? = null
    ): PhotoGalleryResult? {
        if (html.isBlank()) return null
        val htmlCarouselHint = hasInstagramCarouselHint(html)

        var bestGallery: PhotoGalleryResult? = null
        var bestRank = -1L

        fun considerCandidate(jsonText: String?, defaultSource: String) {
            if (jsonText.isNullOrBlank()) return
            val source = structuredSourceOverride ?: defaultSource
            val parsed = parseInstagramPhotoGalleryFromJson(
                jsonText = jsonText,
                pageUrl = pageUrl,
                headers = headers,
                extractionSource = source
            ) ?: return
            val enriched = if (htmlCarouselHint && !parsed.hasCarouselHint) {
                parsed.copy(hasCarouselHint = true)
            } else {
                parsed
            }
            val rank = instagramGalleryRank(enriched)
            if (rank > bestRank) {
                bestRank = rank
                bestGallery = enriched
            }
        }

        // 1. Escaped or object "contextJSON" inside /embed/captioned/ script blocks
        for (match in INSTAGRAM_CONTEXT_JSON_KEY_REGEX.findAll(html)) {
            val pos = match.range.last + 1
            if (pos >= html.length) continue
            when (html[pos]) {
                '"', '\'' -> {
                    val unescaped = extractJsonStringLiteral(html, pos)
                    considerCandidate(unescaped, SOURCE_EMBED_GQL)
                }
                '{' -> {
                    val obj = extractBalancedJsonObject(html, pos)
                    considerCandidate(obj, SOURCE_EMBED_GQL)
                }
            }
        }

        // 2. window.__additionalDataLoaded('extra', {...})
        for (match in INSTAGRAM_ADDITIONAL_DATA_START_REGEX.findAll(html)) {
            val pos = match.range.last + 1
            if (pos < html.length && html[pos] == '{') {
                val obj = extractBalancedJsonObject(html, pos)
                considerCandidate(obj, SOURCE_EMBED_GQL)
            }
        }

        // 3. <script type="application/json"> (Relay / Polaris / xdt_api__v1__media__shortcode__web_info)
        for (match in SCRIPT_JSON_TAG_REGEX.findAll(html)) {
            val body = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (body.length < 20) continue
            if (!body.contains("edge_sidecar_to_children") &&
                !body.contains("carousel_media") &&
                !body.contains("xdt_api__v1__media__shortcode__web_info") &&
                !body.contains("xdt_shortcode_media") &&
                !body.contains("image_versions2") &&
                !body.contains("display_url") &&
                !body.contains("shortcode_media")
            ) {
                continue
            }
            considerCandidate(body, SOURCE_WEB_JSON)
        }

        // 4. Unescaped inline objects: "gql_data": {...}, "xdt_shortcode_media": {...}, etc.
        for (match in INSTAGRAM_EMBEDDED_JSON_KEY_REGEX.findAll(html)) {
            val pos = match.range.last + 1
            if (pos < html.length && html[pos] == '{') {
                val obj = extractBalancedJsonObject(html, pos)
                val keyName = match.groupValues.getOrNull(1).orEmpty()
                val src = if (keyName == "gql_data") SOURCE_EMBED_GQL else SOURCE_WEB_JSON
                considerCandidate(obj, src)
            }
        }

        if (bestGallery != null) {
            return bestGallery
        }

        // 5. Last-resort fallback: Instagram public embed HTML (`EmbeddedMediaImage`) and OpenGraph `og:image`.
        val shortcode = extractInstagramShortcode(pageUrl) ?: "post"
        val embedImgUrl = (
            EMBED_MEDIA_IMG_REGEX.find(html)?.groupValues?.getOrNull(1)
                ?: EMBED_MEDIA_IMG_SRC_FIRST_REGEX.find(html)?.groupValues?.getOrNull(1)
            )?.let(::unescapeHtmlUrl)?.takeIf { isValidInstagramMediaUrl(it) }

        val ogImageUrl = (
            OG_IMAGE_REGEX.find(html)?.groupValues?.getOrNull(1)
                ?: OG_IMAGE_CONTENT_FIRST_REGEX.find(html)?.groupValues?.getOrNull(1)
            )?.let(::unescapeHtmlUrl)?.takeIf { isValidInstagramMediaUrl(it) }

        val chosenUrl = embedImgUrl ?: ogImageUrl ?: return null
        val author = EMBED_USERNAME_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
        val title = OG_TITLE_REGEX.find(html)?.groupValues?.getOrNull(1)?.let(::unescapeHtmlText)?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals("Instagram", ignoreCase = true) }
            ?: author?.let { "@$it" }
            ?: "Instagram Photo"

        return PhotoGalleryResult(
            id = shortcode,
            platform = PLATFORM_INSTAGRAM,
            title = title,
            author = author,
            webpageUrl = pageUrl.trim(),
            items = listOf(
                ExtractedPhotoItem(
                    id = "${shortcode}_slide_1",
                    imageUrl = chosenUrl,
                    thumbnailUrl = chosenUrl,
                    extension = inferImageExtension(chosenUrl),
                    isVideo = false
                )
            ),
            backgroundAudio = null,
            httpHeaders = ensureDefaultReferer(headers, "https://www.instagram.com/"),
            extractionSource = SOURCE_OG_IMAGE_FALLBACK,
            hasCarouselHint = htmlCarouselHint
        )
    }

    fun parseInstagramPhotoGalleryFromJson(
        jsonText: String,
        pageUrl: String,
        headers: Map<String, String> = emptyMap(),
        extractionSource: String = SOURCE_WEB_JSON
    ): PhotoGalleryResult? {
        val root = decodePossibleNestedJsonObject(jsonText) ?: return null
        val shortcode = extractInstagramShortcode(pageUrl)
        val mediaNode = findInstagramMediaNode(root, shortcode) ?: return null

        val resolvedId = mediaNode.optString("shortcode", "").trim()
            .ifEmpty { mediaNode.optString("code", "").trim() }
            .ifEmpty { shortcode.orEmpty() }
            .ifEmpty { mediaNode.optString("id", "").trim() }
            .ifEmpty { "post" }
        val parentMediaId = mediaNode.optString("id", "").trim()
            .ifEmpty { mediaNode.optString("pk", "").trim() }

        val author = mediaNode.optJSONObject("owner")?.optString("username", "")?.trim()?.takeIf { it.isNotEmpty() }
            ?: mediaNode.optJSONObject("user")?.optString("username", "")?.trim()?.takeIf { it.isNotEmpty() }

        val caption = extractInstagramCaption(mediaNode)
        val title = caption?.take(80)?.takeIf { it.isNotBlank() }
            ?: author?.let { "@$it" }
            ?: "Instagram Photos"

        val items = mutableListOf<ExtractedPhotoItem>()
        val seenCanonicalUrls = LinkedHashSet<String>()
        val seenMediaIds = LinkedHashSet<String>()

        fun appendSlide(childNode: JSONObject) {
            val childMediaId = childNode.optString("id", "").trim()
                .ifEmpty { childNode.optString("pk", "").trim() }
            val slide = extractInstagramSlideItem(childNode, resolvedId, items.size + 1) ?: return
            val canonicalUrl = canonicalInstagramMediaUrl(slide.imageUrl)
            if (canonicalUrl.isNotEmpty() && !seenCanonicalUrls.add(canonicalUrl)) return
            if (childMediaId.isNotEmpty() && childMediaId != parentMediaId && !seenMediaIds.add(childMediaId)) {
                return
            }
            items.add(slide)
        }

        // GraphQL carousel: edge_sidecar_to_children.edges[].node
        val sidecarEdges = mediaNode.optJSONObject("edge_sidecar_to_children")?.optJSONArray("edges")
        if (sidecarEdges != null && sidecarEdges.length() > 0) {
            for (i in 0 until sidecarEdges.length()) {
                val child = sidecarEdges.optJSONObject(i)?.optJSONObject("node") ?: continue
                appendSlide(child)
            }
        }

        // Web API carousel: carousel_media[]
        if (items.isEmpty()) {
            val carouselArr = mediaNode.optJSONArray("carousel_media")
            if (carouselArr != null && carouselArr.length() > 0) {
                for (i in 0 until carouselArr.length()) {
                    val child = carouselArr.optJSONObject(i) ?: continue
                    appendSlide(child)
                }
            }
        }

        // Single-photo post
        if (items.isEmpty()) {
            appendSlide(mediaNode)
        }

        if (items.isEmpty()) return null

        return PhotoGalleryResult(
            id = resolvedId,
            platform = PLATFORM_INSTAGRAM,
            title = title,
            author = author,
            webpageUrl = pageUrl.trim(),
            items = items,
            backgroundAudio = null,
            httpHeaders = ensureDefaultReferer(headers, "https://www.instagram.com/"),
            extractionSource = extractionSource,
            hasCarouselHint = hasInstagramCarouselHintInNode(mediaNode)
        )
    }

    /**
     * Detects whether an Instagram HTML page or final URL represents a genuine private post
     * or login wall.
     */
    fun detectInstagramAccessWall(html: String, finalUrl: String? = null): ExtractorAccessErrorKind? {
        val lowerUrl = finalUrl?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (lowerUrl.contains("/accounts/login") || lowerUrl.contains("/challenge/")) {
            return ExtractorAccessErrorKind.LOGIN_REQUIRED
        }
        val lowerHtml = html.lowercase(Locale.ROOT)
        if (lowerHtml.contains("this account is private") ||
            lowerHtml.contains("akun ini bersifat pribadi") ||
            lowerHtml.contains("\"is_private\":true")
        ) {
            return ExtractorAccessErrorKind.PRIVATE_POST
        }
        if (lowerHtml.contains("\"login_required\"") ||
            lowerHtml.contains("log in to instagram") ||
            lowerHtml.contains("masuk ke instagram") ||
            (lowerHtml.contains("name=\"username\"") && lowerHtml.contains("name=\"password\""))
        ) {
            return ExtractorAccessErrorKind.LOGIN_REQUIRED
        }
        return null
    }

    /**
     * Builds a [PhotoGalleryResult] from DOM-scraped image URLs produced by the silent offscreen
     * WebView fallback when neither Python HTML nor JSON script tags had structured slides.
     */
    fun buildFromScrapedDomImages(
        platform: String,
        pageUrl: String,
        pageTitle: String?,
        author: String?,
        imageUrls: List<String>,
        audioUrl: String?,
        headers: Map<String, String>,
        extractionSource: String = SOURCE_WEBVIEW_DOM
    ): PhotoGalleryResult? {
        val id = when (platform) {
            PLATFORM_TIKTOK -> TikTokPhotoModeDetector.photoPostId(pageUrl) ?: "tiktok"
            PLATFORM_INSTAGRAM -> extractInstagramShortcode(pageUrl) ?: "post"
            else -> "post"
        }
        val seen = LinkedHashSet<String>()
        val items = mutableListOf<ExtractedPhotoItem>()
        for (raw in imageUrls) {
            val clean = unescapeHtmlUrl(raw).trim()
            if (!isHttpUrl(clean)) continue
            if (platform == PLATFORM_INSTAGRAM && !isValidInstagramMediaUrl(clean)) continue
            if (platform == PLATFORM_TIKTOK && !isValidTikTokSlideImageUrl(clean)) continue
            val dedupKey = if (platform == PLATFORM_INSTAGRAM) canonicalInstagramMediaUrl(clean) else clean
            if (!seen.add(dedupKey)) continue
            items.add(
                ExtractedPhotoItem(
                    id = "${id}_slide_${items.size + 1}",
                    imageUrl = clean,
                    thumbnailUrl = clean,
                    extension = inferImageExtension(clean),
                    isVideo = false
                )
            )
        }
        if (items.isEmpty()) return null

        val defaultReferer = if (platform == PLATFORM_INSTAGRAM) {
            "https://www.instagram.com/"
        } else {
            "https://www.tiktok.com/"
        }
        val resolvedHeaders = ensureDefaultReferer(headers, defaultReferer)
        val cleanAudio = audioUrl?.trim()?.takeIf { isHttpUrl(it) }?.let {
            ExtractedAudioItem(
                url = it,
                title = null,
                extension = inferAudioExtension(it),
                httpHeaders = resolvedHeaders
            )
        }
        val resolvedTitle = pageTitle?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals("TikTok", true) && !it.equals("Instagram", true) }
            ?: author?.let { "@$it" }
            ?: if (platform == PLATFORM_INSTAGRAM) "Instagram Photos" else "TikTok Photos"

        return PhotoGalleryResult(
            id = id,
            platform = platform,
            title = resolvedTitle,
            author = author?.trim()?.takeIf { it.isNotEmpty() },
            webpageUrl = pageUrl.trim(),
            items = items,
            backgroundAudio = cleanAudio,
            httpHeaders = resolvedHeaders,
            extractionSource = extractionSource
        )
    }

    private fun extractInstagramSlideItem(
        node: JSONObject,
        postId: String,
        index: Int
    ): ExtractedPhotoItem? {
        val isVideo = node.optBoolean("is_video", false) || node.optInt("media_type", 0) == 2

        // Prefer highest-res image candidate
        var bestImageUrl: String? = null
        var bestWidth: Int? = null
        var bestHeight: Int? = null

        val displayResources = node.optJSONArray("display_resources")
        if (displayResources != null && displayResources.length() > 0) {
            var maxArea = -1L
            for (i in 0 until displayResources.length()) {
                val res = displayResources.optJSONObject(i) ?: continue
                val src = res.optString("src", "").trim().let(::unescapeHtmlUrl)
                if (!isHttpUrl(src)) continue
                val w = res.optInt("config_width", 0)
                val h = res.optInt("config_height", 0)
                val area = w.toLong() * h.toLong()
                if (area >= maxArea) {
                    maxArea = area
                    bestImageUrl = src
                    bestWidth = w.takeIf { it > 0 }
                    bestHeight = h.takeIf { it > 0 }
                }
            }
        }

        val candidates = node.optJSONObject("image_versions2")?.optJSONArray("candidates")
        if (bestImageUrl == null && candidates != null && candidates.length() > 0) {
            var maxArea = -1L
            for (i in 0 until candidates.length()) {
                val cand = candidates.optJSONObject(i) ?: continue
                val url = cand.optString("url", "").trim().let(::unescapeHtmlUrl)
                if (!isHttpUrl(url)) continue
                val w = cand.optInt("width", 0)
                val h = cand.optInt("height", 0)
                val area = w.toLong() * h.toLong()
                if (area >= maxArea) {
                    maxArea = area
                    bestImageUrl = url
                    bestWidth = w.takeIf { it > 0 }
                    bestHeight = h.takeIf { it > 0 }
                }
            }
        }

        if (bestImageUrl == null) {
            val displayUrl = node.optString("display_url", "").trim().let(::unescapeHtmlUrl)
            if (isHttpUrl(displayUrl)) {
                bestImageUrl = displayUrl
                val dims = node.optJSONObject("dimensions")
                bestWidth = dims?.optInt("width", 0)?.takeIf { it > 0 }
                bestHeight = dims?.optInt("height", 0)?.takeIf { it > 0 }
            }
        }

        if (isVideo) {
            val videoUrl = node.optString("video_url", "").trim().let(::unescapeHtmlUrl).takeIf { isHttpUrl(it) }
                ?: selectBestInstagramVideoVersion(node.optJSONArray("video_versions"))
            if (videoUrl != null) {
                return ExtractedPhotoItem(
                    id = "${postId}_slide_$index",
                    imageUrl = videoUrl,
                    thumbnailUrl = bestImageUrl ?: videoUrl,
                    width = bestWidth,
                    height = bestHeight,
                    extension = "mp4",
                    isVideo = true
                )
            }
        }

        val finalUrl = bestImageUrl ?: return null
        return ExtractedPhotoItem(
            id = "${postId}_slide_$index",
            imageUrl = finalUrl,
            thumbnailUrl = finalUrl,
            width = bestWidth,
            height = bestHeight,
            extension = inferImageExtension(finalUrl),
            isVideo = false
        )
    }

    private fun selectBestInstagramVideoVersion(arr: JSONArray?): String? {
        if (arr == null || arr.length() == 0) return null
        var bestUrl: String? = null
        var bestArea = -1L
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val url = obj.optString("url", "").trim().let(::unescapeHtmlUrl)
            if (!isHttpUrl(url)) continue
            val area = obj.optInt("width", 0).toLong() * obj.optInt("height", 0).toLong()
            if (area >= bestArea) {
                bestArea = area
                bestUrl = url
            }
        }
        return bestUrl
    }

    private fun hasTikTokImagePost(node: JSONObject?): Boolean {
        val images = node?.optJSONObject("imagePost")?.optJSONArray("images")
        return images != null && images.length() > 0
    }

    private fun extractTikTokMusicPlayUrl(musicObj: JSONObject?): String? {
        if (musicObj == null) return null
        val direct = musicObj.optString("playUrl", "").trim()
        if (isHttpUrl(direct)) return direct
        val nestedUrlList = musicObj.optJSONObject("playUrl")?.optJSONArray("urlList")
            ?: musicObj.optJSONObject("play_url")?.optJSONArray("url_list")
            ?: musicObj.optJSONArray("playUrl")
        if (nestedUrlList != null) {
            for (i in 0 until nestedUrlList.length()) {
                val u = nestedUrlList.optString(i, "").trim()
                if (isHttpUrl(u)) return u
            }
        }
        return null
    }

    private fun findTikTokImagePostOwnerWithScope(
        root: JSONObject,
        expectedPostId: String?
    ): Pair<JSONObject, String>? {
        val defaultScope = root.optJSONObject("__DEFAULT_SCOPE__")
        if (defaultScope != null) {
            val preferredScopes = listOf(
                "webapp.video-detail",
                "webapp.reflow.video.detail"
            )
            for (scopeKey in preferredScopes) {
                val scopeObj = defaultScope.optJSONObject(scopeKey) ?: continue
                val itemStruct = scopeObj.optJSONObject("itemInfo")?.optJSONObject("itemStruct")
                if (hasTikTokImagePost(itemStruct)) {
                    return itemStruct!! to scopeKey
                }
            }
            val scopeKeys = defaultScope.keys()
            while (scopeKeys.hasNext()) {
                val key = scopeKeys.next()
                if (key in preferredScopes) continue
                val scopeObj = defaultScope.optJSONObject(key) ?: continue
                val itemStruct = scopeObj.optJSONObject("itemInfo")?.optJSONObject("itemStruct")
                if (hasTikTokImagePost(itemStruct)) {
                    return itemStruct!! to key
                }
            }
        }

        val itemModule = root.optJSONObject("ItemModule")
        if (itemModule != null) {
            if (!expectedPostId.isNullOrBlank()) {
                val exact = itemModule.optJSONObject(expectedPostId)
                if (hasTikTokImagePost(exact)) {
                    return exact!! to "SIGI_STATE.ItemModule"
                }
            }
            val itemKeys = itemModule.keys()
            while (itemKeys.hasNext()) {
                val key = itemKeys.next()
                val item = itemModule.optJSONObject(key)
                if (hasTikTokImagePost(item)) {
                    return item!! to "SIGI_STATE.ItemModule"
                }
            }
        }

        val fallback = findTikTokImagePostOwner(root, depth = 0)
        return fallback?.let { it to "recursive_fallback" }
    }

    private fun findTikTokImagePostOwner(node: Any?, depth: Int = 0): JSONObject? {
        if (node == null || depth > 16) return null
        when (node) {
            is JSONObject -> {
                if (hasTikTokImagePost(node)) {
                    return node
                }
                val keys = node.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    findTikTokImagePostOwner(node.opt(key), depth + 1)?.let { return it }
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    findTikTokImagePostOwner(node.opt(i), depth + 1)?.let { return it }
                }
            }
        }
        return null
    }

    private fun hasInstagramCarouselHintInNode(node: JSONObject): Boolean {
        if (node.optString("__typename", "").equals("GraphSidecar", ignoreCase = true)) {
            return true
        }
        if (node.optInt("media_type", 0) == 8) {
            return true
        }
        if (node.optInt("carousel_media_count", 0) > 1) {
            return true
        }
        val sidecarLen = node.optJSONObject("edge_sidecar_to_children")?.optJSONArray("edges")?.length() ?: 0
        if (sidecarLen > 1) return true
        val carouselLen = node.optJSONArray("carousel_media")?.length() ?: 0
        return carouselLen > 1
    }

    private fun scoreInstagramMediaNode(node: JSONObject, expectedShortcode: String?): Long {
        val sidecarLen = node.optJSONObject("edge_sidecar_to_children")?.optJSONArray("edges")?.length() ?: 0
        val carouselLen = node.optJSONArray("carousel_media")?.length() ?: 0
        val maxCarouselLen = maxOf(sidecarLen, carouselLen)
        val hasMedia = maxCarouselLen > 0 ||
            node.optJSONObject("image_versions2") != null ||
            (node.optJSONArray("display_resources")?.length() ?: 0) > 0 ||
            isHttpUrl(unescapeHtmlUrl(node.optString("display_url", "")))
        if (!hasMedia) return -1L

        val code = node.optString("shortcode", "").trim()
            .ifEmpty { node.optString("code", "").trim() }
        val codeMatch = when {
            expectedShortcode != null && code.equals(expectedShortcode, ignoreCase = true) -> 2L
            expectedShortcode != null && code.isEmpty() -> 1L
            expectedShortcode != null -> 0L
            code.isNotEmpty() -> 1L
            else -> 0L
        }
        val hasMultiSlide = if (maxCarouselLen > 1) 1L else 0L
        val isCarouselType = if (hasInstagramCarouselHintInNode(node)) 1L else 0L
        return (codeMatch shl 40) or
            (hasMultiSlide shl 32) or
            (maxCarouselLen.coerceAtMost(999).toLong() shl 16) or
            (isCarouselType shl 8) or
            1L
    }

    private fun findInstagramMediaNode(
        root: Any?,
        expectedShortcode: String?,
        maxDepth: Int = 32
    ): JSONObject? {
        var bestNode: JSONObject? = null
        var bestScore = -1L

        fun walk(curr: Any?, depth: Int) {
            if (curr == null || depth > maxDepth) return
            when (curr) {
                is JSONObject -> {
                    val score = scoreInstagramMediaNode(curr, expectedShortcode)
                    if (score > bestScore) {
                        bestScore = score
                        bestNode = curr
                        val matchedCode = (score shr 40) == 2L
                        val hasMultiSlide = ((score shr 32) and 1L) == 1L
                        if (matchedCode && hasMultiSlide) {
                            return
                        }
                    }
                    val skipCarouselChildren = score > 0L && (((score shr 32) and 1L) == 1L)
                    val keys = curr.keys()
                    while (keys.hasNext()) {
                        val key = keys.next()
                        if (skipCarouselChildren && (key == "edge_sidecar_to_children" || key == "carousel_media")) {
                            continue
                        }
                        val value = curr.opt(key)
                        if (value is JSONObject || value is JSONArray) {
                            walk(value, depth + 1)
                        }
                    }
                }
                is JSONArray -> {
                    for (i in 0 until curr.length()) {
                        val item = curr.opt(i)
                        if (item is JSONObject || item is JSONArray) {
                            walk(item, depth + 1)
                        }
                    }
                }
            }
        }

        walk(root, 0)
        return bestNode
    }

    private fun instagramGalleryRank(gallery: PhotoGalleryResult): Long {
        val itemScore = gallery.items.size.coerceAtMost(999).toLong() shl 16
        val structuredScore = if (gallery.extractionSource == SOURCE_OG_IMAGE_FALLBACK) 0L else (1L shl 8)
        val sourcePref = when (gallery.extractionSource) {
            SOURCE_EMBED_GQL -> 3L
            SOURCE_WEBVIEW_JSON -> 2L
            SOURCE_WEB_JSON -> 1L
            else -> 0L
        }
        return itemScore or structuredScore or sourcePref
    }

    internal fun canonicalInstagramMediaUrl(url: String): String {
        val cleaned = unescapeHtmlUrl(url).substringBefore('#').trim()
        if (cleaned.isEmpty()) return ""
        val uri = runCatching { URI(cleaned) }.getOrNull()
        val host = uri?.host?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT).orEmpty()
        val path = uri?.path.orEmpty()
        if (host.endsWith("cdninstagram.com") || host.endsWith("fbcdn.net")) {
            val lastSeg = path.substringAfterLast('/')
            if ((path.contains("/v/") || path.contains("/t51.") || path.contains("/t50.")) &&
                lastSeg.contains('.') &&
                lastSeg.length >= 8
            ) {
                return "ig_path:$path"
            }
        }
        return cleaned
    }

    private fun decodePossibleNestedJsonObject(raw: String, maxLayers: Int = 3): JSONObject? {
        var current = raw.trim()
        repeat(maxLayers) {
            if (current.isEmpty()) return null
            if (current.startsWith("{")) {
                return runCatching { JSONObject(current) }.getOrNull()
            }
            if (current.startsWith("\"") && current.endsWith("\"")) {
                current = runCatching { JSONObject("{\"v\":$current}").optString("v", "") }
                    .getOrNull()
                    ?.trim()
                    .orEmpty()
            } else {
                return null
            }
        }
        return if (current.startsWith("{")) runCatching { JSONObject(current) }.getOrNull() else null
    }

    private fun extractBalancedJsonObject(text: String, startIdx: Int, maxLen: Int = 2 * 1024 * 1024): String? {
        if (startIdx < 0 || startIdx >= text.length || text[startIdx] != '{') return null
        val limit = minOf(text.length, startIdx + maxLen)
        var depth = 0
        var inString = false
        var escaped = false
        var i = startIdx
        while (i < limit) {
            val ch = text[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return text.substring(startIdx, i + 1)
                        }
                    }
                }
            }
            i++
        }
        return null
    }

    private fun extractJsonStringLiteral(text: String, startIdx: Int, maxLen: Int = 2 * 1024 * 1024): String? {
        if (startIdx < 0 || startIdx >= text.length) return null
        val quote = text[startIdx]
        if (quote != '"' && quote != '\'') return null
        val limit = minOf(text.length, startIdx + maxLen)
        var i = startIdx + 1
        while (i < limit) {
            val ch = text[i]
            if (ch == '\\') {
                i += 2
                continue
            }
            if (ch == quote) {
                val rawLiteral = text.substring(startIdx, i + 1)
                return if (quote == '"') {
                    runCatching { JSONObject("{\"v\":$rawLiteral}").optString("v", "") }.getOrNull()
                } else {
                    val inner = rawLiteral.substring(1, rawLiteral.length - 1)
                        .replace("\\\"", "\"")
                        .replace("\"", "\\\"")
                        .replace("\\'", "'")
                    runCatching { JSONObject("{\"v\":\"$inner\"}").optString("v", "") }.getOrNull()
                        ?: inner.replace("\\/", "/").replace("\\\\", "\\")
                }
            }
            i++
        }
        return null
    }

    private fun extractInstagramCaption(node: JSONObject): String? {
        val edges = node.optJSONObject("edge_media_to_caption")?.optJSONArray("edges")
        if (edges != null && edges.length() > 0) {
            val text = edges.optJSONObject(0)?.optJSONObject("node")?.optString("text", "")?.trim()
            if (!text.isNullOrEmpty()) return text
        }
        val captionObj = node.optJSONObject("caption")
        val captionText = captionObj?.optString("text", "")?.trim()
        if (!captionText.isNullOrEmpty()) return captionText
        return null
    }

    private fun selectBestTikTokImageUrl(imgObj: JSONObject): String? {
        val urlLists = listOfNotNull(
            imgObj.optJSONObject("imageURL")?.optJSONArray("urlList"),
            imgObj.optJSONObject("displayImage")?.optJSONArray("urlList"),
            imgObj.optJSONArray("urlList")
        )
        val urls = mutableListOf<String>()
        for (arr in urlLists) {
            for (i in 0 until arr.length()) {
                val u = arr.optString(i, "").trim()
                if (isHttpUrl(u)) urls.add(u)
            }
        }
        if (urls.isEmpty()) return null
        // Prefer standard JPEG/JPG/PNG/WEBP over HEIC for maximum gallery compatibility.
        return urls.firstOrNull { u ->
            val lower = u.lowercase(Locale.ROOT)
            !lower.contains(".heic") && (lower.contains(".jpeg") || lower.contains(".jpg") || lower.contains(".png"))
        } ?: urls.firstOrNull { !it.lowercase(Locale.ROOT).contains(".heic") }
            ?: urls.first()
    }

    private fun isValidInstagramMediaUrl(url: String): Boolean {
        if (!isHttpUrl(url)) return false
        val lower = url.lowercase(Locale.ROOT)
        if (lower.contains("static.cdninstagram.com/rsrc") ||
            lower.contains("/static/images/") ||
            lower.contains("favicon") ||
            lower.contains("s150x150")
        ) {
            return false
        }
        val host = hostOf(url) ?: return false
        return host.endsWith("cdninstagram.com") ||
            host.endsWith("fbcdn.net") ||
            host.endsWith("instagram.com")
    }

    private fun isValidTikTokSlideImageUrl(url: String): Boolean {
        if (!isHttpUrl(url)) return false
        val lower = url.lowercase(Locale.ROOT)
        if (lower.contains("avatar") ||
            lower.contains("/avt/") ||
            lower.contains("favicon") ||
            lower.contains("obj/tiktok-web") ||
            lower.contains("ttwstatic.com")
        ) {
            return false
        }
        return TikTokMediaCandidate.isTikTokHost(url)
    }

    internal fun inferImageExtension(url: String): String {
        val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return when {
            path.endsWith(".png") -> "png"
            path.endsWith(".webp") -> "webp"
            path.endsWith(".jpeg") || path.endsWith(".jpg") -> "jpg"
            else -> "jpg"
        }
    }

    internal fun inferAudioExtension(url: String): String {
        val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return when {
            path.endsWith(".m4a") -> "m4a"
            path.endsWith(".aac") -> "aac"
            path.endsWith(".ogg") -> "ogg"
            path.endsWith(".opus") -> "opus"
            else -> "mp3"
        }
    }

    private fun ensureDefaultReferer(headers: Map<String, String>, defaultReferer: String): Map<String, String> {
        val copy = LinkedHashMap<String, String>(headers)
        if (copy.keys.none { it.equals("Referer", ignoreCase = true) }) {
            copy["Referer"] = defaultReferer
        }
        return copy
    }

    private fun sanitizeToken(raw: String, maxLen: Int): String {
        val sb = StringBuilder(raw.length.coerceAtMost(maxLen))
        for (ch in raw) {
            if (sb.length >= maxLen) break
            if (ch.isLetterOrDigit() || ch == '_' || ch == '-') {
                sb.append(ch)
            } else if (ch == ' ' || ch == '.') {
                if (sb.isNotEmpty() && sb.last() != '_') sb.append('_')
            }
        }
        return sb.toString().trim('_')
    }

    private fun unescapeHtmlUrl(raw: String): String =
        raw.replace("&amp;", "&")
            .replace("\\u0026", "&")
            .replace("\\/", "/")
            .trim()

    private fun unescapeHtmlText(raw: String): String =
        raw.replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#x27;", "'")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")

    private fun isHttpUrl(url: String): Boolean {
        val lower = url.trim().lowercase(Locale.ROOT)
        return lower.startsWith("http://") || lower.startsWith("https://")
    }

    private fun hostOf(url: String): String? =
        runCatching { URI(url.trim()).host?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT) }.getOrNull()
            ?.takeIf { it.isNotEmpty() }

    // =========================================================================
    // Pinterest Image Pin & X (Twitter) Photo Tweet Parsers (Additive & Isolated)
    // =========================================================================

    private const val MAX_X_TWEET_PHOTOS = 20
    private const val MAX_PINTEREST_CAROUSEL_PHOTOS = 10

    private val PINTEREST_ORIGINALS_URL_REGEX = Regex(
        pattern = """https?://i\.pinimg\.com/originals/[A-Za-z0-9/_-]+\.(?:jpe?g|png|webp)""",
        option = RegexOption.IGNORE_CASE
    )
    private val PINTEREST_SIZE_PATH_REGEX = Regex(
        pattern = """^/(originals|\d+x\d*)/(.+)$""",
        option = RegexOption.IGNORE_CASE
    )
    private val PINTEREST_LD_JSON_SCRIPT_REGEX = Regex(
        pattern = """<script[^>]*type=["']application/ld\+json["'][^>]*>(.*?)</script>""",
        options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val PINTEREST_DATA_SCRIPT_REGEX = Regex(
        pattern = """<script[^>]*(?:id=["']__PWS_INITIAL_PROPS__["']|data-relay-response|type=["']application/json["'])[^>]*>(.*?)</script>""",
        options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val TWITTER_IMAGE_META_REGEX = Regex(
        pattern = """<meta[^>]*name=["']twitter:image(?::src)?["'][^>]*content=["']([^"']+)["']""",
        option = RegexOption.IGNORE_CASE
    )
    private val TWITTER_IMAGE_META_CONTENT_FIRST_REGEX = Regex(
        pattern = """<meta[^>]*content=["']([^"']+)["'][^>]*name=["']twitter:image(?::src)?["']""",
        option = RegexOption.IGNORE_CASE
    )
    private val OG_DESCRIPTION_REGEX = Regex(
        pattern = """<meta[^>]*property=["']og:description["'][^>]*content=["']([^"']+)["']""",
        option = RegexOption.IGNORE_CASE
    )
    private val X_MEDIA_URL_REGEX = Regex(
        pattern = """https?://pbs\.twimg\.com/media/[A-Za-z0-9_-]+(?:\.(?:jpe?g|png|webp)(?::[a-z]+)?)?(?:\?[^"'\s<>\\)]*)?""",
        option = RegexOption.IGNORE_CASE
    )
    private val X_FORMAT_QUERY_REGEX = Regex(
        pattern = """(?:^|[?&])format=(jpg|jpeg|png|webp)(?:&|$)""",
        option = RegexOption.IGNORE_CASE
    )

    private data class ScoredPinterestCandidate(
        val url: String,
        val width: Int? = null,
        val height: Int? = null,
        val score: Int
    )

    /**
     * Parses a Pinterest Pin page's HTML/embedded JSON to extract the highest-resolution Pin
     * image(s), prioritizing `i.pinimg.com/originals/...` and filtering out avatars, UI icons,
     * and small board thumbnails.
     */
    fun parsePinterestPinPhotoFromHtml(
        html: String,
        pageUrl: String,
        headers: Map<String, String> = emptyMap(),
        extractionSource: String = SOURCE_PINTEREST_HTTP_HTML
    ): PhotoGalleryResult? {
        if (html.isBlank()) return null

        val expectedPinId = SocialPlatformUrlHelper.extractPinterestPinId(pageUrl)
        var resolvedPinId = expectedPinId
        var resolvedTitle: String? = null
        var resolvedAuthor: String? = null

        val originalsByCanonicalKey = LinkedHashMap<String, String>()
        for (match in PINTEREST_ORIGINALS_URL_REGEX.findAll(html)) {
            val rawUrl = unescapeHtmlUrl(match.value)
            if (!isValidPinterestPinImageUrl(rawUrl)) continue
            val key = canonicalPinterestImageKey(rawUrl)
            if (key.isNotEmpty()) {
                originalsByCanonicalKey.putIfAbsent(key, rawUrl)
            }
        }

        val selectedByKey = LinkedHashMap<String, ScoredPinterestCandidate>()

        fun considerCandidate(rawUrl: String?, width: Int? = null, height: Int? = null) {
            val clean = rawUrl?.let(::unescapeHtmlUrl)?.takeIf { it.isNotBlank() } ?: return
            if (!isValidPinterestPinImageUrl(clean)) return
            val key = canonicalPinterestImageKey(clean).ifEmpty { clean }
            val upgradedUrl = originalsByCanonicalKey[key] ?: clean
            val score = pinterestImageQualityScore(upgradedUrl)
            val existing = selectedByKey[key]
            if (existing == null || score > existing.score) {
                selectedByKey[key] = ScoredPinterestCandidate(
                    url = upgradedUrl,
                    width = width,
                    height = height,
                    score = score
                )
            }
        }

        // 1. Structured Pin JSON blocks (__PWS_INITIAL_PROPS__, data-relay-response, application/json)
        for (match in PINTEREST_DATA_SCRIPT_REGEX.findAll(html)) {
            val body = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (body.length < 20 || !body.contains("pinimg.com")) continue
            val root = runCatching { JSONObject(body) }.getOrNull() ?: continue
            val pinNode = findPinterestPinNode(root, expectedPinId) ?: continue

            if (resolvedPinId.isNullOrBlank()) {
                resolvedPinId = pinNode.optString("id", "").trim()
                    .ifEmpty { pinNode.optString("entityId", "").trim() }
                    .takeIf { it.isNotEmpty() }
            }
            if (resolvedTitle.isNullOrBlank()) {
                resolvedTitle = pinNode.optString("grid_title", "").trim().takeIf { it.isNotEmpty() }
                    ?: pinNode.optString("title", "").trim().takeIf { it.isNotEmpty() }
                    ?: pinNode.optString("seo_title", "").trim().takeIf { it.isNotEmpty() }
                    ?: pinNode.optString("description", "").trim().takeIf { it.isNotEmpty() }
            }
            if (resolvedAuthor.isNullOrBlank()) {
                val pinner = pinNode.optJSONObject("pinner") ?: pinNode.optJSONObject("native_creator")
                resolvedAuthor = pinner?.optString("username", "")?.trim()?.takeIf { it.isNotEmpty() }
                    ?: pinner?.optString("full_name", "")?.trim()?.takeIf { it.isNotEmpty() }
            }

            // Multi-image Pin carousel slots (if present)
            val carouselSlots = pinNode.optJSONObject("carousel_data")?.optJSONArray("carousel_slots")
            if (carouselSlots != null && carouselSlots.length() > 0) {
                for (i in 0 until minOf(carouselSlots.length(), MAX_PINTEREST_CAROUSEL_PHOTOS)) {
                    val slot = carouselSlots.optJSONObject(i) ?: continue
                    val slotImages = slot.optJSONObject("images")
                    extractBestPinterestImageFromImagesObject(slotImages)?.let { best ->
                        considerCandidate(best.url, best.width, best.height)
                    }
                }
            }

            // Primary Pin image
            if (selectedByKey.isEmpty()) {
                extractBestPinterestImageFromImagesObject(pinNode.optJSONObject("images"))?.let { best ->
                    considerCandidate(best.url, best.width, best.height)
                }
                if (selectedByKey.isEmpty()) {
                    considerCandidate(pinNode.optString("image_large_url", ""))
                }
            }

            if (selectedByKey.isNotEmpty()) break
        }

        // 2. JSON-LD <script type="application/ld+json">
        if (selectedByKey.isEmpty()) {
            for (match in PINTEREST_LD_JSON_SCRIPT_REGEX.findAll(html)) {
                val body = match.groupValues.getOrNull(1)?.trim().orEmpty()
                val obj = runCatching { JSONObject(body) }.getOrNull() ?: continue
                val imageField = obj.opt("image")
                when (imageField) {
                    is String -> considerCandidate(imageField)
                    is JSONObject -> considerCandidate(
                        imageField.optString("url", ""),
                        imageField.optInt("width", 0).takeIf { it > 0 },
                        imageField.optInt("height", 0).takeIf { it > 0 }
                    )
                    is JSONArray -> {
                        for (i in 0 until minOf(imageField.length(), MAX_PINTEREST_CAROUSEL_PHOTOS)) {
                            val el = imageField.opt(i)
                            if (el is String) considerCandidate(el)
                            else if (el is JSONObject) considerCandidate(el.optString("url", ""))
                        }
                    }
                }
                if (resolvedTitle.isNullOrBlank()) {
                    resolvedTitle = obj.optString("headline", "").trim().takeIf { it.isNotEmpty() }
                        ?: obj.optString("name", "").trim().takeIf { it.isNotEmpty() }
                }
                if (resolvedAuthor.isNullOrBlank()) {
                    resolvedAuthor = obj.optJSONObject("author")?.optString("name", "")?.trim()
                        ?.takeIf { it.isNotEmpty() }
                }
                if (selectedByKey.isNotEmpty()) break
            }
        }

        // 3. OpenGraph / Twitter meta tags (e.g. og:image)
        if (selectedByKey.isEmpty()) {
            val metaCandidates = listOfNotNull(
                OG_IMAGE_REGEX.find(html)?.groupValues?.getOrNull(1),
                OG_IMAGE_CONTENT_FIRST_REGEX.find(html)?.groupValues?.getOrNull(1),
                TWITTER_IMAGE_META_REGEX.find(html)?.groupValues?.getOrNull(1),
                TWITTER_IMAGE_META_CONTENT_FIRST_REGEX.find(html)?.groupValues?.getOrNull(1)
            )
            for (raw in metaCandidates) {
                considerCandidate(raw)
                if (selectedByKey.isNotEmpty()) break
            }
        }

        // 4. Last resort: explicit i.pinimg.com/originals/... URL present in HTML
        if (selectedByKey.isEmpty() && originalsByCanonicalKey.isNotEmpty()) {
            considerCandidate(originalsByCanonicalKey.values.first())
        }

        if (selectedByKey.isEmpty()) return null

        val finalId = resolvedPinId?.takeIf { it.isNotBlank() } ?: "pin"
        val ogTitle = OG_TITLE_REGEX.find(html)?.groupValues?.getOrNull(1)
            ?.let(::unescapeHtmlText)?.trim()?.takeIf { it.isNotEmpty() }
        val finalTitle = resolvedTitle?.let(::unescapeHtmlText)?.takeIf { it.isNotBlank() }
            ?: ogTitle
            ?: "Pinterest Pin"

        val items = selectedByKey.values
            .take(MAX_PINTEREST_CAROUSEL_PHOTOS)
            .mapIndexed { idx, candidate ->
                ExtractedPhotoItem(
                    id = "${finalId}_pin_${idx + 1}",
                    imageUrl = candidate.url,
                    thumbnailUrl = candidate.url,
                    width = candidate.width,
                    height = candidate.height,
                    extension = inferImageExtension(candidate.url),
                    isVideo = false
                )
            }

        return PhotoGalleryResult(
            id = finalId,
            platform = PLATFORM_PINTEREST,
            title = finalTitle,
            author = resolvedAuthor?.let(::unescapeHtmlText)?.takeIf { it.isNotBlank() },
            webpageUrl = pageUrl.trim(),
            items = items,
            httpHeaders = ensureDefaultReferer(headers, "https://www.pinterest.com/"),
            extractionSource = extractionSource
        )
    }

    internal fun isValidPinterestPinImageUrl(url: String): Boolean {
        if (!isHttpUrl(url)) return false
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val host = uri.host?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT) ?: return false
        if (host != "i.pinimg.com") return false

        val pathLower = uri.rawPath.orEmpty().lowercase(Locale.ROOT)
        if (pathLower.isEmpty()) return false
        if (pathLower.contains("/avatars/") ||
            pathLower.contains("/user/") ||
            pathLower.contains("/users/") ||
            pathLower.contains("default_") ||
            pathLower.contains("favicon") ||
            pathLower.contains("sprite") ||
            pathLower.contains("logo") ||
            pathLower.startsWith("/30x30") ||
            pathLower.startsWith("/60x60") ||
            pathLower.startsWith("/75x75") ||
            pathLower.startsWith("/136x136") ||
            pathLower.startsWith("/140x140") ||
            pathLower.startsWith("/170x") ||
            pathLower.startsWith("/236x") ||
            pathLower.startsWith("/280x280")
        ) {
            return false
        }
        return pathLower.endsWith(".jpg") ||
            pathLower.endsWith(".jpeg") ||
            pathLower.endsWith(".png") ||
            pathLower.endsWith(".webp")
    }

    internal fun canonicalPinterestImageKey(url: String): String {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return ""
        val path = uri.rawPath.orEmpty()
        val match = PINTEREST_SIZE_PATH_REGEX.find(path)
        return match?.groupValues?.getOrNull(2)?.lowercase(Locale.ROOT)
            ?: path.trimStart('/').lowercase(Locale.ROOT)
    }

    private fun pinterestImageQualityScore(url: String): Int {
        val path = runCatching { URI(url.trim()).rawPath.orEmpty() }.getOrDefault("")
        val sizeSegment = PINTEREST_SIZE_PATH_REGEX.find(path)?.groupValues?.getOrNull(1)
            ?.lowercase(Locale.ROOT).orEmpty()
        return when {
            sizeSegment == "originals" -> 10_000
            sizeSegment.endsWith("x") -> sizeSegment.removeSuffix("x").toIntOrNull() ?: 400
            sizeSegment.contains('x') -> sizeSegment.substringBefore('x').toIntOrNull() ?: 400
            else -> 400
        }
    }

    private fun extractBestPinterestImageFromImagesObject(imagesObj: JSONObject?): ScoredPinterestCandidate? {
        if (imagesObj == null) return null
        var best: ScoredPinterestCandidate? = null
        val preferredKeys = listOf("orig", "originals", "1200x", "736x", "564x", "474x")
        val keys = LinkedHashSet<String>(preferredKeys)
        val iter = imagesObj.keys()
        while (iter.hasNext()) {
            keys.add(iter.next())
        }
        for (key in keys) {
            val entry = imagesObj.optJSONObject(key) ?: continue
            val url = entry.optString("url", "").trim().let(::unescapeHtmlUrl)
            if (!isValidPinterestPinImageUrl(url)) continue
            val width = entry.optInt("width", 0).takeIf { it > 0 }
            val height = entry.optInt("height", 0).takeIf { it > 0 }
            val score = pinterestImageQualityScore(url) + (if (key == "orig" || key == "originals") 500 else 0)
            if (best == null || score > best.score) {
                best = ScoredPinterestCandidate(url = url, width = width, height = height, score = score)
            }
        }
        return best
    }

    private fun findPinterestPinNode(root: JSONObject, expectedPinId: String?): JSONObject? {
        var bestFallback: JSONObject? = null

        fun walk(node: Any?, depth: Int): JSONObject? {
            if (node == null || depth > 14) return null
            when (node) {
                is JSONObject -> {
                    val hasImages = node.optJSONObject("images") != null ||
                        node.optJSONObject("carousel_data")?.optJSONArray("carousel_slots") != null ||
                        node.optString("image_large_url", "").contains("pinimg.com")
                    if (hasImages) {
                        val nodeId = node.optString("id", "").trim()
                            .ifEmpty { node.optString("entityId", "").trim() }
                        if (!expectedPinId.isNullOrBlank() && nodeId == expectedPinId) {
                            return node
                        }
                        if (bestFallback == null) {
                            bestFallback = node
                        }
                    }
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val child = node.opt(k)
                        if (child is JSONObject || child is JSONArray) {
                            walk(child, depth + 1)?.let { return it }
                        }
                    }
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) {
                        val child = node.opt(i)
                        if (child is JSONObject || child is JSONArray) {
                            walk(child, depth + 1)?.let { return it }
                        }
                    }
                }
            }
            return null
        }

        return walk(root, 0) ?: bestFallback
    }

    /**
     * Parses X (Twitter) photo-only tweets (multi-photo posts & carousels) from public syndication
     * JSON (`cdn.syndication.twimg.com/tweet-result`), FxTwitter JSON, or VxTwitter JSON.
     *
     * Skips `video` and `animated_gif` entries so video/GIF tweets continue using `yt-dlp`.
     */
    fun parseXPhotoTweetFromJson(
        jsonText: String,
        pageUrl: String,
        headers: Map<String, String> = emptyMap(),
        extractionSource: String = SOURCE_X_SYNDICATION_JSON
    ): PhotoGalleryResult? {
        val root = runCatching { JSONObject(jsonText.trim()) }.getOrNull() ?: return null
        val tweetObj = root.optJSONObject("tweet") ?: root

        val tweetId = tweetObj.optString("id_str", "").trim()
            .ifEmpty { tweetObj.optString("id", "").trim() }
            .ifEmpty { tweetObj.optString("tweetID", "").trim() }
            .ifEmpty { SocialPlatformUrlHelper.extractXTweetId(pageUrl).orEmpty() }
            .ifEmpty { "tweet" }

        val userObj = tweetObj.optJSONObject("user") ?: tweetObj.optJSONObject("author")
        val author = userObj?.optString("screen_name", "")?.trim()?.takeIf { it.isNotEmpty() }
            ?: userObj?.optString("screenName", "")?.trim()?.takeIf { it.isNotEmpty() }
            ?: tweetObj.optString("user_screen_name", "").trim().takeIf { it.isNotEmpty() }
            ?: SocialPlatformUrlHelper.extractXHandle(pageUrl)

        val title = tweetObj.optString("text", "").trim().takeIf { it.isNotEmpty() }
            ?: author?.let { "@$it" }
            ?: "X Photos"

        val items = mutableListOf<ExtractedPhotoItem>()
        val seenKeys = LinkedHashSet<String>()

        fun addPhotoCandidate(rawUrl: String?, width: Int? = null, height: Int? = null) {
            if (items.size >= MAX_X_TWEET_PHOTOS) return
            val clean = rawUrl?.let(::unescapeHtmlUrl)?.takeIf { it.isNotBlank() } ?: return
            if (!isValidXTweetPhotoUrl(clean)) return
            val key = canonicalXMediaKey(clean).ifEmpty { clean }
            if (!seenKeys.add(key)) return
            val upgraded = upgradeXPhotoUrlToBestQuality(clean)
            items.add(
                ExtractedPhotoItem(
                    id = "${tweetId}_photo_${items.size + 1}",
                    imageUrl = upgraded,
                    thumbnailUrl = upgraded,
                    width = width,
                    height = height,
                    extension = inferXPhotoExtension(upgraded),
                    isVideo = false
                )
            )
        }

        // 1. Syndication `mediaDetails[]` (only type == "photo")
        val mediaDetails = tweetObj.optJSONArray("mediaDetails")
        if (mediaDetails != null) {
            for (i in 0 until mediaDetails.length()) {
                val entry = mediaDetails.optJSONObject(i) ?: continue
                val type = entry.optString("type", "").trim().lowercase(Locale.ROOT)
                if (type.isNotEmpty() && type != "photo" && type != "image") continue
                val url = entry.optString("media_url_https", "").trim()
                    .ifEmpty { entry.optString("media_url", "").trim() }
                val origInfo = entry.optJSONObject("original_info")
                val w = origInfo?.optInt("width", 0)?.takeIf { it > 0 }
                val h = origInfo?.optInt("height", 0)?.takeIf { it > 0 }
                addPhotoCandidate(url, w, h)
            }
        }

        // 2. Syndication `photos[]` or FxTwitter `media.photos[]`
        val photosArrays = listOfNotNull(
            tweetObj.optJSONArray("photos"),
            tweetObj.optJSONObject("media")?.optJSONArray("photos")
        )
        for (arr in photosArrays) {
            for (i in 0 until arr.length()) {
                val photo = arr.optJSONObject(i) ?: continue
                val url = photo.optString("url", "").trim()
                val w = photo.optInt("width", 0).takeIf { it > 0 }
                val h = photo.optInt("height", 0).takeIf { it > 0 }
                addPhotoCandidate(url, w, h)
            }
        }

        // 3. VxTwitter `media_extended[]` (only type == "image" or "photo")
        val mediaExtended = tweetObj.optJSONArray("media_extended")
        if (mediaExtended != null) {
            for (i in 0 until mediaExtended.length()) {
                val entry = mediaExtended.optJSONObject(i) ?: continue
                val type = entry.optString("type", "").trim().lowercase(Locale.ROOT)
                if (type != "image" && type != "photo") continue
                val url = entry.optString("url", "").trim()
                val sizeObj = entry.optJSONObject("size")
                val w = sizeObj?.optInt("width", 0)?.takeIf { it > 0 }
                val h = sizeObj?.optInt("height", 0)?.takeIf { it > 0 }
                addPhotoCandidate(url, w, h)
            }
        }

        if (items.isEmpty()) return null

        return PhotoGalleryResult(
            id = tweetId,
            platform = PLATFORM_X,
            title = title,
            author = author,
            webpageUrl = pageUrl.trim(),
            items = items,
            httpHeaders = ensureDefaultReferer(headers, "https://x.com/"),
            extractionSource = extractionSource
        )
    }

    /**
     * Lightweight HTML fallback for X (Twitter) photo tweets (1–4 photos): extracts valid
     * `pbs.twimg.com/media/...` photo URLs, upgrades them to `name=orig`, and strictly filters
     * out `profile_images`, emoji, video thumbnails, and ad cards.
     */
    fun parseXPhotoTweetFromHtml(
        html: String,
        pageUrl: String,
        headers: Map<String, String> = emptyMap(),
        extractionSource: String = SOURCE_X_HTML
    ): PhotoGalleryResult? {
        if (html.isBlank()) return null

        val tweetId = SocialPlatformUrlHelper.extractXTweetId(pageUrl) ?: "tweet"
        val author = SocialPlatformUrlHelper.extractXHandle(pageUrl)
        val ogDesc = OG_DESCRIPTION_REGEX.find(html)?.groupValues?.getOrNull(1)
            ?.let(::unescapeHtmlText)?.trim()?.takeIf { it.isNotEmpty() }
        val ogTitle = OG_TITLE_REGEX.find(html)?.groupValues?.getOrNull(1)
            ?.let(::unescapeHtmlText)?.trim()?.takeIf { it.isNotEmpty() }
        val title = ogDesc ?: ogTitle ?: author?.let { "@$it" } ?: "X Photos"

        val items = mutableListOf<ExtractedPhotoItem>()
        val seenKeys = LinkedHashSet<String>()

        fun addCandidate(rawUrl: String?) {
            if (items.size >= MAX_X_TWEET_PHOTOS) return
            val clean = rawUrl?.let(::unescapeHtmlUrl)?.takeIf { it.isNotBlank() } ?: return
            if (!isValidXTweetPhotoUrl(clean)) return
            val key = canonicalXMediaKey(clean).ifEmpty { clean }
            if (!seenKeys.add(key)) return
            val upgraded = upgradeXPhotoUrlToBestQuality(clean)
            items.add(
                ExtractedPhotoItem(
                    id = "${tweetId}_photo_${items.size + 1}",
                    imageUrl = upgraded,
                    thumbnailUrl = upgraded,
                    extension = inferXPhotoExtension(upgraded),
                    isVideo = false
                )
            )
        }

        for (match in OG_IMAGE_REGEX.findAll(html)) {
            addCandidate(match.groupValues.getOrNull(1))
        }
        for (match in OG_IMAGE_CONTENT_FIRST_REGEX.findAll(html)) {
            addCandidate(match.groupValues.getOrNull(1))
        }
        for (match in TWITTER_IMAGE_META_REGEX.findAll(html)) {
            addCandidate(match.groupValues.getOrNull(1))
        }
        for (match in TWITTER_IMAGE_META_CONTENT_FIRST_REGEX.findAll(html)) {
            addCandidate(match.groupValues.getOrNull(1))
        }
        for (match in X_MEDIA_URL_REGEX.findAll(html)) {
            addCandidate(match.value)
        }

        if (items.isEmpty()) return null

        return PhotoGalleryResult(
            id = tweetId,
            platform = PLATFORM_X,
            title = title,
            author = author,
            webpageUrl = pageUrl.trim(),
            items = items,
            httpHeaders = ensureDefaultReferer(headers, "https://x.com/"),
            extractionSource = extractionSource
        )
    }

    internal fun isValidXTweetPhotoUrl(url: String): Boolean {
        if (!isHttpUrl(url)) return false
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val host = uri.host?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT) ?: return false
        if (host != "pbs.twimg.com") return false

        val pathLower = uri.rawPath.orEmpty().lowercase(Locale.ROOT)
        if (!pathLower.startsWith("/media/")) return false
        if (pathLower.contains("profile_images") ||
            pathLower.contains("profile_banners") ||
            pathLower.contains("emoji") ||
            pathLower.contains("twemoji") ||
            pathLower.contains("card_img") ||
            pathLower.contains("ext_tw_video_thumb") ||
            pathLower.contains("amplify_video_thumb") ||
            pathLower.contains("tweet_video_thumb") ||
            pathLower.contains("semantic_core_img") ||
            pathLower.contains("hashflags")
        ) {
            return false
        }
        val mediaSegment = pathLower.removePrefix("/media/").substringBefore('/')
        return mediaSegment.length >= 6
    }

    internal fun canonicalXMediaKey(url: String): String {
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return ""
        val path = uri.rawPath.orEmpty()
        if (!path.startsWith("/media/", ignoreCase = true)) return ""
        return path.substringAfter("/media/")
            .substringBefore('/')
            .substringBefore(':')
            .substringBefore('.')
            .trim()
            .lowercase(Locale.ROOT)
    }

    /**
     * Upgrades any `pbs.twimg.com/media/...` photo URL to original quality (`name=orig`) while
     * preserving the image format (`jpg`, `png`, `webp`).
     */
    internal fun upgradeXPhotoUrlToBestQuality(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return trimmed
        val host = uri.host?.lowercase(Locale.ROOT) ?: return trimmed
        if (host != "pbs.twimg.com") return trimmed

        val rawPath = uri.rawPath.orEmpty()
        val cleanPath = rawPath.substringBefore(':')
        val formatFromQuery = X_FORMAT_QUERY_REGEX.find(uri.rawQuery.orEmpty())
            ?.groupValues?.getOrNull(1)?.lowercase(Locale.ROOT)
        val hasPathExt = cleanPath.lowercase(Locale.ROOT).let {
            it.endsWith(".jpg") || it.endsWith(".jpeg") || it.endsWith(".png") || it.endsWith(".webp")
        }

        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: "https"
        return if (formatFromQuery != null) {
            "$scheme://$host$cleanPath?format=$formatFromQuery&name=orig"
        } else if (hasPathExt) {
            "$scheme://$host$cleanPath?name=orig"
        } else {
            "$scheme://$host$cleanPath?format=jpg&name=orig"
        }
    }

    private fun inferXPhotoExtension(url: String): String {
        val formatFromQuery = X_FORMAT_QUERY_REGEX.find(url.substringAfter('?', ""))
            ?.groupValues?.getOrNull(1)?.lowercase(Locale.ROOT)
        if (formatFromQuery != null) {
            return if (formatFromQuery == "jpeg") "jpg" else formatFromQuery
        }
        return inferImageExtension(url)
    }
}
