@file:OptIn(ExperimentalForeignApi::class)

package it.mensa.shared.archive

import it.mensa.shared.archive.cinterop.MENSA_ENTRY_DIRECTORY
import it.mensa.shared.archive.cinterop.MENSA_ENTRY_FILE
import cnames.structs.mensa_archive
import it.mensa.shared.archive.cinterop.mensa_archive_close
import it.mensa.shared.archive.cinterop.mensa_archive_error
import it.mensa.shared.archive.cinterop.mensa_archive_next
import it.mensa.shared.archive.cinterop.mensa_archive_open
import it.mensa.shared.archive.cinterop.mensa_archive_read
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.set
import kotlinx.cinterop.value
import platform.Foundation.NSString
import platform.Foundation.create
import platform.Foundation.precomposedStringWithCanonicalMapping

internal actual val nativeArchiveAvailable: Boolean = true

/** `mensa_archive.h` (libarchive) attraverso cinterop, linkata staticamente in `Shared.framework`. */
internal actual class NativeArchive actual constructor(path: String) : AutoCloseable {
    private var handle: CPointer<mensa_archive>? = memScoped {
        val error = allocArray<ByteVar>(512)
        error[0] = 0
        mensa_archive_open(path, error, 512u)
            ?: throw ArchiveException(nativeFailure(error.toKString()), error.toKString())
    }

    actual fun next(): NativeEntry? = memScoped {
        val active = handle ?: return null
        val name = alloc<CPointerVar<ByteVar>>()
        val type = alloc<IntVar>()
        val size = alloc<LongVar>()
        val encrypted = alloc<IntVar>()
        when (mensa_archive_next(active, name.ptr, type.ptr, size.ptr, encrypted.ptr)) {
            1 -> NativeEntry(
                // libarchive su Apple scrive i nomi scomposti (NFD, "a" + accento
                // a parte), come voleva HFS+. Si ricompongono: altrimenti
                // "citta'" dentro l'archivio non sarebbe uguale a quella
                // scritta da noi, e la somiglianza dei nomi sbaglierebbe.
                name = NSString.create(string = name.value?.toKString().orEmpty()).precomposedStringWithCanonicalMapping,
                isFile = type.value == MENSA_ENTRY_FILE.toInt(),
                isDirectory = type.value == MENSA_ENTRY_DIRECTORY.toInt(),
                encrypted = encrypted.value != 0,
            )
            0 -> null
            else -> {
                val message = mensa_archive_error(active)?.toKString()
                throw ArchiveException(nativeFailure(message), message)
            }
        }
    }

    actual fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val active = handle ?: return 0
        if (length <= 0) return 0
        val n = buffer.usePinned { pinned -> mensa_archive_read(active, pinned.addressOf(offset), length.convert()) }
        if (n < 0) {
            val message = mensa_archive_error(active)?.toKString()
            throw ArchiveException(nativeFailure(message), message)
        }
        return n.toInt()
    }

    actual override fun close() {
        handle?.let { mensa_archive_close(it) }
        handle = null
    }
}
