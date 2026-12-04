package it.mensa.shared.archive

/** CRC-32 (IEEE 802.3), quello di zip e gzip. */
internal class Crc32 {
    private var crc = 0xFFFFFFFFL.toInt()

    fun update(buffer: ByteArray, offset: Int, length: Int) {
        var c = crc
        for (i in offset until offset + length) {
            c = TABLE[(c xor buffer[i].toInt()) and 0xFF] xor (c ushr 8)
        }
        crc = c
    }

    /** Il valore a 32 bit senza segno. */
    val value: Long get() = (crc.inv().toLong()) and 0xFFFFFFFFL

    private companion object {
        val TABLE = IntArray(256) { n ->
            var c = n
            repeat(8) { c = if (c and 1 != 0) (0xEDB88320L.toInt() xor (c ushr 1)) else (c ushr 1) }
            c
        }
    }
}

/** Little-endian, come tutto in zip e gzip. */
internal fun ByteArray.u16(at: Int): Int = (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8)

internal fun ByteArray.u32(at: Int): Long =
    (u16(at).toLong()) or (u16(at + 2).toLong() shl 16)

internal fun ByteArray.u64(at: Int): Long = u32(at) or (u32(at + 4) shl 32)

/** Legge esattamente [length] byte o lancia: un archivio troncato non e' un caso da tollerare a meta'. */
internal fun LocalFileReader.readFully(position: Long, length: Int): ByteArray {
    val out = ByteArray(length)
    var done = 0
    while (done < length) {
        val n = read(position + done, out, done, length - done)
        if (n <= 0) throw ArchiveException(ArchiveFailure.CORRUPTED, "fine file inattesa a ${position + done}")
        done += n
    }
    return out
}

/**
 * I nomi dei file negli zip fatti con Esplora risorse di Windows.
 *
 * Lo zip dice "UTF-8" con un bit apposito; senza quel bit la specifica vuole
 * la code page 437 del DOS, ed e' quello che Windows scrive davvero: un
 * "Verbale_consiglio_città.pdf" arriva con `à` codificata come 0x85.
 * Letto come UTF-8 sarebbe un carattere di sostituzione.
 */
internal object Cp437 {
    private const val HIGH =
        "ÇüéâäàåçêëèïîìÄÅÉæÆôöòûùÿÖÜ¢£¥₧ƒáíóúñÑªº¿⌐¬½¼¡«»░▒▓│┤╡╢╖╕╣║╗╝╜╛┐" +
            "└┴┬├─┼╞╟╚╔╩╦╠═╬╧╨╤╥╙╘╒╓╫╪┘┌█▄▌▐▀αßΓπΣσµτΦΘΩδ∞φε∩≡±≥≤⌠⌡÷≈°∙·√ⁿ²■ "

    fun decode(bytes: ByteArray): String = buildString(bytes.size) {
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            append(if (v < 0x80) v.toChar() else HIGH[v - 0x80])
        }
    }
}

/**
 * Il nome di una voce d'archivio.
 *
 * Senza il bit UTF-8 si prova comunque UTF-8 in modo stretto prima della 437:
 * l'Archivio di macOS e parecchi programmi su Linux scrivono UTF-8 senza
 * dichiararlo, e una sequenza UTF-8 valida con caratteri accentati per caso in
 * CP437 e' praticamente impossibile.
 */
internal fun decodeEntryName(bytes: ByteArray, declaredUtf8: Boolean): String {
    if (declaredUtf8) return bytes.decodeToString()
    if (bytes.all { it >= 0 }) return bytes.decodeToString()
    return try {
        bytes.decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        Cp437.decode(bytes)
    }
}
