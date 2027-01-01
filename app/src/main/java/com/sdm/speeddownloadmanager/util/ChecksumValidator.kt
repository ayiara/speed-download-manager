package com.sdm.speeddownloadmanager.util

import android.content.Context
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale

/**
 * Supported hash algorithms for pre-download expected checksum verification.
 */
enum class ChecksumAlgorithm(
    val jcaName: String,
    val displayName: String,
    val hexLength: Int
) {
    MD5("MD5", "MD5", 32),
    SHA256("SHA-256", "SHA-256", 64)
}

/**
 * Persisted string constants stored in `download_tasks.checksumStatus`.
 */
object ChecksumStatus {
    const val PENDING = "PENDING"
    const val VERIFIED = "VERIFIED"
    const val MISMATCH = "MISMATCH"
    const val ERROR = "ERROR"
}

data class ParsedChecksum(
    val algorithm: ChecksumAlgorithm,
    val normalizedHex: String
)

sealed interface ChecksumParseResult {
    data object Empty : ChecksumParseResult
    data class Valid(val checksum: ParsedChecksum) : ChecksumParseResult
    data object Invalid : ChecksumParseResult
}

data class ChecksumVerificationOutcome(
    val status: String,
    val algorithm: ChecksumAlgorithm?,
    val expectedHex: String,
    val actualHex: String? = null
)

/**
 * Pure helper for parsing, validating, and verifying MD5 / SHA-256 checksums.
 *
 * Supported user input formats:
 * - Raw 32-char hex (MD5) or 64-char hex (SHA-256), any case
 * - Algorithm-prefixed form: `sha256:<hex>`, `sha-256:<hex>`, `md5:<hex>`
 * - GNU coreutils `SHA256SUMS` / `MD5SUMS` lines: `<hex>  filename.apk` or `<hex> *filename.apk`
 * - BSD/OpenSSL style: `SHA256 (filename.apk) = <hex>` / `MD5 (filename.apk) = <hex>`
 */
object ChecksumValidator {

    private const val STREAM_BUFFER_SIZE = 64 * 1024
    private val HEX_32 = Regex("^[0-9a-f]{32}$")
    private val HEX_64 = Regex("^[0-9a-f]{64}$")
    private val BSD_FORMAT = Regex("""^(sha-?256|md5)\s*\([^)]*\)\s*=\s*([0-9a-f]+)$""", RegexOption.IGNORE_CASE)
    private val PREFIX_FORMAT = Regex("""^(sha-?256|md5)\s*:\s*(\S+).*$""", RegexOption.IGNORE_CASE)

    fun parse(rawInput: String?): ChecksumParseResult {
        if (rawInput.isNullOrBlank()) return ChecksumParseResult.Empty

        val firstNonBlankLine = rawInput
            .lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: return ChecksumParseResult.Empty

        // 1. BSD / OpenSSL format: SHA256 (file.apk) = <hex>
        BSD_FORMAT.matchEntire(firstNonBlankLine)?.let { match ->
            val algoToken = match.groupValues[1].lowercase(Locale.ROOT)
            val hex = match.groupValues[2].lowercase(Locale.ROOT)
            return validateWithExpectedPrefix(algoToken, hex)
        }

        // 2. Prefix format: sha256:<hex> or md5:<hex>
        PREFIX_FORMAT.matchEntire(firstNonBlankLine)?.let { match ->
            val algoToken = match.groupValues[1].lowercase(Locale.ROOT)
            val hex = match.groupValues[2].lowercase(Locale.ROOT)
            return validateWithExpectedPrefix(algoToken, hex)
        }

        // 3. GNU SHA256SUMS / MD5SUMS format ("<hex>  filename") or plain hex
        val firstToken = firstNonBlankLine
            .split(Regex("""\s+"""))
            .firstOrNull()
            ?.lowercase(Locale.ROOT)
            .orEmpty()

        return when {
            HEX_64.matches(firstToken) -> ChecksumParseResult.Valid(
                ParsedChecksum(ChecksumAlgorithm.SHA256, firstToken)
            )
            HEX_32.matches(firstToken) -> ChecksumParseResult.Valid(
                ParsedChecksum(ChecksumAlgorithm.MD5, firstToken)
            )
            else -> ChecksumParseResult.Invalid
        }
    }

    fun detectAlgorithm(normalizedHex: String?): ChecksumAlgorithm? {
        val clean = normalizedHex?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return when {
            HEX_64.matches(clean) -> ChecksumAlgorithm.SHA256
            HEX_32.matches(clean) -> ChecksumAlgorithm.MD5
            else -> null
        }
    }

    /**
     * Streams [input] through a single [MessageDigest] for [algorithm] and returns
     * the lowercase hex digest. Propagates [CancellationException].
     */
    suspend fun computeDigest(
        input: InputStream,
        algorithm: ChecksumAlgorithm
    ): String {
        val digest = MessageDigest.getInstance(algorithm.jcaName)
        val buffer = ByteArray(STREAM_BUFFER_SIZE)
        while (true) {
            currentCoroutineContext().ensureActive()
            val bytesRead = input.read(buffer)
            if (bytesRead <= 0) break
            digest.update(buffer, 0, bytesRead)
        }
        return digest.digest().toHexLower()
    }

    /**
     * Verifies [input] against [expectedChecksum] using only the matching algorithm.
     */
    suspend fun verifyStream(
        input: InputStream,
        expectedChecksum: String
    ): ChecksumVerificationOutcome {
        val parsed = when (val result = parse(expectedChecksum)) {
            is ChecksumParseResult.Valid -> result.checksum
            else -> {
                return ChecksumVerificationOutcome(
                    status = ChecksumStatus.ERROR,
                    algorithm = null,
                    expectedHex = expectedChecksum.trim().lowercase(Locale.ROOT)
                )
            }
        }
        val actualHex = computeDigest(input, parsed.algorithm)
        val status = if (actualHex.equals(parsed.normalizedHex, ignoreCase = true)) {
            ChecksumStatus.VERIFIED
        } else {
            ChecksumStatus.MISMATCH
        }
        return ChecksumVerificationOutcome(
            status = status,
            algorithm = parsed.algorithm,
            expectedHex = parsed.normalizedHex,
            actualHex = actualHex
        )
    }

    /**
     * Verifies an exported [exportedUri] on [Dispatchers.IO] without ever modifying or deleting the file.
     */
    suspend fun verifyUri(
        context: Context,
        exportedUri: String,
        expectedChecksum: String
    ): ChecksumVerificationOutcome = withContext(Dispatchers.IO) {
        val parsed = when (val result = parse(expectedChecksum)) {
            is ChecksumParseResult.Valid -> result.checksum
            else -> {
                return@withContext ChecksumVerificationOutcome(
                    status = ChecksumStatus.ERROR,
                    algorithm = null,
                    expectedHex = expectedChecksum.trim().lowercase(Locale.ROOT)
                )
            }
        }
        try {
            val stream = context.contentResolver.openInputStream(exportedUri.toUri())
                ?: return@withContext ChecksumVerificationOutcome(
                    status = ChecksumStatus.ERROR,
                    algorithm = parsed.algorithm,
                    expectedHex = parsed.normalizedHex
                )
            stream.use { input ->
                verifyStream(input, parsed.normalizedHex)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            ChecksumVerificationOutcome(
                status = ChecksumStatus.ERROR,
                algorithm = parsed.algorithm,
                expectedHex = parsed.normalizedHex
            )
        }
    }

    private fun validateWithExpectedPrefix(
        algoToken: String,
        hex: String
    ): ChecksumParseResult {
        return when {
            algoToken == "sha256" || algoToken == "sha-256" -> {
                if (HEX_64.matches(hex)) {
                    ChecksumParseResult.Valid(ParsedChecksum(ChecksumAlgorithm.SHA256, hex))
                } else {
                    ChecksumParseResult.Invalid
                }
            }
            algoToken == "md5" -> {
                if (HEX_32.matches(hex)) {
                    ChecksumParseResult.Valid(ParsedChecksum(ChecksumAlgorithm.MD5, hex))
                } else {
                    ChecksumParseResult.Invalid
                }
            }
            else -> ChecksumParseResult.Invalid
        }
    }

    private fun ByteArray.toHexLower(): String {
        val chars = CharArray(size * 2)
        val digits = "0123456789abcdef"
        for (i in indices) {
            val value = this[i].toInt() and 0xFF
            chars[i * 2] = digits[value ushr 4]
            chars[i * 2 + 1] = digits[value and 0x0F]
        }
        return String(chars)
    }
}
