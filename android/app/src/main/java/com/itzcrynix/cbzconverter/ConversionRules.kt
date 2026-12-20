package com.itzcrynix.cbzconverter

/**
 * Pure rules shared by the converter, kept free of Android classes so they can be unit tested.
 * They mirror the behaviour of the Python `CBZConverter` class.
 */
object ConversionRules {

    /** Extensions accepted as a comic archive (same as the Python version). */
    val ARCHIVE_EXTENSIONS = listOf(".cbz", ".zip")

    /** Extensions taken as comic pages (same as the Python version). */
    val IMAGE_EXTENSIONS = listOf(".jpg", ".jpeg", ".png", ".webp")

    /** ComicInfo.xml tag -> PDF metadata key. Later tags win, as in the Python dict. */
    val CONVERSION_TABLE = mapOf(
        "Writer" to "Author",
        "Penciller" to "Author",
        "Genre" to "Keywords",
        "Series" to "Title",
        "Title" to "Subject",
    )

    const val PRODUCER = "ItzCrynix"
    const val CREATOR = "CBZ Converter"

    fun isArchiveName(name: String): Boolean =
        ARCHIVE_EXTENSIONS.any { name.endsWith(it, ignoreCase = true) }

    /** Files that are not part of the comic: macOS resource forks and hidden files. */
    fun isJunkEntry(path: String): Boolean =
        path.startsWith("__MACOSX/") || path.substringAfterLast('/').startsWith(".")

    fun isPageEntry(path: String): Boolean =
        !isJunkEntry(path) && IMAGE_EXTENSIONS.any { path.endsWith(it, ignoreCase = true) }

    /** Picks the metadata file: ComicInfo.xml when present, otherwise the first .xml file. */
    fun pickMetadataEntry(paths: List<String>): String? {
        val xmlFiles = paths.filter { !isJunkEntry(it) && it.endsWith(".xml", ignoreCase = true) }
        return xmlFiles.firstOrNull { it.substringAfterLast('/').equals("ComicInfo.xml", true) }
            ?: xmlFiles.firstOrNull()
    }

    /** Turns ComicInfo tags into PDF metadata keys (without the leading slash). */
    fun toPdfMetadata(comicInfo: Map<String, String>): LinkedHashMap<String, String> {
        val metadata = linkedMapOf("Producer" to PRODUCER, "Creator" to CREATOR)
        for ((tag, value) in comicInfo) {
            metadata[CONVERSION_TABLE[tag] ?: tag] = value
        }
        return metadata
    }

    /** Removes characters that would break a file name, plus anything in parentheses. */
    fun cleanName(raw: String): String =
        raw.replace(Regex("""["'|:?*<>\\/]|\(.+?\)"""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .trimEnd('.')
            .trim()

    data class Target(val folder: String?, val fileName: String)

    /**
     * Where a converted file goes, relative to the chosen output folder:
     * `<Series>/<Series> - Capitulo <Number>.pdf`, as in the Python version.
     * When the archive has no series or number, the source file name is used instead,
     * so that several archives without metadata never overwrite each other.
     */
    fun resolveTarget(metadata: Map<String, String>, sourceName: String): Target {
        val title = metadata["Title"]?.let(::cleanName)?.takeIf { it.isNotEmpty() }
        val number = metadata["Number"]?.let(::cleanName)?.takeIf { it.isNotEmpty() }
        val sourceBase = cleanName(sourceName.substringBeforeLast('.'))
            .ifEmpty { "Manga" }

        return when {
            title != null && number != null -> Target(title, "$title - Capitulo $number.pdf")
            title != null -> Target(title, "$sourceBase.pdf")
            else -> Target(null, "$sourceBase.pdf")
        }
    }

    /** Orders "page2" before "page10", ignoring case. */
    val NATURAL_ORDER = Comparator<String> { a, b ->
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca in '0'..'9' && cb in '0'..'9') {
                val startA = i
                while (i < a.length && a[i] in '0'..'9') i++
                val startB = j
                while (j < b.length && b[j] in '0'..'9') j++
                val numA = a.substring(startA, i).trimStart('0')
                val numB = b.substring(startB, j).trimStart('0')
                if (numA.length != numB.length) return@Comparator numA.length - numB.length
                val cmp = numA.compareTo(numB)
                if (cmp != 0) return@Comparator cmp
            } else {
                val cmp = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (cmp != 0) return@Comparator cmp
                i++
                j++
            }
        }
        (a.length - i) - (b.length - j)
    }

    data class JpegInfo(val width: Int, val height: Int, val components: Int, val bitsPerComponent: Int)

    /**
     * Reads the frame header of a JPEG. Returns null when the data is not a JPEG
     * that a PDF can hold as-is (baseline, extended or progressive Huffman).
     */
    fun readJpegInfo(bytes: ByteArray): JpegInfo? {
        fun u8(index: Int) = bytes[index].toInt() and 0xFF
        if (bytes.size < 4 || u8(0) != 0xFF || u8(1) != 0xD8) return null

        var i = 2
        while (i + 3 < bytes.size) {
            if (u8(i) != 0xFF) return null
            val marker = u8(i + 1)
            when {
                marker == 0xFF -> { i++; continue } // fill byte
                marker == 0x01 || marker in 0xD0..0xD7 -> { i += 2; continue } // no length
                marker == 0xD9 || marker == 0xDA -> return null // end of image / start of scan
            }
            val length = (u8(i + 2) shl 8) or u8(i + 3)
            if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                if (marker !in 0xC0..0xC2 || i + 9 >= bytes.size) return null
                val precision = u8(i + 4)
                val height = (u8(i + 5) shl 8) or u8(i + 6)
                val width = (u8(i + 7) shl 8) or u8(i + 8)
                val components = u8(i + 9)
                return if (width > 0 && height > 0) JpegInfo(width, height, components, precision) else null
            }
            if (length < 2) return null
            i += 2 + length
        }
        return null
    }
}
