import SwiftUI

/// Chi apre il wrap a tutto schermo: la scheda in Home, la push e la riga
/// nella lista notifiche chiamano `open(wrapId:)`, il `fullScreenCover`
/// agganciato alla shell (`wrapPresentation()`) lo mostra sopra a tutto.
///
/// Un posto solo, come `koin.birthdayGreeting.requestShow()` per gli auguri:
/// una push toccata ad app chiusa lascia qui la richiesta, e la copertura sale
/// appena la shell c'e'.
@MainActor @Observable
final class WrapPresenter {
    static let shared = WrapPresenter()

    struct Request: Identifiable, Equatable {
        let wrapId: String
        var id: String { wrapId }
    }

    /// Il wrap aperto, nil quando non c'e' niente a schermo.
    var request: Request?

    /// Dove andare dopo la chiusura (il messaggio `open` della pagina): si
    /// naviga a copertura scesa, altrimenti il foglio non sale.
    @ObservationIgnored private var afterClose: NotificationTarget?

    private init() {}

    /// Vero mentre la copertura e' davvero a schermo.
    @ObservationIgnored fileprivate var isShowing = false

    func open(wrapId: String) {
        guard !wrapId.isEmpty else { return }
        let next = Request(wrapId: wrapId)
        guard request == next else {
            request = next
            return
        }
        // Stesso wrap gia' a schermo: niente da fare.
        if isShowing { return }
        // Richiesta rimasta appesa: la copertura non e' salita perche' in quel
        // momento c'era un altro foglio (auguri, novita'). La si ripropone,
        // altrimenti la scheda in Home non aprirebbe piu' niente.
        request = nil
        Task { @MainActor in self.request = next }
    }

    func close(then target: NotificationTarget? = nil) {
        afterClose = target
        request = nil
    }

    /// Chiamata quando la copertura e' scesa del tutto.
    fileprivate func didDismiss() {
        isShowing = false
        guard let target = afterClose else { return }
        afterClose = nil
        // Stessa strada delle push di tipo evento: `MainTabView` apre il foglio.
        PushDeepLinkRouter.post(target: target)
    }
}

private struct WrapPresentationModifier: ViewModifier {
    @State private var presenter = WrapPresenter.shared

    func body(content: Content) -> some View {
        content
            .fullScreenCover(item: $presenter.request, onDismiss: { presenter.didDismiss() }) { request in
                WrapPlayerView(wrapId: request.wrapId) { target in
                    presenter.close(then: target)
                }
                .onAppear { presenter.isShowing = true }
            }
    }
}

extension View {
    /// Il lettore del wrap, a tutto schermo sopra la shell.
    func wrapPresentation() -> some View { modifier(WrapPresentationModifier()) }
}
