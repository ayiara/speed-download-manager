package com.sdm.speeddownloadmanager.util

import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class LocalizationParityTest {

    private data class StringEntry(
        val name: String,
        val value: String,
        val translatable: Boolean,
        val formatted: Boolean
    )

    private data class FormatSpecifier(
        val argIndex: Int,
        val conversion: Char
    )

    @Test
    fun allTranslatableEnglishStringsExistAndAreNonEmptyInIndonesian() {
        val enEntries = parseStringEntries(resolveResFile("values/strings.xml"))
        val idEntries = parseStringEntries(resolveResFile("values-in/strings.xml"))

        assertTrue("Expected default values/strings.xml to contain strings", enEntries.isNotEmpty())
        assertTrue("Expected values-in/strings.xml to contain strings", idEntries.isNotEmpty())

        val missingKeys = mutableListOf<String>()
        val emptyKeys = mutableListOf<String>()

        for ((key, enEntry) in enEntries) {
            if (!enEntry.translatable) continue
            val idEntry = idEntries[key]
            if (idEntry == null) {
                missingKeys.add(key)
            } else if (idEntry.value.trim().isEmpty()) {
                emptyKeys.add(key)
            }
        }

        val extraInIndonesian = idEntries.keys.filter { it !in enEntries }

        assertTrue(
            "Missing Indonesian translations in values-in/strings.xml: $missingKeys",
            missingKeys.isEmpty()
        )
        assertTrue(
            "Empty Indonesian translations in values-in/strings.xml: $emptyKeys",
            emptyKeys.isEmpty()
        )
        assertTrue(
            "Unexpected orphan keys in values-in/strings.xml not present in values/strings.xml: $extraInIndonesian",
            extraInIndonesian.isEmpty()
        )
    }

    @Test
    fun formatSpecifiersMatchBetweenEnglishAndIndonesianForAllSharedKeys() {
        val enEntries = parseStringEntries(resolveResFile("values/strings.xml"))
        val idEntries = parseStringEntries(resolveResFile("values-in/strings.xml"))

        val mismatches = mutableListOf<String>()

        for ((key, enEntry) in enEntries) {
            val idEntry = idEntries[key] ?: continue

            if (enEntry.formatted != idEntry.formatted) {
                mismatches.add(
                    "$key: formatted attribute mismatch (EN=${enEntry.formatted} vs ID=${idEntry.formatted})"
                )
                continue
            }
            // Strings explicitly marked formatted="false" contain literal '%' characters, not format args
            if (!enEntry.formatted) continue

            val enSpecs = extractFormatSpecifiers(enEntry.value)
            val idSpecs = extractFormatSpecifiers(idEntry.value)

            val enArgTypes = enSpecs.associate { it.argIndex to it.conversion }
            val idArgTypes = idSpecs.associate { it.argIndex to it.conversion }

            if (enSpecs.size != idSpecs.size || enArgTypes != idArgTypes) {
                mismatches.add(
                    "$key: EN=${enSpecs.map { "%${it.argIndex}\$${it.conversion}" }} " +
                        "vs ID=${idSpecs.map { "%${it.argIndex}\$${it.conversion}" }}"
                )
            }
        }

        assertTrue(
            "Format specifier mismatches between EN and ID strings:\n${mismatches.joinToString("\n")}",
            mismatches.isEmpty()
        )
    }

    private fun resolveResFile(relativeResPath: String): File {
        val candidates = listOf(
            File("src/main/res/$relativeResPath"),
            File("app/src/main/res/$relativeResPath")
        )
        val found = candidates.firstOrNull { it.exists() }
        assertTrue(
            "Could not locate $relativeResPath (checked ${candidates.map { it.absolutePath }})",
            found != null
        )
        return found!!
    }

    private fun parseStringEntries(xmlFile: File): LinkedHashMap<String, StringEntry> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = false
        }
        val doc = factory.newDocumentBuilder().parse(xmlFile)
        val nodes = doc.getElementsByTagName("string")
        val result = LinkedHashMap<String, StringEntry>()

        for (i in 0 until nodes.length) {
            val element = nodes.item(i) as? Element ?: continue
            val name = element.getAttribute("name").trim()
            if (name.isEmpty()) continue
            val translatableAttr = element.getAttribute("translatable").trim()
            val translatable = !translatableAttr.equals("false", ignoreCase = true)
            val formattedAttr = element.getAttribute("formatted").trim()
            val formatted = !formattedAttr.equals("false", ignoreCase = true)
            val textValue = element.textContent.orEmpty()
            result[name] = StringEntry(
                name = name,
                value = textValue,
                translatable = translatable,
                formatted = formatted
            )
        }
        return result
    }

    private fun extractFormatSpecifiers(rawValue: String): List<FormatSpecifier> {
        val specs = mutableListOf<FormatSpecifier>()
        var implicitIndex = 1

        for (match in FORMAT_SPECIFIER_REGEX.findAll(rawValue)) {
            val conversionChar = match.groupValues[4].single()
            if (conversionChar == '%' || conversionChar == 'n') {
                // Escaped literal percent (%%) or platform newline (%n) consumes no format argument
                continue
            }
            val explicitIndex = match.groupValues[1].toIntOrNull()
            val argIndex = explicitIndex ?: implicitIndex++
            specs.add(FormatSpecifier(argIndex = argIndex, conversion = conversionChar.lowercaseChar()))
        }
        return specs
    }

    companion object {
        // Matches standard Java/Android Formatter placeholders:
        // %[argument_index$][flags][width][.precision]conversion
        private val FORMAT_SPECIFIER_REGEX =
            Regex("""%(?:(\d+)\$)?([-#+ 0,(<]*)(\d+(?:\.\d+)?|\.\d+)?([a-zA-Z%])""")
    }
}
