package it.mensa.app.features.documents

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.ext.SdkExtensions
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import it.mensa.shared.api.isMensaHost
import it.mensa.shared.archive.ArchiveException
import it.mensa.shared.archive.ArchiveFailure
import it.mensa.shared.archive.ArchiveNode
import it.mensa.shared.archive.DocumentFiles
import it.mensa.shared.archive.DocumentPresentation
import it.mensa.shared.archive.DocumentType
import it.mensa.shared.archive.OpenedDocument
import it.mensa.shared.auth.AuthHolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

/** Le proporzioni di una pagina, in punti PDF: bastano a dare l'altezza alla lista. */
data class PdfPageSize(val width: Int, val height: Int) {
    // Guardia su entrambi i lati: con width a zero il rapporto sarebbe 0f, e
    // `pageWidth / 0f` da' Dp.Infinity, che arrotondata in pixel diventa
    // Int.MAX_VALUE e fa saltare la creazione dei Constraints — la schermata
    // crasherebbe invece di mostrare l'errore.
    val aspectRatio: Float get() =
        if (width <= 0 || height <= 0) 1f else width.toFloat() / height.toFloat()
}

/** Perche' il documento non si vede: la UI ne fa una frase. */
enum class DocumentError { DOWNLOAD, PDF, ENCRYPTED, UNSUPPORTED, CORRUPTED, TOO_LARGE, EMPTY }

/** Quello che serve a dire "stai guardando un file dentro un archivio". */
data class ArchiveSummary(val root: String, val format: String, val fileCount: Int, val shownName: String)

sealed class DocumentViewerState {
    object Loading : DocumentViewerState()

    /**
     * Un PDF pronto. [archive] c'e' quando il PDF e' quello scelto dentro un
     * archivio: serve all'avviso in fondo e al bottone "Esplora tutti i file".
     */
    data class Pdf(val pages: List<PdfPageSize>, val archive: ArchiveSummary?) : DocumentViewerState()

    /** Un'immagine, con zoom libero. */
    data class Image(val path: String) : DocumentViewerState()

    /**
     * Un documento (Word, Excel, email, testo…) gia' trasformato in pagina da
     * `shared`; per le email [attachmentsPath] e' la cartella degli allegati.
     */
    data class Html(
        val htmlPath: String,
        val attachmentsPath: String?,
        val attachmentCount: Int,
        /** Se la pagina ricostruisce un'impaginazione (Word, email…): si avvisa. */
        val approximate: Boolean,
    ) : DocumentViewerState()

    /** Un archivio senza PDF: si esplora subito. */
    data class Folder(val rootPath: String, val nodes: List<ArchiveNode>, val skipped: Int) : DocumentViewerState()

    /** Un formato che non leggiamo: si apre con un'altra app o si condivide. */
    data class Other(val path: String) : DocumentViewerState()
    data class Error(val error: DocumentError, val detail: String?) : DocumentViewerState()
}

/**
 * Apre un documento — PDF, archivio o altro — e ne disegna le pagine su richiesta.
 *
 * La decisione su *come* mostrarlo (PDF, `main.pdf` di un archivio,
 * esplorazione, "apri con") e' in `shared` ([DocumentFiles.open]); qui c'e'
 * lo scaricamento autenticato e il disegno delle pagine con [PdfRenderer].
 *
 * [url] e' l'indirizzo del backend, oppure `local:<percorso in Base64>`
 * (vedi [DocumentsRoutes.localFile]) quando si apre un file estratto da un archivio.
 *
 * Prima qui si rasterizzavano *tutte* le pagine a 2x in `ARGB_8888` e si
 * tenevano in una `List<Bitmap>` viva quanto lo schermo. Una pagina A4 a 2x
 * sono 1190x1684 px, cioe' circa 8 MB: un verbale di consiglio da trenta
 * pagine ne chiedeva oltre duecento, piu' di quanto l'heap di parecchi
 * telefoni conceda, e finiva in `OutOfMemoryError` prima ancora di mostrare
 * la prima riga.
 *
 * Adesso il renderer resta aperto e disegna la singola pagina quando la lista
 * la chiede, alla larghezza che serve davvero a schermo; una cache LRU a
 * budget di byte tiene le ultime. [PdfRenderer] non e' thread-safe e apre una
 * pagina per volta, quindi ogni disegno passa da [renderMutex].
 */
/** Se `PdfRenderer` sa cercare nel testo su questo telefono. */
val pdfSearchSupported: Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM ||
        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13)

class DocumentViewerViewModel(private val url: String) : ViewModel() {

    private val _state = MutableStateFlow<DocumentViewerState>(DocumentViewerState.Loading)
    val state: StateFlow<DocumentViewerState> = _state.asStateFlow()

    /**
     * Il file da condividere, appena e' su disco: anche quando poi non si
     * riesce ad aprirlo, ed e' proprio il caso in cui serve di piu' —
     * lo si manda a un computer e lo si apre li'.
     */
    private val _shareFile = MutableStateFlow<File?>(null)
    val shareFile: StateFlow<File?> = _shareFile.asStateFlow()

    // Scritti su Dispatchers.IO e letti dal thread della UI: servono volatili.
    @Volatile
    private var renderer: PdfRenderer? = null

    @Volatile
    private var descriptor: ParcelFileDescriptor? = null

    @Volatile
    private var loading = false

    private val renderMutex = Mutex()

    /**
     * Un ottavo dell'heap concesso al processo, tra 16 e 96 MB.
     *
     * E' la stessa logica delle cache immagini: abbastanza per tenere le
     * pagine attorno a quella che si sta leggendo, poco abbastanza da non
     * competere con il resto dell'app.
     */
    private val cache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 8).coerceIn(16L * 1024 * 1024, 96L * 1024 * 1024).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun load(context: Context) {
        if (renderer != null || loading || _state.value !is DocumentViewerState.Loading) return
        loading = true
        val appContext = context.applicationContext
        viewModelScope.launch {
            try {
                _state.value = withContext(Dispatchers.IO) { resolve(appContext) }
            } finally {
                loading = false
            }
        }
    }

    private fun resolve(context: Context): DocumentViewerState {
        val file = try {
            localFile(context) ?: downloadAndCache(context, url)
        } catch (e: Exception) {
            return DocumentViewerState.Error(DocumentError.DOWNLOAD, e.message)
        }
        _shareFile.value = file

        val opened = try {
            DocumentFiles.open(file.absolutePath, context.cacheDir.absolutePath, file.name)
        } catch (e: ArchiveException) {
            return DocumentViewerState.Error(e.failure.toDocumentError(), e.message)
        }

        val pdf = opened.pdfPath
        return when (opened.presentation) {
            DocumentPresentation.PDF -> try {
                DocumentViewerState.Pdf(openRenderer(File(pdf!!)), archive = null)
            } catch (e: Exception) {
                DocumentViewerState.Error(DocumentError.PDF, e.message)
            }
            DocumentPresentation.IMAGE -> DocumentViewerState.Image(file.absolutePath)
            DocumentPresentation.ARCHIVE_WITH_PDF -> try {
                val summary = ArchiveSummary(
                    root = opened.archiveRootPath!!,
                    format = opened.archiveFormat?.label ?: "ZIP",
                    fileCount = opened.archiveFileCount,
                    shownName = File(pdf!!).name,
                )
                DocumentViewerState.Pdf(openRenderer(File(pdf)), summary)
            } catch (_: Exception) {
                // Un PDF che non si apre non deve nascondere il resto:
                // si ripiega sull'esplorazione.
                folder(opened)
            }
            DocumentPresentation.ARCHIVE -> folder(opened)
            DocumentPresentation.DOCUMENT -> document(context, file, opened.documentType)
            DocumentPresentation.OTHER -> DocumentViewerState.Other(file.absolutePath)
        }
    }

    /**
     * Su Android non c'e' un'anteprima di sistema per i documenti: li legge
     * sempre `shared`. Quelli che non sa leggere (i `.doc` binari) vanno ad
     * "apri con" e condividi.
     */
    private fun document(context: Context, file: File, type: DocumentType?): DocumentViewerState {
        if (type == null) return DocumentViewerState.Other(file.absolutePath)
        return try {
            val rendered = DocumentFiles.render(file.absolutePath, context.cacheDir.absolutePath, file.name, type)
            DocumentViewerState.Html(
                rendered.htmlPath,
                rendered.attachmentsPath,
                rendered.attachmentCount,
                approximate = DocumentFiles.isApproximateRendering(type),
            )
        } catch (_: ArchiveException) {
            DocumentViewerState.Other(file.absolutePath)
        }
    }

    private fun folder(opened: OpenedDocument): DocumentViewerState {
        val root = opened.archiveRootPath ?: return DocumentViewerState.Error(DocumentError.EMPTY, null)
        return DocumentViewerState.Folder(root, DocumentFiles.list(root), opened.skippedEntries)
    }

    /**
     * Un file locale si accetta solo dentro la cache dell'app: e' li' che
     * finiscono gli archivi estratti, e nessun altro percorso ha motivo di
     * arrivare a questo visore.
     */
    private fun localFile(context: Context): File? {
        if (!url.startsWith(DocumentsRoutes.LOCAL_PREFIX)) return null
        val file = File(DocumentsRoutes.decodePath(url.removePrefix(DocumentsRoutes.LOCAL_PREFIX))).canonicalFile
        val cache = context.cacheDir.canonicalFile
        if (!file.path.startsWith(cache.path + File.separator)) error("percorso fuori dalla cache")
        if (!file.isFile) error("file non trovato")
        return file
    }

    /**
     * Cerca [query] in tutte le pagine. Ci vuole `PdfRenderer.Page.searchText`,
     * che c'e' da Android 15 e, con gli aggiornamenti di sistema, da Android 12
     * in poi: dove non c'e' [pdfSearchSupported] e' falso e la UI non mostra
     * la lente.
     */
    @SuppressLint("NewApi")
    suspend fun searchPdf(query: String): List<PdfMatch> {
        if (!pdfSearchSupported || query.isBlank()) return emptyList()
        return withContext(Dispatchers.IO) {
            renderMutex.withLock {
                val active = renderer ?: return@withLock emptyList()
                val out = ArrayList<PdfMatch>()
                for (index in 0 until active.pageCount) {
                    val page = active.openPage(index)
                    try {
                        page.searchText(query).forEach { out += PdfMatch(index, it.bounds) }
                    } catch (_: Exception) {
                        // Una pagina che non si lascia leggere non ferma le altre.
                    } finally {
                        page.close()
                    }
                }
                out
            }
        }
    }

    /**
     * La pagina [index] disegnata larga [widthPx], o `null` se il documento e'
     * stato chiuso nel frattempo o la memoria non basta.
     *
     * Un `OutOfMemoryError` qui non deve chiudere l'app: si svuota la cache e
     * si rinuncia a quella pagina, che resta un riquadro vuoto invece di un
     * crash in mezzo alla lettura.
     */
    suspend fun page(index: Int, widthPx: Int): Bitmap? {
        if (widthPx <= 0) return null
        val key = "$index@$widthPx"
        cache.get(key)?.let { return it }

        return withContext(Dispatchers.IO) {
            renderMutex.withLock {
                cache.get(key)?.let { return@withLock it }
                val active = renderer ?: return@withLock null
                if (index !in 0 until active.pageCount) return@withLock null
                try {
                    val page = active.openPage(index)
                    try {
                        val heightPx = (widthPx.toFloat() * page.height / page.width).toInt().coerceAtLeast(1)
                        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
                        // Il PDF non porta un fondo: senza questo il testo nero
                        // finirebbe su trasparente, cioe' nero su nero in tema scuro.
                        bitmap.eraseColor(android.graphics.Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        cache.put(key, bitmap)
                        bitmap
                    } finally {
                        page.close()
                    }
                } catch (_: OutOfMemoryError) {
                    cache.evictAll()
                    null
                } catch (_: Exception) {
                    null
                }
            }
        }
    }

    /**
     * Chiude renderer e descrittore.
     *
     * Le bitmap in cache non si riciclano: la lista puo' averne ancora una sul
     * canvas mentre si esce, e disegnare una bitmap riciclata e' un crash.
     * Basta lasciarle al garbage collector.
     */
    override fun onCleared() {
        viewModelScope.launch(Dispatchers.IO) {
            renderMutex.withLock {
                runCatching { renderer?.close() }
                runCatching { descriptor?.close() }
                renderer = null
                descriptor = null
            }
        }
        cache.evictAll()
        super.onCleared()
    }

    private fun openRenderer(file: File): List<PdfPageSize> {
        val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        // `PdfRenderer` lancia su PDF corrotto o protetto da password. Se il
        // descrittore non lo chiudiamo noi qui, resta aperto: l'utente riprova,
        // ogni tentativo ne perde uno, e dopo un po' il processo non apre piu'
        // niente. Il file troncato che porta qui e' un caso reale, vedi il
        // download atomico piu' sotto.
        val opened = try {
            PdfRenderer(fd)
        } catch (e: Throwable) {
            runCatching { fd.close() }
            throw e
        }
        descriptor = fd
        renderer = opened
        return (0 until opened.pageCount).map { i ->
            val page = opened.openPage(i)
            try {
                PdfPageSize(page.width, page.height)
            } finally {
                page.close()
            }
        }
    }

    /**
     * Scarica il documento, autenticando la richiesta.
     *
     * L'header e' cio' che serve: il backend serve gli allegati solo a
     * richieste autenticate e a chiunque altro risponde 404. Senza,
     * l'utente vedeva "HTTP 404" al posto di ogni documento.
     *
     * `isMensaHost` e' la stessa regola del client Ktor e dell'ImageLoader: il
     * Bearer va al nostro backend e a nessun altro, che questo viewer puo'
     * ricevere anche URL di terzi.
     *
     * Il token si legge qui e non si tiene: e' quello della sessione corrente.
     */
    private fun downloadAndCache(context: Context, url: String): File {
        // Il file tiene il suo nome vero, perche' e' quello che si condivide:
        // prima si chiamava `<hash>.pdf` anche quando era uno zip, e chi lo
        // riceveva su un computer non riusciva ad aprirlo.
        val name = url.toHttpUrlOrNull()?.pathSegments?.lastOrNull()
            ?.replace('/', '_')?.takeIf { it.isNotBlank() && it != "." && it != ".." } ?: "documento"
        val cacheDir = File(File(context.cacheDir, "documents"), url.hashCode().toUInt().toString(16))
            .also { it.mkdirs() }
        val fileName = name
        val file = File(cacheDir, fileName)
        if (file.exists() && file.length() > 0) return file

        val client = OkHttpClient()
        val request = Request.Builder()
            .url(url)
            .apply {
                val token = AuthHolder.token
                if (token != null && isMensaHost(url.toHttpUrlOrNull()?.host.orEmpty())) {
                    header("Authorization", "Bearer $token")
                }
            }
            .build()
        // Si scarica su un file di appoggio e lo si rinomina solo a scaricamento
        // finito. Prima si scriveva dritti sul file definitivo: se la rete
        // cadeva a meta', restava in cache un PDF troncato lungo piu' di zero,
        // e la guardia qui sopra lo considerava buono. Da quel momento quel
        // documento rispondeva "Impossibile aprire il PDF" per sempre, perche'
        // il nome del file e' deterministico e nessuno lo invalidava.
        val partial = File(cacheDir, "$fileName.part")
        try {
            // OkHttp segue da solo il 307 verso S3 e in quel passaggio toglie
            // l'Authorization, perche' il redirect cambia host: il token della
            // sessione non finisce in un dominio che non e' nostro.
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error("HTTP ${response.code}")
                val body = response.body ?: error("Empty response body")
                FileOutputStream(partial).use { out -> body.byteStream().copyTo(out) }
            }
            if (partial.length() <= 0) error("Download vuoto")
            if (!partial.renameTo(file)) {
                partial.copyTo(file, overwrite = true)
            }
        } finally {
            if (partial.exists()) partial.delete()
        }
        return file
    }
}

private fun ArchiveFailure.toDocumentError(): DocumentError = when (this) {
    ArchiveFailure.ENCRYPTED -> DocumentError.ENCRYPTED
    ArchiveFailure.UNSUPPORTED -> DocumentError.UNSUPPORTED
    ArchiveFailure.CORRUPTED -> DocumentError.CORRUPTED
    ArchiveFailure.TOO_LARGE -> DocumentError.TOO_LARGE
    ArchiveFailure.EMPTY -> DocumentError.EMPTY
}
