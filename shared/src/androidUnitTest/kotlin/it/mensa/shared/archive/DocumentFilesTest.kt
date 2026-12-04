package it.mensa.shared.archive

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.CRC32
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DocumentFilesTest {
    private lateinit var tmp: File
    private lateinit var cache: File

    private val pdfBytes = "%PDF-1.4\n%fake\n".toByteArray()

    @BeforeTest
    fun setUp() {
        tmp = Files.createTempDirectory("archive-test").toFile()
        cache = File(tmp, "cache").apply { mkdirs() }
    }

    @AfterTest
    fun tearDown() {
        tmp.deleteRecursively()
    }

    private fun zip(name: String, vararg entries: Pair<String, ByteArray?>, stored: Boolean = false): File {
        val file = File(tmp, name)
        ZipOutputStream(file.outputStream()).use { out ->
            for ((path, data) in entries) {
                val entry = ZipEntry(path)
                if (stored && data != null) {
                    entry.method = ZipEntry.STORED
                    entry.size = data.size.toLong()
                    entry.crc = CRC32().apply { update(data) }.value
                }
                out.putNextEntry(entry)
                if (data != null) out.write(data)
                out.closeEntry()
            }
        }
        return file
    }

    private fun open(file: File) = DocumentFiles.open(file.absolutePath, cache.absolutePath, file.name)

    @Test
    fun pdfIsRecognisedByContentNotName() {
        val file = File(tmp, "verbale.zip").apply { writeBytes(pdfBytes) }
        val doc = open(file)
        assertEquals(DocumentPresentation.PDF, doc.presentation)
        assertEquals(file.absolutePath, doc.pdfPath)
    }

    @Test
    fun unknownFileIsOther() {
        // Binario che non e' niente di noto: "apri con" e condividi.
        val file = File(tmp, "dati.bin").apply { writeBytes(byteArrayOf(0, 1, 2, 3, 0, 0, 7, 9) + ByteArray(100)) }
        assertEquals(DocumentPresentation.OTHER, open(file).presentation)
    }

    @Test
    fun zipWithoutPdfsOpensTheExplorer() {
        val file = zip(
            "consiglio.zip",
            "allegati/" to null,
            "allegati/Allegato 10.docx" to "a".toByteArray(),
            "allegati/Allegato 2.docx" to "b".toByteArray(),
            "relazione.txt" to "testo".toByteArray(),
        )
        val doc = open(file)
        assertEquals(DocumentPresentation.ARCHIVE, doc.presentation)
        assertNull(doc.pdfPath)
        val root = assertNotNull(doc.archiveRootPath)
        assertTrue(root.endsWith("/consiglio"))

        val top = DocumentFiles.list(root)
        assertEquals(listOf("allegati", "relazione.txt"), top.map { it.name })
        assertTrue(top[0].isDirectory)
        assertEquals(2L, top[0].size)
        assertEquals(ArchiveNodeKind.TEXT, top[1].kind)
        assertEquals("testo", File(top[1].path).readText())

        // Ordine naturale: 2 prima di 10.
        assertEquals(listOf("Allegato 2.docx", "Allegato 10.docx"), DocumentFiles.list(top[0].path).map { it.name })
        assertEquals(ArchiveFormat.ZIP, doc.archiveFormat)
        assertEquals(3, doc.archiveFileCount)
    }

    @Test
    fun aSinglePdfIsShownWhateverItsName() {
        val file = zip("pacchetto.zip", "docs/Relazione finale.pdf" to pdfBytes, "foto.jpg" to "x".toByteArray())
        val doc = open(file)
        assertEquals(DocumentPresentation.ARCHIVE_WITH_PDF, doc.presentation)
        assertTrue(doc.pdfPath!!.endsWith("/Relazione finale.pdf"))
        assertEquals(2, doc.archiveFileCount)
    }

    @Test
    fun withoutMainThePdfClosestToTheArchiveNameWins() {
        // Il suffisso casuale di PocketBase non deve contare.
        val file = zip(
            "Verbale_CDN_12_novembre_k3j9x0a2bq.zip",
            "Allegato A.pdf" to pdfBytes,
            "allegati/verbale cdn 12 novembre firmato.pdf" to pdfBytes,
            "Bilancio.pdf" to pdfBytes,
        )
        val doc = open(file)
        assertEquals(DocumentPresentation.ARCHIVE_WITH_PDF, doc.presentation)
        assertTrue(doc.pdfPath!!.endsWith("/verbale cdn 12 novembre firmato.pdf"))
    }

    @Test
    fun similarityIgnoresOrderCaseAndAccents() {
        val close = DocumentFiles.nameSimilarity("Verbale consiglio città", "consiglio_verbale_citta")
        val far = DocumentFiles.nameSimilarity("Verbale consiglio città", "Allegato B")
        assertTrue(close > far, "$close <= $far")
    }

    @Test
    fun imagesAreRecognisedByContent() {
        val png = File(tmp, "scan.bin").apply {
            writeBytes(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        }
        assertEquals(DocumentPresentation.IMAGE, open(png).presentation)
        val jpeg = File(tmp, "foto").apply { writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())) }
        assertEquals(DocumentPresentation.IMAGE, open(jpeg).presentation)
        val text = File(tmp, "nota.txt").apply { writeText("BM non e' una bitmap") }
        assertEquals(DocumentPresentation.DOCUMENT, open(text).presentation)
    }

    @Test
    fun mainPdfIsShownAndTheShallowestWins() {
        val file = zip(
            "delibera.zip",
            "deep/main.pdf" to "%PDF-deep".toByteArray(),
            "Main.PDF" to pdfBytes,
            "altro.pdf" to pdfBytes,
        )
        val doc = open(file)
        assertEquals(DocumentPresentation.ARCHIVE_WITH_PDF, doc.presentation)
        val main = assertNotNull(doc.pdfPath)
        assertTrue(main.endsWith("/Main.PDF"))
        assertEquals(file.absolutePath, doc.sourcePath)
    }

    @Test
    fun singleWrappingFolderIsOpenedDirectly() {
        val file = zip(
            "cartella.zip",
            "Verbali 2026/main.pdf" to pdfBytes,
            "Verbali 2026/sub/a.txt" to "a".toByteArray(),
            "__MACOSX/Verbali 2026/._main.pdf" to "junk".toByteArray(),
            "Verbali 2026/.DS_Store" to "junk".toByteArray(),
        )
        val doc = open(file)
        assertEquals(DocumentPresentation.ARCHIVE_WITH_PDF, doc.presentation)
        assertTrue(doc.archiveRootPath!!.endsWith("/Verbali 2026"))
        assertEquals(listOf("sub", "main.pdf"), DocumentFiles.list(doc.archiveRootPath!!).map { it.name })
    }

    @Test
    fun storedEntriesAreRead() {
        val file = zip("stored.zip", "a.txt" to "aaa".toByteArray(), "b.txt" to "bb".toByteArray(), stored = true)
        val doc = open(file)
        assertEquals(listOf("a.txt", "b.txt"), DocumentFiles.list(doc.archiveRootPath!!).map { it.name })
        assertEquals("aaa", File(doc.archiveRootPath!!, "a.txt").readText())
    }

    @Test
    fun pathTraversalEntriesAreDropped() {
        val file = zip(
            "evil.zip",
            "../../escape.txt" to "x".toByteArray(),
            "/abs/ok.txt" to "ok".toByteArray(),
            "C:\\win\\ok2.txt" to "ok".toByteArray(),
        )
        val doc = open(file)
        assertTrue(!File(cache, "escape.txt").exists() && !File(tmp, "escape.txt").exists())
        val root = File(doc.archiveRootPath!!)
        assertTrue(root.walk().none { it.name == "escape.txt" })
        assertTrue(root.walk().any { it.name == "ok.txt" })
        assertTrue(root.walk().any { it.name == "ok2.txt" })
    }

    @Test
    fun cp437NamesFromWindowsAreDecoded() {
        // "città.txt" in CP437, senza il bit UTF-8: come lo scrive Esplora risorse.
        val name = byteArrayOf('c'.code.toByte(), 'i'.code.toByte(), 't'.code.toByte(), 't'.code.toByte(), 0x85.toByte())
        assertEquals("città", decodeEntryName(name, declaredUtf8 = false))
        assertEquals("città", decodeEntryName("città".toByteArray(), declaredUtf8 = false))
    }

    @Test
    fun cp437TableIsComplete() {
        val all = ByteArray(256) { it.toByte() }
        assertEquals(256, Cp437.decode(all).length)
    }

    @Test
    fun tarGzIsExtracted() {
        val tar = ByteArrayOutputStream()
        fun header(name: String, size: Int, type: Char) {
            val h = ByteArray(512)
            name.toByteArray().copyInto(h, 0)
            "0000644\u0000".toByteArray().copyInto(h, 100)
            String.format("%011o\u0000", size).toByteArray().copyInto(h, 124)
            h[156] = type.code.toByte()
            "ustar\u000000".toByteArray().copyInto(h, 257)
            tar.write(h)
        }
        fun data(bytes: ByteArray) {
            tar.write(bytes)
            tar.write(ByteArray((512 - bytes.size % 512) % 512))
        }
        header("pacco/", 0, '5')
        header("pacco/main.pdf", pdfBytes.size, '0')
        data(pdfBytes)
        header("pacco/note.txt", 4, '0')
        data("note".toByteArray())
        tar.write(ByteArray(1024))

        val file = File(tmp, "pacco.tar.gz")
        GZIPOutputStream(file.outputStream()).use { it.write(tar.toByteArray()) }

        val doc = open(file)
        assertEquals(DocumentPresentation.ARCHIVE_WITH_PDF, doc.presentation)
        assertTrue(doc.pdfPath!!.endsWith("/pacco/main.pdf"))
        assertEquals("note", File(doc.archiveRootPath!!, "note.txt").readText())
        assertEquals(ArchiveFormat.TAR_GZ, doc.archiveFormat)
        // Riaperto dalla cache, il formato resta lo stesso.
        assertEquals(ArchiveFormat.TAR_GZ, open(file).archiveFormat)
    }

    @Test
    fun plainGzipBecomesASingleFile() {
        val file = File(tmp, "relazione.txt.gz")
        GZIPOutputStream(file.outputStream()).use { it.write("contenuto".toByteArray()) }
        val doc = open(file)
        assertEquals(DocumentPresentation.ARCHIVE, doc.presentation)
        val nodes = DocumentFiles.list(doc.archiveRootPath!!)
        assertEquals(1, nodes.size)
        assertEquals("contenuto", File(nodes[0].path).readText())
    }

    @Test
    fun extractionIsReusedUntilTheFileChanges() {
        val file = zip("riuso.zip", "a.txt" to "1".toByteArray())
        val first = open(file)
        File(first.archiveRootPath!!, "segno.txt").writeText("ancora qui")
        val second = open(file)
        assertEquals(first.archiveRootPath, second.archiveRootPath)
        assertTrue(File(second.archiveRootPath!!, "segno.txt").exists())
    }

    @Test
    fun zipBombIsStopped() {
        val file = zip("bomba.zip", "zeri.bin" to ByteArray(2 * 1024 * 1024))
        val e = assertFailsWith<ArchiveException> {
            DocumentFiles.open(file.absolutePath, cache.absolutePath, file.name, ArchiveLimits(maxTotalBytes = 1024 * 1024))
        }
        assertEquals(ArchiveFailure.TOO_LARGE, e.failure)
        // Niente estrazione a meta' lasciata in cache.
        assertTrue(File(cache, "mensa-archives").listFiles().orEmpty().isEmpty())
    }

    @Test
    fun corruptedCrcSkipsTheEntry() {
        val file = zip("rotto.zip", "a.txt" to "aaaa".toByteArray(), "b.txt" to "bbbb".toByteArray(), stored = true)
        val bytes = file.readBytes()
        // Si cambia un byte del contenuto di a.txt (memorizzato in chiaro).
        val at = String(bytes, Charsets.ISO_8859_1).indexOf("aaaa")
        bytes[at] = 'z'.code.toByte()
        file.writeBytes(bytes)
        val doc = open(file)
        assertEquals(1, doc.skippedEntries)
        assertEquals(ArchiveFailure.CORRUPTED, doc.skippedReason)
        assertEquals(listOf("b.txt"), DocumentFiles.list(doc.archiveRootPath!!).map { it.name })
    }

    @Test
    fun truncatedZipFails() {
        val file = zip("tronco.zip", "a.txt" to ByteArray(10_000) { it.toByte() })
        file.writeBytes(file.readBytes().copyOf(200))
        val e = assertFailsWith<ArchiveException> { open(file) }
        assertEquals(ArchiveFailure.CORRUPTED, e.failure)
    }
}
