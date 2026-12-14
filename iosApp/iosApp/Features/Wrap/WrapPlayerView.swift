import SwiftUI
import UIKit
import WebKit
import Shared

/// Il blu del marchio dietro la pagina, anche prima che carichi: niente lampo bianco.
private let wrapBlueUI = UIColor(red: 41 / 255, green: 73 / 255, blue: 165 / 255, alpha: 1) // #2949A5
private let wrapBlue = Color(uiColor: wrapBlueUI)

/// Il wrap a tutto schermo: la pagina HTML del server (canvas, musica, storie e
/// comandi suoi) in una `WKWebView`, con attorno solo quello che deve essere
/// nativo: caricamento, errore, condivisione, ciclo di vita, sessione audio.
/// Contratto server/pagina/app, §3 e §5. Mirrors Android `WrapActivity`.
struct WrapPlayerView: View {
    /// Chiude la copertura; con un `NotificationTarget` ci si va dopo (`open`).
    let onClose: (NotificationTarget?) -> Void

    @State private var model: WrapPlayerModel
    @Environment(\.scenePhase) private var scenePhase
    @State private var idleTimerWasDisabled = false
    /// `onAppear` puo' arrivare due volte senza un `onDisappear` in mezzo: la
    /// sessione audio e lo stato dello schermo si salvano una volta sola.
    @State private var started = false

    init(wrapId: String, onClose: @escaping (NotificationTarget?) -> Void) {
        self.onClose = onClose
        _model = State(initialValue: WrapPlayerModel(wrapId: wrapId))
    }

    var body: some View {
        GeometryReader { proxy in
            ZStack {
                wrapBlue.ignoresSafeArea()

                // Sempre montata, sotto barra di stato e barra home: la pagina
                // usa i margini che le passiamo con `MensaWrap.setInsets`.
                WrapWebViewHost(webView: model.webView)
                    .ignoresSafeArea()
                    .accessibilityHidden(model.phase != .ready)

                switch model.phase {
                case .ready:
                    EmptyView()
                case .loading:
                    loadingOverlay
                case .failed(let unavailable):
                    failureOverlay(unavailable: unavailable)
                }
            }
            .onChange(of: proxy.safeAreaInsets, initial: true) { _, insets in
                model.updateInsets(insets)
            }
        }
        .environment(\.colorScheme, .dark)
        .preferredColorScheme(.dark)
        .sheet(item: $model.shareItem, onDismiss: { model.resume() }) { item in
            WrapShareSheet(item: item)
        }
        .onAppear {
            model.onClose = { target in onClose(target) }
            guard !started else { return }
            started = true
            WrapAudioSession.begin()
            // Schermo acceso mentre il wrap e' aperto.
            idleTimerWasDisabled = UIApplication.shared.isIdleTimerDisabled
            UIApplication.shared.isIdleTimerDisabled = true
            model.load()
        }
        .onDisappear {
            // La musica si ferma davvero: la vista web si svuota prima di
            // rimettere la sessione audio com'era.
            guard started else { return }
            started = false
            model.tearDown()
            WrapAudioSession.end()
            UIApplication.shared.isIdleTimerDisabled = idleTimerWasDisabled
        }
        .onChange(of: scenePhase) { _, phase in
            switch phase {
            case .active:
                if model.shareItem == nil { model.resume() }
            case .inactive, .background:
                model.pause()
            @unknown default:
                break
            }
        }
    }

    // MARK: - Nativi: caricamento ed errore

    /// Il tasto di chiusura nativo, sempre raggiungibile finche' la pagina non
    /// ha i suoi comandi.
    private var closeButton: some View {
        Button {
            onClose(nil)
        } label: {
            Image(systemName: "xmark")
                .font(.body.weight(.semibold))
                .frame(width: 30, height: 30)
        }
        .compatGlassButtonStyle()
        .buttonBorderShape(.circle)
        .tint(.white)
        .accessibilityLabel(tr("app.close", fallback: "Chiudi"))
    }

    private var loadingOverlay: some View {
        ZStack(alignment: .topTrailing) {
            wrapBlue.ignoresSafeArea()
            VStack(spacing: 16) {
                ProgressView()
                    .controlSize(.large)
                    .tint(.white)
                Text(tr("wrap.loading", fallback: "Stiamo preparando il tuo anno…"))
                    .font(.body)
                    .foregroundStyle(.white)
                    .multilineTextAlignment(.center)
            }
            .padding(32)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            closeButton.padding(16)
        }
    }

    private func failureOverlay(unavailable: Bool) -> some View {
        ZStack(alignment: .topTrailing) {
            wrapBlue.ignoresSafeArea()
            ContentUnavailableView {
                Label(
                    unavailable
                        ? tr("wrap.unavailable.title", fallback: "Questo wrap non è più disponibile")
                        : tr("wrap.error.title", fallback: "Non riusciamo a caricare il tuo anno"),
                    systemImage: unavailable ? "hourglass" : "wifi.exclamationmark"
                )
            } description: {
                Text(unavailable
                     ? tr("wrap.unavailable.body", fallback: "Il riepilogo di quest'anno non è più visibile. Ti aspettiamo al prossimo!")
                     : tr("wrap.error.body", fallback: "Controlla la connessione e riprova."))
            } actions: {
                if !unavailable {
                    Button {
                        model.load()
                    } label: {
                        Text(tr("wrap.retry", fallback: "Riprova"))
                            .font(.headline)
                            .foregroundStyle(wrapBlue)
                            .padding(.horizontal, 12)
                    }
                    .compatGlassProminentButtonStyle()
                    .tint(.white)
                }
                Button(tr("app.close", fallback: "Chiudi")) { onClose(nil) }
                    .compatGlassButtonStyle()
                    .tint(.white)
            }
            .foregroundStyle(.white)
            closeButton.padding(16)
        }
    }
}

// MARK: - Modello

/// Possiede la `WKWebView` (una sola per tutta la vita del lettore, cosi'
/// "Riprova" ricarica la stessa) e lo stato del lettore.
@MainActor @Observable
final class WrapPlayerModel {
    enum Phase: Equatable {
        case loading
        /// La pagina ha detto `ready`: i comandi sono i suoi.
        case ready
        /// `unavailable`: il wrap non c'e' piu' (404), "Riprova" non servirebbe.
        case failed(unavailable: Bool)
    }

    /// Oltre questo tempo senza `ready` (pagina, asset, musica) si mostra l'errore.
    private static let readyTimeout: Duration = .seconds(45)

    private(set) var phase: Phase = .loading
    /// L'immagine da condividere: con un valore sale il foglio di condivisione.
    var shareItem: WrapShareItem?

    @ObservationIgnored let webView: WKWebView
    @ObservationIgnored var onClose: ((NotificationTarget?) -> Void)?
    @ObservationIgnored private let wrapId: String
    @ObservationIgnored private let bridge: WrapWebBridge
    @ObservationIgnored private var insets = EdgeInsets()
    @ObservationIgnored private var loadTask: Task<Void, Never>?
    @ObservationIgnored private var timeoutTask: Task<Void, Never>?
    @ObservationIgnored private var tornDown = false

    init(wrapId: String) {
        self.wrapId = wrapId
        let bridge = WrapWebBridge()
        self.bridge = bridge

        let config = WKWebViewConfiguration()
        config.defaultWebpagePreferences.allowsContentJavaScript = true
        // La musica parte da sola, in linea, senza un tocco.
        config.allowsInlineMediaPlayback = true
        config.mediaTypesRequiringUserActionForPlayback = []
        config.allowsPictureInPictureMediaPlayback = false
        config.dataDetectorTypes = []
        // Il gestore e' il ponte, che tiene il modello in modo debole:
        // `WKUserContentController` trattiene i gestori, e con il modello
        // dentro sarebbe un ciclo modello -> vista web -> gestore -> modello.
        config.userContentController.add(bridge, name: WrapBridge.shared.IOS_HANDLER)
        config.userContentController.addUserScript(WKUserScript(
            source: Self.noSelectionScript,
            injectionTime: .atDocumentEnd,
            forMainFrameOnly: true
        ))

        let view = WKWebView(frame: .zero, configuration: config)
        view.isOpaque = false
        view.backgroundColor = wrapBlueUI
        view.underPageBackgroundColor = wrapBlueUI
        view.scrollView.backgroundColor = wrapBlueUI
        // Edge to edge e niente rimbalzo, scorrimento o zoom: la pagina e' un canvas.
        view.scrollView.contentInsetAdjustmentBehavior = .never
        view.scrollView.bounces = false
        view.scrollView.alwaysBounceVertical = false
        view.scrollView.alwaysBounceHorizontal = false
        view.scrollView.isScrollEnabled = false
        view.scrollView.minimumZoomScale = 1
        view.scrollView.maximumZoomScale = 1
        view.scrollView.pinchGestureRecognizer?.isEnabled = false
        view.scrollView.showsVerticalScrollIndicator = false
        view.scrollView.showsHorizontalScrollIndicator = false
        view.allowsLinkPreview = false
        view.allowsBackForwardNavigationGestures = false
        webView = view

        view.navigationDelegate = bridge
        view.uiDelegate = bridge
        view.scrollView.delegate = bridge
        bridge.model = self
    }

    /// Niente selezione del testo, menu al tocco lungo o rimbalzo del documento.
    private static let noSelectionScript = """
    (function(){var s=document.createElement('style');\
    s.textContent='html,body{-webkit-user-select:none;user-select:none;-webkit-touch-callout:none;\
    overscroll-behavior:none;-webkit-tap-highlight-color:transparent;}';\
    (document.head||document.documentElement).appendChild(s);})();
    """

    // MARK: Caricamento

    /// Scarica la pagina con il client autenticato e la carica con l'origine
    /// del server come indirizzo base (asset con percorso assoluto, canvas pulito).
    func load() {
        guard !tornDown else { return }
        loadTask?.cancel()
        phase = .loading
        startTimeout()
        loadTask = Task { [weak self] in
            guard let self else { return }
            do {
                let html = try await koin.wrap.html(id: wrapId)
                guard !Task.isCancelled, !tornDown else { return }
                bridge.expectingPageLoad = true
                webView.loadHTMLString(html, baseURL: URL(string: koin.wrap.baseUrl + "/"))
            } catch {
                guard !Task.isCancelled else { return }
                let unavailable = (error as NSError).userInfo["KotlinException"] is WrapUnavailableException
                fail(unavailable: unavailable)
            }
        }
    }

    private func startTimeout() {
        timeoutTask?.cancel()
        timeoutTask = Task { [weak self] in
            try? await Task.sleep(for: Self.readyTimeout)
            guard let self, !Task.isCancelled, self.phase == .loading else { return }
            fail(unavailable: false)
        }
    }

    func fail(unavailable: Bool) {
        guard !tornDown else { return }
        timeoutTask?.cancel()
        // Un errore dopo `ready` ferma la musica sotto il messaggio nativo.
        pause()
        phase = .failed(unavailable: unavailable)
    }

    // MARK: Ponte

    /// Un messaggio della pagina (`window.webkit.messageHandlers.mensaWrap`).
    func receive(_ body: Any) {
        guard !tornDown else { return }
        // Il JSON del messaggio: il corpo arriva come oggetto, se la pagina
        // manda una stringa la si prende cosi' com'e'.
        let raw: String?
        if let string = body as? String {
            raw = string
        } else if JSONSerialization.isValidJSONObject(body),
                  let data = try? JSONSerialization.data(withJSONObject: body) {
            raw = String(data: data, encoding: .utf8)
        } else {
            raw = nil
        }
        guard let raw else { return }

        // L'immagine da condividere pesa qualche MB: lettura e decodifica fuori
        // dal thread principale.
        if let dict = body as? [String: Any], dict["type"] as? String == "share" {
            pause()
            Task { [weak self] in
                let item = await Task.detached(priority: .userInitiated) { WrapShareItem.make(fromJSON: raw) }.value
                guard let self, !self.tornDown else { return }
                if let item { self.shareItem = item } else { self.resume() }
            }
            return
        }

        // Sconosciuto o malformato: si ignora.
        guard let message = WrapBridge.shared.parse(raw: raw) else { return }
        switch message {
        case is WrapMessageReady:
            guard phase == .loading else { return }
            timeoutTask?.cancel()
            phase = .ready
            sendInsets()
        case is WrapMessageClose:
            onClose?(nil)
        case is WrapMessageError:
            fail(unavailable: false)
        case let open as WrapMessageOpenEvent:
            // Stessa strada delle notifiche di tipo evento, a copertura chiusa.
            onClose?(open.eventId.map { NotificationTarget.event($0) } ?? .eventsList)
        default:
            break
        }
    }

    // MARK: Margini sicuri e ciclo di vita

    func updateInsets(_ value: EdgeInsets) {
        insets = value
        sendInsets()
    }

    private func sendInsets() {
        guard phase == .ready else { return }
        // In px CSS, cioe' punti: la pagina ha `width=device-width`.
        evaluate(WrapBridge.shared.setInsetsScript(
            top: Double(insets.top),
            right: Double(insets.trailing),
            bottom: Double(insets.bottom),
            left: Double(insets.leading)
        ))
    }

    func pause() { evaluate(WrapBridge.shared.PAUSE_SCRIPT) }

    func resume() {
        guard phase == .ready else { return }
        evaluate(WrapBridge.shared.RESUME_SCRIPT)
    }

    private func evaluate(_ script: String) {
        guard !tornDown else { return }
        webView.evaluateJavaScript(script, completionHandler: nil)
    }

    /// Alla chiusura: niente piu' musica ne' messaggi, e il ponte staccato.
    func tearDown() {
        guard !tornDown else { return }
        tornDown = true
        loadTask?.cancel()
        timeoutTask?.cancel()
        webView.pauseAllMediaPlayback(completionHandler: nil)
        webView.stopLoading()
        webView.configuration.userContentController.removeScriptMessageHandler(forName: WrapBridge.shared.IOS_HANDLER)
        webView.navigationDelegate = nil
        webView.uiDelegate = nil
        webView.scrollView.delegate = nil
        webView.loadHTMLString("", baseURL: nil)
    }
}

// MARK: - Ponte e delegati della vista web

/// Gestore dei messaggi della pagina e delegato di navigazione: tiene il
/// modello in modo debole, vedi `WrapPlayerModel.init`.
final class WrapWebBridge: NSObject, WKScriptMessageHandler, WKNavigationDelegate, WKUIDelegate, UIScrollViewDelegate {
    weak var model: WrapPlayerModel?
    /// Il prossimo caricamento della pagina principale e' il nostro
    /// `loadHTMLString`; ogni altro si blocca.
    var expectingPageLoad = false

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        guard message.name == WrapBridge.shared.IOS_HANDLER else { return }
        let body = message.body
        MainActor.assumeIsolated { model?.receive(body) }
    }

    /// La vista web non lascia mai la pagina: un link verso fuori toccato dal
    /// socio va nel browser, il resto si ignora.
    func webView(
        _ webView: WKWebView,
        decidePolicyFor action: WKNavigationAction,
        decisionHandler: @escaping @MainActor (WKNavigationActionPolicy) -> Void
    ) {
        let isMainFrame = action.targetFrame?.isMainFrame ?? true
        if isMainFrame, expectingPageLoad, action.navigationType == .other {
            expectingPageLoad = false
            return decisionHandler(.allow)
        }
        if !isMainFrame, let scheme = action.request.url?.scheme?.lowercased(), ["about", "data", "blob"].contains(scheme) {
            return decisionHandler(.allow)
        }
        openOutside(action)
        decisionHandler(.cancel)
    }

    /// `window.open` e i link con `target=_blank`: fuori, mai una seconda vista web.
    func webView(
        _ webView: WKWebView,
        createWebViewWith configuration: WKWebViewConfiguration,
        for action: WKNavigationAction,
        windowFeatures: WKWindowFeatures
    ) -> WKWebView? {
        openOutside(action)
        return nil
    }

    private func openOutside(_ action: WKNavigationAction) {
        guard action.navigationType == .linkActivated,
              let url = action.request.url,
              ExternalLink.browsable(url.absoluteString) != nil else { return }
        UIApplication.shared.open(url)
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        MainActor.assumeIsolated { pageFailed() }
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        MainActor.assumeIsolated { pageFailed() }
    }

    /// Il processo della pagina e' morto (memoria): errore nativo con "Riprova".
    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        MainActor.assumeIsolated { model?.fail(unavailable: false) }
    }

    @MainActor
    private func pageFailed() {
        guard let model, model.phase == .loading else { return }
        model.fail(unavailable: false)
    }

    /// Niente zoom, nemmeno con il doppio tocco.
    func viewForZooming(in scrollView: UIScrollView) -> UIView? { nil }
}

/// La vista web del modello dentro SwiftUI. Non la crea: la vista web vive
/// quanto il lettore, non quanto un ridisegno.
private struct WrapWebViewHost: UIViewRepresentable {
    let webView: WKWebView

    func makeUIView(context: Context) -> WKWebView { webView }

    func updateUIView(_ view: WKWebView, context: Context) {}
}

// MARK: - Condivisione

/// Un PNG temporaneo pronto per il foglio di condivisione, con nome ed
/// estensione giusti: Instagram, WhatsApp e "Salva immagine" lo accettano.
struct WrapShareItem: Identifiable, Sendable {
    let url: URL
    let text: String?
    var id: String { url.absoluteString }

    /// Legge il messaggio `share`, decodifica il base64 e scrive il file.
    /// Da chiamare fuori dal thread principale. Nil se il messaggio non regge.
    static func make(fromJSON raw: String) -> WrapShareItem? {
        guard let share = WrapBridge.shared.parse(raw: raw) as? WrapMessageShare,
              let data = Data(base64Encoded: share.data, options: .ignoreUnknownCharacters) else { return nil }
        let fm = FileManager.default
        let dir = fm.temporaryDirectory.appendingPathComponent("wrap", isDirectory: true)
        // Una condivisione alla volta: quelle di prima non servono piu'.
        try? fm.removeItem(at: dir)
        do {
            try fm.createDirectory(at: dir, withIntermediateDirectories: true)
            let file = dir.appendingPathComponent(share.filename)
            try data.write(to: file, options: .atomic)
            return WrapShareItem(url: file, text: share.text)
        } catch {
            return nil
        }
    }
}

/// Il foglio di condivisione di sistema con l'immagine e, se c'e', la didascalia.
private struct WrapShareSheet: UIViewControllerRepresentable {
    let item: WrapShareItem

    func makeUIViewController(context: Context) -> UIActivityViewController {
        var items: [Any] = [item.url]
        if let text = item.text, !text.isEmpty { items.append(WrapCaptionSource(text: text)) }
        return UIActivityViewController(activityItems: items, applicationActivities: nil)
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

/// La didascalia, ma non per chi vuole solo l'immagine: Instagram (storie e
/// post) e "Salva immagine" con un testo accanto rifiutano o ignorano il file.
private final class WrapCaptionSource: NSObject, UIActivityItemSource {
    let text: String

    init(text: String) { self.text = text }

    func activityViewControllerPlaceholderItem(_ activityViewController: UIActivityViewController) -> Any { text }

    func activityViewController(
        _ activityViewController: UIActivityViewController,
        itemForActivityType activityType: UIActivity.ActivityType?
    ) -> Any? {
        guard let type = activityType?.rawValue else { return text }
        if type == UIActivity.ActivityType.saveToCameraRoll.rawValue || type.lowercased().contains("instagram") {
            return nil
        }
        return text
    }
}
