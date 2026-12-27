package com.sdm.speeddownloadmanager.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MultiThreadIntegrityHardeningTest {

    @Test
    fun resolveIfRangeValidator_prefersStrongEtagAndFallsBackToLastModified() {
        assertEquals(
            "\"abc123\"",
            MultiThreadDownloadEngine.resolveIfRangeValidator(
                etag = "\"abc123\"",
                lastModified = "Wed, 21 Oct 2025 07:28:00 GMT"
            )
        )
        // Weak ETags are disallowed by RFC 9110 for If-Range; must fall back to Last-Modified
        assertEquals(
            "Wed, 21 Oct 2025 07:28:00 GMT",
            MultiThreadDownloadEngine.resolveIfRangeValidator(
                etag = "W/\"weak-tag\"",
                lastModified = "Wed, 21 Oct 2025 07:28:00 GMT"
            )
        )
        assertNull(
            MultiThreadDownloadEngine.resolveIfRangeValidator(
                etag = "w/\"weak-only\"",
                lastModified = null
            )
        )
        assertNull(
            MultiThreadDownloadEngine.resolveIfRangeValidator(
                etag = "   ",
                lastModified = "  "
            )
        )
    }

    @Test
    fun parseContentRangeBounds_parsesValidRangesAndRejectsMalformed() {
        val exact = MultiThreadDownloadEngine.parseContentRangeBounds("bytes 1024-2047/4096")
        assertEquals(1024L, exact?.start)
        assertEquals(2047L, exact?.end)
        assertEquals(4096L, exact?.total)

        val unknownTotal = MultiThreadDownloadEngine.parseContentRangeBounds("bytes 0-511/*")
        assertEquals(0L, unknownTotal?.start)
        assertEquals(511L, unknownTotal?.end)
        assertEquals(-1L, unknownTotal?.total)

        // Unsatisfied range or invalid bounds must return null
        assertNull(MultiThreadDownloadEngine.parseContentRangeBounds("bytes */4096"))
        assertNull(MultiThreadDownloadEngine.parseContentRangeBounds("bytes 500-100/1000"))
        assertNull(MultiThreadDownloadEngine.parseContentRangeBounds("items 0-10/20"))
        assertNull(MultiThreadDownloadEngine.parseContentRangeBounds(null))
    }
}
