package com.sdm.speeddownloadmanager.util

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets

class ChecksumValidatorTest {

    // Known hashes for "Speed Download Manager"
    private val samplePayload = "Speed Download Manager".toByteArray(StandardCharsets.UTF_8)
    // echo -n "Speed Download Manager" | sha256sum / md5sum
    private val validSha256 = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
    private val validMd5 = "d41d8cd98f00b204e9800998ecf8427e"

    @Test
    fun parse_emptyOrBlank_returnsEmpty() {
        assertEquals(ChecksumParseResult.Empty, ChecksumValidator.parse(null))
        assertEquals(ChecksumParseResult.Empty, ChecksumValidator.parse(""))
        assertEquals(ChecksumParseResult.Empty, ChecksumValidator.parse("   \n\t  "))
    }

    @Test
    fun parse_plainMd5AndSha256_normalizesToLowercase() {
        val md5Res = ChecksumValidator.parse("  ${validMd5.uppercase()}  ")
        assertTrue(md5Res is ChecksumParseResult.Valid)
        val md5 = (md5Res as ChecksumParseResult.Valid).checksum
        assertEquals(ChecksumAlgorithm.MD5, md5.algorithm)
        assertEquals(validMd5, md5.normalizedHex)

        val shaRes = ChecksumValidator.parse(validSha256.uppercase())
        assertTrue(shaRes is ChecksumParseResult.Valid)
        val sha = (shaRes as ChecksumParseResult.Valid).checksum
        assertEquals(ChecksumAlgorithm.SHA256, sha.algorithm)
        assertEquals(validSha256, sha.normalizedHex)
    }

    @Test
    fun parse_prefixedFormats_detectsAlgorithmAndNormalizes() {
        val shaPrefixed = ChecksumValidator.parse("sha256:$validSha256")
        assertTrue(shaPrefixed is ChecksumParseResult.Valid)
        assertEquals(
            ParsedChecksum(ChecksumAlgorithm.SHA256, validSha256),
            (shaPrefixed as ChecksumParseResult.Valid).checksum
        )

        val shaHyphenPrefixed = ChecksumValidator.parse("SHA-256: ${validSha256.uppercase()}")
        assertTrue(shaHyphenPrefixed is ChecksumParseResult.Valid)
        assertEquals(
            ParsedChecksum(ChecksumAlgorithm.SHA256, validSha256),
            (shaHyphenPrefixed as ChecksumParseResult.Valid).checksum
        )

        val md5Prefixed = ChecksumValidator.parse("MD5:$validMd5")
        assertTrue(md5Prefixed is ChecksumParseResult.Valid)
        assertEquals(
            ParsedChecksum(ChecksumAlgorithm.MD5, validMd5),
            (md5Prefixed as ChecksumParseResult.Valid).checksum
        )
    }

    @Test
    fun parse_sha256SumsAndBsdLines_extractsHash() {
        val gnuLine = "$validSha256  SpeedDownloadManager-v1.6.0.apk"
        val gnuRes = ChecksumValidator.parse(gnuLine)
        assertTrue(gnuRes is ChecksumParseResult.Valid)
        assertEquals(
            ParsedChecksum(ChecksumAlgorithm.SHA256, validSha256),
            (gnuRes as ChecksumParseResult.Valid).checksum
        )

        val gnuBinaryLine = "$validMd5 *archive.zip"
        val md5Res = ChecksumValidator.parse(gnuBinaryLine)
        assertTrue(md5Res is ChecksumParseResult.Valid)
        assertEquals(
            ParsedChecksum(ChecksumAlgorithm.MD5, validMd5),
            (md5Res as ChecksumParseResult.Valid).checksum
        )

        val bsdLine = "SHA256 (release.apk) = ${validSha256.uppercase()}"
        val bsdRes = ChecksumValidator.parse(bsdLine)
        assertTrue(bsdRes is ChecksumParseResult.Valid)
        assertEquals(
            ParsedChecksum(ChecksumAlgorithm.SHA256, validSha256),
            (bsdRes as ChecksumParseResult.Valid).checksum
        )
    }

    @Test
    fun parse_invalidInputs_returnsInvalid() {
        assertEquals(ChecksumParseResult.Invalid, ChecksumValidator.parse("not-a-hash"))
        assertEquals(ChecksumParseResult.Invalid, ChecksumValidator.parse("1234567890abcdef"))
        assertEquals(
            ChecksumParseResult.Invalid,
            ChecksumValidator.parse("zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz")
        )
        // Prefix/length mismatch must be rejected
        assertEquals(ChecksumParseResult.Invalid, ChecksumValidator.parse("sha256:$validMd5"))
        assertEquals(ChecksumParseResult.Invalid, ChecksumValidator.parse("md5:$validSha256"))
    }

    @Test
    fun verifyStream_matchingSha256AndMd5_returnsVerified() = runTest {
        val expectedSha256 = ChecksumValidator.computeDigest(
            ByteArrayInputStream(samplePayload),
            ChecksumAlgorithm.SHA256
        )
        val expectedMd5 = ChecksumValidator.computeDigest(
            ByteArrayInputStream(samplePayload),
            ChecksumAlgorithm.MD5
        )

        val shaOutcome = ChecksumValidator.verifyStream(
            ByteArrayInputStream(samplePayload),
            "sha256:$expectedSha256"
        )
        assertEquals(ChecksumStatus.VERIFIED, shaOutcome.status)
        assertEquals(ChecksumAlgorithm.SHA256, shaOutcome.algorithm)
        assertEquals(expectedSha256, shaOutcome.actualHex)

        val md5Outcome = ChecksumValidator.verifyStream(
            ByteArrayInputStream(samplePayload),
            "$expectedMd5  sample.bin"
        )
        assertEquals(ChecksumStatus.VERIFIED, md5Outcome.status)
        assertEquals(ChecksumAlgorithm.MD5, md5Outcome.algorithm)
        assertEquals(expectedMd5, md5Outcome.actualHex)
    }

    @Test
    fun verifyStream_differentPayload_returnsMismatch() = runTest {
        // Empty-input SHA-256 & MD5 will not match non-empty samplePayload
        val shaOutcome = ChecksumValidator.verifyStream(
            ByteArrayInputStream(samplePayload),
            validSha256
        )
        assertEquals(ChecksumStatus.MISMATCH, shaOutcome.status)
        assertEquals(ChecksumAlgorithm.SHA256, shaOutcome.algorithm)

        val md5Outcome = ChecksumValidator.verifyStream(
            ByteArrayInputStream(samplePayload),
            validMd5
        )
        assertEquals(ChecksumStatus.MISMATCH, md5Outcome.status)
        assertEquals(ChecksumAlgorithm.MD5, md5Outcome.algorithm)
    }
}
