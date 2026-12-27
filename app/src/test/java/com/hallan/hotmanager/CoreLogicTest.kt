package com.hallan.hotmanager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreLogicTest {
    @Test
    fun vaultPbkdf2IsDeterministicAndSalted() {
        val h1 = Vault.hashPbkdf2("0011223344556677", "pin", "1234")
        val h2 = Vault.hashPbkdf2("0011223344556677", "pin", "1234")
        val h3 = Vault.hashPbkdf2("ffeeddccbbaa9988", "pin", "1234")
        val h4 = Vault.hashPbkdf2("0011223344556677", "pattern", "1234")

        assertTrue(h1.startsWith("v2:"))
        assertEquals(h1, h2)
        assertNotEquals(h1, h3)
        assertNotEquals(h1, h4)
    }

    @Test
    fun hexDumpFormatsPrintableAndBinaryBytes() {
        val data = byteArrayOf(0x48, 0x69, 0x00, 0x0A, 0x7F, 0x21)
        val dump = HexViewerActivity.formatHexDump(data, 0x10L, 8)
        assertTrue(dump.startsWith("00000010  48 69 00 0A 7F 21       "))
        assertTrue(dump.endsWith("Hi...!"))
    }

    @Test
    fun formatSizeHandlesUnits() {
        assertEquals("512 B", U.size(512))
        assertEquals("1.0 KB", U.size(1024))
        assertEquals("1.0 MB", U.size(1024L * 1024L))
        assertEquals("1.0 GB", U.size(1024L * 1024L * 1024L))
    }

    @Test
    fun formatTimeHandlesShortAndLongDurations() {
        assertEquals("0:05", U.time(5_000L))
        assertEquals("2:15", U.time(135_000L))
        assertEquals("1:01:05", U.time(3_665_000L))
    }

    @Test
    fun extLowercasesAndHandlesNoExtension() {
        assertEquals("pdf", U.ext("Report.PDF"))
        assertEquals("gz", U.ext("backup.tar.gz"))
        assertEquals("", U.ext("README"))
    }

    @Test
    fun archiveBaseNameStripsCompoundExtensions() {
        assertEquals("backup", ArchiveExtractor.baseName("backup.tar.gz"))
        assertEquals("photos", ArchiveExtractor.baseName("photos.zip"))
        assertEquals("bundle", ArchiveExtractor.baseName("bundle.7z"))
    }
}
