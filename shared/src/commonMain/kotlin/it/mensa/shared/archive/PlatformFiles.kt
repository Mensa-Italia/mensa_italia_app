package it.mensa.shared.archive

/**
 * Le poche primitive di piattaforma che servono a leggere gli archivi.
 *
 * Tutta la logica — riconoscere il formato, leggere zip, tar e gzip, scegliere
 * cosa mostrare — sta in `commonMain`. Qui c'e' solo cio' che Kotlin comune non
 * sa fare da solo: aprire un file, scriverne uno, decomprimere DEFLATE.
 * Su Android sono `java.io` e `java.util.zip.Inflater`, su iOS POSIX,
 * `NSFileManager` e la zlib di sistema.
 *
 * Tutte bloccanti: chi le usa sta gia' fuori dal thread della UI.
 */

/** Un file aperto in sola lettura, con accesso a posizione arbitraria. */
internal expect class LocalFileReader(path: String) : AutoCloseable {
    val size: Long

    /**
     * Legge fino a [length] byte a partire da [position] dentro [buffer]
     * (da [offset]). Torna quanti ne ha letti, 0 a fine file.
     */
    fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int

    override fun close()
}

/** Un file nuovo (o troncato) aperto in scrittura. */
internal expect class LocalFileWriter(path: String) : AutoCloseable {
    fun write(buffer: ByteArray, offset: Int, length: Int)

    override fun close()
}

/** Operazioni sul file system, con i path come stringhe separate da `/`. */
internal expect object LocalFs {
    fun exists(path: String): Boolean
    fun isDirectory(path: String): Boolean

    /** Crea la cartella e le mancanti sopra di lei. `true` se alla fine c'e'. */
    fun mkdirs(path: String): Boolean

    /** I nomi (non i path) di cio' che sta nella cartella; vuota se non e' una cartella. */
    fun list(path: String): List<String>
    fun size(path: String): Long

    /** Un numero che cambia quando il file cambia: serve solo a invalidare la cache. */
    fun lastModified(path: String): Long

    /** Cancella file o cartella con tutto il contenuto. */
    fun deleteRecursively(path: String)
    fun rename(from: String, to: String): Boolean
}

/**
 * DEFLATE "nudo" (RFC 1951, senza intestazioni zlib): quello di zip e gzip.
 * Stessa forma di `java.util.zip.Inflater(nowrap = true)`.
 */
internal expect class RawInflater() : AutoCloseable {
    /** Dati compressi da consumare. Va chiamato solo quando [needsInput]. */
    fun setInput(buffer: ByteArray, offset: Int, length: Int)

    /** Decomprime in [buffer]; torna i byte scritti, anche 0. */
    fun inflate(buffer: ByteArray, offset: Int, length: Int): Int
    fun needsInput(): Boolean
    fun finished(): Boolean

    /** I byte di input passati con [setInput] e non ancora consumati. */
    fun remaining(): Int

    override fun close()
}

/** Una voce di un archivio letto dalla libreria nativa. */
internal class NativeEntry(val name: String, val isFile: Boolean, val isDirectory: Boolean, val encrypted: Boolean)

/**
 * Un archivio RAR (v4 e v5) letto con libarchive, voce per voce.
 *
 * Il RAR e' un formato chiuso e il suo decompressore e' troppo complesso per
 * riscriverlo in Kotlin come zip, tar e gzip: qui si passa dal C. Su Android
 * via JNI, su iOS via cinterop; su watchOS non c'e' e [nativeArchiveAvailable]
 * e' `false`. Il costruttore lancia [ArchiveException] se l'archivio non si apre.
 */
internal expect class NativeArchive(path: String) : AutoCloseable {
    /** La voce successiva, o `null` a fine archivio. Lancia su archivio rovinato. */
    fun next(): NativeEntry?

    /** Byte della voce corrente in [buffer]; 0 a fine voce. Lancia su dati rovinati. */
    fun read(buffer: ByteArray, offset: Int, length: Int): Int

    override fun close()
}

/** Se [NativeArchive] c'e' su questa piattaforma (e, su Android, se la libreria si carica). */
internal expect val nativeArchiveAvailable: Boolean

/** Il motivo di un errore di libarchive, dal suo messaggio. */
internal fun nativeFailure(message: String?): ArchiveFailure {
    val m = message.orEmpty().lowercase()
    return when {
        "encrypt" in m || "password" in m || "passphrase" in m -> ArchiveFailure.ENCRYPTED
        "unsupported" in m || "not supported" in m -> ArchiveFailure.UNSUPPORTED
        else -> ArchiveFailure.CORRUPTED
    }
}
