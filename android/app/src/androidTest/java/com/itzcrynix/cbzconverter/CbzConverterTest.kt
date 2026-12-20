package com.itzcrynix.cbzconverter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.util.Base64
import androidx.documentfile.provider.DocumentFile
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.itzcrynix.cbzconverter.CbzConverter.ConversionException
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Runs the real conversion (PDFBox, bitmaps, zip) on a device or emulator. */
@RunWith(AndroidJUnit4::class)
class CbzConverterTest {

    private lateinit var context: Context
    private lateinit var workDir: File
    private lateinit var outputDir: File

    @Before
    fun setUp() {
        context = InstrumentationRegistry.getInstrumentation().targetContext
        PDFBoxResourceLoader.init(context)
        workDir = File(context.cacheDir, "converter-test").apply { deleteRecursively(); mkdirs() }
        outputDir = File(workDir, "out").apply { mkdirs() }
    }

    @After
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun convertsArchiveWithComicInfo() = runBlocking {
        val archive = zip(
            "chapter.cbz",
            "ch/page10.jpg" to image(400, 600, Color.BLUE, Bitmap.CompressFormat.JPEG),
            "ch/page2.png" to image(300, 500, Color.TRANSPARENT, Bitmap.CompressFormat.PNG),
            "ch/page1.webp" to image(200, 300, Color.RED, Bitmap.CompressFormat.WEBP),
            "__MACOSX/ch/._page1.webp" to byteArrayOf(1, 2, 3),
            "ComicInfo.xml" to """
                <?xml version="1.0"?>
                <ComicInfo>
                  <Series>My Series (Digital)</Series>
                  <Number>12</Number>
                  <Title>The Chapter</Title>
                  <Writer>Someone</Writer>
                  <Genre>Action, Drama</Genre>
                  <Pages><Page Image="0"/></Pages>
                </ComicInfo>
            """.trimIndent().toByteArray(),
        )

        val pages = mutableListOf<Int>()
        val output = CbzConverter(context).convert(
            Uri.fromFile(archive), archive.name, DocumentFile.fromFile(outputDir)
        ) { done, _ -> pages += done }

        assertEquals(listOf(1, 2, 3), pages)
        assertEquals("My Series", output.folder)
        val pdf = File(outputDir, "My Series/My Series - Capitulo 12.pdf")
        assertTrue("missing $pdf", pdf.isFile)

        PDDocument.load(pdf).use { document ->
            assertEquals(3, document.numberOfPages)
            // Natural order: page1 (200x300), page2 (300x500), page10 (400x600).
            val sizes = document.pages.map { it.mediaBox.width.toInt() to it.mediaBox.height.toInt() }
            assertEquals(listOf(200 to 300, 300 to 500, 400 to 600), sizes)

            val info = document.documentInformation
            assertEquals("My Series (Digital)", info.title)
            assertEquals("The Chapter", info.subject)
            assertEquals("Someone", info.author)
            assertEquals("Action, Drama", info.keywords)
            assertEquals("ItzCrynix", info.producer)
            assertEquals("CBZ Converter", info.creator)
            assertEquals("12", info.getCustomMetadataValue("Number"))
        }
    }

    @Test
    fun archiveWithoutMetadataUsesItsFileName() = runBlocking {
        val archive = zip("Some Comic.zip", "1.jpg" to image(100, 150, Color.GREEN, Bitmap.CompressFormat.JPEG))
        CbzConverter(context).convert(Uri.fromFile(archive), archive.name, DocumentFile.fromFile(outputDir)) { _, _ -> }

        PDDocument.load(File(outputDir, "Some Comic.pdf")).use { assertEquals(1, it.numberOfPages) }
    }

    @Test
    fun grayJpegKeepsItsColorSpace() = runBlocking {
        val archive = zip("gray.cbz", "1.jpg" to Base64.decode(GRAY_JPEG, Base64.DEFAULT))
        CbzConverter(context).convert(Uri.fromFile(archive), archive.name, DocumentFile.fromFile(outputDir)) { _, _ -> }

        PDDocument.load(File(outputDir, "gray.pdf")).use { document ->
            val page = document.getPage(0)
            val image = page.resources.xObjectNames
                .map { page.resources.getXObject(it) }
                .filterIsInstance<PDImageXObject>()
                .single()
            assertEquals("DeviceGray", image.colorSpace.name)
            assertEquals(16 to 24, image.width to image.height)
        }
    }

    @Test
    fun rejectsFilesThatAreNotArchives() = runBlocking {
        val file = File(workDir, "broken.cbz").apply { writeText("not a zip") }
        assertFails(ConversionException.Reason.NOT_AN_ARCHIVE) {
            CbzConverter(context).convert(Uri.fromFile(file), file.name, DocumentFile.fromFile(outputDir)) { _, _ -> }
        }
    }

    @Test
    fun rejectsArchivesWithoutPages() = runBlocking {
        val archive = zip("empty.cbz", "readme.txt" to "hi".toByteArray())
        assertFails(ConversionException.Reason.NO_IMAGES) {
            CbzConverter(context).convert(Uri.fromFile(archive), archive.name, DocumentFile.fromFile(outputDir)) { _, _ -> }
        }
    }

    private suspend fun assertFails(reason: ConversionException.Reason, block: suspend () -> Unit) {
        try {
            block()
            fail("expected $reason")
        } catch (e: ConversionException) {
            assertEquals(reason, e.reason)
        }
    }

    private companion object {
        /** A 16x24 grayscale JPEG (one colour component). */
        const val GRAY_JPEG = "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAYEBQYFBAYGBQYHBwYIChAKCgkJChQODwwQFxQYGBcUFhYaHSUfGhsjHBYWICwgIyYnKSopGR8tMC0oMCUoKSj/wAALCAAYABABAREA/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/9oACAEBAAA/AOytoNT1fXPEKr4h1Kxgs71LeGG2itioX7NBISTJCzElpG7+lFzBqeka54eVvEOpX0F5evbzQ3MVsFK/Zp5AQY4VYENGvf1q74Y/5Dfi7/sKJ/6RWtHif/kN+Ef+wo//AKRXVUrafU9I1zxCy+HtSvoLy9S4hmtpbYKV+zQRkESTKwIaNu3pRcz6nq+ueHmbw9qVjBZ3r3E01zLbFQv2aeMACOZmJLSL29a//9k="
    }

    private fun image(width: Int, height: Int, color: Int, format: Bitmap.CompressFormat): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(color)
        return ByteArrayOutputStream().also { bitmap.compress(format, 90, it) }.toByteArray()
    }

    private fun zip(name: String, vararg entries: Pair<String, ByteArray>): File {
        val file = File(workDir, name)
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((path, bytes) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }
}
