import Foundation
import SwiftUI
import Shared

/// Single source of truth for the in-app language.
///
/// The user can override the device locale (System Settings → Language) with
/// a per-app choice persisted in `UserDefaults`. The override is the IETF
/// language tag the i18n loader feeds to Tolgee (`it`, `en`, `fr`, etc.) — or
/// `nil` meaning "follow the system".
///
/// `version` is bumped on every catalog refresh so SwiftUI consumers can
/// `.id(localeManager.version)` a high-level view and force a full re-render
/// when the language changes (cheaper than threading bindings through every
/// `tr()` call site).
@MainActor
final class LocaleManager: ObservableObject {
    static let shared = LocaleManager()

    private static var overrideKey: String { AppLocale.overrideKey }

    /// Bumped each time `koin.i18n.ready` re-emits (catalog reload after
    /// `bootstrap`). Attach `.id(localeManager.version)` somewhere near the
    /// root to force every `tr()` lookup to re-evaluate.
    @Published private(set) var version: Int = 0

    /// Locales advertised by the backend (`languages` config). Updated live.
    @Published private(set) var availableLocales: [String] = ["it"]

    /// Currently active language tag (override > device > "it").
    @Published private(set) var activeTag: String

    /// User override, persisted. `nil` = follow device locale.
    @Published private(set) var override: String?

    private var readySub: Closeable?
    private var localesSub: Closeable?

    private init() {
        let stored = UserDefaults.standard.string(forKey: Self.overrideKey)
        self.override = stored
        let tag = AppLocale.resolveTag(override: stored)
        self.activeTag = tag
        AppLocale.update(tag: tag)
    }

    /// Tag the i18n loader should be fed at boot (or after an override change).
    var preferredTag: String { activeTag }

    /// Hook this once after the first `koin.i18n.bootstrap` call (RootView).
    func startObservingCatalog() {
        readySub?.close()
        let readyFlow = koin.i18n.ready as Kotlinx_coroutines_coreFlow
        // We only care about the *event* (catalog reloaded), not the payload —
        // type the callback as the most permissive `AnyObject?` so we don't
        // depend on the exact Kotlin → Swift bridged name of `TranslationLoader.Ready`.
        readySub = subscribeOptionalFlow(readyFlow) { [weak self] (_: AnyObject?) in
            Task { @MainActor [weak self] in
                self?.version &+= 1
            }
        } onError: { _ in }

        localesSub?.close()
        let localesFlow = koin.i18n.availableLocales as Kotlinx_coroutines_coreFlow
        localesSub = subscribeFlow(localesFlow) { [weak self] (list: NSArray) in
            Task { @MainActor [weak self] in
                let arr = (list as? [String]) ?? []
                self?.availableLocales = arr.isEmpty ? ["it"] : arr
            }
        } onError: { _ in }
    }

    func stopObservingCatalog() {
        readySub?.close(); readySub = nil
        localesSub?.close(); localesSub = nil
    }

    /// Switch to a specific language. Pass `nil` to clear the override and
    /// follow the device locale. Re-bootstraps the i18n loader; on success
    /// the `ready` flow emits and `version` increments → views re-render.
    func setOverride(_ tag: String?) async {
        if let tag, tag.isEmpty { return }
        override = tag
        if let tag {
            UserDefaults.standard.set(tag, forKey: Self.overrideKey)
        } else {
            UserDefaults.standard.removeObject(forKey: Self.overrideKey)
        }
        let resolved = AppLocale.resolveTag(override: tag)
        activeTag = resolved
        AppLocale.update(tag: resolved)
        try? await koin.i18n.bootstrap(preferred: resolved)
        // Defensive bump in case the StateFlow doesn't re-emit (same Ready ref).
        version &+= 1
        // Anche le push cambiano lingua: il server la legge dalla riga di
        // questo telefono.
        Task { await PushTokenStore.shared.ensureRegistered() }
    }

    /// Display name for a language tag, in the user's CURRENT active locale
    /// (not in the language tag itself). E.g. "Inglese" when active is `it`,
    /// "English" when active is `en`.
    func displayName(for tag: String) -> String {
        let target = Locale(identifier: tag)
        let display = Locale(identifier: activeTag)
        return display.localizedString(forIdentifier: target.identifier)
            ?? target.identifier.capitalized
    }

    /// Display name in the language's OWN tongue (used as a quiet subtitle:
    /// "English", "Français", "Italiano"). Helps the user recognise their
    /// language even when the active locale is one they don't read.
    func nativeName(for tag: String) -> String {
        let target = Locale(identifier: tag)
        return target.localizedString(forIdentifier: target.identifier)
            ?? target.identifier.capitalized
    }
}

/// La lingua dell'app per tutto cio' che si formatta per l'utente: date, ore,
/// mesi, giorni della settimana, date relative, numeri e valute.
///
/// Regola unica: il locale e' `Locale(identifier: tag)` della lingua scelta in
/// Profilo → Lingua (o di quella del telefono, se non c'e' una scelta), senza
/// regione del dispositivo. Mai `Locale.current`, mai `it_IT` scritto a mano.
/// Le date per il server (ISO 8601, `en_US_POSIX`) non passano di qui.
///
/// Non e' `@MainActor` apposta: la leggono anche view model, formatter e
/// funzioni libere che non sono isolati. Lo stato e' protetto da un lock e lo
/// aggiorna `LocaleManager` (all'avvio e a ogni cambio di lingua). I formatter
/// sono in cache PER LINGUA: un `static let` che tiene il primo formatter
/// continuerebbe a parlare la lingua di prima dopo un cambio.
enum AppLocale {
    private final class State: @unchecked Sendable {
        private let lock = NSLock()
        private var _tag: String
        private var cache: [String: Formatter] = [:]

        init(tag: String) { _tag = tag }

        var tag: String {
            lock.lock(); defer { lock.unlock() }
            return _tag
        }

        func set(_ tag: String) {
            lock.lock(); defer { lock.unlock() }
            _tag = tag
        }

        func formatter<F: Formatter>(_ key: String, make: () -> F) -> F {
            lock.lock(); defer { lock.unlock() }
            if let cached = cache[key] as? F { return cached }
            let made = make()
            cache[key] = made
            return made
        }
    }

    /// La scelta dell'utente in `UserDefaults` (la scrive `LocaleManager`).
    static let overrideKey = "app.locale.override"

    private static let state = State(
        tag: resolveTag(override: UserDefaults.standard.string(forKey: overrideKey))
    )

    /// Il tag della lingua dell'app (`it`, `en`, …).
    static var tag: String { state.tag }

    /// Il locale con cui formattare per l'utente.
    static var current: Locale { Locale(identifier: state.tag) }

    /// Il calendario dell'utente (fuso del telefono, come `Calendar.current`)
    /// con la lingua dell'app: nomi dei mesi e primo giorno della settimana.
    static var calendar: Foundation.Calendar {
        var cal = Foundation.Calendar.current
        cal.locale = current
        return cal
    }

    /// Solo `LocaleManager`.
    static func update(tag: String) { state.set(tag) }

    /// Un `DateFormatter` da un modello di campi (`"dMMMMy"`, `"EEEEdMMMM"`):
    /// l'ordine e la punteggiatura li decide la lingua ("14 marzo 1988",
    /// "March 14, 1988"). `timeZone` nil = quello del telefono.
    static func dateFormatter(template: String, timeZone: TimeZone? = nil) -> DateFormatter {
        let tag = state.tag
        return state.formatter("date|\(tag)|t:\(template)|\(timeZone?.identifier ?? "-")") {
            let f = DateFormatter()
            f.locale = Locale(identifier: tag)
            if let timeZone { f.timeZone = timeZone }
            f.setLocalizedDateFormatFromTemplate(template)
            return f
        }
    }

    /// Un `DateFormatter` con gli stili di sistema (`.medium`, `.full`…).
    static func dateFormatter(
        date: DateFormatter.Style,
        time: DateFormatter.Style,
        timeZone: TimeZone? = nil
    ) -> DateFormatter {
        let tag = state.tag
        return state.formatter("date|\(tag)|s:\(date.rawValue),\(time.rawValue)|\(timeZone?.identifier ?? "-")") {
            let f = DateFormatter()
            f.locale = Locale(identifier: tag)
            if let timeZone { f.timeZone = timeZone }
            f.dateStyle = date
            f.timeStyle = time
            return f
        }
    }

    /// "2 giorni fa", "ieri".
    static func relativeFormatter(style: RelativeDateTimeFormatter.UnitsStyle = .full) -> RelativeDateTimeFormatter {
        let tag = state.tag
        return state.formatter("relative|\(tag)|\(style.rawValue)") {
            let f = RelativeDateTimeFormatter()
            f.locale = Locale(identifier: tag)
            f.unitsStyle = style
            return f
        }
    }

    /// Importi in euro: la valuta resta EUR, separatori e simbolo della lingua.
    static func euroFormatter() -> NumberFormatter {
        let tag = state.tag
        return state.formatter("money|\(tag)") {
            let f = NumberFormatter()
            f.locale = Locale(identifier: tag)
            f.numberStyle = .currency
            f.currencyCode = "EUR"
            return f
        }
    }

    static func resolveTag(override: String?) -> String {
        if let override, !override.isEmpty { return override }
        // `Locale.current.identifier` reflects the formatting locale (date/
        // number formats) — NOT the user's preferred app language. A user
        // with Italian as their only language but US region returns `it_US`
        // — but if iOS falls back to `en_…` for the formatting locale we'd
        // wrongly serve English. The correct source is
        // `Locale.preferredLanguages`, which is the ordered language list
        // from Settings → General → Language & Region (BCP-47, e.g. `it-IT`).
        let preferred = Locale.preferredLanguages.first ?? "it"
        // Strip region/script suffix: `it-IT` → `it`, `zh-Hans-CN` → `zh`.
        return String(preferred.split(separator: "-").first ?? "it")
    }
}
