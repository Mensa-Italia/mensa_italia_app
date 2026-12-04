import SwiftUI
import WebKit

/// La pagina in cui `shared` ha trasformato un documento (email,
/// OpenDocument, ePub, testo…), in un `WKWebView` chiuso: niente JavaScript,
/// solo il file locale. La pagina vieta da se' ogni caricamento remoto
/// (Content-Security-Policy), cosi' un pixel tracciante in un'email non parte.
///
/// Lo zoom e' quello delle dita, libero. I collegamenti si aprono fuori, in
/// Safari o nell'app giusta; dentro la pagina non si naviga.
struct HTMLDocumentView: UIViewRepresentable {
    let page: URL
    let finder: DocumentFinder

    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.defaultWebpagePreferences.allowsContentJavaScript = false
        config.websiteDataStore = .nonPersistent()
        let view = WKWebView(frame: .zero, configuration: config)
        view.navigationDelegate = context.coordinator
        view.isOpaque = false
        view.backgroundColor = .systemBackground
        view.scrollView.minimumZoomScale = 0.25
        view.scrollView.maximumZoomScale = 10
        // La ricerca di sistema, aperta dalla lente in alto.
        view.isFindInteractionEnabled = true
        finder.target = view
        view.loadFileURL(page, allowingReadAccessTo: page.deletingLastPathComponent())
        context.coordinator.loaded = page
        return view
    }

    func updateUIView(_ view: WKWebView, context: Context) {
        guard context.coordinator.loaded != page else { return }
        context.coordinator.loaded = page
        view.loadFileURL(page, allowingReadAccessTo: page.deletingLastPathComponent())
    }

    final class Coordinator: NSObject, WKNavigationDelegate {
        var loaded: URL?

        func webView(
            _ webView: WKWebView,
            decidePolicyFor action: WKNavigationAction,
            decisionHandler: @escaping @MainActor (WKNavigationActionPolicy) -> Void
        ) {
            guard let url = action.request.url else { return decisionHandler(.cancel) }
            // Il caricamento della pagina stessa (e i suoi `data:`) si', i
            // link toccati no: escono dall'app.
            if action.navigationType != .linkActivated, url.isFileURL || url.scheme == "data" || url.scheme == "about" {
                return decisionHandler(.allow)
            }
            if action.navigationType == .linkActivated,
               let scheme = url.scheme?.lowercased(),
               ["http", "https", "mailto", "tel"].contains(scheme) {
                UIApplication.shared.open(url)
            }
            decisionHandler(.cancel)
        }
    }
}
