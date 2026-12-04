package it.mensa.shared.archive

/** Le funzioni di `mensa_archive_jni.c`. */
internal object NativeArchiveJni {
    /**
     * Si carica una volta sola, e se non c'e' (i test JVM sul computer non
     * hanno la `.so` Android) i RAR risultano non supportati invece di
     * chiudere l'app.
     */
    val loaded: Boolean by lazy {
        try {
            System.loadLibrary("mensaarchive")
            true
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic external fun open(path: String, error: Array<String?>): Long

    @JvmStatic external fun next(handle: Long, info: IntArray, size: LongArray): ByteArray?

    @JvmStatic external fun read(handle: Long, buffer: ByteArray, offset: Int, length: Int): Int

    @JvmStatic external fun error(handle: Long): String

    @JvmStatic external fun close(handle: Long)
}

internal actual val nativeArchiveAvailable: Boolean get() = NativeArchiveJni.loaded

internal actual class NativeArchive actual constructor(path: String) : AutoCloseable {
    private var handle: Long

    init {
        if (!NativeArchiveJni.loaded) throw ArchiveException(ArchiveFailure.UNSUPPORTED, "libreria nativa assente")
        val error = arrayOfNulls<String>(1)
        handle = NativeArchiveJni.open(path, error)
        if (handle == 0L) throw ArchiveException(nativeFailure(error[0]), error[0])
    }

    private val info = IntArray(2)
    private val size = LongArray(1)

    actual fun next(): NativeEntry? {
        val name = NativeArchiveJni.next(handle, info, size)
        if (name == null) {
            if (info[0] < 0) {
                val message = NativeArchiveJni.error(handle)
                throw ArchiveException(nativeFailure(message), message)
            }
            return null
        }
        return NativeEntry(
            name = name.decodeToString(),
            isFile = info[0] == 1,
            isDirectory = info[0] == 2,
            encrypted = info[1] != 0,
        )
    }

    actual fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val n = NativeArchiveJni.read(handle, buffer, offset, length)
        if (n < 0) {
            val message = NativeArchiveJni.error(handle)
            throw ArchiveException(nativeFailure(message), message)
        }
        return n
    }

    actual override fun close() {
        if (handle != 0L) {
            NativeArchiveJni.close(handle)
            handle = 0L
        }
    }
}
