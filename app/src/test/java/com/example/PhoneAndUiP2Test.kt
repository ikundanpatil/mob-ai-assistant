package com.example

import com.example.model.DeviceAction
import com.example.model.DeviceActionType
import com.example.services.DeviceActionExecutor
import com.example.services.PhoneNumberParser
import com.example.services.PhoneParseResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import javax.xml.parsers.DocumentBuilderFactory

class PhoneAndUiP2Test {

    @Test
    fun `phone parser accepts valid E164, local numbers, and pure contact names`() {
        assertEquals(
            PhoneParseResult.ValidNumber("+919876543210"),
            PhoneNumberParser.parse("+91 98765 43210")
        )
        assertEquals(
            PhoneParseResult.ValidNumber("9876543210"),
            PhoneNumberParser.parse("(987) 654-3210")
        )
        assertEquals(
            PhoneParseResult.ContactName("Dr. Anita Sharma"),
            PhoneNumberParser.parse("  Dr. Anita Sharma ")
        )
    }

    @Test
    fun `phone parser rejects mixed names with numbers, extensions, and ambiguous payloads`() {
        assertTrue(PhoneNumberParser.parse("Rahul 101") is PhoneParseResult.AmbiguousOrInvalid)
        assertTrue(PhoneNumberParser.parse("Mom room 402") is PhoneParseResult.AmbiguousOrInvalid)
        assertTrue(PhoneNumberParser.parse("ext 123") is PhoneParseResult.AmbiguousOrInvalid)
        assertTrue(PhoneNumberParser.parse("+1 555 010 9999 ext 45") is PhoneParseResult.AmbiguousOrInvalid)
        assertTrue(PhoneNumberParser.parse("+1 555 010 9999 x45") is PhoneParseResult.AmbiguousOrInvalid)
        assertTrue(PhoneNumberParser.parse("555-1234 or 555-5678") is PhoneParseResult.AmbiguousOrInvalid)
        assertTrue(PhoneNumberParser.parse("12345") is PhoneParseResult.AmbiguousOrInvalid)
        assertTrue(PhoneNumberParser.parse("+1234567890123456") is PhoneParseResult.AmbiguousOrInvalid)
        assertTrue(PhoneNumberParser.parse("00000000") is PhoneParseResult.AmbiguousOrInvalid)
        assertTrue(PhoneNumberParser.parse("+0987654321") is PhoneParseResult.AmbiguousOrInvalid)

        assertNull(
            DeviceActionExecutor.validateAndSanitize(
                DeviceAction(DeviceActionType.DIAL_PHONE, "Open Dialer", "Rahul 101")
            )
        )
        assertNull(
            DeviceActionExecutor.validateAndSanitize(
                DeviceAction(DeviceActionType.DIAL_PHONE, "Open Dialer", "ext 123")
            )
        )
        val contactAction = DeviceActionExecutor.validateAndSanitize(
            DeviceAction(DeviceActionType.DIAL_PHONE, "Open Dialer", "Rahul")
        )
        assertNotNull(contactAction)
        assertEquals("Rahul", contactAction?.payload)
    }

    @Test
    fun `bundled Sora and Inter fonts are single-weight Regular and Type kt stays honest`() {
        val mainDir = resolveAppMainDir()
        val soraFile = File(mainDir, "res/font/sora.ttf")
        val interFile = File(mainDir, "res/font/inter.ttf")
        val typeKtFile = File(mainDir, "java/com/example/ui/theme/Type.kt")

        assertTrue(soraFile.exists())
        assertTrue(interFile.exists())
        assertTrue(typeKtFile.exists())

        val soraTables = readTtfTableNamesAndWeight(soraFile)
        val interTables = readTtfTableNamesAndWeight(interFile)
        assertFalse("sora.ttf must be static (no fvar table)", soraTables.first.contains("fvar"))
        assertFalse("inter.ttf must be static (no fvar table)", interTables.first.contains("fvar"))
        assertEquals(400, soraTables.second)
        assertEquals(400, interTables.second)

        val typeKtText = typeKtFile.readText()
        assertFalse(
            "Type.kt must not alias single Regular font files to Medium/SemiBold/Bold weights",
            typeKtText.contains("Font(R.font.sora, weight = FontWeight.Medium)") ||
                typeKtText.contains("Font(R.font.sora, weight = FontWeight.SemiBold)") ||
                typeKtText.contains("Font(R.font.sora, weight = FontWeight.Bold)") ||
                typeKtText.contains("Font(R.font.inter, weight = FontWeight.Medium)")
        )
    }

    @Test
    fun `strings xml defines localized resources for navigation, settings, privacy, and backup`() {
        val mainDir = resolveAppMainDir()
        val stringsFile = File(mainDir, "res/values/strings.xml")
        assertTrue(stringsFile.exists())

        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(stringsFile)
        val stringNodes = doc.getElementsByTagName("string")
        val names = (0 until stringNodes.length).map { idx ->
            stringNodes.item(idx).attributes.getNamedItem("name").nodeValue
        }.toSet()

        val required = listOf(
            "app_name",
            "nav_home",
            "nav_conversation",
            "nav_history",
            "settings_title",
            "settings_section_privacy",
            "settings_section_backup",
            "privacy_cloud_ai_label",
            "privacy_cloud_voice_label",
            "backup_connect_drive_btn",
            "backup_now_btn",
            "backup_restore_preview_title"
        )
        required.forEach { key ->
            assertTrue("Missing localized string resource: $key", names.contains(key))
        }
    }

    private fun readTtfTableNamesAndWeight(file: File): Pair<Set<String>, Int> {
        RandomAccessFile(file, "r").use { raf ->
            raf.skipBytes(4) // sfntVersion
            val numTables = raf.readUnsignedShort()
            raf.skipBytes(6) // searchRange, entrySelector, rangeShift
            val tables = mutableSetOf<String>()
            var os2Offset = -1L
            for (i in 0 until numTables) {
                val tagBytes = ByteArray(4)
                raf.readFully(tagBytes)
                val tag = String(tagBytes, Charsets.US_ASCII)
                raf.readInt() // checksum
                val offset = raf.readInt().toLong() and 0xFFFFFFFFL
                raf.readInt() // length
                tables.add(tag)
                if (tag == "OS/2") {
                    os2Offset = offset
                }
            }
            var weight = -1
            if (os2Offset >= 0) {
                raf.seek(os2Offset + 4) // version (2) + xAvgCharWidth (2) -> usWeightClass
                weight = raf.readUnsignedShort()
            }
            return tables to weight
        }
    }

    private fun resolveAppMainDir(): File {
        val candidates = listOf(File("src/main"), File("app/src/main"))
        return candidates.first { it.exists() }
    }
}
