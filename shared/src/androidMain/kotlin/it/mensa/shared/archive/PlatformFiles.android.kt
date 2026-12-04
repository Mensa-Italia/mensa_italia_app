package it.mensa.shared.archive

import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.zip.Inflater

internal actual class LocalFileReader actual constructor(path: String) : AutoCloseable {
    private val file = RandomAccessFile(path, "r")

    actual val size: Long = file.length()

    actual fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (position >= size) return 0
        file.seek(position)
        return file.read(buffer, offset, length).coerceAtLeast(0)
    }

    actual override fun close() = file.close()
}

internal actual class LocalFileWriter actual constructor(path: String) : AutoCloseable {
    private val out = FileOutputStream(path)

    actual fun write(buffer: ByteArray, offset: Int, length: Int) = out.write(buffer, offset, length)

    actual override fun close() = out.close()
}

internal actual object LocalFs {
    actual fun exists(path: String): Boolean = File(path).exists()
    actual fun isDirectory(path: String): Boolean = File(path).isDirectory
    actual fun mkdirs(path: String): Boolean = File(path).let { it.isDirectory || it.mkdirs() }
    actual fun list(path: String): List<String> = File(path).list()?.toList().orEmpty()
    actual fun size(path: String): Long = File(path).length()
    actual fun lastModified(path: String): Long = File(path).lastModified()
    actual fun deleteRecursively(path: String) {
        File(path).deleteRecursively()
    }
    actual fun rename(from: String, to: String): Boolean = File(from).renameTo(File(to))
}

internal actual class RawInflater actual constructor() : AutoCloseable {
    private val inflater = Inflater(true)

    actual fun setInput(buffer: ByteArray, offset: Int, length: Int) = inflater.setInput(buffer, offset, length)

    actual fun inflate(buffer: ByteArray, offset: Int, length: Int): Int =
        try {
            inflater.inflate(buffer, offset, length)
        } catch (e: java.util.zip.DataFormatException) {
            throw ArchiveException(ArchiveFailure.CORRUPTED, e.message)
        }

    actual fun needsInput(): Boolean = inflater.needsInput()
    actual fun finished(): Boolean = inflater.finished()
    actual fun remaining(): Int = inflater.remaining
    actual override fun close() = inflater.end()
}
