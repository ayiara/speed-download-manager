package com.sdm.speeddownloadmanager.browser.adblock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.StringReader
import java.io.StringWriter

class FilterListParserTest {

    @Test
    fun parse_supportsAdblockHostsPlainDomainsAndExceptions_andSkipsUnsupportedRules() {
        val raw = """
            [Adblock Plus 2.0]
            ! Title: AdGuard DNS Filter Sample
            # Standard hosts comment

            ||ads.example.com^
            ||tracker.net^${'$'}important
            @@||safe.example.com^
            @@||allow-important.net^${'$'}important
            0.0.0.0 evil.org
            127.0.0.1 telemetry.example.org # inline comment
            plain-ad.example.net
            UPPERCASE.AD-HOST.IO.

            # Must be skipped:
            0.0.0.0 localhost
            127.0.0.1 localhost.localdomain
            0.0.0.0 broadcasthost
            192.168.1.1
            example.com##.ad
            example.com#@#.safe-banner
            example.com#?#.promoted
            example.com${'$'}${'$'}script[tag-content="ad"]
            /^https?:\/\/ads\.regex\.example\/.*${'$'}/
            ||site.com/ads/*
            ||site.com/banner.js^
            ||site.com^${'$'}third-party
            ||script-only.com^${'$'}script
            ||scoped.com^${'$'}domain=news.com
            @@||scoped-allow.com^${'$'}third-party
            invalid_underscore.com
            singlelabel
        """.trimIndent()

        val parsed = FilterListParser.parse(BufferedReader(StringReader(raw)))

        assertEquals(
            setOf(
                "ads.example.com",
                "tracker.net",
                "evil.org",
                "telemetry.example.org",
                "plain-ad.example.net",
                "uppercase.ad-host.io"
            ),
            parsed.blockedDomains
        )
        assertEquals(
            setOf(
                "safe.example.com",
                "allow-important.net"
            ),
            parsed.exceptionDomains
        )
        assertFalse("site.com" in parsed.blockedDomains)
        assertFalse("script-only.com" in parsed.blockedDomains)
        assertFalse("scoped.com" in parsed.blockedDomains)
        assertFalse("localhost" in parsed.blockedDomains)
        assertFalse("broadcasthost" in parsed.blockedDomains)
        assertFalse("scoped-allow.com" in parsed.exceptionDomains)
    }

    @Test
    fun parse_enforcesBlockedAndExceptionDomainCapsSafely() {
        val input = buildString {
            for (i in 1..250) {
                append("||ad-domain-").append(i).append(".example.com^\n")
            }
            for (i in 1..60) {
                append("@@||allow-domain-").append(i).append(".example.com^\n")
            }
        }

        val parsed = FilterListParser.parse(
            reader = BufferedReader(StringReader(input)),
            maxBlockedDomains = 100,
            maxExceptionDomains = 25
        )

        assertEquals(100, parsed.blockedDomains.size)
        assertEquals(25, parsed.exceptionDomains.size)
        assertTrue("ad-domain-1.example.com" in parsed.blockedDomains)
        assertTrue("allow-domain-1.example.com" in parsed.exceptionDomains)
    }

    @Test
    fun compiledDomainsFormat_roundTripsBlockedAndExceptionDomains() {
        val blocked = setOf("ads.example.com", "pop.network.xyz")
        val allowed = setOf("safe.pop.network.xyz")

        val sw = StringWriter()
        BufferedWriter(sw).use { writer ->
            FilterListParser.writeCompiledFile(writer, blocked, allowed)
        }

        val serialized = sw.toString()
        assertTrue(serialized.contains("ads.example.com"))
        assertTrue(serialized.contains("@safe.pop.network.xyz"))

        val readBlocked = HashSet<String>()
        val readAllowed = HashSet<String>()
        BufferedReader(StringReader(serialized)).use { reader ->
            FilterListParser.readCompiledFile(reader, readBlocked, readAllowed)
        }

        assertEquals(blocked, readBlocked)
        assertEquals(allowed, readAllowed)
    }

    @Test
    fun normalizeDomain_validatesHostnamesStrictly() {
        assertEquals("sub.example.com", FilterListParser.normalizeDomain("  SUB.Example.COM.  "))
        assertNull(FilterListParser.normalizeDomain("localhost"))
        assertNull(FilterListParser.normalizeDomain("127.0.0.1"))
        assertNull(FilterListParser.normalizeDomain("10.0.0.1"))
        assertNull(FilterListParser.normalizeDomain("-bad.example.com"))
        assertNull(FilterListParser.normalizeDomain("bad-.example.com"))
        assertNull(FilterListParser.normalizeDomain("example.com/path"))
        assertNull(FilterListParser.normalizeDomain("a".repeat(254) + ".com"))
    }
}
