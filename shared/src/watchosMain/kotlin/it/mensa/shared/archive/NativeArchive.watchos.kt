package it.mensa.shared.archive

/** Sull'orologio i documenti non si aprono: niente libarchive. */
internal actual val nativeArchiveAvailable: Boolean = false

internal actual class NativeArchive actual constructor(path: String) : AutoCloseable {
    init {
        throw ArchiveException(ArchiveFailure.UNSUPPORTED, "rar non disponibile su watchOS")
    }

    actual fun next(): NativeEntry? = null

    actual fun read(buffer: ByteArray, offset: Int, length: Int): Int = 0

    actual override fun close() = Unit
}
