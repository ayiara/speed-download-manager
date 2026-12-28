package com.sdm.speeddownloadmanager.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

sealed interface ReleaseNotesInlineSpan {
    val text: String

    data class Plain(override val text: String) : ReleaseNotesInlineSpan
    data class Bold(override val text: String) : ReleaseNotesInlineSpan
    data class Italic(override val text: String) : ReleaseNotesInlineSpan
    data class Code(override val text: String) : ReleaseNotesInlineSpan
}

sealed interface ReleaseNotesBlock {
    data class Heading(
        val level: Int,
        val spans: List<ReleaseNotesInlineSpan>
    ) : ReleaseNotesBlock

    data class BulletItem(
        val spans: List<ReleaseNotesInlineSpan>
    ) : ReleaseNotesBlock

    data class NumberedItem(
        val number: String,
        val spans: List<ReleaseNotesInlineSpan>
    ) : ReleaseNotesBlock

    data class Blockquote(
        val spans: List<ReleaseNotesInlineSpan>
    ) : ReleaseNotesBlock

    data class Paragraph(
        val spans: List<ReleaseNotesInlineSpan>
    ) : ReleaseNotesBlock

    data object Divider : ReleaseNotesBlock
}

fun List<ReleaseNotesInlineSpan>.toPlainText(): String =
    joinToString(separator = "") { it.text }

private val HEADING_REGEX = Regex("""^(#{1,6})\s+(.+?)\s*#*\s*$""")
private val BULLET_REGEX = Regex("""^\s*[-*+]\s+(.+)$""")
private val ORDERED_REGEX = Regex("""^\s*(\d+)\.\s+(.+)$""")
private val BLOCKQUOTE_REGEX = Regex("""^\s*>\s?(.*)$""")
private val DIVIDER_REGEX = Regex("""^\s*(?:-{3,}|\*{3,}|_{3,})\s*$""")
private val CODE_FENCE_REGEX = Regex("""^\s*```.*$""")
private val VERIFICATION_HEADING_REGEX =
    Regex("""(?i)\b(?:verification|checksums?|sha-?256)\b""")
private val SHA256_HASH_LINE_REGEX = Regex("""(?i)\b[0-9a-f]{64}\b""")

/**
 * Strips technical SHA-256 verification sections (e.g. `## Verification (SHA-256)`) and
 * raw 64-character hex digest lines from release notes shown to users in the UI dialog.
 *
 * This is purely a display transform and does not alter the raw release `body` used by
 * the backend updater for SHA-256 verification.
 */
fun stripTechnicalVerificationSection(markdown: String): String {
    if (markdown.isBlank()) return ""

    val normalized = markdown.replace("\r\n", "\n").replace('\r', '\n')
    val lines = normalized.split('\n')
    val kept = mutableListOf<String>()
    var skippingSectionLevel: Int? = null
    var inCodeFence = false

    for (rawLine in lines) {
        val trimmed = rawLine.trim()
        if (CODE_FENCE_REGEX.matches(trimmed)) {
            inCodeFence = !inCodeFence
            continue
        }

        val headingMatch = if (!inCodeFence) HEADING_REGEX.matchEntire(trimmed) else null
        if (headingMatch != null) {
            val level = headingMatch.groupValues[1].length
            val headingText = headingMatch.groupValues[2].trim()
            if (VERIFICATION_HEADING_REGEX.containsMatchIn(headingText)) {
                skippingSectionLevel = level
                continue
            } else if (skippingSectionLevel != null && level <= skippingSectionLevel) {
                skippingSectionLevel = null
            }
        }

        if (skippingSectionLevel != null) continue
        if (SHA256_HASH_LINE_REGEX.containsMatchIn(rawLine)) continue

        kept.add(rawLine)
    }

    // Trim trailing blank lines and orphaned horizontal rules left after stripping verification blocks
    while (kept.isNotEmpty()) {
        val last = kept.last().trim()
        if (last.isEmpty() || DIVIDER_REGEX.matches(last)) {
            kept.removeAt(kept.lastIndex)
        } else {
            break
        }
    }

    return kept.joinToString("\n").trim()
}

/**
 * Parses GitHub Releases Markdown into structured [ReleaseNotesBlock] items with
 * raw Markdown syntax (`##`, `###`, `- `, `1. `, `> `, `**bold**`, `*italic*`, `` `code` ``)
 * stripped cleanly and technical SHA-256 verification blocks hidden from the dialog UI.
 */
fun parseReleaseNotesBlocks(
    markdown: String,
    hideVerificationSection: Boolean = true
): List<ReleaseNotesBlock> {
    val prepared = if (hideVerificationSection) {
        stripTechnicalVerificationSection(markdown)
    } else {
        markdown.replace("\r\n", "\n").replace('\r', '\n')
    }
    if (prepared.isBlank()) return emptyList()

    val lines = prepared.split('\n')
    val blocks = mutableListOf<ReleaseNotesBlock>()
    val paragraphBuffer = mutableListOf<String>()
    val blockquoteBuffer = mutableListOf<String>()

    fun flushParagraph() {
        if (paragraphBuffer.isNotEmpty()) {
            val joined = paragraphBuffer.joinToString("\n")
            blocks.add(ReleaseNotesBlock.Paragraph(parseReleaseNotesInlineSpans(joined)))
            paragraphBuffer.clear()
        }
    }

    fun flushBlockquote() {
        if (blockquoteBuffer.isNotEmpty()) {
            val joined = blockquoteBuffer.joinToString("\n").trim()
            if (joined.isNotEmpty()) {
                blocks.add(ReleaseNotesBlock.Blockquote(parseReleaseNotesInlineSpans(joined)))
            }
            blockquoteBuffer.clear()
        }
    }

    for (rawLine in lines) {
        val trimmed = rawLine.trim()
        if (trimmed.isEmpty()) {
            flushParagraph()
            flushBlockquote()
            continue
        }
        if (CODE_FENCE_REGEX.matches(trimmed)) {
            flushParagraph()
            flushBlockquote()
            continue
        }

        val quoteMatch = BLOCKQUOTE_REGEX.matchEntire(rawLine)
        if (quoteMatch != null) {
            flushParagraph()
            val quoteLine = quoteMatch.groupValues[1].trimEnd()
            if (quoteLine.isNotEmpty() || blockquoteBuffer.isNotEmpty()) {
                blockquoteBuffer.add(quoteLine)
            }
            continue
        } else {
            flushBlockquote()
        }

        if (DIVIDER_REGEX.matches(trimmed)) {
            flushParagraph()
            blocks.add(ReleaseNotesBlock.Divider)
            continue
        }

        val headingMatch = HEADING_REGEX.matchEntire(trimmed)
        if (headingMatch != null) {
            flushParagraph()
            val level = headingMatch.groupValues[1].length
            val content = headingMatch.groupValues[2].trim()
            if (content.isNotEmpty()) {
                blocks.add(
                    ReleaseNotesBlock.Heading(
                        level = level,
                        spans = parseReleaseNotesInlineSpans(content)
                    )
                )
            }
            continue
        }

        val bulletMatch = BULLET_REGEX.matchEntire(rawLine)
        if (bulletMatch != null) {
            flushParagraph()
            val content = bulletMatch.groupValues[1].trim()
            if (content.isNotEmpty()) {
                blocks.add(ReleaseNotesBlock.BulletItem(parseReleaseNotesInlineSpans(content)))
            }
            continue
        }

        val orderedMatch = ORDERED_REGEX.matchEntire(rawLine)
        if (orderedMatch != null) {
            flushParagraph()
            val number = orderedMatch.groupValues[1]
            val content = orderedMatch.groupValues[2].trim()
            if (content.isNotEmpty()) {
                blocks.add(
                    ReleaseNotesBlock.NumberedItem(
                        number = number,
                        spans = parseReleaseNotesInlineSpans(content)
                    )
                )
            }
            continue
        }

        paragraphBuffer.add(trimmed)
    }

    flushParagraph()
    flushBlockquote()

    return blocks
}

/**
 * Parses inline `**bold**`, `*italic*`, `` `code` ``, and `[label](url)` spans in a single
 * linear pass without losing characters on unclosed delimiters.
 */
fun parseReleaseNotesInlineSpans(text: String): List<ReleaseNotesInlineSpan> {
    if (text.isEmpty()) return emptyList()

    val spans = mutableListOf<ReleaseNotesInlineSpan>()
    val plain = StringBuilder()
    var i = 0
    val len = text.length

    fun flushPlain() {
        if (plain.isNotEmpty()) {
            spans.add(ReleaseNotesInlineSpan.Plain(plain.toString()))
            plain.clear()
        }
    }

    while (i < len) {
        when {
            text[i] == '`' -> {
                val closeIdx = text.indexOf('`', startIndex = i + 1)
                if (closeIdx > i + 1) {
                    flushPlain()
                    spans.add(ReleaseNotesInlineSpan.Code(text.substring(i + 1, closeIdx)))
                    i = closeIdx + 1
                } else {
                    plain.append('`')
                    i++
                }
            }

            i + 1 < len && text[i] == '*' && text[i + 1] == '*' -> {
                val closeIdx = text.indexOf("**", startIndex = i + 2)
                if (closeIdx > i + 2) {
                    flushPlain()
                    val inner = text.substring(i + 2, closeIdx)
                    // Handle inline code embedded inside a bold segment (e.g., **`v1.3.0`**)
                    if ('`' in inner) {
                        appendBoldWithEmbeddedCode(inner, spans)
                    } else {
                        spans.add(ReleaseNotesInlineSpan.Bold(inner))
                    }
                    i = closeIdx + 2
                } else {
                    plain.append("**")
                    i += 2
                }
            }

            text[i] == '*' && (i + 1 < len && !text[i + 1].isWhitespace() && text[i + 1] != '*') -> {
                val closeIdx = findClosingSingleAsterisk(text, startIndex = i + 1)
                if (closeIdx > i + 1) {
                    flushPlain()
                    spans.add(ReleaseNotesInlineSpan.Italic(text.substring(i + 1, closeIdx)))
                    i = closeIdx + 1
                } else {
                    plain.append('*')
                    i++
                }
            }

            text[i] == '[' -> {
                val closeBracket = text.indexOf(']', startIndex = i + 1)
                if (closeBracket > i + 1 && closeBracket + 1 < len && text[closeBracket + 1] == '(') {
                    val closeParen = text.indexOf(')', startIndex = closeBracket + 2)
                    if (closeParen > closeBracket + 2) {
                        val label = text.substring(i + 1, closeBracket)
                        plain.append(label)
                        i = closeParen + 1
                        continue
                    }
                }
                plain.append('[')
                i++
            }

            else -> {
                plain.append(text[i])
                i++
            }
        }
    }

    flushPlain()
    return spans
}

private fun findClosingSingleAsterisk(text: String, startIndex: Int): Int {
    var idx = startIndex
    val len = text.length
    while (idx < len) {
        if (text[idx] == '\n') return -1
        if (text[idx] == '*') {
            val prevIsAsterisk = idx > 0 && text[idx - 1] == '*'
            val nextIsAsterisk = idx + 1 < len && text[idx + 1] == '*'
            val prevIsWhitespace = idx > startIndex && text[idx - 1].isWhitespace()
            if (!prevIsAsterisk && !nextIsAsterisk && !prevIsWhitespace) {
                return idx
            }
        }
        idx++
    }
    return -1
}

private fun appendBoldWithEmbeddedCode(
    inner: String,
    out: MutableList<ReleaseNotesInlineSpan>
) {
    val boldBuf = StringBuilder()
    var idx = 0
    val n = inner.length

    fun flushBold() {
        if (boldBuf.isNotEmpty()) {
            out.add(ReleaseNotesInlineSpan.Bold(boldBuf.toString()))
            boldBuf.clear()
        }
    }

    while (idx < n) {
        if (inner[idx] == '`') {
            val closeIdx = inner.indexOf('`', startIndex = idx + 1)
            if (closeIdx > idx + 1) {
                flushBold()
                out.add(ReleaseNotesInlineSpan.Code(inner.substring(idx + 1, closeIdx)))
                idx = closeIdx + 1
                continue
            }
        }
        boldBuf.append(inner[idx])
        idx++
    }
    flushBold()
}

/**
 * Builds a styled Compose [AnnotatedString] from parsed [ReleaseNotesInlineSpan]s.
 */
fun buildReleaseNotesAnnotatedString(
    spans: List<ReleaseNotesInlineSpan>,
    boldColor: Color,
    codeColor: Color,
    codeBackground: Color
): AnnotatedString = buildAnnotatedString {
    for (span in spans) {
        when (span) {
            is ReleaseNotesInlineSpan.Plain -> append(span.text)
            is ReleaseNotesInlineSpan.Bold -> {
                withStyle(
                    SpanStyle(
                        fontWeight = FontWeight.Bold,
                        color = boldColor
                    )
                ) {
                    append(span.text)
                }
            }
            is ReleaseNotesInlineSpan.Italic -> {
                withStyle(
                    SpanStyle(
                        fontStyle = FontStyle.Italic
                    )
                ) {
                    append(span.text)
                }
            }
            is ReleaseNotesInlineSpan.Code -> {
                withStyle(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        color = codeColor,
                        background = codeBackground
                    )
                ) {
                    append(span.text)
                }
            }
        }
    }
}

/**
 * Lightweight pure-Compose Markdown renderer for GitHub Releases changelogs
 * inside the in-app Update Available dialog.
 */
@Composable
fun ReleaseNotesText(
    markdown: String,
    modifier: Modifier = Modifier
) {
    val blocks = remember(markdown) { parseReleaseNotesBlocks(markdown) }
    val colorScheme = MaterialTheme.colorScheme
    val bodyStyle = MaterialTheme.typography.bodySmall
    val headingColor = colorScheme.onSurface
    val bodyColor = colorScheme.onSurfaceVariant
    val codeColor = colorScheme.primary
    val codeBackground = colorScheme.surfaceContainerHighest.copy(alpha = 0.85f)
    val quoteBarColor = colorScheme.primary.copy(alpha = 0.65f)
    val quoteBackground = colorScheme.surfaceContainerHigh.copy(alpha = 0.65f)

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        blocks.forEachIndexed { index, block ->
            when (block) {
                is ReleaseNotesBlock.Heading -> {
                    val headingStyle = if (block.level <= 2) {
                        MaterialTheme.typography.titleSmall
                    } else {
                        MaterialTheme.typography.labelLarge
                    }
                    Text(
                        text = buildReleaseNotesAnnotatedString(
                            spans = block.spans,
                            boldColor = headingColor,
                            codeColor = codeColor,
                            codeBackground = codeBackground
                        ),
                        style = headingStyle,
                        fontWeight = FontWeight.Bold,
                        color = headingColor,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = if (index > 0) 6.dp else 0.dp)
                    )
                }

                is ReleaseNotesBlock.BulletItem -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = "•",
                            style = bodyStyle,
                            fontWeight = FontWeight.Bold,
                            color = colorScheme.primary,
                            modifier = Modifier.width(14.dp)
                        )
                        Text(
                            text = buildReleaseNotesAnnotatedString(
                                spans = block.spans,
                                boldColor = headingColor,
                                codeColor = codeColor,
                                codeBackground = codeBackground
                            ),
                            style = bodyStyle,
                            color = bodyColor,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                is ReleaseNotesBlock.NumberedItem -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "${block.number}.",
                            style = bodyStyle,
                            fontWeight = FontWeight.SemiBold,
                            color = colorScheme.primary,
                            modifier = Modifier.widthIn(min = 18.dp)
                        )
                        Text(
                            text = buildReleaseNotesAnnotatedString(
                                spans = block.spans,
                                boldColor = headingColor,
                                codeColor = codeColor,
                                codeBackground = codeBackground
                            ),
                            style = bodyStyle,
                            color = bodyColor,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                is ReleaseNotesBlock.Blockquote -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(quoteBackground)
                            .height(IntrinsicSize.Min)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .fillMaxHeight()
                                .background(quoteBarColor)
                        )
                        Text(
                            text = buildReleaseNotesAnnotatedString(
                                spans = block.spans,
                                boldColor = headingColor,
                                codeColor = codeColor,
                                codeBackground = codeBackground
                            ),
                            style = bodyStyle,
                            fontStyle = FontStyle.Italic,
                            color = bodyColor,
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }

                is ReleaseNotesBlock.Paragraph -> {
                    Text(
                        text = buildReleaseNotesAnnotatedString(
                            spans = block.spans,
                            boldColor = headingColor,
                            codeColor = codeColor,
                            codeBackground = codeBackground
                        ),
                        style = bodyStyle,
                        color = bodyColor,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                ReleaseNotesBlock.Divider -> {
                    HorizontalDivider(
                        color = colorScheme.outlineVariant.copy(alpha = 0.45f),
                        modifier = Modifier.padding(vertical = 2.dp)
                    )
                }
            }
        }
    }
}
