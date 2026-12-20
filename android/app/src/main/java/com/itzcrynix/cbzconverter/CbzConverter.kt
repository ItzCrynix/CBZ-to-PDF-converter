package com.itzcrynix.cbzconverter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Xml
import androidx.documentfile.provider.DocumentFile
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceGray
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserException
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Calendar
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import kotlin.coroutines.coroutineContext

/** Converts a comic archive (.cbz / .zip) into a PDF, like the Python `CBZConverter`. */
class CbzConverter(private val context: Context) {

    data class Output(val uri: Uri, val fileName: String, val folder: String?, val pageCount: Int)

    class ConversionException(val reason: Reason, cause: Throwable? = null) :
        Exception(reason.name, cause) {
        enum class Reason { CANNOT_READ, NOT_AN_ARCHIVE, NO_IMAGES, BAD_IMAGE, CANNOT_WRITE, OUT_OF_MEMORY }
    }

    /**
     * Converts [input] and writes the PDF inside the folder [outputRoot].
     * [onPage] is called after each page with (pagesDone, totalPages).
     */
    suspend fun convert(
        input: Uri,
        sourceName: String,
        outputRoot: DocumentFile,
        onPage: (done: Int, total: Int) -> Unit,
    ): Output = withContext(Dispatchers.IO) {
        val tempArchive = File.createTempFile("source", ".zip", context.cacheDir)
        try {
            copyToFile(input, tempArchive)

            val zip = try {
                ZipFile(tempArchive)
            } catch (e: IOException) {
                throw ConversionException(ConversionException.Reason.NOT_AN_ARCHIVE, e)
            }

            zip.use {
                val entries = zip.entries().asSequence().filter { !it.isDirectory }.toList()
                val pages = entries
                    .filter { ConversionRules.isPageEntry(it.name) }
                    .sortedWith(compareBy(ConversionRules.NATURAL_ORDER) { it.name })
                if (pages.isEmpty()) throw ConversionException(ConversionException.Reason.NO_IMAGES)

                val metadata = ConversionRules.toPdfMetadata(readComicInfo(zip, entries))
                val target = ConversionRules.resolveTarget(metadata, sourceName)

                // Image data is kept in a scratch file instead of the heap, so long chapters fit.
                val memory = MemoryUsageSetting.setupTempFileOnly().setTempDir(context.cacheDir)
                PDDocument(memory).use { document ->
                    pages.forEachIndexed { index, entry ->
                        coroutineContext.ensureActive()
                        addPage(document, zip, entry)
                        onPage(index + 1, pages.size)
                    }
                    applyMetadata(document, metadata)
                    coroutineContext.ensureActive()
                    val saved = save(document, outputRoot, target)
                    Output(saved.uri, saved.name ?: target.fileName, target.folder, pages.size)
                }
            }
        } catch (e: OutOfMemoryError) {
            throw ConversionException(ConversionException.Reason.OUT_OF_MEMORY, e)
        } finally {
            tempArchive.delete()
        }
    }

    private fun copyToFile(uri: Uri, file: File) {
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: throw IOException("No stream for $uri")
            input.use { source ->
                FileOutputStream(file).use { source.copyTo(it, BUFFER_SIZE) }
            }
        } catch (e: IOException) {
            throw ConversionException(ConversionException.Reason.CANNOT_READ, e)
        } catch (e: SecurityException) {
            throw ConversionException(ConversionException.Reason.CANNOT_READ, e)
        }
    }

    /** Reads the direct children of the ComicInfo.xml root as tag -> text. */
    private fun readComicInfo(zip: ZipFile, entries: List<ZipEntry>): Map<String, String> {
        val name = ConversionRules.pickMetadataEntry(entries.map { it.name }) ?: return emptyMap()
        val entry = zip.getEntry(name) ?: return emptyMap()
        val result = LinkedHashMap<String, String>()

        try {
            zip.getInputStream(entry).use { input ->
                val parser = Xml.newPullParser()
                parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
                parser.setInput(input, null)

                var tag: String? = null
                val text = StringBuilder()
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    when (event) {
                        XmlPullParser.START_TAG -> if (parser.depth == 2) {
                            tag = parser.name
                            text.setLength(0)
                        }
                        XmlPullParser.TEXT -> if (parser.depth == 2) text.append(parser.text)
                        XmlPullParser.END_TAG -> if (parser.depth == 2) {
                            val value = text.toString().trim()
                            if (tag != null && value.isNotEmpty()) result[tag] = value
                            tag = null
                        }
                    }
                    event = parser.next()
                }
            }
        } catch (e: XmlPullParserException) {
            // Broken metadata should not stop the conversion: keep what was read.
        } catch (e: IOException) {
            // Same as above.
        }
        return result
    }

    private fun addPage(document: PDDocument, zip: ZipFile, entry: ZipEntry) {
        val bytes = zip.getInputStream(entry).use { it.readBytes() }
        val image = createImage(document, bytes)
        val width = image.width.toFloat()
        val height = image.height.toFloat()

        // One pixel = one point, like Pillow's default when it saves a PDF.
        val page = PDPage(PDRectangle(width, height))
        document.addPage(page)
        PDPageContentStream(document, page).use { it.drawImage(image, 0f, 0f, width, height) }
    }

    private fun createImage(document: PDDocument, bytes: ByteArray): PDImageXObject {
        // Gray and colour JPEGs go into the PDF untouched: no quality loss and no re-encoding.
        // The colour space comes from the JPEG header: PDFBox-Android's JPEGFactory
        // labels gray JPEGs as RGB, which garbles them.
        val jpeg = ConversionRules.readJpegInfo(bytes)
        val colorSpace = when (jpeg?.components) {
            1 -> PDDeviceGray.INSTANCE
            3 -> PDDeviceRGB.INSTANCE
            else -> null
        }
        if (jpeg != null && colorSpace != null && jpeg.bitsPerComponent == 8) {
            return PDImageXObject(
                document, ByteArrayInputStream(bytes), COSName.DCT_DECODE,
                jpeg.width, jpeg.height, jpeg.bitsPerComponent, colorSpace,
            )
        }

        // PNG, WebP and unusual JPEGs (CMYK...) are decoded, flattened on white
        // (like Pillow's convert("RGB")) and stored as JPEG.
        val bitmap = decodeOpaque(bytes)
            ?: throw ConversionException(ConversionException.Reason.BAD_IMAGE)
        try {
            return JPEGFactory.createFromImage(document, bitmap, JPEG_QUALITY)
        } finally {
            bitmap.recycle()
        }
    }

    private fun decodeOpaque(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth.toLong() / sample * (bounds.outHeight.toLong() / sample) > MAX_PIXELS) {
            sample *= 2
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        if (!decoded.hasAlpha()) return decoded

        val opaque = Bitmap.createBitmap(decoded.width, decoded.height, Bitmap.Config.ARGB_8888)
        Canvas(opaque).apply {
            drawColor(Color.WHITE)
            drawBitmap(decoded, 0f, 0f, null)
        }
        decoded.recycle()
        opaque.setHasAlpha(false)
        return opaque
    }

    private fun applyMetadata(document: PDDocument, metadata: Map<String, String>) {
        val info = document.documentInformation
        val now = Calendar.getInstance()
        info.creationDate = now
        info.modificationDate = now

        for ((key, value) in metadata) {
            when (key) {
                "Title" -> info.title = value
                "Author" -> info.author = value
                "Subject" -> info.subject = value
                "Keywords" -> info.keywords = value
                "Creator" -> info.creator = value
                "Producer" -> info.producer = value
                "CreationDate", "ModDate", "Trapped" -> Unit // reserved, set above
                else -> info.setCustomMetadataValue(key, value)
            }
        }
    }

    private fun save(document: PDDocument, root: DocumentFile, target: ConversionRules.Target): DocumentFile {
        if (!root.canWrite()) throw ConversionException(ConversionException.Reason.CANNOT_WRITE)

        val folder = when (val name = target.folder) {
            null -> root
            else -> root.findFile(name)?.takeIf { it.isDirectory } ?: root.createDirectory(name)
        } ?: throw ConversionException(ConversionException.Reason.CANNOT_WRITE)

        // Replace an earlier conversion of the same chapter, as the Python version does.
        folder.findFile(target.fileName)?.takeIf { it.isFile }?.delete()
        // Providers add the extension that matches the MIME type themselves.
        val file = folder.createFile(PDF_MIME, target.fileName.removeSuffix(".pdf"))
            ?: throw ConversionException(ConversionException.Reason.CANNOT_WRITE)

        try {
            val output = context.contentResolver.openOutputStream(file.uri, "w")
                ?: throw IOException("No output stream for ${file.uri}")
            output.buffered(BUFFER_SIZE).use { document.save(it) }
        } catch (e: Exception) {
            file.delete()
            throw if (e is ConversionException) e
            else ConversionException(ConversionException.Reason.CANNOT_WRITE, e)
        }
        return file
    }

    companion object {
        const val PDF_MIME = "application/pdf"
        private const val JPEG_QUALITY = 0.92f
        private const val MAX_PIXELS = 16_000_000L
        private const val BUFFER_SIZE = 64 * 1024

        /** The name a document provider shows for [uri], or its last path segment. */
        fun displayName(context: Context, uri: Uri): String {
            try {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { cursor ->
                        if (cursor.moveToFirst() && !cursor.isNull(0)) return cursor.getString(0)
                    }
            } catch (e: Exception) {
                // Some providers refuse queries: fall through.
            }
            return uri.lastPathSegment?.substringAfterLast('/') ?: "comic.cbz"
        }
    }
}
