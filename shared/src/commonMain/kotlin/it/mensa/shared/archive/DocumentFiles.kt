package it.mensa.shared.archive

import it.mensa.shared.archive.render.DocxRenderer
import it.mensa.shared.archive.render.EmailRenderer
import it.mensa.shared.archive.render.EpubRenderer
import it.mensa.shared.archive.render.HtmlPage
import it.mensa.shared.archive.render.MAX_IMAGE
import it.mensa.shared.archive.render.OdfRenderer
import it.mensa.shared.archive.render.PptxRenderer
import it.mensa.shared.archive.render.RtfRenderer
import it.mensa.shared.archive.render.TextRenderer
import it.mensa.shared.archive.render.XlsxRenderer
import it.mensa.shared.archive.render.decodeSingleByte
import it.mensa.shared.archive.render.decodeUtf8OrLatin
import it.mensa.shared.archive.render.decodeXmlBytes
import it.mensa.shared.archive.render.imageTag

/**
 * Come aprire un documento scaricato: e' qui la regola, le UI la mostrano.
 *
 * Il consiglio carica soprattutto PDF, ma non solo: l'ultimo verbale e'
 * arrivato come zip, e il visore che sapeva solo di PDF rispondeva
 * "Impossibile aprire il PDF". Ora:
 *
 *  - un PDF si mostra come PDF, un'immagine come immagine (riconosciuti dal
 *    contenuto, non dal nome);
 *  - un archivio (zip, rar, tar, tar.gz, gz) si estrae. Se dentro c'e' un PDF da
 *    mostrare (vedi [DocumentFiles.choosePdf]) si apre quello, avvisando che
 *    il documento e' un archivio e lasciando l'esplorazione a un bottone di
 *    distanza; altrimenti si apre subito l'esplorazione a cartelle;
 *  - tutto il resto si lascia alla piattaforma (anteprima o "apri con"), e il
 *    file si puo' sempre condividere per leggerlo altrove.
 */
enum class DocumentPresentation {
    /** Un PDF: [OpenedDocument.pdfPath] e' il file stesso. */
    PDF,

    /** Un'immagine (PNG, JPEG, GIF, WebP, HEIC): visore con zoom libero. */
    IMAGE,

    /** Un archivio con almeno un PDF: si mostra quello scelto, con "Esplora tutti i file". */
    ARCHIVE_WITH_PDF,

    /** Un archivio senza PDF: si apre direttamente l'esplorazione. */
    ARCHIVE,

    /**
     * Un documento da leggere: Office, OpenDocument, ePub, RTF, email, testo.
     * [OpenedDocument.documentType] dice quale; [DocumentFiles.render] lo
     * trasforma in una pagina HTML, oppure la piattaforma usa la sua anteprima
     * dove e' migliore ([DocumentFiles.prefersSystemPreview]).
     */
    DOCUMENT,

    /** Un formato che non leggiamo noi: "apri con" e condividi. */
    OTHER,
}

/** Che documento e', per [DocumentPresentation.DOCUMENT]. */
enum class DocumentType {
    WORD, SPREADSHEET, PRESENTATION, OPEN_DOCUMENT, EPUB, IWORK, LEGACY_OFFICE, RTF, EMAIL, HTML, TEXT, CSV,
}

/** Un documento trasformato in pagina HTML, con gli eventuali allegati (email). */
data class RenderedDocument(
    val htmlPath: String,
    /** Cartella degli allegati, se ce ne sono. */
    val attachmentsPath: String?,
    val attachmentCount: Int,
)

/** Il tipo di archivio, da dire all'utente ("archivio ZIP"). */
enum class ArchiveFormat(val label: String) { ZIP("ZIP"), TAR("TAR"), TAR_GZ("TAR.GZ"), GZIP("GZ"), RAR("RAR") }

data class OpenedDocument(
    val presentation: DocumentPresentation,
    /** Il file scaricato, quello da condividere: per un archivio e' l'archivio intero. */
    val sourcePath: String,
    /** Il PDF da mostrare, per [DocumentPresentation.PDF] e [DocumentPresentation.ARCHIVE_WITH_PDF]. */
    val pdfPath: String?,
    /** La cartella da cui parte l'esplorazione, per gli archivi. */
    val archiveRootPath: String?,
    /** Che archivio e', per gli archivi. */
    val archiveFormat: ArchiveFormat?,
    /** Quanti file (non cartelle) ci sono nell'archivio. */
    val archiveFileCount: Int,
    /** Voci dell'archivio che non si sono potute estrarre (cifrate, metodo ignoto, rovinate). */
    val skippedEntries: Int,
    /** Perche' sono state saltate, se tutte per lo stesso motivo; altrimenti `null`. */
    val skippedReason: ArchiveFailure?,
    /** Il tipo di documento, per [DocumentPresentation.DOCUMENT]. */
    val documentType: DocumentType? = null,
)

/** Limiti contro gli archivi esplosivi (un "zip bomb" da 40 KB che diventa 4 GB). */
data class ArchiveLimits(
    val maxEntries: Int = 10_000,
    val maxTotalBytes: Long = 1024L * 1024 * 1024,
) {
    companion object {
        /** Per Swift, che non vede i valori di default dei parametri. */
        val DEFAULT = ArchiveLimits()
    }
}

/** Il tipo di una voce nell'esplorazione: serve alle UI per l'icona. */
enum class ArchiveNodeKind { FOLDER, PDF, IMAGE, TEXT, WORD, SPREADSHEET, PRESENTATION, ARCHIVE, EMAIL, AUDIO, VIDEO, OTHER }

data class ArchiveNode(
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    /** Byte per i file, numero di elementi per le cartelle. */
    val size: Long,
    val kind: ArchiveNodeKind,
)

object DocumentFiles {
    private const val MAIN_PDF = "main.pdf"
    private const val ARCHIVES_DIR = "mensa-archives"
    private const val COMPLETE_MARKER = ".complete"

    /**
     * Decide come mostrare il file in [path], estraendolo se e' un archivio.
     *
     * L'estrazione va in `[cacheDir]/mensa-archives/<chiave>/` e si riusa
     * finche' il file non cambia: riaprire lo stesso documento non rifa' il
     * lavoro. Bloccante: va chiamata fuori dal thread della UI.
     *
     * [displayName] e' il nome con cui il file e' noto (serve al nome della
     * cartella radice e al gzip di un file singolo); se vuoto si usa quello sul disco.
     */
    @Throws(ArchiveException::class)
    fun open(
        path: String,
        cacheDir: String,
        displayName: String = "",
        limits: ArchiveLimits = ArchiveLimits(),
    ): OpenedDocument = guarded {
        val name = displayName.ifBlank { path.substringAfterLast('/') }
        when (val format = sniff(path, name)) {
            Sniffed.PDF -> single(DocumentPresentation.PDF, path, pdf = true)
            Sniffed.IMAGE -> single(DocumentPresentation.IMAGE, path, pdf = false)
            Sniffed.OTHER -> single(DocumentPresentation.OTHER, path, pdf = false)
            Sniffed.DOCUMENT -> single(DocumentPresentation.DOCUMENT, path, pdf = false)
                .copy(documentType = documentType(path, name))
            else -> {
                val extracted = extract(path, format, cacheDir, name, limits)
                val root = descendSingleFolder(extracted.root)
                val files = collectFiles(root)
                val chosen = choosePdf(files.filter { it.name.endsWith(".pdf", ignoreCase = true) }, name)
                OpenedDocument(
                    presentation = if (chosen != null) DocumentPresentation.ARCHIVE_WITH_PDF else DocumentPresentation.ARCHIVE,
                    sourcePath = path,
                    pdfPath = chosen?.path,
                    archiveRootPath = root,
                    archiveFormat = when {
                        format == Sniffed.ZIP -> ArchiveFormat.ZIP
                        format == Sniffed.TAR -> ArchiveFormat.TAR
                        format == Sniffed.RAR -> ArchiveFormat.RAR
                        extracted.wasTar -> ArchiveFormat.TAR_GZ
                        else -> ArchiveFormat.GZIP
                    },
                    archiveFileCount = files.size,
                    skippedEntries = extracted.skipped,
                    skippedReason = extracted.skippedReason,
                )
            }
        }
    }

    /**
     * Il contenuto di una cartella: prima le cartelle, poi i file, in ordine
     * alfabetico naturale ("Allegato 2" prima di "Allegato 10").
     */
    fun list(directoryPath: String): List<ArchiveNode> =
        LocalFs.list(directoryPath)
            .filterNot { it.startsWith(".") }
            .map { child ->
                val childPath = "$directoryPath/$child"
                val dir = LocalFs.isDirectory(childPath)
                ArchiveNode(
                    name = child,
                    path = childPath,
                    isDirectory = dir,
                    size = if (dir) LocalFs.list(childPath).count { !it.startsWith(".") }.toLong() else LocalFs.size(childPath),
                    kind = if (dir) ArchiveNodeKind.FOLDER else kindOf(child),
                )
            }
            .sortedWith(compareBy<ArchiveNode> { !it.isDirectory }.thenComparator { a, b -> naturalCompare(a.name, b.name) })

    /** Il tipo di un file dal nome, per l'icona. */
    fun kindOf(name: String): ArchiveNodeKind = when (name.substringAfterLast('.', "").lowercase()) {
        "pdf" -> ArchiveNodeKind.PDF
        "jpg", "jpeg", "png", "gif", "heic", "heif", "webp", "bmp", "tif", "tiff", "svg" -> ArchiveNodeKind.IMAGE
        "txt", "md", "csv", "rtf", "json", "xml", "html", "htm", "log" -> ArchiveNodeKind.TEXT
        "doc", "docx", "odt", "pages" -> ArchiveNodeKind.WORD
        "xls", "xlsx", "ods", "numbers" -> ArchiveNodeKind.SPREADSHEET
        "ppt", "pptx", "odp", "key" -> ArchiveNodeKind.PRESENTATION
        "zip", "tar", "gz", "tgz", "rar", "7z" -> ArchiveNodeKind.ARCHIVE
        "eml", "emlx", "msg", "mht", "mhtml" -> ArchiveNodeKind.EMAIL
        "mp3", "m4a", "wav", "aac", "ogg", "flac" -> ArchiveNodeKind.AUDIO
        "mp4", "mov", "m4v", "avi", "mkv", "webm" -> ArchiveNodeKind.VIDEO
        else -> ArchiveNodeKind.OTHER
    }

    /** Il tipo MIME, per "apri con" e per la condivisione su Android. */
    fun mimeTypeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "pdf" -> "application/pdf"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "heic", "heif" -> "image/heif"
        "txt", "log", "md" -> "text/plain"
        "csv" -> "text/csv"
        "html", "htm" -> "text/html"
        "rtf" -> "application/rtf"
        "doc" -> "application/msword"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xls" -> "application/vnd.ms-excel"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "ppt" -> "application/vnd.ms-powerpoint"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "odt" -> "application/vnd.oasis.opendocument.text"
        "ods" -> "application/vnd.oasis.opendocument.spreadsheet"
        "odp" -> "application/vnd.oasis.opendocument.presentation"
        "zip" -> "application/zip"
        "eml" -> "message/rfc822"
        "epub" -> "application/epub+zip"
        "gz", "tgz" -> "application/gzip"
        "tar" -> "application/x-tar"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "mp4", "m4v" -> "video/mp4"
        "mov" -> "video/quicktime"
        else -> "application/octet-stream"
    }

    // -----------------------------------------------------------------------

    internal enum class Sniffed { PDF, IMAGE, ZIP, TAR, GZIP, RAR, DOCUMENT, OTHER }

    private fun single(presentation: DocumentPresentation, path: String, pdf: Boolean) =
        OpenedDocument(presentation, path, if (pdf) path else null, null, null, 0, 0, null)

    /**
     * Dove l'anteprima di sistema rende meglio di noi: su iOS QuickLook
     * impagina Word, Excel, PowerPoint, iWork e RTF come le app originali, e
     * legge anche i vecchi `.doc`/`.xls`/`.ppt` binari. Le UI che ce l'hanno la
     * usano per questi; il resto (email, OpenDocument, ePub, testo) passa da
     * [render].
     */
    /**
     * Se la pagina di [render] e' una ricostruzione con un'impaginazione
     * originale da tradire (Word, email, ePub…), e quindi va detto. Testo e
     * CSV no: non hanno impaginazione, si vedono come sono.
     */
    fun isApproximateRendering(type: DocumentType): Boolean = when (type) {
        DocumentType.TEXT, DocumentType.CSV -> false
        else -> true
    }

    fun prefersSystemPreview(type: DocumentType): Boolean = when (type) {
        DocumentType.WORD, DocumentType.SPREADSHEET, DocumentType.PRESENTATION,
        DocumentType.IWORK, DocumentType.LEGACY_OFFICE, DocumentType.RTF -> true
        else -> false
    }

    /**
     * Il formato dai primi byte. Il nome conta solo come ultima risorsa: un
     * file caricato come ".pdf" puo' essere uno zip, e viceversa.
     */
    internal fun sniff(path: String, name: String): Sniffed {
        val head = LocalFileReader(path).use { reader ->
            val length = minOf(reader.size, 1024L).toInt()
            if (length == 0) return Sniffed.OTHER
            reader.readFully(0, length)
        }
        fun at(i: Int) = if (i < head.size) head[i].toInt() and 0xFF else -1
        // La specifica PDF ammette l'intestazione ovunque nei primi 1024 byte.
        if (head.decodeAscii(0, head.size).contains("%PDF-")) return Sniffed.PDF
        if (at(0) == 0x50 && at(1) == 0x4B && (at(2) == 3 || at(2) == 5 || at(2) == 7)) {
            // Word, Excel, PowerPoint, OpenDocument, ePub e iWork sono zip:
            // trattati da archivio si entrava a vedere gli XML interni.
            return if (zipDocumentType(path, name) != null) Sniffed.DOCUMENT else Sniffed.ZIP
        }
        if (at(0) == 0x1F && at(1) == 0x8B) return Sniffed.GZIP
        if (RarFormat.looksLikeRar(head)) return Sniffed.RAR
        if (TarFormat.looksLikeTar(head)) return Sniffed.TAR
        if (looksLikeImage(head)) return Sniffed.IMAGE
        // Zip con qualcosa davanti (autoestraenti): lo riconosce solo la coda.
        if (name.lowercase().endsWith(".zip")) return Sniffed.ZIP
        if (head.startsWith(OLE_MAGIC)) return Sniffed.DOCUMENT
        if (head.decodeAscii(0, 5) == "{\\rtf") return Sniffed.DOCUMENT
        if (looksLikeText(head)) return Sniffed.DOCUMENT
        return Sniffed.OTHER
    }

    /** L'intestazione dei file "Compound File" di Office 97-2003 (`.doc`, `.xls`, `.ppt`, `.msg`). */
    private val OLE_MAGIC = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte())

    private fun ByteArray.startsWith(prefix: ByteArray) = size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }

    /** Testo: niente byte nulli nei primi KB e quasi tutto stampabile. */
    private fun looksLikeText(head: ByteArray): Boolean {
        if (head.isEmpty()) return false
        if (head.size >= 2 && ((head[0] == 0xFE.toByte() && head[1] == 0xFF.toByte()) || (head[0] == 0xFF.toByte() && head[1] == 0xFE.toByte()))) return true
        if (head.any { it.toInt() == 0 }) return false
        val control = head.count { val v = it.toInt() and 0xFF; v < 0x20 && v != 9 && v != 10 && v != 13 && v != 12 && v != 27 }
        return control * 50 < head.size
    }

    /** Il tipo di un file che si e' gia' visto essere un documento. */
    internal fun documentType(path: String, name: String): DocumentType {
        val head = LocalFileReader(path).use { it.readFully(0, minOf(it.size, 4096L).toInt()) }
        if (head.size >= 4 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte()) {
            zipDocumentType(path, name)?.let { return it }
        }
        if (head.startsWith(OLE_MAGIC)) return DocumentType.LEGACY_OFFICE
        if (head.decodeAscii(0, 5) == "{\\rtf") return DocumentType.RTF
        val ext = name.substringAfterLast('.', "").lowercase()
        val text = decodeUtf8OrLatin(head)
        val start = text.trimStart().take(200).lowercase()
        return when {
            ext in setOf("eml", "mht", "mhtml", "emlx") || looksLikeEmail(text) -> DocumentType.EMAIL
            ext in setOf("html", "htm", "xhtml") || start.startsWith("<!doctype html") || start.startsWith("<html") -> DocumentType.HTML
            ext in setOf("csv", "tsv") -> DocumentType.CSV
            else -> DocumentType.TEXT
        }
    }

    /** Le intestazioni tipiche di un messaggio salvato, in apertura del file. */
    private fun looksLikeEmail(text: String): Boolean {
        val header = text.substringBefore("\n\n").substringBefore("\r\n\r\n")
        val lines = header.lines().map { it.substringBefore(':').trim().lowercase() }.toSet()
        val known = setOf("from", "to", "subject", "date", "message-id", "mime-version", "received", "return-path", "delivered-to", "content-type")
        return lines.count { it in known } >= 3
    }

    /** Se uno zip e' in realta' un documento: guarda le voci che i formati dichiarano. */
    private fun zipDocumentType(path: String, name: String): DocumentType? = try {
        LocalFileReader(path).use { reader ->
            val zip = ZipFormat.index(reader)
            val ext = name.substringAfterLast('.', "").lowercase()
            when {
                zip.has("[Content_Types].xml") && zip.has("word/document.xml") -> DocumentType.WORD
                zip.has("[Content_Types].xml") && zip.has("xl/workbook.xml") -> DocumentType.SPREADSHEET
                zip.has("[Content_Types].xml") && zip.has("ppt/presentation.xml") -> DocumentType.PRESENTATION
                zip.has("mimetype") -> {
                    val mime = zip.bytes("mimetype", 256)?.decodeToString()?.trim().orEmpty()
                    when {
                        mime.startsWith("application/vnd.oasis.opendocument") -> DocumentType.OPEN_DOCUMENT
                        mime == "application/epub+zip" -> DocumentType.EPUB
                        else -> null
                    }
                }
                ext in setOf("pages", "numbers", "key") && (zip.has("Index/Document.iwa") || zip.has("index.xml") || zip.has("preview.jpg")) -> DocumentType.IWORK
                else -> null
            }
        }
    } catch (_: Exception) {
        null
    }

    // -----------------------------------------------------------------------
    // Lettura in HTML

    private const val RENDER_DIR = "mensa-render"
    private const val MAX_TEXT_BYTES = 40 * 1024 * 1024

    /**
     * Trasforma il documento in [path] in una pagina HTML, una volta sola per
     * versione del file: la pagina sta in `[cacheDir]/mensa-render/<chiave>/`,
     * con gli allegati (per le email) in una cartella accanto. Bloccante.
     *
     * Lancia [ArchiveException] con [ArchiveFailure.UNSUPPORTED] per i tipi
     * che non sappiamo leggere noi (i vecchi `.doc` binari): la UI ripiega su
     * "apri con" e condividi.
     */
    @Throws(ArchiveException::class)
    fun render(path: String, cacheDir: String, displayName: String, type: DocumentType): RenderedDocument = guarded {
        val workDir = "$cacheDir/$RENDER_DIR/${cacheKey(path)}"
        val htmlPath = "$workDir/documento.html"
        val attachmentsDir = "$workDir/Allegati"
        val marker = "$workDir/$COMPLETE_MARKER"
        if (LocalFs.exists(marker) && LocalFs.exists(htmlPath)) {
            val count = if (LocalFs.isDirectory(attachmentsDir)) LocalFs.list(attachmentsDir).count { !it.startsWith(".") } else 0
            return@guarded RenderedDocument(htmlPath, attachmentsDir.takeIf { count > 0 }, count)
        }
        LocalFs.deleteRecursively(workDir)
        LocalFs.mkdirs(workDir)
        val title = displayName.ifBlank { path.substringAfterLast('/') }
        var attachments = 0
        val html = when (type) {
            DocumentType.WORD, DocumentType.SPREADSHEET, DocumentType.PRESENTATION,
            DocumentType.OPEN_DOCUMENT, DocumentType.EPUB, DocumentType.IWORK -> LocalFileReader(path).use { reader ->
                val zip = ZipFormat.index(reader)
                val body = when (type) {
                    DocumentType.WORD -> DocxRenderer(zip).render()
                    DocumentType.SPREADSHEET -> XlsxRenderer(zip).render()
                    DocumentType.PRESENTATION -> PptxRenderer(zip).render()
                    DocumentType.OPEN_DOCUMENT -> OdfRenderer(zip).render()
                    DocumentType.EPUB -> EpubRenderer(zip).render()
                    else -> iworkPreview(zip)
                }
                HtmlPage.build(title, body.ifBlank { "<p class=\"note\">Il documento non contiene testo da mostrare.</p>" })
            }
            DocumentType.LEGACY_OFFICE -> throw ArchiveException(ArchiveFailure.UNSUPPORTED, "Office 97-2003")
            DocumentType.RTF -> HtmlPage.build(title, RtfRenderer.render(decodeSingleByte(readAll(path), cp1252 = true)))
            DocumentType.EMAIL -> {
                val mail = EmailRenderer.render(readAll(path))
                if (mail.attachments.isNotEmpty()) {
                    LocalFs.mkdirs(attachmentsDir)
                    val used = HashSet<String>()
                    for (attachment in mail.attachments) {
                        val name = uniqueName(safeSegment(attachment.name).ifEmpty { "allegato" }, used)
                        LocalFileWriter("$attachmentsDir/$name").use { it.write(attachment.bytes, 0, attachment.bytes.size) }
                    }
                    attachments = mail.attachments.size
                }
                mail.html
            }
            DocumentType.HTML -> {
                val text = decodeUtf8OrLatin(readAll(path))
                val styles = Regex("(?is)<style[^>]*>.*?</style>").findAll(text).joinToString("") { it.value }
                val body = (Regex("(?is)<body[^>]*>(.*)</body>").find(text)?.groupValues?.get(1) ?: text)
                    .replace(Regex("(?is)<script[^>]*>.*?</script>"), "")
                HtmlPage.build(title, body, styles)
            }
            DocumentType.CSV -> HtmlPage.build(title, TextRenderer.csv(decodeUtf8OrLatin(readAll(path))))
            DocumentType.TEXT -> HtmlPage.build(title, TextRenderer.plain(decodeText(readAll(path))))
        }
        val bytes = html.encodeToByteArray()
        LocalFileWriter(htmlPath).use { it.write(bytes, 0, bytes.size) }
        LocalFileWriter(marker).use { }
        RenderedDocument(htmlPath, attachmentsDir.takeIf { attachments > 0 }, attachments)
    }

    private fun readAll(path: String): ByteArray = LocalFileReader(path).use { reader ->
        if (reader.size > MAX_TEXT_BYTES) throw ArchiveException(ArchiveFailure.TOO_LARGE, "documento troppo grande")
        reader.readFully(0, reader.size.toInt())
    }

    private fun decodeText(bytes: ByteArray): String =
        if (bytes.size >= 2 && (bytes[0] == 0xFE.toByte() || bytes[0] == 0xFF.toByte())) decodeXmlBytes(bytes) else decodeUtf8OrLatin(bytes)

    /** Pages, Numbers e Keynote non sono leggibili fuori da Apple: si mostra l'anteprima che il file porta con se'. */
    private fun iworkPreview(zip: ZipIndex): String {
        val preview = listOf("preview.jpg", "QuickLook/Thumbnail.jpg", "preview-web.jpg").firstOrNull { zip.has(it) }
            ?: throw ArchiveException(ArchiveFailure.UNSUPPORTED, "iWork senza anteprima")
        return "<p>" + imageTag(zip.bytes(preview, MAX_IMAGE), preview) + "</p>" +
            "<p class=\"note\">E' l'anteprima della prima pagina. Il documento completo si apre con Pages, Numbers o Keynote.</p>"
    }

    private fun uniqueName(name: String, used: MutableSet<String>): String {
        var candidate = name
        var n = 2
        while (!used.add(candidate.lowercase())) {
            val dot = name.lastIndexOf('.')
            candidate = if (dot > 0) name.substring(0, dot) + " ($n)" + name.substring(dot) else "$name ($n)"
            n++
        }
        return candidate
    }

    private class Extracted(
        val root: String,
        val skipped: Int,
        val skippedReason: ArchiveFailure?,
        /** Per un gzip: se dentro c'era un tar. */
        val wasTar: Boolean,
    )

    private fun extract(
        path: String,
        format: Sniffed,
        cacheDir: String,
        displayName: String,
        limits: ArchiveLimits,
    ): Extracted {
        val rootName = safeSegment(stripArchiveExtension(displayName)).ifEmpty { "Archivio" }
        val workDir = "$cacheDir/$ARCHIVES_DIR/${cacheKey(path)}"
        val root = "$workDir/$rootName"
        val marker = "$workDir/$COMPLETE_MARKER"
        if (LocalFs.exists(marker) && LocalFs.isDirectory(root)) {
            return readMarker(marker, root)
        }

        LocalFs.deleteRecursively(workDir)
        if (!LocalFs.mkdirs(workDir)) throw ArchiveException(ArchiveFailure.CORRUPTED, "cartella di lavoro")
        val partial = "$workDir/.partial"
        LocalFs.mkdirs(partial)
        val sink = DiskSink(partial, limits)
        try {
            val wasTar = when (format) {
                Sniffed.ZIP -> LocalFileReader(path).use { ZipFormat.extract(it, sink, limits) }.let { false }
                Sniffed.TAR -> LocalFileReader(path).use { TarFormat.extract(it, sink) }.let { true }
                Sniffed.RAR -> RarFormat.extract(path, sink).let { false }
                Sniffed.GZIP -> extractGzip(path, workDir, displayName, sink)
                else -> false
            }
            if (sink.written == 0) {
                throw ArchiveException(sink.uniformSkipReason ?: ArchiveFailure.EMPTY, "nessun file estratto")
            }
            if (!LocalFs.rename(partial, root)) throw ArchiveException(ArchiveFailure.CORRUPTED, "rename")
            LocalFileWriter(marker).use { w ->
                val text = "${sink.skipped}:${sink.uniformSkipReason?.name.orEmpty()}:$wasTar".encodeToByteArray()
                w.write(text, 0, text.size)
            }
            return Extracted(root, sink.skipped, sink.uniformSkipReason, wasTar)
        } catch (e: Throwable) {
            LocalFs.deleteRecursively(workDir)
            throw e
        }
    }

    private fun readMarker(marker: String, root: String): Extracted {
        val text = runCatching {
            LocalFileReader(marker).use { it.readFully(0, it.size.toInt()).decodeToString() }
        }.getOrDefault("")
        val fields = text.split(':')
        val skipped = fields.getOrNull(0)?.toIntOrNull() ?: 0
        val reason = fields.getOrNull(1)?.takeIf { it.isNotEmpty() }
            ?.let { r -> ArchiveFailure.entries.firstOrNull { it.name == r } }
        return Extracted(root, skipped, reason, wasTar = fields.getOrNull(2) == "true")
    }

    /** gzip: un file solo, che se e' un tar si apre a sua volta. Torna `true` se era un tar. */
    private fun extractGzip(path: String, workDir: String, displayName: String, sink: DiskSink): Boolean {
        val inner = "$workDir/.gunzip"
        val result = LocalFileReader(path).use { reader ->
            LocalFileWriter(inner).use { writer ->
                var total = 0L
                GzipFormat.decompress(reader) { b, o, l ->
                    total += l
                    if (total > sink.limits.maxTotalBytes) throw ArchiveException(ArchiveFailure.TOO_LARGE, "gzip")
                    writer.write(b, o, l)
                }
            }
        }
        try {
            val isTar = LocalFileReader(inner).use { r ->
                TarFormat.looksLikeTar(r.readFully(0, minOf(r.size, 512L).toInt()))
            }
            if (isTar) {
                LocalFileReader(inner).use { TarFormat.extract(it, sink) }
            } else {
                val name = result.originalName?.substringAfterLast('/')?.substringAfterLast('\\')
                    ?.let(::safeSegment)?.takeIf { it.isNotEmpty() }
                    ?: safeSegment(displayName.removeSuffix(".gz").removeSuffix(".GZ")).ifEmpty { "file" }
                LocalFileReader(inner).use { r ->
                    sink.file(listOf(name)) { write ->
                        copyRange(r, 0, r.size, write)
                        true
                    }
                }
            }
            return isTar
        } finally {
            LocalFs.deleteRecursively(inner)
        }
    }

    /**
     * Uno zip che contiene una sola cartella (succede quasi sempre quando si
     * comprime una cartella intera) si apre direttamente dentro: altrimenti la
     * prima schermata sarebbe una lista con una voce sola da toccare.
     */
    private fun descendSingleFolder(root: String): String {
        var current = root
        repeat(8) {
            val children = LocalFs.list(current).filterNot { it.startsWith(".") }
            val only = children.singleOrNull() ?: return current
            val next = "$current/$only"
            if (!LocalFs.isDirectory(next)) return current
            current = next
        }
        return current
    }

    /** Un file dell'archivio, con quanto sta in profondita' rispetto alla radice. */
    internal class FoundFile(val name: String, val path: String, val depth: Int)

    /** Tutti i file sotto [root], cartella per cartella, nell'ordine della lista. */
    private fun collectFiles(root: String): List<FoundFile> {
        val out = ArrayList<FoundFile>()
        var level = listOf(root)
        var depth = 0
        while (level.isNotEmpty() && depth < 32) {
            val next = ArrayList<String>()
            for (dir in level) {
                for (node in list(dir)) {
                    if (node.isDirectory) next += node.path else out += FoundFile(node.name, node.path, depth)
                }
            }
            level = next
            depth++
        }
        return out
    }

    /**
     * Il PDF da mostrare quando si apre un archivio:
     *
     *  1. se ce n'e' uno solo, quello;
     *  2. se sono di piu', quello che si chiama `main.pdf` (il meno profondo);
     *  3. altrimenti quello con il nome piu' simile a quello dell'archivio —
     *     "Verbale CDN 12-11.zip" apre "verbale_cdn_12_11_firmato.pdf" e non
     *     "Allegato A.pdf". A parita' vince il meno profondo, poi l'ordine alfabetico.
     *
     * Nessun PDF: `null`, e si apre l'esplorazione.
     */
    internal fun choosePdf(pdfs: List<FoundFile>, archiveName: String): FoundFile? {
        if (pdfs.size <= 1) return pdfs.firstOrNull()
        pdfs.filter { it.name.equals(MAIN_PDF, ignoreCase = true) }.minByOrNull { it.depth }?.let { return it }
        val reference = archiveBaseName(archiveName)
        return pdfs.sortedWith(
            compareByDescending<FoundFile> { nameSimilarity(reference, it.name.substringBeforeLast('.')) }
                .thenBy { it.depth }
                .thenComparator { a, b -> naturalCompare(a.name, b.name) },
        ).first()
    }

    /**
     * Il nome dell'archivio senza estensione e senza il suffisso casuale che
     * PocketBase aggiunge ai file caricati (`verbale_k3j9x0a2bq.zip`): quei
     * dieci caratteri non c'entrano niente con il contenuto e sporcherebbero
     * il confronto.
     */
    private fun archiveBaseName(name: String): String =
        stripArchiveExtension(name).replace(POCKETBASE_SUFFIX, "")

    private val POCKETBASE_SUFFIX = Regex("_[a-z0-9]{10}$")

    /**
     * Quanto due nomi di file si somigliano, tra 0 e 1.
     *
     * Media di due misure, perche' ognuna da sola sbaglia: la distanza di
     * Levenshtein sui caratteri premia nomi quasi uguali ma non sa che
     * "verbale consiglio" e "consiglio verbale" sono la stessa cosa; le parole
     * in comune (Dice) lo sanno, ma non vedono "verbali" vicino a "verbale".
     * Prima si normalizza: minuscole, niente accenti, `_ - .` come spazi.
     */
    internal fun nameSimilarity(a: String, b: String): Double {
        val na = normalizeName(a)
        val nb = normalizeName(b)
        if (na.isEmpty() || nb.isEmpty()) return 0.0
        val lev = 1.0 - levenshtein(na, nb).toDouble() / maxOf(na.length, nb.length)
        val ta = na.split(' ').toSet()
        val tb = nb.split(' ').toSet()
        val dice = 2.0 * ta.intersect(tb).size / (ta.size + tb.size)
        return (lev + dice) / 2
    }

    private fun normalizeName(raw: String): String {
        val folded = buildString {
            for (c in raw.lowercase().take(200)) {
                append(
                    when (c) {
                        'à', 'á', 'â', 'ä', 'ã' -> 'a'
                        'è', 'é', 'ê', 'ë' -> 'e'
                        'ì', 'í', 'î', 'ï' -> 'i'
                        'ò', 'ó', 'ô', 'ö', 'õ' -> 'o'
                        'ù', 'ú', 'û', 'ü' -> 'u'
                        else -> if (c.isLetterOrDigit()) c else ' '
                    },
                )
            }
        }
        return folded.split(' ').filter { it.isNotEmpty() }.joinToString(" ")
    }

    private fun levenshtein(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }

    /** PNG, JPEG, GIF, WebP, BMP, HEIC/HEIF dai primi byte. */
    private fun looksLikeImage(head: ByteArray): Boolean {
        fun at(i: Int) = if (i < head.size) head[i].toInt() and 0xFF else -1
        if (at(0) == 0x89 && head.decodeAscii(1, 3) == "PNG") return true
        if (at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF) return true
        if (head.decodeAscii(0, 4) == "GIF8") return true
        if (head.decodeAscii(0, 4) == "RIFF" && head.decodeAscii(8, 4) == "WEBP") return true
        // BMP: "BM" e basta sarebbe l'inizio di parecchi file di testo; la
        // dimensione dell'intestazione DIB a 14 restringe ai BMP veri.
        if (head.decodeAscii(0, 2) == "BM" && at(14) in BMP_DIB_SIZES && at(15) == 0) return true
        if (head.decodeAscii(4, 4) == "ftyp" && head.decodeAscii(8, 4) in HEIF_BRANDS) return true
        return false
    }

    private val BMP_DIB_SIZES = setOf(12, 40, 52, 56, 108, 124)
    private val HEIF_BRANDS = setOf("heic", "heix", "heim", "heis", "hevc", "hevx", "mif1", "msf1")

    private fun stripArchiveExtension(name: String): String {
        val lower = name.lowercase()
        for (ext in listOf(".tar.gz", ".tgz", ".zip", ".tar", ".gz", ".rar")) {
            if (lower.endsWith(ext)) return name.dropLast(ext.length)
        }
        return name.substringBeforeLast('.')
    }

    private fun safeSegment(raw: String): String =
        raw.replace('/', '_').replace('\\', '_').replace("\u0000", "").trim().trimStart('.')

    /** FNV-1a a 64 bit su path, dimensione e data di modifica. */
    private fun cacheKey(path: String): String {
        var hash = -0x340d631b7bdddcdbL
        val input = "$path|${LocalFs.size(path)}|${LocalFs.lastModified(path)}".encodeToByteArray()
        for (b in input) {
            hash = hash xor (b.toLong() and 0xFF)
            hash *= 0x100000001b3L
        }
        return hash.toULong().toString(16)
    }

    private fun naturalCompare(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a[i]
            val cb = b[j]
            if (ca.isDigit() && cb.isDigit()) {
                val si = i
                val sj = j
                while (i < a.length && a[i].isDigit()) i++
                while (j < b.length && b[j].isDigit()) j++
                val na = a.substring(si, i).trimStart('0')
                val nb = b.substring(sj, j).trimStart('0')
                if (na.length != nb.length) return na.length - nb.length
                val c = na.compareTo(nb)
                if (c != 0) return c
            } else {
                val c = ca.lowercaseChar().compareTo(cb.lowercaseChar())
                if (c != 0) return c
                i++
                j++
            }
        }
        return (a.length - i) - (b.length - j)
    }

    /**
     * Su iOS un'eccezione che non e' dichiarata in `@Throws` chiude l'app.
     * Qui tutto cio' che non e' gia' un [ArchiveException] lo diventa.
     */
    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: ArchiveException) {
        throw e
    } catch (e: Exception) {
        throw ArchiveException(ArchiveFailure.CORRUPTED, e.message)
    }
}

/** Scrive le voci sotto [root], contando e facendo rispettare i limiti. */
private class DiskSink(private val root: String, val limits: ArchiveLimits) : ArchiveSink {
    var written = 0
        private set
    var skipped = 0
        private set
    private var entries = 0
    private var totalBytes = 0L
    private val reasons = HashSet<ArchiveFailure>()

    val uniformSkipReason: ArchiveFailure? get() = reasons.singleOrNull()

    override fun directory(segments: List<String>) {
        countEntry()
        LocalFs.mkdirs(root + "/" + segments.joinToString("/"))
    }

    override fun file(segments: List<String>, write: ((ByteArray, Int, Int) -> Unit) -> Boolean) {
        countEntry()
        val parent = root + segments.dropLast(1).joinToString("") { "/$it" }
        if (!LocalFs.mkdirs(parent)) return skipped(ArchiveFailure.CORRUPTED)
        val target = "$parent/${segments.last()}"
        // Una voce che e' gia' una cartella (archivio incoerente): si salta.
        if (LocalFs.isDirectory(target)) return skipped(ArchiveFailure.CORRUPTED)
        val ok = try {
            LocalFileWriter(target).use { writer ->
                write { b, o, l ->
                    totalBytes += l
                    if (totalBytes > limits.maxTotalBytes) {
                        throw ArchiveException(ArchiveFailure.TOO_LARGE, "oltre ${limits.maxTotalBytes} byte")
                    }
                    writer.write(b, o, l)
                }
            }
        } catch (e: ArchiveException) {
            if (e.failure == ArchiveFailure.TOO_LARGE) throw e
            false
        }
        if (ok) {
            written++
        } else {
            LocalFs.deleteRecursively(target)
            skipped(ArchiveFailure.CORRUPTED)
        }
    }

    override fun skipped(reason: ArchiveFailure) {
        skipped++
        reasons += reason
    }

    private fun countEntry() {
        entries++
        if (entries > limits.maxEntries) throw ArchiveException(ArchiveFailure.TOO_LARGE, "oltre ${limits.maxEntries} voci")
    }
}
