import SwiftUI
import PDFKit
import WebKit
import Shared

/// Cosa mostrare di un documento. La regola sta in `shared`
/// (`DocumentFiles.open`): qui c'e' solo la traduzione in view.
private enum DocumentContent {
    /// Un PDF; con `archive` e' il PDF scelto dentro un archivio.
    case pdf(PDFDocument, archive: ArchiveSummary?)
    /// Un'immagine: visore con zoom libero.
    case image(URL)
    /// Un archivio senza PDF: si esplora subito.
    case folder(root: URL, skipped: Int)
    /// Un documento letto da `shared` (email, OpenDocument, ePub, testo…);
    /// per le email `attachments` e' la cartella degli allegati.
    case html(URL, attachments: URL?, attachmentCount: Int, approximate: Bool)
    /// Word, Excel, PowerPoint, iWork, RTF, e cio' che non leggiamo noi:
    /// l'anteprima di sistema.
    case other(URL)
    case failed(title: String, detail: String)
}

/// Quello che serve a dire "stai guardando un file dentro un archivio".
private struct ArchiveSummary {
    let root: URL
    let format: String
    let fileCount: Int
    let shownName: String
}

/// Il visore dei documenti: PDF, archivi e tutto il resto.
///
/// - PDF: PDFKit, come prima.
/// - Immagine: un visore con zoom libero, anche sotto la misura dello schermo.
/// - Archivio (zip, tar, tar.gz, gz) con dei PDF: quello scelto da `shared`
///   (l'unico, `main.pdf`, o il piu' simile al nome dell'archivio), e in fondo
///   l'avviso che e' un archivio con "Esplora tutti i file".
/// - Archivio senza PDF: subito le cartelle.
/// - Word, Excel, PowerPoint, iWork, RTF: l'anteprima di sistema (QuickLook).
/// - Email (con gli allegati da esplorare), OpenDocument, ePub, testo, CSV:
///   la pagina che ne fa `shared`, in un `WKWebView` senza script ne' rete.
/// - Il resto: anteprima di sistema se la sa fare, e sempre "Condividi".
///
/// "Condividi" in alto a destra c'e' appena il file e' su disco, anche quando
/// non si riesce ad aprirlo: e' la via per leggerlo su un altro dispositivo.
///
/// `url` e' l'indirizzo del backend oppure un file locale, quando si apre un
/// file estratto da un archivio.
struct DocumentFileView: View {
    let url: URL
    @State private var content: DocumentContent?
    /// Il file scaricato su disco: e' quello che si condivide, mai l'URL remoto.
    @State private var localFile: URL?
    /// La vista in cui cercare (PDF o pagina), per la lente in alto.
    @State private var finder = DocumentFinder()

    var body: some View {
        Group {
            switch content {
            case nil:
                ProgressView()
            case let .pdf(document, archive?):
                // Come il mini player: la capsula galleggia sopra il documento,
                // che le scorre sotto.
                ZStack(alignment: .bottom) {
                    PDFKitRepresentedView(document: document, finder: finder)
                        .ignoresSafeArea(edges: .bottom)
                    FloatingNoticeBar(
                        symbol: "doc.zipper",
                        title: tr(
                            "addons.documents.archive_notice",
                            fallback: "Archivio {format} · {count} file",
                            ["format": archive.format, "count": String(archive.fileCount)]
                        ),
                        subtitle: tr("addons.documents.archive_showing", fallback: "Stai vedendo {name}", ["name": archive.shownName]),
                        actionSymbol: "folder",
                        accessibility: tr("addons.documents.explore_all", fallback: "Esplora tutti i file")
                    ) {
                        ArchiveFolderView(directory: archive.root)
                    }
                    .padding(.horizontal, 12)
                    .padding(.bottom, 8)
                }
            case let .html(page, attachments, count, approximate):
                ZStack(alignment: .bottom) {
                    HTMLDocumentView(page: page, finder: finder)
                        .ignoresSafeArea(edges: .bottom)
                    VStack(spacing: 8) {
                        if approximate {
                            // Solo un avviso, non si tocca: la pagina e' una
                            // ricostruzione e l'impaginazione puo' differire.
                            NoticeCapsule(
                                symbol: "info.circle",
                                title: tr("addons.documents.approximate_title", fallback: "Anteprima semplificata"),
                                subtitle: tr(
                                    "addons.documents.approximate_body",
                                    fallback: "L'impaginazione può differire dall'originale. Per vederla esatta, apri il file con un'app adatta."
                                ),
                                actionSymbol: nil,
                                subtitleLines: 3
                            )
                            // Rettangolo arrotondato e non capsula: su piu'
                            // righe le estremita' tonde tagliavano il testo.
                            .compatGlass(cornerRadius: 20)
                            .accessibilityElement(children: .combine)
                        }
                        if let attachments {
                            FloatingNoticeBar(
                                symbol: "paperclip",
                                title: tr("addons.documents.mail_attachments", fallback: "Email · {count} allegati", ["count": String(count)]),
                                subtitle: tr("addons.documents.mail_attachments_hint", fallback: "Tocca per vedere gli allegati"),
                                actionSymbol: "folder",
                                accessibility: tr("addons.documents.mail_attachments_open", fallback: "Apri gli allegati")
                            ) {
                                ArchiveFolderView(directory: attachments)
                            }
                        }
                    }
                    .padding(.horizontal, 12)
                    .padding(.bottom, 8)
                }
            case let .pdf(document, nil):
                PDFKitRepresentedView(document: document, finder: finder)
                    .ignoresSafeArea(edges: .bottom)
            case let .image(file):
                ZoomableImageView(url: file)
                    .ignoresSafeArea(edges: .bottom)
            case let .folder(root, skipped):
                ArchiveFolderList(directory: root, skipped: skipped)
            case let .other(file):
                QLPreview(file: file)
                    .ignoresSafeArea(edges: .bottom)
            case let .failed(title, detail):
                ContentUnavailableView {
                    Label(title, systemImage: "exclamationmark.triangle")
                } description: {
                    Text(detail)
                } actions: {
                    if let localFile {
                        ShareLink(item: localFile) {
                            Label(tr("common.share", fallback: "Condividi"), systemImage: "square.and.arrow.up")
                        }
                        .buttonStyle(.borderedProminent)
                    }
                }
            }
        }
        .navigationTitle(title)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if isSearchable {
                ToolbarItem(placement: .topBarTrailing) {
                    Button {
                        finder.present()
                    } label: {
                        Label(tr("addons.documents.search_in_document", fallback: "Cerca nel documento"), systemImage: "magnifyingglass")
                    }
                }
            }
            ToolbarItem(placement: .topBarTrailing) {
                // Si condivide il file, non l'URL. Un `/api/files/...` passato
                // a qualcun altro risponde 404: il backend serve gli allegati
                // solo a chi si autentica, e chi riceve il link non ha la
                // nostra sessione. Il bottone compare quando il file c'e'.
                if let localFile {
                    ShareLink(item: localFile) {
                        Label(tr("app.share", fallback: "Condividi"), systemImage: "square.and.arrow.up")
                    }
                }
            }
        }
        .task { await load() }
    }

    /// Si cerca nei PDF e nelle pagine generate; nelle immagini, nelle
    /// cartelle e nell'anteprima di sistema no.
    private var isSearchable: Bool {
        switch content {
        case .pdf, .html: return true
        default: return false
        }
    }

    /// Per i file estratti il nome; per i documenti del backend resta
    /// generico, perche' il nome sul server ha un suffisso casuale.
    private var title: String {
        if url.isFileURL { return url.lastPathComponent }
        return tr("addons.documents.pdf_title", fallback: "Documento")
    }

    /// Scarica il documento con l'header, poi lo apre da disco.
    ///
    /// `PDFDocument(url:)` su un URL remoto se la fa la rete da solo, dentro
    /// PDFKit, e non c'e' modo di infilarci un header: da quando il backend
    /// serve gli allegati solo a richieste autenticate, quella strada prende un
    /// 404 e torna nil — cioe' "Impossibile aprire il PDF" su ogni documento.
    private func load() async {
        guard content == nil else { return }
        let file = url.isFileURL ? url : await MensaAuth.downloadToTemporaryFile(from: url)
        guard let file else {
            content = .failed(
                title: tr("addons.documents.file_unavailable", fallback: "Documento non disponibile"),
                detail: tr("addons.documents.download_error", fallback: "Controlla la connessione e riprova.")
            )
            return
        }
        localFile = file
        let cacheDir = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].path
        // Estrarre un archivio o aprire un PDF grosso non va fatto sul main thread.
        content = await Task.detached(priority: .userInitiated) {
            Self.resolve(file: file, cacheDir: cacheDir)
        }.value
    }

    private nonisolated static func resolve(file: URL, cacheDir: String) -> DocumentContent {
        let opened: OpenedDocument
        do {
            opened = try DocumentFiles.shared.open(
                path: file.path,
                cacheDir: cacheDir,
                displayName: file.lastPathComponent,
                limits: ArchiveLimits.companion.DEFAULT
            )
        } catch {
            let failure = ((error as NSError).userInfo["KotlinException"] as? ArchiveException)?.failure
            return .failed(
                title: tr("addons.documents.archive_error", fallback: "Impossibile aprire l'archivio"),
                detail: archiveFailureMessage(failure)
            )
        }

        let pdf = opened.pdfPath.flatMap { PDFDocument(url: URL(fileURLWithPath: $0)) }
        let root = opened.archiveRootPath.map { URL(fileURLWithPath: $0, isDirectory: true) }
        switch opened.presentation {
        case .pdf:
            guard let pdf else {
                return .failed(
                    title: tr("addons.documents.pdf_error", fallback: "Impossibile aprire il PDF"),
                    detail: tr("addons.documents.share_hint", fallback: "Puoi condividerlo e aprirlo su un altro dispositivo.")
                )
            }
            return .pdf(pdf, archive: nil)
        case .image:
            return .image(file)
        case .archiveWithPdf, .archive:
            // Un PDF che non si apre non deve nascondere il resto:
            // si ripiega sull'esplorazione.
            guard let root else { return .other(file) }
            if let pdf, let pdfPath = opened.pdfPath {
                return .pdf(pdf, archive: ArchiveSummary(
                    root: root,
                    format: opened.archiveFormat?.label ?? "ZIP",
                    fileCount: Int(opened.archiveFileCount),
                    shownName: (pdfPath as NSString).lastPathComponent
                ))
            }
            return .folder(root: root, skipped: Int(opened.skippedEntries))
        case .document:
            return document(file: file, cacheDir: cacheDir, type: opened.documentType)
        default:
            return .other(file)
        }
    }

    /// Word, Excel, PowerPoint, iWork e RTF li impagina meglio QuickLook; il
    /// resto (email, OpenDocument, ePub, testo) lo legge `shared`. La regola
    /// sta in `DocumentFiles.prefersSystemPreview`, uguale per tutti.
    private nonisolated static func document(file: URL, cacheDir: String, type: DocumentType?) -> DocumentContent {
        guard let type, !DocumentFiles.shared.prefersSystemPreview(type: type) else { return .other(file) }
        do {
            let rendered = try DocumentFiles.shared.render(
                path: file.path,
                cacheDir: cacheDir,
                displayName: file.lastPathComponent,
                type: type
            )
            return .html(
                URL(fileURLWithPath: rendered.htmlPath),
                attachments: rendered.attachmentsPath.map { URL(fileURLWithPath: $0, isDirectory: true) },
                attachmentCount: Int(rendered.attachmentCount),
                approximate: DocumentFiles.shared.isApproximateRendering(type: type)
            )
        } catch {
            return .other(file)
        }
    }
}

/// Una barra che galleggia sul documento, con lo stesso disegno del mini
/// player (`MiniAudioPlayer`): capsula di vetro da 56 pt, "copertina" 40x40,
/// titolo e sottotitolo, un'azione a destra, tutta la barra toccabile. La
/// usano il PDF scelto dentro un archivio e le email con allegati.
private struct FloatingNoticeBar<Destination: View>: View {
    let symbol: String
    let title: String
    let subtitle: String
    let actionSymbol: String
    let accessibility: String
    @ViewBuilder let destination: () -> Destination

    var body: some View {
        NavigationLink {
            destination()
        } label: {
            NoticeCapsule(symbol: symbol, title: title, subtitle: subtitle, actionSymbol: actionSymbol, subtitleLines: 1)
                .contentShape(Capsule())
        }
        .buttonStyle(.plain)
        .compatGlassCapsule()
        .accessibilityLabel(Text(accessibility))
    }
}

/// Il contenuto delle capsule in basso: "copertina" 40x40, titolo,
/// sottotitolo e, se c'e', l'icona dell'azione a destra. Alta almeno 56 pt
/// come il mini player; cresce se il sottotitolo va su piu' righe.
private struct NoticeCapsule: View {
    let symbol: String
    let title: String
    let subtitle: String
    let actionSymbol: String?
    let subtitleLines: Int

    var body: some View {
        HStack(spacing: 12) {
            ZStack {
                RoundedRectangle(cornerRadius: 6, style: .continuous)
                    .fill(AppTheme.Colors.brandPrimary.opacity(0.15))
                Image(systemName: symbol)
                    .font(.system(size: 18, weight: .semibold))
                    .foregroundStyle(AppTheme.Colors.brandTintAdaptive)
            }
            .frame(width: 40, height: 40)

            VStack(alignment: .leading, spacing: 1) {
                Text(title)
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                Text(subtitle)
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(subtitleLines)
                    .truncationMode(subtitleLines == 1 ? .middle : .tail)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            if let actionSymbol {
                Image(systemName: actionSymbol)
                    .font(.system(size: 18, weight: .semibold))
                    .foregroundStyle(.primary)
                    .frame(width: 44, height: 44)
            }
        }
        .padding(.leading, 8)
        .padding(.trailing, actionSymbol == nil ? 18 : 4)
        .padding(.vertical, 8)
        .frame(minHeight: 56)
        .frame(maxWidth: .infinity)
    }
}

/// Collega la lente della barra in alto alla ricerca di sistema della vista
/// che mostra il documento: `PDFView` e `WKWebView` hanno entrambe la loro
/// `UIFindInteraction` (la stessa di Safari e di File).
@MainActor
final class DocumentFinder {
    weak var target: UIView?

    func present() {
        if let pdf = target as? PDFView {
            pdf.findInteraction.presentFindNavigator(showingReplace: false)
        } else if let web = target as? WKWebView {
            web.findInteraction?.presentFindNavigator(showingReplace: false)
        }
    }
}

/// La frase per un archivio che non si apre.
func archiveFailureMessage(_ failure: ArchiveFailure?) -> String {
    if failure == .encrypted {
        return tr("addons.documents.archive_encrypted", fallback: "L'archivio è protetto da password. Condividilo per aprirlo su un altro dispositivo.")
    }
    if failure == .unsupported {
        return tr("addons.documents.archive_unsupported", fallback: "L'archivio usa una compressione che l'app non legge. Condividilo per aprirlo su un altro dispositivo.")
    }
    if failure == .tooLarge {
        return tr("addons.documents.archive_too_large", fallback: "L'archivio è troppo grande per aprirlo nell'app. Condividilo per aprirlo su un altro dispositivo.")
    }
    if failure == .empty {
        return tr("addons.documents.archive_empty", fallback: "L'archivio è vuoto.")
    }
    return tr("addons.documents.archive_corrupted", fallback: "Il file sembra danneggiato o incompleto.")
}

/// La `PDFView` di PDFKit: pinch, trascinamento e doppio tap li fa gia' lei.
///
/// L'unica cosa che qui andava sistemata e' la durata dello zoom. `autoScales`
/// vuol dire "riadatta la scala ogni volta che cambi misura": lasciato acceso
/// per sempre, ogni rimisurazione della view — ruotare il telefono, lo Split
/// View su iPad, la barra di navigazione che passa da grande a compatta —
/// ricalcolava la scala di riempimento e cancellava l'ingrandimento scelto da
/// chi stava leggendo un comma in corpo otto.
///
/// Quindi: `autoScales` acceso per il primo layout, che e' quello che fa
/// entrare la pagina nello schermo, e poi spento. Da li' in avanti la scala e'
/// dell'utente, e alle rimisurazioni successive la riportiamo noi.
private struct PDFKitRepresentedView: UIViewRepresentable {
    let document: PDFDocument
    let finder: DocumentFinder

    /// Una `PDFView` che avvisa quando cambia misura.
    ///
    /// Non basta agganciarsi a `updateUIView`: SwiftUI lo chiama quando
    /// rivaluta il body, e su iPad la rotazione non cambia la size class,
    /// quindi puo' non arrivare affatto. Con `autoScales` spento nessuno
    /// rifarebbe il conto e la pagina resterebbe alla scala di prima, storta.
    /// `layoutSubviews` invece scatta sempre, perche' e' il layout vero.
    final class BoundsAwarePDFView: PDFView {
        var onResize: ((BoundsAwarePDFView) -> Void)?
        private var lastSize: CGSize = .zero

        override func layoutSubviews() {
            super.layoutSubviews()
            guard bounds.size != lastSize else { return }
            lastSize = bounds.size
            onResize?(self)
        }
    }

    func makeUIView(context: Context) -> BoundsAwarePDFView {
        let v = BoundsAwarePDFView()
        v.autoScales = true
        v.displayMode = .singlePageContinuous
        v.displayDirection = .vertical
        v.usePageViewController(false)
        // La ricerca di sistema: barra sopra la tastiera, risultati
        // evidenziati, contatore e frecce. Si apre dalla lente (o con ⌘F).
        v.isFindInteractionEnabled = true
        finder.target = v
        v.document = document
        context.coordinator.observe(v)
        v.onResize = { [coordinator = context.coordinator] view in
            coordinator.applyScale(to: view)
        }
        return v
    }

    func updateUIView(_ uiView: BoundsAwarePDFView, context: Context) {
        if uiView.document != document {
            uiView.document = document
            context.coordinator.reset()
        }
        context.coordinator.applyScale(to: uiView)
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    final class Coordinator {
        private var didFit = false
        /// La scala scelta col pizzico, `nil` finche' l'utente non zooma.
        private var userScale: CGFloat?
        /// L'ultimo valore scritto da noi, per non scambiarlo per un gesto.
        private var lastApplied: CGFloat?
        /// La registrazione al centro notifiche, da togliere quando si esce.
        private var observer: NSObjectProtocol?

        deinit {
            // `addObserver(forName:object:queue:using:)` restituisce un token e
            // il blocco resta registrato finche' non lo si rimuove: senza
            // questo, ogni documento aperto ne lasciava uno per sempre.
            if let observer { NotificationCenter.default.removeObserver(observer) }
        }

        func reset() {
            didFit = false
            userScale = nil
            lastApplied = nil
        }

        func observe(_ view: PDFView) {
            if let observer { NotificationCenter.default.removeObserver(observer) }
            observer = NotificationCenter.default.addObserver(
                forName: .PDFViewScaleChanged,
                object: view,
                queue: .main
            ) { [weak self, weak view] _ in
                guard let self, let view, self.didFit else { return }
                let current = view.scaleFactor
                // Anche le nostre assegnazioni fanno scattare questa notifica:
                // se le registrassimo come zoom dell'utente, la scala di
                // riempimento di ieri diventerebbe il "volere dell'utente" di oggi.
                if let lastApplied = self.lastApplied, abs(current - lastApplied) < 0.0001 { return }
                self.userScale = current
            }
        }

        /// Primo layout utile: si congela il fit. Dai successivi in poi si
        /// rimette la scala dell'utente, che altrimenti PDFKit sovrascriverebbe.
        func applyScale(to view: PDFView) {
            guard view.bounds.width > 0, view.document != nil else { return }
            let fit = view.scaleFactorForSizeToFit
            guard fit > 0 else { return }

            // La scala di riempimento cambia con i bounds, quindi i limiti vanno
            // rifatti ogni volta: dopo una rotazione il minimo di prima non
            // farebbe piu' entrare la pagina nello schermo.
            view.minScaleFactor = fit
            view.maxScaleFactor = fit * 8

            // Chi non ha mai zoomato continua a vedere la pagina intera a ogni
            // rimisurazione, esattamente come faceva `autoScales`.
            let target = userScale.map { max(fit, $0) } ?? fit
            lastApplied = target

            if !didFit {
                didFit = true
                view.autoScales = false
            }
            view.scaleFactor = target
        }
    }
}
