package it.mensa.app.features.documents

import android.graphics.Bitmap
import android.graphics.RectF
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Attachment
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import it.mensa.app.services.audio.AudioPlayerController
import org.koin.compose.koinInject
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import it.mensa.app.support.tr
import it.mensa.app.ui.components.MensaScaffold
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf
import java.io.File
import kotlin.math.ceil

private const val MIN_SCALE = 1f
private const val MAX_SCALE = 5f
private const val DOUBLE_TAP_SCALE = 2.5f

/** Oltre questa larghezza una pagina A4 costa decine di MB: non ne vale la pena. */
private const val MAX_RENDER_WIDTH_PX = 2048

/**
 * Il visore dei documenti: PDF, archivi e tutto il resto.
 *
 * Cosa mostrare lo decide `shared` ([it.mensa.shared.archive.DocumentFiles]):
 *  - PDF: le pagine;
 *  - archivio con `main.pdf`: quel PDF, e in fondo "Esplora tutti i file";
 *  - archivio senza: subito le cartelle;
 *  - altro formato: "Apri con…" e "Condividi".
 *
 * In alto a destra c'e' sempre "Condividi" appena il file e' scaricato,
 * anche quando non si riesce ad aprirlo: e' la via d'uscita per leggerlo su
 * un altro dispositivo. Su iOS c'era gia', su Android mancava.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentViewerScreen(
    encodedUrl: String,
    onBack: () -> Unit,
    onOpenFolder: (path: String) -> Unit,
    onOpenFile: (path: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val url = remember(encodedUrl) {
        java.net.URLDecoder.decode(encodedUrl, "UTF-8")
    }
    val vm: DocumentViewerViewModel = koinViewModel(parameters = { parametersOf(url) })
    val state by vm.state.collectAsStateWithLifecycle()
    val shareFile by vm.shareFile.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val noApp = tr("addons.documents.no_app", fallback = "Nessuna app sul telefono apre questo file. Puoi condividerlo.")

    LaunchedEffect(url) { vm.load(context) }

    val finder = remember { DocumentFinder() }
    val searchable = when (state) {
        is DocumentViewerState.Html -> true
        is DocumentViewerState.Pdf -> pdfSearchSupported
        else -> false
    }
    // Si cerca mentre si scrive, con una piccola pausa: su un PDF lungo ogni
    // ricerca passa tutte le pagine.
    LaunchedEffect(finder.query, finder.active, state) {
        if (!finder.active) return@LaunchedEffect
        delay(250)
        when (state) {
            is DocumentViewerState.Pdf -> finder.showPdfMatches(vm.searchPdf(finder.query))
            is DocumentViewerState.Html -> finder.findInPage(finder.query)
            else -> Unit
        }
    }
    BackHandler(enabled = finder.active) { finder.close() }

    // Per i file estratti il titolo e' il loro nome; per i documenti del
    // backend il nome sul server ha un suffisso casuale, quindi resta generico.
    val title = if (url.startsWith(DocumentsRoutes.LOCAL_PREFIX)) {
        shareFile?.name ?: tr("addons.documents.pdf_title", fallback = "Documento")
    } else {
        tr("addons.documents.pdf_title", fallback = "Documento")
    }

    MensaScaffold(
        modifier = modifier,
        snackbarHostState = snackbar,
        topBar = {
            if (finder.active) {
                DocumentSearchTopBar(finder)
            } else TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = tr("common.back", fallback = "Indietro"))
                    }
                },
                actions = {
                    if (searchable) {
                        IconButton(onClick = { finder.active = true }) {
                            Icon(Icons.Outlined.Search, contentDescription = tr("addons.documents.search_in_document", fallback = "Cerca nel documento"))
                        }
                    }
                    shareFile?.let { file ->
                        IconButton(onClick = { DocumentIntents.share(context, file) }) {
                            Icon(Icons.Outlined.Share, contentDescription = tr("common.share", fallback = "Condividi"))
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
            )
        },
    ) { innerPadding ->
        Box(Modifier.fillMaxSize().padding(innerPadding)) {
            when (val s = state) {
                is DocumentViewerState.Loading -> {
                    CircularProgressIndicator(Modifier.align(Alignment.Center))
                }

                is DocumentViewerState.Error -> {
                    DocumentMessage(
                        title = errorTitle(s.error),
                        detail = errorDetail(s.error),
                        file = shareFile,
                        onOpenWith = null,
                    )
                }

                is DocumentViewerState.Pdf -> {
                    PdfPageList(pages = s.pages, vm = vm, finder = finder)
                    s.archive?.let { archive ->
                        // Come il mini player: galleggia sopra il documento.
                        FloatingNoticeBar(
                            icon = Icons.Outlined.FolderZip,
                            title = tr(
                                "addons.documents.archive_notice",
                                fallback = "Archivio {format} · {count} file",
                                "format" to archive.format,
                                "count" to archive.fileCount,
                            ),
                            subtitle = tr("addons.documents.archive_showing", fallback = "Stai vedendo {name}", "name" to archive.shownName),
                            actionIcon = Icons.Outlined.FolderOpen,
                            actionLabel = tr("addons.documents.explore_all", fallback = "Esplora tutti i file"),
                            onClick = { onOpenFolder(archive.root) },
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 8.dp + audioPlayerLift(), start = 12.dp, end = 12.dp),
                        )
                    }
                }

                is DocumentViewerState.Html -> {
                    HtmlDocumentView(path = s.htmlPath, finder = finder)
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 8.dp + audioPlayerLift(), start = 12.dp, end = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (s.approximate) {
                            // Solo un avviso, non si tocca: la pagina e' una
                            // ricostruzione e l'impaginazione puo' differire.
                            FloatingNoticeBar(
                                icon = Icons.Outlined.Info,
                                title = tr("addons.documents.approximate_title", fallback = "Anteprima semplificata"),
                                subtitle = tr(
                                    "addons.documents.approximate_body",
                                    fallback = "L'impaginazione può differire dall'originale. Per vederla esatta, apri il file con un'app adatta.",
                                ),
                                subtitleLines = 3,
                            )
                        }
                        s.attachmentsPath?.let { attachments ->
                            FloatingNoticeBar(
                                icon = Icons.Outlined.Attachment,
                                title = tr(
                                    "addons.documents.mail_attachments",
                                    fallback = "Email · {count} allegati",
                                    "count" to s.attachmentCount,
                                ),
                                subtitle = tr("addons.documents.mail_attachments_hint", fallback = "Tocca per vedere gli allegati"),
                                actionIcon = Icons.Outlined.FolderOpen,
                                actionLabel = tr("addons.documents.mail_attachments_open", fallback = "Apri gli allegati"),
                                onClick = { onOpenFolder(attachments) },
                            )
                        }
                    }
                }

                is DocumentViewerState.Image -> {
                    ZoomableImage(path = s.path)
                }

                is DocumentViewerState.Folder -> {
                    ArchiveNodeList(
                        nodes = s.nodes,
                        skipped = s.skipped,
                        onOpenFolder = onOpenFolder,
                        onOpenFile = onOpenFile,
                    )
                }

                is DocumentViewerState.Other -> {
                    val file = File(s.path)
                    DocumentMessage(
                        title = file.name,
                        detail = tr(
                            "addons.documents.other_format",
                            fallback = "L'app non mostra questo formato. Aprilo con un'altra app o condividilo.",
                        ),
                        file = file,
                        onOpenWith = {
                            if (!DocumentIntents.open(context, file)) scope.launch { snackbar.showSnackbar(noApp) }
                        },
                    )
                }
            }
        }
    }
}

/**
 * Una barra che galleggia sul documento, con lo stesso disegno del mini player
 * ([it.mensa.app.ui.components.MiniAudioPlayer]): 56dp arrotondata,
 * "copertina" 40x40, titolo e sottotitolo, un'azione a destra, tutta la barra
 * toccabile. La usano il PDF scelto dentro un archivio ("Archivio ZIP · 12
 * file") e le email con allegati.
 *
 * Senza [onClick] e' solo un avviso: niente azione a destra, non si tocca, e
 * il sottotitolo puo' andare su [subtitleLines] righe (la barra cresce).
 */
@Composable
private fun FloatingNoticeBar(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    actionIcon: ImageVector? = null,
    actionLabel: String? = null,
    onClick: (() -> Unit)? = null,
    subtitleLines: Int = 1,
) {
    val shape = RoundedCornerShape(16.dp)
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .border(1.dp, colors.outlineVariant.copy(alpha = 0.3f), shape)
            .clip(shape)
            .then(if (onClick != null) Modifier.clickable(onClickLabel = actionLabel, onClick = onClick) else Modifier),
        shape = shape,
        color = colors.surfaceContainerHigh.copy(alpha = 0.94f),
        tonalElevation = 8.dp,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(colors.primaryContainer),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = colors.onPrimaryContainer)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = colors.onSurface,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    maxLines = subtitleLines,
                    overflow = if (subtitleLines == 1) TextOverflow.MiddleEllipsis else TextOverflow.Ellipsis,
                    color = colors.onSurfaceVariant,
                )
            }
            if (onClick != null && actionIcon != null) {
                IconButton(onClick = onClick) {
                    Icon(actionIcon, contentDescription = actionLabel, modifier = Modifier.size(22.dp), tint = colors.onSurface)
                }
            }
        }
    }
}

/**
 * Se il mini player e' aperto galleggia anche lui in fondo, sopra le
 * schermate: l'avviso sale della sua altezza invece di finirci sotto.
 */
@Composable
private fun audioPlayerLift(): androidx.compose.ui.unit.Dp {
    val controller: AudioPlayerController = koinInject()
    val track by controller.currentTrack.collectAsStateWithLifecycle()
    return if (track != null) 64.dp else 0.dp
}

/** Un messaggio a centro schermo, con le azioni sul file quando c'e'. */
@Composable
private fun DocumentMessage(
    title: String,
    detail: String,
    file: File?,
    onOpenWith: (() -> Unit)?,
) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Icon(
            if (onOpenWith != null) Icons.AutoMirrored.Outlined.InsertDriveFile else Icons.Outlined.ErrorOutline,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        Text(
            detail,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        if (onOpenWith != null) {
            Button(onClick = onOpenWith) {
                Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(tr("addons.documents.open_with", fallback = "Apri con…"))
            }
        }
        if (file != null) {
            OutlinedButton(onClick = { DocumentIntents.share(context, file) }) {
                Icon(Icons.Outlined.Share, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(tr("common.share", fallback = "Condividi"))
            }
        }
    }
}

@Composable
private fun errorTitle(error: DocumentError): String = when (error) {
    DocumentError.DOWNLOAD -> tr("addons.documents.file_unavailable", fallback = "Documento non disponibile")
    DocumentError.PDF -> tr("addons.documents.pdf_error", fallback = "Impossibile aprire il PDF")
    else -> tr("addons.documents.archive_error", fallback = "Impossibile aprire l'archivio")
}

@Composable
private fun errorDetail(error: DocumentError): String = when (error) {
    DocumentError.DOWNLOAD -> tr("addons.documents.download_error", fallback = "Controlla la connessione e riprova.")
    DocumentError.PDF -> tr("addons.documents.share_hint", fallback = "Puoi condividerlo e aprirlo su un altro dispositivo.")
    DocumentError.ENCRYPTED -> tr(
        "addons.documents.archive_encrypted",
        fallback = "L'archivio è protetto da password. Condividilo per aprirlo su un altro dispositivo.",
    )
    DocumentError.UNSUPPORTED -> tr(
        "addons.documents.archive_unsupported",
        fallback = "L'archivio usa una compressione che l'app non legge. Condividilo per aprirlo su un altro dispositivo.",
    )
    DocumentError.CORRUPTED -> tr(
        "addons.documents.archive_corrupted",
        fallback = "Il file sembra danneggiato o incompleto.",
    )
    DocumentError.TOO_LARGE -> tr(
        "addons.documents.archive_too_large",
        fallback = "L'archivio è troppo grande per aprirlo nell'app. Condividilo per aprirlo su un altro dispositivo.",
    )
    DocumentError.EMPTY -> tr("addons.documents.archive_empty", fallback = "L'archivio è vuoto.")
}

/**
 * La lista delle pagine, con zoom e spostamento.
 *
 * Il punto della riscrittura: prima lo zoom era un `graphicsLayer` applicato a
 * ogni immagine *dentro* la `LazyColumn`. `graphicsLayer` e' un effetto di
 * disegno e non tocca il layout, quindi la casella della lista restava alta
 * quanto a 1x mentre l'immagine cresceva: le pagine finivano una sopra
 * l'altra. E `detectTransformGestures` consumava ogni trascinamento, cosi' la
 * lista non scorreva piu' — "non posso muovermi all'interno del foglio".
 *
 * Adesso lo zoom cambia la *larghezza* della pagina, che e' una misura di
 * layout: l'altezza della casella cresce di conseguenza e due pagine non si
 * toccano mai. Lo scorrimento verticale torna a essere quello della lista.
 */
@Composable
private fun PdfPageList(pages: List<PdfPageSize>, vm: DocumentViewerViewModel, finder: DocumentFinder) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    // `rememberSaveable`: ruotando il telefono si rimisura tutto, e perdere
    // l'ingrandimento proprio mentre si gira lo schermo per leggere meglio e'
    // il contrario di quel che serve. Su iOS la scala si conserva allo stesso modo.
    var scale by rememberSaveable { mutableFloatStateOf(MIN_SCALE) }
    var offsetX by rememberSaveable { mutableFloatStateOf(0f) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val baseWidth: Dp = maxWidth
        val viewportWidthPx = with(LocalDensity.current) { baseWidth.toPx() }

        /** Quanto si puo' spostare di lato: zero finche' la pagina ci sta tutta. */
        fun maxPan(forScale: Float) = (viewportWidthPx * forScale - viewportWidthPx).coerceAtLeast(0f)

        /**
         * Applica uno zoom tenendo fermo il punto sotto le dita: senza questo,
         * ingrandire porterebbe sempre verso il bordo sinistro del foglio.
         */
        fun zoomBy(factor: Float, focusX: Float) {
            val newScale = (scale * factor).coerceIn(MIN_SCALE, MAX_SCALE)
            if (newScale == scale) return
            val contentX = (focusX - offsetX) / scale
            offsetX = (focusX - contentX * newScale).coerceIn(-maxPan(newScale), 0f)
            scale = newScale
        }

        fun panBy(dx: Float) {
            offsetX = (offsetX + dx).coerceIn(-maxPan(scale), 0f)
        }

        // Dopo una rotazione la finestra e' larga diversamente, quindi lo
        // spostamento ripescato puo' cadere fuori dai nuovi bordi: si rimette
        // dentro, altrimenti la pagina resta spostata di lato senza motivo.
        LaunchedEffect(viewportWidthPx, scale) {
            offsetX = offsetX.coerceIn(-maxPan(scale), 0f)
        }

        // Al risultato scelto: la sua pagina, con la riga un po' sotto il bordo.
        LaunchedEffect(finder.current, finder.pdfMatches) {
            val match = finder.pdfMatches.getOrNull(finder.current) ?: return@LaunchedEffect
            val size = pages.getOrNull(match.page) ?: return@LaunchedEffect
            val top = match.rects.minOfOrNull { it.top } ?: 0f
            val pxPerPoint = viewportWidthPx * scale / size.width.coerceAtLeast(1)
            listState.animateScrollToItem(match.page, (top * pxPerPoint - viewportWidthPx / 4).toInt().coerceAtLeast(0))
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                // Il pizzico si prende gli eventi nella passata Initial, cioe'
                // prima della lista: altrimenti la `LazyColumn`, che e' piu'
                // interna, scorrerebbe mentre si sta zoomando.
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        var event: androidx.compose.ui.input.pointer.PointerEvent
                        do {
                            event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.count { it.pressed } >= 2) {
                                val zoom = event.calculateZoom()
                                val pan = event.calculatePan()
                                if (zoom != 1f || pan != androidx.compose.ui.geometry.Offset.Zero) {
                                    zoomBy(zoom, event.calculateCentroid(useCurrent = true).x)
                                    panBy(pan.x)
                                    // Il verticale lo fa scorrere alla lista, cosi'
                                    // due dita muovono il foglio come un dito solo.
                                    if (pan.y != 0f) scope.launch { listState.scrollBy(-pan.y) }
                                    event.changes.forEach { if (it.pressed) it.consume() }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
                // Un dito in orizzontale sposta il foglio; in verticale la lista
                // scorre da sola, perche' `draggable` e' bloccato su un asse.
                .draggable(
                    state = rememberDraggableState { delta -> panBy(delta) },
                    orientation = Orientation.Horizontal,
                    enabled = scale > MIN_SCALE,
                )
                .pointerInput(Unit) {
                    detectTapGestures(
                        onDoubleTap = { tap ->
                            if (scale > MIN_SCALE) {
                                scale = MIN_SCALE
                                offsetX = 0f
                            } else {
                                zoomBy(DOUBLE_TAP_SCALE, tap.x)
                            }
                        },
                    )
                },
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(count = pages.size, key = { it }) { index ->
                PdfPageItem(
                    index = index,
                    size = pages[index],
                    pageWidth = baseWidth * scale,
                    renderWidthPx = renderWidthFor(viewportWidthPx, scale),
                    offsetX = offsetX,
                    vm = vm,
                    highlights = finder.pdfMatches.withIndex()
                        .filter { it.value.page == index }
                        .flatMap { (i, m) -> m.rects.map { it to (i == finder.current) } },
                )
            }
        }
    }
}

/**
 * La larghezza a cui disegnare davvero la pagina.
 *
 * Si sale a scatti interi invece che seguire lo zoom in continuo: cosi' un
 * pizzico non fa ridisegnare il documento a ogni fotogramma, e la cache del
 * view model trova quello che ha gia' fatto.
 */
private fun renderWidthFor(viewportWidthPx: Float, scale: Float): Int {
    val steps = ceil(scale).toInt().coerceIn(1, 3)
    return (viewportWidthPx * steps).toInt().coerceIn(1, MAX_RENDER_WIDTH_PX)
}

@Composable
private fun PdfPageItem(
    index: Int,
    size: PdfPageSize,
    pageWidth: Dp,
    renderWidthPx: Int,
    offsetX: Float,
    vm: DocumentViewerViewModel,
    highlights: List<Pair<RectF, Boolean>>,
) {
    val pageHeight: Dp = pageWidth / size.aspectRatio
    var bitmap by remember(index) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(index, renderWidthPx) {
        bitmap = vm.page(index, renderWidthPx)
    }

    // La casella e' larga quanto la finestra e alta quanto la pagina ingrandita:
    // e' questo che tiene le pagine separate. Quel che esce di lato si taglia.
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(pageHeight)
            .clipToBounds()
            .background(Color.White),
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.FillBounds,
                // `requiredWidth` e non `width`: `width` rispetta i vincoli che
                // arrivano dal genitore, e il genitore e' largo quanto la
                // finestra. Zoomando, la larghezza chiesta veniva riportata a
                // quella della finestra mentre l'altezza restava quella
                // ingrandita, e `FillBounds` allungava la pagina per riempire
                // una casella troppo alta: il testo si deformava. `required`
                // esce dai vincoli, quel che sporge lo taglia il `clipToBounds`
                // del genitore, ed e' anche cio' che rende visibile lo
                // spostamento laterale — prima l'immagine non sporgeva mai.
                modifier = Modifier
                    // `wrapContentWidth(Start, unbounded = true)` prima di
                    // `requiredWidth`, e non e' un dettaglio: quando un figlio
                    // non entra nei vincoli, i modificatori `required` lo
                    // CENTRANO nello spazio disponibile. Lo spostamento qui
                    // sotto e' invece calcolato assumendo il foglio ancorato a
                    // sinistra, e con la sporgenza divisa a meta' sui due lati
                    // la parte sinistra della pagina — l'inizio delle righe —
                    // non si riusciva piu' a raggiungere, mentre dall'altra
                    // parte si finiva oltre il bordo destro sul bianco.
                    // Cosi' il foglio parte da sinistra e sporge tutto a
                    // destra, come l'intervallo di `offsetX` presume.
                    //
                    // In piu' questo nodo riporta la larghezza rientrata nei
                    // vincoli, quindi la casella resta larga quanto la finestra
                    // e il `clipToBounds` del contenitore taglia davvero: senza,
                    // il Box cresceva fino alla pagina ingrandita e a tagliare
                    // restava solo la lista.
                    .wrapContentWidth(Alignment.Start, unbounded = true)
                    .requiredWidth(pageWidth)
                    .requiredHeight(pageHeight)
                    .graphicsLayer { translationX = offsetX },
            )
            if (highlights.isNotEmpty()) {
                // I risultati della ricerca, sopra la pagina e con gli stessi
                // modificatori dell'immagine: zoom e spostamento li seguono.
                Canvas(
                    modifier = Modifier
                        .wrapContentWidth(Alignment.Start, unbounded = true)
                        .requiredWidth(pageWidth)
                        .requiredHeight(pageHeight)
                        .graphicsLayer { translationX = offsetX },
                ) {
                    val k = this.size.width / size.width.coerceAtLeast(1)
                    for ((rect, current) in highlights) {
                        drawRect(
                            color = if (current) Color(0x99FF9500) else Color(0x66FFD60A),
                            topLeft = Offset(rect.left * k, rect.top * k),
                            size = Size(rect.width() * k, rect.height() * k),
                        )
                    }
                }
            }
        } else {
            CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
    }
}
