package com.sdm.speeddownloadmanager.util

import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CustomHeadersParserTest {

    @Test
    fun roundTripJson_preservesStandardAndCustomHeaders() {
        val input = linkedMapOf(
            "Referer" to "https://example.com/watch?v=1",
            "Cookie" to "sid=abc123; theme=dark",
            "User-Agent" to "CustomAgent/2.0",
            "Authorization" to "Bearer secret-token-42",
            "X-Custom-Client" to "SDM-Mobile"
        )

        val json = CustomHeadersParser.serializeToJson(input)
        assertTrue(json.isNotBlank())

        val parsed = CustomHeadersParser.parseJson(json)
        assertEquals(input, parsed)
    }

    @Test
    fun rejectCrLfHeaderInjectionInNamesAndValues() {
        assertEquals(
            HeaderValidationError.HEADER_INJECTION_DETECTED,
            CustomHeadersParser.validateEntry("X-Test\r\nEvil", "value")
        )
        assertEquals(
            HeaderValidationError.HEADER_INJECTION_DETECTED,
            CustomHeadersParser.validateEntry("X-Test", "ok\r\nX-Injected: bad")
        )
        assertEquals(
            HeaderValidationError.HEADER_INJECTION_DETECTED,
            CustomHeadersParser.validateEntry("X-Test", "line1\nline2")
        )
        assertEquals(
            HeaderValidationError.HEADER_INJECTION_DETECTED,
            CustomHeadersParser.validateEntry("X-Test", "null\u0000byte")
        )

        val sanitized = CustomHeadersParser.sanitizeMap(
            mapOf(
                "X-Safe" to "good-value",
                "X-Bad-Name\r\nInject" to "1",
                "X-Bad-Value" to "hello\r\nSet-Cookie: hacked=1",
                "X-LF-Value" to "hello\nworld"
            )
        )
        assertEquals(mapOf("X-Safe" to "good-value"), sanitized)

        // Malicious JSON injected directly into DB string is also rejected on parse
        val maliciousJson = """{"X-Safe":"ok","X-Evil":"a\r\nB: c","Bad\nKey":"1"}"""
        val parsed = CustomHeadersParser.parseJson(maliciousJson)
        assertEquals(mapOf("X-Safe" to "ok"), parsed)
    }

    @Test
    fun blankAndInvalidHeaderNames_areRejectedSafely() {
        assertEquals(
            HeaderValidationError.BLANK_NAME,
            CustomHeadersParser.validateEntry("", "value")
        )
        assertEquals(
            HeaderValidationError.BLANK_NAME,
            CustomHeadersParser.validateEntry("   ", "value")
        )
        assertEquals(
            HeaderValidationError.INVALID_NAME_CHARS,
            CustomHeadersParser.validateEntry("Bad Name", "value")
        )
        assertEquals(
            HeaderValidationError.INVALID_NAME_CHARS,
            CustomHeadersParser.validateEntry("Bad:Name", "value")
        )
        assertNull(CustomHeadersParser.validateEntry("X-Api_Key.v2", "token=123"))

        val sanitized = CustomHeadersParser.sanitizeMap(
            mapOf(
                "" to "ignored",
                "   " to "ignored",
                "Has Space" to "ignored",
                "Referer" to "https://valid.example.com"
            )
        )
        assertEquals(mapOf("Referer" to "https://valid.example.com"), sanitized)
        assertEquals("", CustomHeadersParser.serializeToJson(mapOf("" to "x", " " to "y")))
    }

    @Test
    fun parseLines_extractsValidKeyValuesAndSkipsInvalidLines() {
        val raw = """
            Referer: https://example.org/page
            Authorization: Bearer tok_123
            : missing-key
            Bad Key: nope
            X-Trace-Id: abc-999
        """.trimIndent()

        val parsed = CustomHeadersParser.parseLines(raw)
        assertEquals(
            mapOf(
                "Referer" to "https://example.org/page",
                "Authorization" to "Bearer tok_123",
                "X-Trace-Id" to "abc-999"
            ),
            parsed
        )
    }

    @Test
    fun parseJson_handlesBlankOrMalformedInputGracefully() {
        assertTrue(CustomHeadersParser.parseJson(null).isEmpty())
        assertTrue(CustomHeadersParser.parseJson("").isEmpty())
        assertTrue(CustomHeadersParser.parseJson("not-json").isEmpty())
        assertTrue(CustomHeadersParser.parseJson("[1,2,3]").isEmpty())
    }

    @Test
    fun applyToRequestBuilder_preservesEngineRangeHeader() {
        val builder = Request.Builder()
            .url("https://cdn.example.com/file.bin")
            .header("Range", "bytes=0-1048575")

        val custom = mapOf(
            "Range" to "bytes=0-1",
            "Host" to "spoofed.example.com",
            "Referer" to "https://origin.example.com/watch?v=99",
            "Cookie" to "session=xyz789; pref=hd",
            "User-Agent" to "SDM-CustomUA/1.1",
            "Authorization" to "Bearer abc",
            "X-Download-Token" to "xyz"
        )
        CustomHeadersParser.applyToRequestBuilder(builder, custom, skipProtectedHeaders = true)
        val request = builder.build()

        assertEquals("bytes=0-1048575", request.header("Range"))
        assertNull(request.header("Host"))
        assertEquals("https://origin.example.com/watch?v=99", request.header("Referer"))
        assertEquals("session=xyz789; pref=hd", request.header("Cookie"))
        assertEquals("SDM-CustomUA/1.1", request.header("User-Agent"))
        assertEquals("Bearer abc", request.header("Authorization"))
        assertEquals("xyz", request.header("X-Download-Token"))
        assertFalse(CustomHeadersParser.isValidHeaderName("Invalid Name"))
    }
}
