package it.mensa.shared.archive

import it.mensa.shared.archive.render.decodeXmlBytes

/** Perche' un archivio non si e' potuto aprire. Le UI lo traducono in una frase. */
enum class ArchiveFailure {
    /** Protetto da password: non lo leggiamo, ma si puo' condividere. */
    ENCRYPTED,

    /** Compresso con un metodo che non sappiamo leggere (LZMA, bzip2, Deflate64…). */
    UNSUPPORTED,

    /** Troncato o rovinato. */
    CORRUPTED,

    /** Oltre i limiti di dimensione o di numero di file. */
    TOO_LARGE,

    /** Dentro non c'e' niente di leggibile. */
    EMPTY,
}

class ArchiveException(val failure: ArchiveFailure, message: String? = null) :
    Exception(message ?: failure.name)

/** Una voce da scrivere su disco, con il path gia' ripulito. */
internal interface ArchiveSink {
    /** Una cartella; i path sono relativi alla radice, separati da `/`. */
    fun directory(segments: List<String>)

    /**
     * Un file. [write] riceve una funzione che scrive i byte e la chiama finche'
     * ce ne sono; torna `false` se la voce va scartata (dati rovinati).
     */
    fun file(segments: List<String>, write: ((ByteArray, Int, Int) -> Unit) -> Boolean)

    /** Una voce che non sappiamo leggere: si salta e si conta. */
    fun skipped(reason: ArchiveFailure)
}

private const val CHUNK = 64 * 1024

/**
 * Decomprime DEFLATE dal file, tra [start] e [start] + [compressedSize]
 * (o fino a fine file se la lunghezza non e' nota), passando i byte a [out].
 * Torna la posizione del primo byte compresso non consumato.
 */
internal fun inflateRange(
    reader: LocalFileReader,
    start: Long,
    compressedSize: Long?,
    out: (ByteArray, Int, Int) -> Unit,
): Long {
    val end = compressedSize?.let { start + it } ?: reader.size
    val input = ByteArray(CHUNK)
    val output = ByteArray(CHUNK)
    var position = start
    RawInflater().use { inflater ->
        while (!inflater.finished()) {
            if (inflater.needsInput()) {
                val want = minOf(CHUNK.toLong(), end - position).toInt()
                if (want <= 0) throw ArchiveException(ArchiveFailure.CORRUPTED, "deflate troncato")
                val n = reader.read(position, input, 0, want)
                if (n <= 0) throw ArchiveException(ArchiveFailure.CORRUPTED, "deflate troncato")
                position += n
                inflater.setInput(input, 0, n)
            }
            val produced = inflater.inflate(output, 0, output.size)
            if (produced > 0) {
                out(output, 0, produced)
            } else if (!inflater.finished() && !inflater.needsInput()) {
                // Ne' output ne' richiesta di input: lo stream e' rotto, e
                // ripetere darebbe lo stesso risultato all'infinito.
                throw ArchiveException(ArchiveFailure.CORRUPTED, "deflate bloccato")
            }
        }
        return position - inflater.remaining()
    }
}

/** Copia [length] byte non compressi da [start]. */
internal fun copyRange(reader: LocalFileReader, start: Long, length: Long, out: (ByteArray, Int, Int) -> Unit) {
    val buffer = ByteArray(CHUNK)
    var done = 0L
    while (done < length) {
        val want = minOf(CHUNK.toLong(), length - done).toInt()
        val n = reader.read(start + done, buffer, 0, want)
        if (n <= 0) throw ArchiveException(ArchiveFailure.CORRUPTED, "voce troncata")
        out(buffer, 0, n)
        done += n
    }
}

// ---------------------------------------------------------------------------
// ZIP
// ---------------------------------------------------------------------------

private const val SIG_LOCAL = 0x04034b50L
private const val SIG_CENTRAL = 0x02014b50L
private const val SIG_EOCD = 0x06054b50L
private const val SIG_ZIP64_LOCATOR = 0x07064b50L
private const val SIG_ZIP64_EOCD = 0x06064b50L
private const val MAX_EOCD_SEARCH = 22 + 0xFFFF

internal class CentralEntry(
    val name: String,
    val flags: Int,
    val method: Int,
    val crc: Long,
    val compressedSize: Long,
    val size: Long,
    val localHeaderOffset: Long,
)

/**
 * Legge uno zip dalla directory centrale, non scorrendo le intestazioni locali.
 *
 * La directory centrale e' l'unica fonte affidabile di dimensioni e offset:
 * chi scrive in streaming (molti programmi, e i telefoni) lascia a zero le
 * dimensioni nell'intestazione locale e le mette in un descrittore dopo i dati.
 * Gestisce zip64 e gli zip con qualcosa davanti (autoestraenti).
 */
internal object ZipFormat {
    /** L'indice di uno zip, per leggerne singole voci senza estrarlo. */
    fun index(reader: LocalFileReader): ZipIndex =
        ZipIndex(reader, readCentralDirectory(reader, ArchiveLimits(maxEntries = 100_000)))

    /** I byte di una voce, o `null` se e' cifrata, di un metodo ignoto o piu' grande di [maxBytes]. */
    internal fun readEntry(reader: LocalFileReader, entry: CentralEntry, maxBytes: Int): ByteArray? {
        if (entry.flags and 1 != 0 || (entry.method != 0 && entry.method != 8)) return null
        if (entry.size > maxBytes) return null
        val dataStart = localDataStart(reader, entry.localHeaderOffset) ?: return null
        val out = ByteArrayBuilder(entry.size.toInt())
        val collect: (ByteArray, Int, Int) -> Unit = { b, o, l ->
            if (out.size + l > maxBytes) throw ArchiveException(ArchiveFailure.TOO_LARGE, entry.name)
            out.append(b, o, l)
        }
        if (entry.method == 0) copyRange(reader, dataStart, entry.compressedSize, collect)
        else inflateRange(reader, dataStart, entry.compressedSize, collect)
        return out.toByteArray()
    }

    fun extract(reader: LocalFileReader, sink: ArchiveSink, limits: ArchiveLimits) {
        val entries = readCentralDirectory(reader, limits)
        for (entry in entries) {
            val segments = sanitizePath(entry.name) ?: continue
            if (entry.name.endsWith('/') || entry.name.endsWith('\\')) {
                sink.directory(segments)
                continue
            }
            if (entry.flags and 1 != 0) {
                sink.skipped(ArchiveFailure.ENCRYPTED)
                continue
            }
            if (entry.method != 0 && entry.method != 8) {
                sink.skipped(ArchiveFailure.UNSUPPORTED)
                continue
            }
            val dataStart = localDataStart(reader, entry.localHeaderOffset)
            if (dataStart == null) {
                sink.skipped(ArchiveFailure.CORRUPTED)
                continue
            }
            sink.file(segments) { write ->
                val crc = Crc32()
                var written = 0L
                val counting: (ByteArray, Int, Int) -> Unit = { b, o, l ->
                    crc.update(b, o, l)
                    written += l
                    write(b, o, l)
                }
                if (entry.method == 0) {
                    copyRange(reader, dataStart, entry.compressedSize, counting)
                } else {
                    inflateRange(reader, dataStart, entry.compressedSize, counting)
                }
                written == entry.size && crc.value == entry.crc
            }
        }
    }

    private fun localDataStart(reader: LocalFileReader, offset: Long): Long? {
        if (offset < 0 || offset + 30 > reader.size) return null
        val header = reader.readFully(offset, 30)
        if (header.u32(0) != SIG_LOCAL) return null
        return offset + 30 + header.u16(26) + header.u16(28)
    }

    private fun readCentralDirectory(reader: LocalFileReader, limits: ArchiveLimits): List<CentralEntry> {
        val size = reader.size
        if (size < 22) throw ArchiveException(ArchiveFailure.CORRUPTED, "zip troppo corto")
        val tailLength = minOf(size, MAX_EOCD_SEARCH.toLong()).toInt()
        val tailStart = size - tailLength
        val tail = reader.readFully(tailStart, tailLength)
        var eocd = -1
        for (i in tailLength - 22 downTo 0) {
            if (tail.u32(i) == SIG_EOCD) {
                eocd = i
                break
            }
        }
        if (eocd < 0) throw ArchiveException(ArchiveFailure.CORRUPTED, "fine della directory centrale assente")
        val eocdPosition = tailStart + eocd

        var count = tail.u16(eocd + 10).toLong()
        var cdSize = tail.u32(eocd + 12)
        var cdOffset = tail.u32(eocd + 16)
        var cdEnd = eocdPosition

        if (count == 0xFFFFL || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) {
            val locator = eocdPosition - 20
            if (locator >= 0) {
                val loc = reader.readFully(locator, 20)
                if (loc.u32(0) == SIG_ZIP64_LOCATOR) {
                    val z64Position = loc.u64(8)
                    val z64 = reader.readFully(z64Position, 56)
                    if (z64.u32(0) != SIG_ZIP64_EOCD) {
                        throw ArchiveException(ArchiveFailure.CORRUPTED, "zip64 incoerente")
                    }
                    count = z64.u64(32)
                    cdSize = z64.u64(40)
                    cdOffset = z64.u64(48)
                    cdEnd = z64Position
                }
            }
        }

        // Se davanti allo zip c'e' altro (un eseguibile autoestraente) gli
        // offset dichiarati sono spostati di tanto quanto e' lungo il prefisso.
        val shift = (cdEnd - cdSize - cdOffset).coerceAtLeast(0)
        if (count > limits.maxEntries) throw ArchiveException(ArchiveFailure.TOO_LARGE, "$count voci")
        if (cdSize > 64L * 1024 * 1024 || cdOffset + shift + cdSize > size) {
            throw ArchiveException(ArchiveFailure.CORRUPTED, "directory centrale fuori dal file")
        }
        val cd = reader.readFully(cdOffset + shift, cdSize.toInt())

        val entries = ArrayList<CentralEntry>(count.toInt())
        var p = 0
        while (p + 46 <= cd.size && cd.u32(p) == SIG_CENTRAL) {
            val flags = cd.u16(p + 8)
            val method = cd.u16(p + 10)
            val crc = cd.u32(p + 16)
            var compressed = cd.u32(p + 20)
            var uncompressed = cd.u32(p + 24)
            val nameLength = cd.u16(p + 28)
            val extraLength = cd.u16(p + 30)
            val commentLength = cd.u16(p + 32)
            var localOffset = cd.u32(p + 42)
            val nameStart = p + 46
            val extraStart = nameStart + nameLength
            if (extraStart + extraLength + commentLength > cd.size) break
            var name = decodeEntryName(cd.copyOfRange(nameStart, extraStart), flags and (1 shl 11) != 0)

            var e = extraStart
            while (e + 4 <= extraStart + extraLength) {
                val id = cd.u16(e)
                val len = cd.u16(e + 2)
                val body = e + 4
                if (body + len > extraStart + extraLength) break
                when (id) {
                    // zip64: ci sono solo i campi che nella directory valgono 0xFFFFFFFF,
                    // in quest'ordine.
                    0x0001 -> {
                        var f = body
                        if (uncompressed == 0xFFFFFFFFL && f + 8 <= body + len) { uncompressed = cd.u64(f); f += 8 }
                        if (compressed == 0xFFFFFFFFL && f + 8 <= body + len) { compressed = cd.u64(f); f += 8 }
                        if (localOffset == 0xFFFFFFFFL && f + 8 <= body + len) { localOffset = cd.u64(f) }
                    }
                    // Info-ZIP Unicode Path: il nome in UTF-8 accanto a quello in 437.
                    // Lo aggiungono 7-Zip e WinRAR, ed e' quello giusto.
                    0x7075 -> if (len > 5 && cd[body].toInt() == 1) {
                        name = cd.copyOfRange(body + 5, body + len).decodeToString()
                    }
                }
                e = body + len
            }

            entries += CentralEntry(name, flags, method, crc, compressed, uncompressed, localOffset + shift)
            p = extraStart + extraLength + commentLength
        }
        if (entries.isEmpty() && count > 0) {
            throw ArchiveException(ArchiveFailure.CORRUPTED, "directory centrale illeggibile")
        }
        return entries
    }
}

/** Le voci di uno zip per nome; i nomi sono quelli dell'archivio, con `/`. */
internal class ZipIndex(private val reader: LocalFileReader, entries: List<CentralEntry>) {
    private val byName = entries.associateBy { it.name }
    private val byLowerName = entries.associateBy { it.name.lowercase() }

    val names: Set<String> get() = byName.keys

    fun has(name: String): Boolean = find(name) != null

    /** I byte della voce [name] (anche con maiuscole diverse), o `null`. */
    fun bytes(name: String, maxBytes: Int = 64 * 1024 * 1024): ByteArray? =
        find(name)?.let { ZipFormat.readEntry(reader, it, maxBytes) }

    /** La voce come testo UTF-8 (o UTF-16 con BOM), o `null`. */
    fun text(name: String): String? = bytes(name)?.let(::decodeXmlBytes)

    private fun find(name: String): CentralEntry? =
        byName[name.removePrefix("/")] ?: byLowerName[name.removePrefix("/").lowercase()]
}

/** Un `ByteArray` che cresce: quello di Kotlin comune non c'e'. */
internal class ByteArrayBuilder(initial: Int) {
    private var data = ByteArray(initial.coerceIn(16, 8 * 1024 * 1024))
    var size = 0
        private set

    fun append(b: ByteArray, o: Int, l: Int) {
        if (size + l > data.size) data = data.copyOf(maxOf(data.size * 2, size + l))
        b.copyInto(data, size, o, o + l)
        size += l
    }

    fun toByteArray(): ByteArray = data.copyOf(size)
}

// ---------------------------------------------------------------------------
// TAR
// ---------------------------------------------------------------------------

/**
 * tar ustar, con i nomi lunghi GNU (`L`) e POSIX pax (`x` con `path=`).
 * Collegamenti e file speciali si saltano: non c'e' niente da leggere.
 */
internal object TarFormat {
    private const val BLOCK = 512

    fun looksLikeTar(head: ByteArray): Boolean =
        head.size >= 262 && head.decodeAscii(257, 5) == "ustar"

    fun extract(reader: LocalFileReader, sink: ArchiveSink) {
        var position = 0L
        var longName: String? = null
        var paxPath: String? = null
        while (position + BLOCK <= reader.size) {
            val header = reader.readFully(position, BLOCK)
            if (header.all { it.toInt() == 0 }) break
            position += BLOCK

            val size = parseSize(header)
            if (size < 0) throw ArchiveException(ArchiveFailure.CORRUPTED, "dimensione tar illeggibile")
            val dataStart = position
            position += (size + BLOCK - 1) / BLOCK * BLOCK

            val type = header[156].toInt().toChar()
            when (type) {
                'L' -> {
                    longName = reader.readFully(dataStart, size.toInt().coerceAtMost(64 * 1024))
                        .decodeToString().trimEnd('\u0000')
                    continue
                }
                'x' -> {
                    paxPath = parsePaxPath(reader.readFully(dataStart, size.toInt().coerceAtMost(64 * 1024)))
                    continue
                }
                'g' -> continue
            }

            val name = paxPath ?: longName ?: headerName(header)
            longName = null
            paxPath = null
            val segments = sanitizePath(name) ?: continue
            when (type) {
                '5' -> sink.directory(segments)
                '0', '\u0000', '7' -> sink.file(segments) { write ->
                    copyRange(reader, dataStart, size, write)
                    true
                }
                else -> Unit
            }
        }
    }

    private fun headerName(header: ByteArray): String {
        val name = header.decodeCString(0, 100)
        val prefix = if (header.decodeAscii(257, 5) == "ustar") header.decodeCString(345, 155) else ""
        return if (prefix.isEmpty()) name else "$prefix/$name"
    }

    /** Ottale, oppure binario big-endian se il primo byte ha il bit alto (GNU, file oltre 8 GB). */
    private fun parseSize(header: ByteArray): Long {
        if (header[124].toInt() and 0x80 != 0) {
            var v = 0L
            for (i in 125 until 136) v = (v shl 8) or (header[i].toLong() and 0xFF)
            return v
        }
        val text = header.decodeAscii(124, 12).trim { it == ' ' || it == '\u0000' }
        if (text.isEmpty()) return 0
        return text.toLongOrNull(8) ?: -1
    }

    /** Record pax: "<lunghezza> <chiave>=<valore>\n". */
    private fun parsePaxPath(data: ByteArray): String? {
        val text = data.decodeToString()
        var i = 0
        while (i < text.length) {
            val space = text.indexOf(' ', i)
            if (space < 0) break
            val length = text.substring(i, space).toIntOrNull() ?: break
            if (length <= 0) break
            val record = text.substring(space + 1, minOf(text.length, i + length)).trimEnd('\n')
            if (record.startsWith("path=")) return record.removePrefix("path=")
            i += length
        }
        return null
    }

    private fun ByteArray.decodeCString(start: Int, length: Int): String {
        var end = start
        while (end < start + length && this[end].toInt() != 0) end++
        return decodeEntryName(copyOfRange(start, end), declaredUtf8 = false)
    }
}

internal fun ByteArray.decodeAscii(start: Int, length: Int): String =
    if (start + length > size) "" else CharArray(length) { (this[start + it].toInt() and 0xFF).toChar() }.concatToString()

// ---------------------------------------------------------------------------
// GZIP
// ---------------------------------------------------------------------------

/** Un gzip (anche a piu' membri, come lo scrive `pigz`) decompresso in un file unico. */
internal object GzipFormat {
    class Result(val originalName: String?)

    fun decompress(reader: LocalFileReader, out: (ByteArray, Int, Int) -> Unit): Result {
        var position = 0L
        var name: String? = null
        var first = true
        while (position + 18 <= reader.size) {
            val head = reader.readFully(position, 10)
            if (head[0].toInt() and 0xFF != 0x1F || head[1].toInt() and 0xFF != 0x8B) {
                if (first) throw ArchiveException(ArchiveFailure.CORRUPTED, "non e' un gzip")
                break
            }
            if (head[2].toInt() != 8) throw ArchiveException(ArchiveFailure.UNSUPPORTED, "gzip non deflate")
            val flags = head[3].toInt()
            position += 10
            if (flags and 0x04 != 0) position += 2 + reader.readFully(position, 2).u16(0)
            if (flags and 0x08 != 0) {
                val (value, next) = readZeroTerminated(reader, position)
                if (first) name = value
                position = next
            }
            if (flags and 0x10 != 0) position = readZeroTerminated(reader, position).second
            if (flags and 0x02 != 0) position += 2

            val crc = Crc32()
            var written = 0L
            position = inflateRange(reader, position, null) { b, o, l ->
                crc.update(b, o, l)
                written += l
                out(b, o, l)
            }
            val trailer = reader.readFully(position, 8)
            if (trailer.u32(0) != crc.value || trailer.u32(4) != (written and 0xFFFFFFFFL)) {
                throw ArchiveException(ArchiveFailure.CORRUPTED, "crc gzip")
            }
            position += 8
            first = false
        }
        return Result(name)
    }

    private fun readZeroTerminated(reader: LocalFileReader, start: Long): Pair<String, Long> {
        val bytes = ArrayList<Byte>()
        var p = start
        val one = ByteArray(1)
        while (true) {
            if (reader.read(p, one, 0, 1) <= 0) throw ArchiveException(ArchiveFailure.CORRUPTED, "gzip troncato")
            p++
            if (one[0].toInt() == 0) break
            if (bytes.size < 1024) bytes += one[0]
        }
        // Lo standard vuole ISO-8859-1; chi scrive UTF-8 non lo dichiara.
        return decodeEntryName(bytes.toByteArray(), declaredUtf8 = false) to p
    }
}

// ---------------------------------------------------------------------------
// RAR
// ---------------------------------------------------------------------------

/** RAR4 e RAR5, attraverso [NativeArchive]; la pulizia dei percorsi resta qui. */
internal object RarFormat {
    private val RAR4 = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x00)
    private val RAR5 = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)

    fun looksLikeRar(head: ByteArray): Boolean = head.startsWith(RAR5) || head.startsWith(RAR4)

    fun extract(path: String, sink: ArchiveSink) {
        if (!nativeArchiveAvailable) throw ArchiveException(ArchiveFailure.UNSUPPORTED, "rar non disponibile")
        NativeArchive(path).use { archive ->
            while (true) {
                val entry = archive.next() ?: break
                val segments = sanitizePath(entry.name) ?: continue
                when {
                    entry.isDirectory -> sink.directory(segments)
                    !entry.isFile -> Unit
                    entry.encrypted -> sink.skipped(ArchiveFailure.ENCRYPTED)
                    else -> sink.file(segments) { write ->
                        val buffer = ByteArray(CHUNK)
                        while (true) {
                            val n = archive.read(buffer, 0, buffer.size)
                            if (n <= 0) break
                            write(buffer, 0, n)
                        }
                        true
                    }
                }
            }
        }
    }

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
}

// ---------------------------------------------------------------------------
// Path
// ---------------------------------------------------------------------------

private val JUNK_NAMES = setOf(".DS_Store", "Thumbs.db", "desktop.ini")

/**
 * Il path di una voce, ridotto a segmenti sicuri; `null` se la voce va saltata.
 *
 * E' la difesa dallo "zip slip": un `../../shared_prefs/x.xml` dentro un
 * archivio, scritto pari pari, finirebbe fuori dalla cartella di estrazione e
 * sovrascriverebbe file dell'app. Qui `..` fa scartare la voce, i path
 * assoluti e le lettere di unita' perdono la radice.
 *
 * Si scartano anche gli scarti dei sistemi operativi: `__MACOSX` e i `._`
 * dell'Archivio di macOS, `.DS_Store`, `Thumbs.db`.
 */
internal fun sanitizePath(raw: String): List<String>? {
    val segments = raw.replace('\\', '/')
        .split('/')
        .map { it.replace("\u0000", "") }
        .filter { it.isNotEmpty() && it != "." }
        .toMutableList()
    if (segments.isNotEmpty() && segments[0].length == 2 && segments[0][1] == ':') segments.removeAt(0)
    if (segments.isEmpty()) return null
    if (segments.any { it == ".." }) return null
    if (segments.any { it == "__MACOSX" }) return null
    val last = segments.last()
    if (last in JUNK_NAMES || last.startsWith("._")) return null
    return segments
}
