package com.itzcrynix.cbzconverter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversionRulesTest {

    @Test
    fun pagesAreSortedNaturally() {
        val names = listOf("page10.jpg", "Page2.jpg", "page1.jpg", "page02b.jpg", "cover.jpg")
        assertEquals(
            listOf("cover.jpg", "page1.jpg", "Page2.jpg", "page02b.jpg", "page10.jpg"),
            names.sortedWith(ConversionRules.NATURAL_ORDER),
        )
    }

    @Test
    fun onlyRealPagesAreKept() {
        assertTrue(ConversionRules.isPageEntry("ch1/001.JPG"))
        assertTrue(ConversionRules.isPageEntry("002.webp"))
        assertFalse(ConversionRules.isPageEntry("__MACOSX/ch1/._001.jpg"))
        assertFalse(ConversionRules.isPageEntry("ch1/.hidden.png"))
        assertFalse(ConversionRules.isPageEntry("ComicInfo.xml"))
    }

    @Test
    fun comicInfoIsPreferredOverOtherXml() {
        assertEquals(
            "sub/ComicInfo.xml",
            ConversionRules.pickMetadataEntry(listOf("a.xml", "sub/ComicInfo.xml")),
        )
        assertEquals("a.xml", ConversionRules.pickMetadataEntry(listOf("001.jpg", "a.xml")))
        assertNull(ConversionRules.pickMetadataEntry(listOf("001.jpg")))
    }

    @Test
    fun metadataFollowsThePythonConversionTable() {
        val metadata = ConversionRules.toPdfMetadata(
            linkedMapOf(
                "Series" to "One Piece",
                "Title" to "Romance Dawn",
                "Writer" to "Writer Name",
                "Penciller" to "Artist Name",
                "Genre" to "Action, Adventure",
                "Number" to "1",
            )
        )
        assertEquals("One Piece", metadata["Title"])
        assertEquals("Romance Dawn", metadata["Subject"])
        assertEquals("Artist Name", metadata["Author"]) // Penciller comes last and wins
        assertEquals("Action, Adventure", metadata["Keywords"])
        assertEquals("1", metadata["Number"])
        assertEquals("ItzCrynix", metadata["Producer"])
        assertEquals("CBZ Converter", metadata["Creator"])
    }

    @Test
    fun namesAreCleaned() {
        assertEquals("Boku no Hero", ConversionRules.cleanName("Boku no Hero: (Official)?"))
        assertEquals("AB", ConversionRules.cleanName("A/B"))
        assertEquals("Title", ConversionRules.cleanName("Title (2020) (Digital)"))
    }

    @Test
    fun targetUsesSeriesAndNumber() {
        assertEquals(
            ConversionRules.Target("One Piece", "One Piece - Capitulo 1000.pdf"),
            ConversionRules.resolveTarget(mapOf("Title" to "One Piece", "Number" to "1000"), "x.cbz"),
        )
        assertEquals(
            ConversionRules.Target("One Piece", "chapter.pdf"),
            ConversionRules.resolveTarget(mapOf("Title" to "One Piece"), "chapter.cbz"),
        )
        assertEquals(
            ConversionRules.Target(null, "Some File.pdf"),
            ConversionRules.resolveTarget(emptyMap(), "Some File.cbz"),
        )
    }

    @Test
    fun jpegHeaderIsRead() {
        // SOI, APP0 (length 4), SOF0: 8-bit, 300x200, 3 components
        val jpeg = bytes(
            0xFF, 0xD8,
            0xFF, 0xE0, 0x00, 0x04, 0x00, 0x00,
            0xFF, 0xC0, 0x00, 0x11, 0x08, 0x00, 0xC8, 0x01, 0x2C, 0x03,
        )
        assertEquals(ConversionRules.JpegInfo(300, 200, 3, 8), ConversionRules.readJpegInfo(jpeg))

        val png = bytes(0x89, 0x50, 0x4E, 0x47)
        assertNull(ConversionRules.readJpegInfo(png))
    }

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
}
