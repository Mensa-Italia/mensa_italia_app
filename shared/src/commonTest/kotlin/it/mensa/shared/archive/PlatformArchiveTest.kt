package it.mensa.shared.archive

import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Una cartella temporanea nuova per ogni test. */
internal expect fun newTestDirectory(): String

/**
 * Gli stessi archivi letti su ogni piattaforma: su Android passano da
 * `java.util.zip.Inflater`, su iOS dalla zlib di sistema e da POSIX. I test di
 * `androidUnitTest` coprono la logica; questi coprono le primitive native.
 *
 * Gli archivi sono veri, fatti con `zipfile` e `tarfile` di Python.
 */
@OptIn(ExperimentalEncodingApi::class)
class PlatformArchiveTest {
    private lateinit var dir: String

    @BeforeTest
    fun setUp() {
        dir = newTestDirectory()
    }

    @AfterTest
    fun tearDown() {
        LocalFs.deleteRecursively(dir)
    }

    private fun write(name: String, base64: String): String {
        val bytes = Base64.decode(base64)
        val path = "$dir/$name"
        LocalFileWriter(path).use { it.write(bytes, 0, bytes.size) }
        return path
    }

    private fun read(path: String): String = LocalFileReader(path).use { it.readFully(0, it.size.toInt()).decodeToString() }

    @Test
    fun deflatedZipWithMainPdf() {
        val zip = write("verbale.zip", ZIP)
        val doc = DocumentFiles.open(zip, "$dir/cache", "verbale.zip", ArchiveLimits.DEFAULT)
        assertEquals(DocumentPresentation.ARCHIVE_WITH_PDF, doc.presentation)
        assertTrue(doc.pdfPath!!.endsWith("/Verbale/main.pdf"))
        assertTrue(read(doc.pdfPath!!).startsWith("%PDF-1.4"))
        val allegati = DocumentFiles.list(doc.archiveRootPath!!).first { it.isDirectory }
        val txt = DocumentFiles.list(allegati.path).single()
        assertEquals("città.txt", txt.name)
        assertEquals("àèìòù ".repeat(50), read(txt.path))
    }

    @Test
    fun tarGz() {
        val tgz = write("pacco.tgz", TGZ)
        val doc = DocumentFiles.open(tgz, "$dir/cache", "pacco.tgz", ArchiveLimits.DEFAULT)
        assertEquals(DocumentPresentation.ARCHIVE, doc.presentation)
        val note = DocumentFiles.list(doc.archiveRootPath!!).single()
        assertEquals("note.txt", note.name)
        assertEquals("riga di testo\n".repeat(300), read(note.path))
    }

    /**
     * I RAR passano da libarchive: su iOS e su Android c'e', nei test JVM sul
     * computer no (la libreria e' una `.so` Android) e allora un RAR deve
     * risultare "non supportato", non far cadere niente.
     */
    @Test
    fun rar5() {
        val rar = write("verbale.rar", RAR5_STORED)
        if (!nativeArchiveAvailable) {
            val e = kotlin.test.assertFailsWith<ArchiveException> { DocumentFiles.open(rar, "$dir/cache", "verbale.rar", ArchiveLimits.DEFAULT) }
            assertEquals(ArchiveFailure.UNSUPPORTED, e.failure)
            return
        }
        val doc = DocumentFiles.open(rar, "$dir/cache", "verbale.rar", ArchiveLimits.DEFAULT)
        assertEquals(DocumentPresentation.ARCHIVE, doc.presentation)
        assertEquals(ArchiveFormat.RAR, doc.archiveFormat)
        val file = DocumentFiles.list(doc.archiveRootPath!!).single()
        assertEquals("helloworld.txt", file.name)
        assertEquals(29L, file.size)
    }

    @Test
    fun rar4WithUnicodeNames() {
        if (!nativeArchiveAvailable) return
        val rar = write("unicode.rar", RAR4_UNICODE)
        val doc = DocumentFiles.open(rar, "$dir/cache", "unicode.rar", ArchiveLimits.DEFAULT)
        val names = DocumentFiles.list(doc.archiveRootPath!!).map { it.name }
        assertTrue("abcdefghijklmnopqrsテスト.txt" in names, names.toString())
        assertTrue("表だよ" in names, names.toString())
        val inner = DocumentFiles.list("${doc.archiveRootPath}/表だよ").map { it.name }
        assertTrue("漢字長いファイル名long-filename-in-漢字.txt" in inner, inner.toString())
    }

    @Test
    fun encryptedRarSaysSo() {
        if (!nativeArchiveAvailable) return
        val rar = write("segreto.rar", RAR4_ENCRYPTED)
        val e = kotlin.test.assertFailsWith<ArchiveException> {
            DocumentFiles.open(rar, "$dir/cache", "segreto.rar", ArchiveLimits.DEFAULT)
        }
        assertEquals(ArchiveFailure.ENCRYPTED, e.failure)
    }

    private companion object {
        // Dai test di libarchive 3.8.11 (libarchive/test/*.rar.uu).
        const val RAR5_STORED = "UmFyIRoHAQAzkrXlCgEFBgAFAQGAgAA4MAZjLAIDC50ABJ0ApIMCtEOglYAAAQ5oZWxsb3dvcmxkLnR4dAoDE34Oq1tW6Q4aaGVsbG8gbGliYXJjaGl2ZSB0ZXN0IHN1aXRlIQodd1ZRAwUEAA=="
        const val RAR4_UNICODE = "UmFyIRoHAM+QcwAADQAAAAAAAACoKXQgkpQAAAAAAAAAAAACAAAAACJp4T4UMG8AIAAAAJVcgr6C5lyQVoK1gqKDdINIg4uDX1yQVotLg2WDTINYg2cgg2iDTIOFg4GDk4NnLnR4dACIaGhgMIgwXKqwZVcwRDDVMKipMOswwDBcqrBlj4nGMK0workwyDAgyTCqrTDlMOEw8zCAyDAudHgAdADwJjmE5Jh0IJKTAAUAAAAFAAAAAtydb0K2VHQ+FDBuACAAAACVXIK+guZcir+OmpK3gqKDdINAg0ODi5a8bG9uZy1maWxlbmFtZS1pbi2Kv46aLnR4dACIaGhgMIgwXKoib1dbd5VEMKrVMKEwpDDrMIANVGxvbgBnLWZpAGxlbmEAbWUtaQpuLSJvV1sALnR4dACwdnpoa2FuammULHTgklMAAAAAAAAAAAACAAAAACJp4T4UMC4AEAAAAJVcgr6C5lyQVoK1gqKDdINIg4uDXwCIaGhgMIgwXKqwZVcwRDDVMKipMOswwDAA8CY5hG14dOCSMwAAAAAAAAAAAAIAAAAAD2nhPhQwDgAQAAAAlVyCvoLmAIhoaGAwiDAA8OoJflkOdCCCSAA2AAAANgAAAAMlgvtdWFQLPxQwKADtoQAA6KGo44Gg44KIXOODleOCoeOCpOODqwCIaGhgMIgwXKrVMKEwpDDrMOa8ouWtl+mVt+OBhOODleOCoeOCpOODq+WQjWxvbmctZmlsZW5hbWUtaW4t5ryi5a2XLnR4dJtqdCCAQAAPAAAAEAAAAAMF0LYV3YRnQB0zIAC0gQAAYWJjZGVmZ2hpamtsbW5vcHFyc+ODhuOCueODiC50eHQAkP8Qf+S5/CeDMD0uHNLEPXsAQAcA"
        const val RAR4_ENCRYPTED = "UmFyIRoHAM+QcwAADQAAAAAAAABd/HQkhC8AIAAAABAAAAADXIatpqVMMUMdMwcAtIEAAGZvby50eHRPA7zZ1hZM30VAGpKSiN8VK46ez3C5QOjJR+bO1r9E4rg1qJzoZTcBB0V0JIQvACAAAAAQAAAAA77ikM2mTDFDHTMHALSBAABiYXIudHh0TwO82dYWTN9wdHpIiYgPZlt95Qa5ch6oJVX4yjcBo+308RTzI2TRocQ9ewBABwA="

        const val ZIP = "UEsDBBQAAAAIAGpchF39edT6OgAAAOEOAAAQAAAAVmVyYmFsZS9tYWluLnBkZlMNcHHTNdQz4UrOzytJzSstyVcoyixILQExRoVGhUaFRoVGhUaFRoVGhUaFRoVGhUaFRoVGhYaMEABQSwMEFAAACAgAalyEXcfUEQEVAAAAJgIAABsAAABWZXJiYWxlL2FsbGVnYXRpL2NpdHTDoC50eHQ7vODwisNrDm86vFPh8ChzlImdCQBQSwECFAMUAAAACABqXIRd/XnU+joAAADhDgAAEAAAAAAAAAAAAAAAgAEAAAAAVmVyYmFsZS9tYWluLnBkZlBLAQIUAxQAAAgIAGpchF3H1BEBFQAAACYCAAAbAAAAAAAAAAAAAACAAWgAAABWZXJiYWxlL2FsbGVnYXRpL2NpdHTDoC50eHRQSwUGAAAAAAIAAgCHAAAAtgAAAAAA"
        const val TGZ = "H4sIAAAAAAAA/+3YOwqAMBAAUWtPkRNogsb7BBWxMaIreHyDgqCl4Aec1yyzzaZO78rSp52XOpFZolvooMjzdQanabSx+27bG20zGyl9z3OOplHcEM4/ceuDhrZxqmqV1KP4mKIoiqIoiqIoiqIo6nq9/c8BAAAAAAAAAH+zAK7vi88AKAAA"
    }
}
