package it.mensa.shared.archive

import it.mensa.shared.archive.render.EmailRenderer
import it.mensa.shared.archive.render.RtfRenderer
import it.mensa.shared.archive.render.decodeSingleByte
import it.mensa.shared.archive.render.excelDate
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DocumentRenderTest {
    private lateinit var tmp: File
    private lateinit var cache: File

    @BeforeTest
    fun setUp() {
        tmp = Files.createTempDirectory("render-test").toFile()
        cache = File(tmp, "cache").apply { mkdirs() }
    }

    @AfterTest
    fun tearDown() {
        tmp.deleteRecursively()
    }

    private fun zip(name: String, vararg entries: Pair<String, String>): File {
        val file = File(tmp, name)
        ZipOutputStream(file.outputStream()).use { out ->
            for ((path, text) in entries) {
                out.putNextEntry(ZipEntry(path))
                out.write(text.toByteArray())
                out.closeEntry()
            }
        }
        return file
    }

    private fun openAndRender(file: File): Pair<OpenedDocument, String> {
        val doc = DocumentFiles.open(file.absolutePath, cache.absolutePath, file.name)
        assertEquals(DocumentPresentation.DOCUMENT, doc.presentation)
        val rendered = DocumentFiles.render(file.absolutePath, cache.absolutePath, file.name, doc.documentType!!)
        return doc to File(rendered.htmlPath).readText()
    }

    private val contentTypes = "[Content_Types].xml" to "<Types/>"

    @Test
    fun docxIsADocumentNotAnArchive() {
        val docx = zip(
            "verbale.docx",
            contentTypes,
            "word/document.xml" to """<?xml version="1.0" encoding="UTF-8"?>
<w:document xmlns:w="w"><w:body>
<w:p><w:pPr><w:pStyle w:val="Titolo1"/></w:pPr><w:r><w:t>Verbale del consiglio</w:t></w:r></w:p>
<w:p><w:r><w:rPr><w:b/></w:rPr><w:t>Presenti:</w:t></w:r><w:r><w:t xml:space="preserve"> tutti &amp; nessuno</w:t></w:r></w:p>
<w:p><w:pPr><w:numPr><w:numId w:val="1"/></w:numPr></w:pPr><w:r><w:t>Primo punto</w:t></w:r></w:p>
<w:tbl><w:tr><w:tc><w:p><w:r><w:t>A1</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>B1</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
</w:body></w:document>""",
            "word/styles.xml" to """<w:styles xmlns:w="w"><w:style w:styleId="Titolo1"><w:name w:val="heading 1"/></w:style></w:styles>""",
        )
        val (doc, html) = openAndRender(docx)
        assertEquals(DocumentType.WORD, doc.documentType)
        assertTrue(DocumentFiles.prefersSystemPreview(DocumentType.WORD))
        assertTrue("<h1>Verbale del consiglio</h1>" in html, html)
        assertTrue("<b>Presenti:</b> tutti &amp; nessuno" in html, html)
        assertTrue("<ul><li>Primo punto</li></ul>" in html, html)
        assertTrue("<td>" in html && "A1" in html && "B1" in html)
        assertTrue("Content-Security-Policy" in html)
    }

    @Test
    fun xlsxBecomesTablesWithDates() {
        val xlsx = zip(
            "bilancio.xlsx",
            contentTypes,
            "xl/workbook.xml" to """<workbook><sheets><sheet name="Entrate" r:id="rId1"/></sheets></workbook>""",
            "xl/_rels/workbook.xml.rels" to """<Relationships><Relationship Id="rId1" Target="worksheets/sheet1.xml"/></Relationships>""",
            "xl/sharedStrings.xml" to """<sst><si><t>Quota</t></si><si><r><t>Data </t></r><r><t>versamento</t></r></si></sst>""",
            "xl/styles.xml" to """<styleSheet><cellXfs><xf numFmtId="0"/><xf numFmtId="14"/></cellXfs></styleSheet>""",
            "xl/worksheets/sheet1.xml" to """<worksheet><sheetData>
<row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row>
<row r="2"><c r="A2"><v>12.5</v></c><c r="B2" s="1"><v>46000</v></c></row>
</sheetData></worksheet>""",
        )
        val (doc, html) = openAndRender(xlsx)
        assertEquals(DocumentType.SPREADSHEET, doc.documentType)
        assertTrue("Entrate" in html)
        assertTrue("Data versamento" in html, html)
        assertTrue("12,5" in html, html)
        assertTrue(excelDate(46000.0) in html, html)
        assertEquals("09/12/2025", excelDate(46000.0))
        assertEquals("01/01/2025", excelDate(45658.0))
    }

    @Test
    fun pptxShowsSlidesInOrder() {
        val pptx = zip(
            "presentazione.pptx",
            contentTypes,
            "ppt/presentation.xml" to """<p:presentation xmlns:p="p" xmlns:r="r"><p:sldIdLst><p:sldId r:id="rId2"/><p:sldId r:id="rId1"/></p:sldIdLst></p:presentation>""",
            "ppt/_rels/presentation.xml.rels" to """<Relationships><Relationship Id="rId1" Target="slides/slide1.xml"/><Relationship Id="rId2" Target="slides/slide2.xml"/></Relationships>""",
            "ppt/slides/slide1.xml" to slide("Seconda", "ciao"),
            "ppt/slides/slide2.xml" to slide("Prima", "punto"),
        )
        val (doc, html) = openAndRender(pptx)
        assertEquals(DocumentType.PRESENTATION, doc.documentType)
        assertTrue(html.indexOf("<h2>Prima</h2>") in 0 until html.indexOf("<h2>Seconda</h2>"), html)
    }

    private fun slide(title: String, text: String) = """<p:sld xmlns:p="p" xmlns:a="a"><p:cSld><p:spTree>
<p:sp><p:nvSpPr><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr><p:txBody><a:p><a:r><a:t>$title</a:t></a:r></a:p></p:txBody></p:sp>
<p:sp><p:txBody><a:p><a:r><a:t>$text</a:t></a:r></a:p></p:txBody></p:sp>
</p:spTree></p:cSld></p:sld>"""

    @Test
    fun odtIsReadWithBold() {
        val odt = zip(
            "relazione.odt",
            "mimetype" to "application/vnd.oasis.opendocument.text",
            "content.xml" to """<office:document-content xmlns:office="o" xmlns:text="t" xmlns:style="s" xmlns:fo="f">
<office:automatic-styles><style:style style:name="T1"><style:text-properties fo:font-weight="bold"/></style:style></office:automatic-styles>
<office:body><office:text><text:h text:outline-level="2">Relazione</text:h><text:p>Testo <text:span text:style-name="T1">forte</text:span><text:s text:c="2"/>fine</text:p></office:text></office:body>
</office:document-content>""",
        )
        val (doc, html) = openAndRender(odt)
        assertEquals(DocumentType.OPEN_DOCUMENT, doc.documentType)
        assertTrue("<h2>Relazione</h2>" in html, html)
        assertTrue("Testo <b>forte</b>&nbsp;&nbsp;fine" in html, html)
    }

    @Test
    fun emlWithHtmlBodyInlineImageAndAttachment() {
        val eml = File(tmp, "messaggio.eml").apply {
            writeText(
                """
                From: =?UTF-8?B?Q29uc2lnbGlvIE1lbnNh?= <consiglio@example.org>
                To: soci@example.org
                Subject: =?iso-8859-1?Q?Verbale_della_riunione_di_luned=EC?=
                Date: Mon, 1 Dec 2026 10:00:00 +0100
                MIME-Version: 1.0
                Content-Type: multipart/mixed; boundary="XX"

                --XX
                Content-Type: multipart/alternative; boundary="YY"

                --YY
                Content-Type: text/plain; charset=utf-8

                Versione testo
                --YY
                Content-Type: text/html; charset=utf-8
                Content-Transfer-Encoding: quoted-printable

                <html><body><p>Ciao =C3=A0 tutti</p><img src=3D"cid:logo@x"><script>alert(1)</script></body></html>
                --YY--
                --XX
                Content-Type: image/png
                Content-ID: <logo@x>
                Content-Disposition: inline
                Content-Transfer-Encoding: base64

                iVBORw0KGgo=
                --XX
                Content-Type: application/pdf; name="verbale.pdf"
                Content-Disposition: attachment; filename*=utf-8''verbale%20luned%C3%AC.pdf
                Content-Transfer-Encoding: base64

                JVBERi0xLjQK
                --XX--
                """.trimIndent().replace("\n", "\r\n"),
            )
        }
        val doc = DocumentFiles.open(eml.absolutePath, cache.absolutePath, eml.name)
        assertEquals(DocumentType.EMAIL, doc.documentType)
        val rendered = DocumentFiles.render(eml.absolutePath, cache.absolutePath, eml.name, DocumentType.EMAIL)
        val html = File(rendered.htmlPath).readText()
        assertTrue("Verbale della riunione di lunedì" in html, html)
        assertTrue("Consiglio Mensa" in html, html)
        assertTrue("Ciao à tutti" in html, html)
        assertFalse("Versione testo" in html, "si mostra solo la versione HTML")
        assertTrue("data:image/png;base64," in html, "l'immagine cid: e' dentro la pagina")
        assertFalse("<script>" in html)
        assertEquals(1, rendered.attachmentCount)
        val attachment = File(rendered.attachmentsPath!!).listFiles()!!.single()
        assertEquals("verbale lunedì.pdf", attachment.name)
        assertTrue(attachment.readText().startsWith("%PDF-1.4"))
        // Riaperto, si riusa la cache.
        assertEquals(rendered, DocumentFiles.render(eml.absolutePath, cache.absolutePath, eml.name, DocumentType.EMAIL))
    }

    @Test
    fun emlRecognisedByContentWithoutExtension() {
        val mail = File(tmp, "senza_estensione").apply {
            writeText("Received: from x\nFrom: a@b.it\nTo: c@d.it\nSubject: Prova\n\nCorpo del messaggio\n")
        }
        val (doc, html) = openAndRender(mail)
        assertEquals(DocumentType.EMAIL, doc.documentType)
        assertTrue("Corpo del messaggio" in html)
        assertTrue("Prova" in html)
    }

    @Test
    fun headersDecodeMixedWords() {
        assertEquals("Città di prova", EmailRenderer.decodeHeader("=?utf-8?Q?Citt=C3=A0?= =?utf-8?Q?_di_prova?="))
    }

    @Test
    fun csvWithSemicolons() {
        val csv = File(tmp, "soci.csv").apply { writeText("Nome;Città\n\"Rossi; Mario\";Roma\n") }
        val (doc, html) = openAndRender(csv)
        assertEquals(DocumentType.CSV, doc.documentType)
        assertTrue("<th>Città</th>" in html, html)
        assertTrue("<td>Rossi; Mario</td>" in html, html)
    }

    @Test
    fun plainTextInLatin1IsReadable() {
        val txt = File(tmp, "nota.txt").apply { writeBytes("perché sì".toByteArray(Charsets.ISO_8859_1)) }
        val (doc, html) = openAndRender(txt)
        assertEquals(DocumentType.TEXT, doc.documentType)
        assertTrue("perché sì" in html, html)
    }

    @Test
    fun rtfKeepsTextAndAccents() {
        // Le barre si raddoppiano: e' RTF letterale dentro una stringa Kotlin.
        val html = RtfRenderer.render("{\\rtf1\\ansi{\\fonttbl{\\f0 Arial;}}\\f0 Ciao \\b mondo\\b0  \\'e0 te\\par Seconda \\u8364? riga}")
        assertTrue("Ciao <b>mondo</b> à te" in html, html)
        assertTrue("Seconda € riga" in html, html)
        assertFalse("Arial" in html)
    }

    @Test
    fun legacyOfficeIsDocumentButNotRendered() {
        val doc = File(tmp, "vecchio.doc").apply {
            writeBytes(byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte()) + ByteArray(600))
        }
        val opened = DocumentFiles.open(doc.absolutePath, cache.absolutePath, doc.name)
        assertEquals(DocumentType.LEGACY_OFFICE, opened.documentType)
        val e = assertFailsWith<ArchiveException> { DocumentFiles.render(doc.absolutePath, cache.absolutePath, doc.name, DocumentType.LEGACY_OFFICE) }
        assertEquals(ArchiveFailure.UNSUPPORTED, e.failure)
    }

    @Test
    fun cp1252TableIsComplete() {
        val all = ByteArray(256) { it.toByte() }
        assertEquals(256, decodeSingleByte(all, cp1252 = true).length)
        assertEquals("€", decodeSingleByte(byteArrayOf(0x80.toByte()), cp1252 = true))
    }

    @Test
    fun aRealZipIsStillAnArchive() {
        val plain = zip("cartella.zip", "a.txt" to "a", "b.txt" to "b")
        assertEquals(DocumentPresentation.ARCHIVE, DocumentFiles.open(plain.absolutePath, cache.absolutePath, plain.name).presentation)
    }
}
