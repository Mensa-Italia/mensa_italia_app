@file:OptIn(ExperimentalForeignApi::class)

package it.mensa.shared.archive

import kotlinx.cinterop.BooleanVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.rawValue
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.create
import platform.Foundation.precomposedStringWithCanonicalMapping
import platform.posix.FILE
import platform.posix.SEEK_END
import platform.posix.SEEK_SET
import platform.posix.fclose
import platform.posix.fopen
import platform.posix.fread
import platform.posix.fseeko
import platform.posix.ftello
import platform.posix.fwrite
import platform.posix.memcpy
import platform.posix.stat
import platform.zlib.Z_BUF_ERROR
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2_
import platform.zlib.z_stream
import platform.zlib.zlibVersion

internal actual class LocalFileReader actual constructor(path: String) : AutoCloseable {
    private val fp: CPointer<FILE> =
        fopen(path, "rb") ?: throw ArchiveException(ArchiveFailure.CORRUPTED, "apertura in lettura")

    actual val size: Long = run {
        fseeko(fp, 0, SEEK_END)
        ftello(fp)
    }

    actual fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (length <= 0 || position >= size) return 0
        if (fseeko(fp, position, SEEK_SET) != 0) return 0
        return buffer.usePinned { pinned ->
            fread(pinned.addressOf(offset), 1u, length.convert(), fp).toInt()
        }
    }

    actual override fun close() {
        fclose(fp)
    }
}

internal actual class LocalFileWriter actual constructor(path: String) : AutoCloseable {
    private val fp: CPointer<FILE> =
        fopen(path, "wb") ?: throw ArchiveException(ArchiveFailure.CORRUPTED, "apertura in scrittura")

    actual fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        val written = buffer.usePinned { pinned ->
            fwrite(pinned.addressOf(offset), 1u, length.convert(), fp).toInt()
        }
        // Disco pieno: meglio fermarsi che lasciare un file a meta' che sembra buono.
        if (written != length) throw ArchiveException(ArchiveFailure.TOO_LARGE, "scrittura incompleta")
    }

    actual override fun close() {
        fclose(fp)
    }
}

internal actual object LocalFs {
    private val fm get() = NSFileManager.defaultManager

    actual fun exists(path: String): Boolean = fm.fileExistsAtPath(path)

    actual fun isDirectory(path: String): Boolean = memScoped {
        val dir = alloc<BooleanVar>()
        fm.fileExistsAtPath(path, dir.ptr) && dir.value
    }

    actual fun mkdirs(path: String): Boolean =
        isDirectory(path) || fm.createDirectoryAtPath(path, withIntermediateDirectories = true, attributes = null, error = null)

    /**
     * I nomi si ricompongono (NFC). `NSFileManager` crea le cartelle passando
     * da `fileSystemRepresentation`, che scompone gli accenti (NFD, eredita'
     * di HFS+), mentre i file aperti con POSIX restano come sono: senza questo
     * una cartella "Citta'" e un file "Citta'" avrebbero nomi diversi a
     * seconda di chi li ha creati. APFS li trova comunque in entrambe le forme.
     */
    actual fun list(path: String): List<String> =
        fm.contentsOfDirectoryAtPath(path, null)?.filterIsInstance<String>().orEmpty()
            .map { NSString.create(string = it).precomposedStringWithCanonicalMapping }

    actual fun size(path: String): Long = memScoped {
        val st = alloc<stat>()
        if (stat(path, st.ptr) != 0) 0L else st.st_size.toLong()
    }

    actual fun lastModified(path: String): Long = memScoped {
        val st = alloc<stat>()
        if (stat(path, st.ptr) != 0) 0L else st.st_mtimespec.tv_sec.toLong() * 1000 + st.st_mtimespec.tv_nsec.toLong() / 1_000_000
    }

    actual fun deleteRecursively(path: String) {
        if (fm.fileExistsAtPath(path)) fm.removeItemAtPath(path, null)
    }

    actual fun rename(from: String, to: String): Boolean = fm.moveItemAtPath(from, toPath = to, error = null)
}

/**
 * La zlib di sistema in modalita' "raw" (window bits negativi): niente
 * intestazione zlib, come dentro zip e gzip.
 *
 * Lo stato di zlib e il buffer d'ingresso vivono sull'heap nativo, perche'
 * zlib tiene il puntatore all'input tra una chiamata e l'altra: un `ByteArray`
 * Kotlin si puo' fissare solo per la durata di un blocco.
 */
internal actual class RawInflater actual constructor() : AutoCloseable {
    private val stream = nativeHeap.alloc<z_stream>()
    private var input: CPointer<UByteVar>? = null
    private var inputCapacity = 0
    private var done = false
    private var closed = false

    init {
        stream.next_in = null
        stream.avail_in = 0u
        stream.next_out = null
        stream.avail_out = 0u
        stream.zalloc = null
        stream.zfree = null
        stream.opaque = null
        val rc = inflateInit2_(stream.ptr, -15, zlibVersion()?.toKString(), sizeOf<z_stream>().toInt())
        if (rc != Z_OK) {
            nativeHeap.free(stream.rawPtr)
            throw ArchiveException(ArchiveFailure.CORRUPTED, "zlib init $rc")
        }
    }

    actual fun setInput(buffer: ByteArray, offset: Int, length: Int) {
        if (length > inputCapacity) {
            input?.let { nativeHeap.free(it.rawValue) }
            input = nativeHeap.allocArray<UByteVar>(length)
            inputCapacity = length
        }
        val target = input ?: return
        if (length > 0) {
            buffer.usePinned { pinned -> memcpy(target, pinned.addressOf(offset), length.convert()) }
        }
        stream.next_in = target
        stream.avail_in = length.convert()
    }

    actual fun inflate(buffer: ByteArray, offset: Int, length: Int): Int {
        if (done || length <= 0) return 0
        return buffer.usePinned { pinned ->
            stream.next_out = pinned.addressOf(offset).reinterpret()
            stream.avail_out = length.convert()
            val rc = platform.zlib.inflate(stream.ptr, Z_NO_FLUSH)
            val produced = length - stream.avail_out.toInt()
            stream.next_out = null
            stream.avail_out = 0u
            when (rc) {
                Z_STREAM_END -> done = true
                Z_OK, Z_BUF_ERROR -> Unit
                else -> throw ArchiveException(ArchiveFailure.CORRUPTED, "zlib $rc")
            }
            produced
        }
    }

    actual fun needsInput(): Boolean = !done && stream.avail_in == 0u

    actual fun finished(): Boolean = done

    actual fun remaining(): Int = stream.avail_in.toInt()

    actual override fun close() {
        if (closed) return
        closed = true
        inflateEnd(stream.ptr)
        input?.let { nativeHeap.free(it.rawValue) }
        nativeHeap.free(stream.rawPtr)
    }
}
