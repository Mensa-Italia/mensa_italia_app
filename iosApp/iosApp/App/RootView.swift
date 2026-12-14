import SwiftUI
import Shared

@MainActor @Observable
final class RootViewModel {
    var phase: RootPhase = .loading
    private var authSub: Closeable?
    private var userSub: Closeable?
    private var gateSub: Closeable?
    private var onlineSub: Closeable?
    private var suspendedSub: Closeable?

    /// True when this app process was launched with NO persisted session, i.e.
    /// the user is about to (or just did) sign in interactively. Used by the
    /// DEBUG onboarding force-show below: we only want the onboarding flow on
    /// fresh logins, not every cold launch with a restored session.
    private var sessionRestored: Bool = false

    func start() async {
        // 1. Bootstrap i18n. Honour the per-app language override the user
        //    set in Profile → Lingua, otherwise follow the device locale.
        let preferred = LocaleManager.shared.preferredTag
        try? await koin.i18n.bootstrap(preferred: preferred)
        Log.auth.info("i18n bootstrapped for locale: \(preferred)")
        // Subscribe to the catalog ready flow so future language switches
        // bump LocaleManager.version and re-render the SwiftUI tree.
        LocaleManager.shared.startObservingCatalog()

        // 1b. Server-driven feature switches (public area, org chart, local
        //     groups). Awaited before the shell renders: a late flip would
        //     otherwise flash a section the association has switched off.
        // `try?`: le suspend fun Kotlin arrivano come `async throws` e possono
        // lanciare su cancellazione. `bootstrap` non propaga errori suoi —
        // tiene i valori in cache — quindi un throw qui non deve fermare l'avvio.
        try? await koin.featureFlags.bootstrap()

        // 2. Initialize auth state from persisted token. Capture whether the
        //    init landed us in Authenticated — that means we're resuming an
        //    existing session and the DEBUG onboarding force-show should NOT
        //    trigger. (Fresh logins flip `sessionRestored` back to false
        //    implicitly because they happen after this initial check.)
        // 1b. Prima di doInit, non dopo: e' doInit a decidere se rifare il
        //     login vero o ripiegare sulla sessione salvata, e lo decide
        //     leggendo le credenziali. Recuperate piu' tardi, il primo avvio
        //     dopo l'aggiornamento userebbe ancora la strada debole.
        await FlutterCredentialMigration.run()

        try? await koin.auth.doInit()
        sessionRestored = koin.auth.authState.value is AuthStateAuthenticated

        // 2b. Pre-warm the local SQLDelight cache for the Today screen so the
        //     first frame after the splash is already populated. We tolerate
        //     a tiny extension of the splash (one DB read) to avoid the much
        //     uglier "spinner flash → content" jank on the landing screen.
        //     Only meaningful for an authenticated session — for anonymous
        //     users we land on Login, which doesn't read the cache.
        if sessionRestored {
            await prewarmTodayCache()
        }

        // 3. Subscribe to authState Flow
        let authFlow = koin.auth.authState as Kotlinx_coroutines_coreFlow
        authSub = subscribeFlow(authFlow) { [weak self] (_: AuthState) in
            // Un accesso appena fatto ha scritto voci nuove nel Keychain, e le
            // voci nuove nascono con l'accessibilita' di default — dentro i
            // backup. Qui e' l'unico punto attraversato da tutti i modi di
            // entrare (password, passkey, relogin all'avvio), quindi e' qui
            // che si ripassa. Vedi `KeychainHardening`.
            KeychainHardening.harden()
            Task { @MainActor [weak self] in
                await self?.evaluatePhase()
            }
        } onError: { err in
            Log.auth.error("authState error: \(err.localizedDescription)")
        }

        // 4c. E quando cambia lo stato della connessione (24 ore offline).
        let onlineFlow = koin.connectivity.gate as Kotlinx_coroutines_coreFlow
        onlineSub = subscribeFlow(onlineFlow) { [weak self] (_: OnlineGate) in
            Task { @MainActor [weak self] in
                await self?.evaluatePhase()
            }
        } onError: { _ in }
        // Da qui il database c'e': parte l'osservazione della rete, che
        // ricarica pagine e immagini quando la connessione torna.
        _ = ConnectivityStore.shared

        // 4d. E quando il server sospende (o riattiva) l'account.
        let suspendedFlow = koin.auth.accountSuspended as Kotlinx_coroutines_coreFlow
        suspendedSub = subscribeFlow(suspendedFlow) { [weak self] (_: KotlinBoolean) in
            Task { @MainActor [weak self] in
                await self?.evaluatePhase()
            }
        } onError: { _ in }

        // 4b. E quando cambia il verdetto sulla tessera (arriva il server).
        let gateFlow = koin.auth.membershipGate as Kotlinx_coroutines_coreFlow
        gateSub = subscribeFlow(gateFlow) { [weak self] (_: MembershipGate) in
            Task { @MainActor [weak self] in
                await self?.evaluatePhase()
            }
        } onError: { _ in }

        // 4. Subscribe to currentUser so phase re-evaluates when user record arrives
        let userFlow = koin.auth.currentUser as Kotlinx_coroutines_coreFlow
        userSub = subscribeOptionalFlow(userFlow) { [weak self] (_: UserModel?) in
            Task { @MainActor [weak self] in
                await self?.evaluatePhase()
            }
        } onError: { _ in }

        // 5. Avvia il writer del payload Watch. Osserva auth.currentUser +
        //    events.observeAll() in background e mantiene aggiornato il JSON
        //    nell'App Group `group.it.mensa.app` consumato dalla Watch app e
        //    dal Widget complication. No-op se la Watch app non e' installata.
        WatchPayloadWriter.shared.start()

        Task { await self.evaluatePhase() }
    }

    func stop() {
        authSub?.close()
        authSub = nil
        userSub?.close()
        userSub = nil
        gateSub?.close()
        gateSub = nil
        onlineSub?.close()
        onlineSub = nil
        suspendedSub?.close()
        suspendedSub = nil
    }

    /// Block on a single emission of `events.observeAll()` so the Today
    /// screen has data to render the moment it appears. The flow is a hot
    /// SQLDelight query — its first emission is essentially synchronous (the
    /// DB read), so this adds at most a few milliseconds to the splash. We
    /// cap the wait at 600ms anyway, so a pathological DB hang can't keep us
    /// stuck on the splash forever.
    private func prewarmTodayCache() async {
        let flow = koin.events.observeAll() as Kotlinx_coroutines_coreFlow
        await withCheckedContinuation { (cont: CheckedContinuation<Void, Never>) in
            var resumed = false
            var sub: Closeable?
            sub = subscribeFlow(flow) { (_: NSArray) in
                guard !resumed else { return }
                resumed = true
                sub?.close()
                cont.resume()
            } onError: { _ in
                guard !resumed else { return }
                resumed = true
                sub?.close()
                cont.resume()
            }
            // Safety timeout — splash should never wait more than ~600ms on us.
            Task {
                try? await Task.sleep(nanoseconds: 600_000_000)
                guard !resumed else { return }
                resumed = true
                sub?.close()
                cont.resume()
            }
        }
    }

    /// Rilegge il socio da `/api/cs/me` e riverifica che questo iPhone
    /// risulti fra i dispositivi registrati.
    ///
    /// `auth.doInit()` fa il `/me` solo all'avvio a freddo: un'app rimasta in
    /// background per giorni, o un `/me` fallito una volta perché offline,
    /// continuava a mostrare scadenza tessera, `powers` e `addons` di allora.
    /// Non serve rifare il login con email e password: quei campi li scrive il
    /// server sul record, non le credenziali — e il refresh_token nel Keychain
    /// tiene già viva la sessione.
    func refreshOnForeground() async {
        _ = try? await koin.auth.refreshCurrentUser()
        await PushTokenStore.shared.ensureRegistered()
    }

    private func evaluatePhase() async {
        let state = koin.auth.authState.value
        if state is AuthStateAuthenticated {
            // Account sospeso: prima di tutto, anche col record utente ancora in
            // caricamento. Il server rifiuta qualunque richiesta e l'utente deve
            // sapere perché.
            if (koin.auth.accountSuspended.value as? KotlinBoolean)?.boolValue == true {
                phase = .accountSuspended
                return
            }
            // We need the user record (currentUser) to evaluate the 24h gate.
            // If not loaded yet, stay on .loading (splash) — currentUser
            // subscription will re-call evaluatePhase when it arrives.
            guard let user = koin.auth.currentUser.value as? UserModel else {
                phase = .loading
                return
            }
            // Tessera scaduta: si passa dal muro del rinnovo, prima
            // dell'onboarding. Chi non è in regola non entra, e non ha senso
            // fargli fare il giro di presentazione dell'app. La regola sta in
            // `Membership.gate` (:shared) così Android chiude nello stesso
            // momento, e tiene conto di quanto è fresca la data: scaduta solo
            // secondo la cache si aspetta il server sullo splash, offline si
            // entra.
            // Prima del muro del rinnovo: offline da più di un giorno la
            // tessera non si può verificare in nessun senso.
            let online = koin.connectivity.gate.value as? OnlineGate
            if online == OnlineGate.blocked {
                phase = .offlineBlocked
                return
            }
            if online == OnlineGate.checking {
                phase = .loading
                return
            }
            let gate = koin.auth.membershipGate.value as? MembershipGate
            if gate == MembershipGate.expired {
                phase = .membershipExpired
                return
            }
            if gate == MembershipGate.checking {
                phase = .loading
                return
            }
            #if DEBUG
            // DEBUG override: every FRESH login lands on onboarding so we can
            // iterate on it. If the session was already restored from disk at
            // boot (`sessionRestored == true`), fall through to the prod
            // policy — we don't want to re-see the onboarding on every cold
            // launch. Env var MENSA_SKIP_ONBOARDING=1 still forces .main even
            // for fresh logins, useful when testing post-login screens.
            if ProcessInfo.processInfo.environment["MENSA_SKIP_ONBOARDING"] == "1" {
                phase = .main
            } else if sessionRestored {
                phase = (try? await koin.onboarding.shouldShow(user: user)) == true ? .onboarding : .main
            } else {
                phase = .onboarding
            }
            #else
            phase = (try? await koin.onboarding.shouldShow(user: user)) == true ? .onboarding : .main
            #endif
        } else if state is AuthStateAnonymous {
            phase = .anonymous
        } else {
            phase = .loading
        }
    }
}

struct RootView: View {
    @State private var vm = RootViewModel()
    @StateObject private var locale = LocaleManager.shared
    /// Preferenza utente: "esplora senza account" trasforma l'area pubblica
    /// nella root di lancio. Persiste tra cold-launch via UserDefaults. Da
    /// PublicAreaView, "Sei socio? Accedi" la riporta a false.
    @AppStorage("guestModeEnabled") private var guestMode: Bool = false
    private let previewBypass = ProcessInfo.processInfo.arguments.contains("--preview-authed")
    private let previewLogin = ProcessInfo.processInfo.arguments.contains("--preview-login")
    private let previewOnboarding = ProcessInfo.processInfo.arguments.contains("--preview-onboarding")
    /// "Inizia" premuto nell'anteprima dell'onboarding: si entra nell'app come
    /// dopo un primo accesso, invece di restare fermi sull'ultima pagina.
    @State private var previewOnboardingDone = false
    private let initialPage: Int = {
        let args = ProcessInfo.processInfo.arguments
        if let idx = args.firstIndex(of: "--initial-page"), args.indices.contains(idx + 1) {
            return Int(args[idx + 1]) ?? 0
        }
        return 0
    }()

    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        Group {
            if previewOnboarding && !previewOnboardingDone {
                OnboardingView(initialPage: initialPage, onComplete: {
                    previewOnboardingDone = true
                    Task { await vm.start() }
                })
            } else if previewBypass {
                MainTabView()
            } else if previewLogin {
                LoginView()
            } else {
                switch vm.phase {
                case .loading:
                    SplashView()
                case .anonymous:
                    // Swap-root: se l'utente ha scelto "esplora senza
                    // account", PublicAreaShell e' la pagina di lancio
                    // (niente push, niente back). Dentro PublicArea c'e'
                    // un "Sei socio? Accedi" che rimette guestMode = false
                    // e RootView torna a LoginView.
                    // `public_area_enabled` off vince sulla preferenza
                    // persistente: chi era rimasto in area pubblica da prima
                    // che il flag venisse spento torna al login.
                    if guestMode && koin.featureFlags.publicAreaEnabled {
                        PublicAreaShell()
                            .transition(.opacity.combined(with: .move(edge: .leading)))
                    } else {
                        LoginView()
                            .transition(.opacity.combined(with: .move(edge: .trailing)))
                    }
                case .onboarding:
                    OnboardingView(onComplete: { [weak vm] in
                        // Un socio nuovo ha appena visto l'app intera: le
                        // "novità" di questa versione non gli dicono niente.
                        koin.changelog.markSeen()
                        vm?.phase = .main
                    })
                case .membershipExpired:
                    MembershipExpiredView()
                        .transition(.opacity)
                case .offlineBlocked:
                    // Se ne va da sola quando il server risponde.
                    OfflineBlockedView()
                        .transition(.opacity)
                case .accountSuspended:
                    // "Riprova" rilegge il socio; se la sospensione è tolta
                    // la fase cambia da sola.
                    AccountSuspendedView()
                        .transition(.opacity)
                case .main:
                    MainTabView()
                        // Proposta di attivazione della passkey: una volta sola,
                        // e solo dopo un accesso con password. Agganciata qui e
                        // non alla LoginView per non sovrapporsi all'onboarding.
                        .passkeyEnrollmentPrompt()
                        // Il messaggio degli sviluppatori, se ce n'è uno non
                        // letto, poi "Novità" una volta per versione.
                        .launchNotices()
                        // Il wrap di fine anno a tutto schermo, dalla Home,
                        // dalle push e dalla lista notifiche.
                        .wrapPresentation()
                }
            }
        }
        .animation(.easeInOut(duration: 0.35), value: guestMode)
        // When the user switches language, LocaleManager bumps `version` →
        // re-mounting the entire content forces every `tr()` lookup to resolve
        // against the freshly-loaded catalog. Heavy-handed but correct, and
        // language changes happen at most a handful of times per session.
        .id(locale.version)
        // Date, ore, mesi, `DatePicker`, `Text(date, style:)` e `.formatted()`
        // nella lingua dell'app, non in quella del telefono: vedi `AppLocale`.
        .environment(\.locale, Locale(identifier: locale.activeTag))
        .task {
            // Always bootstrap i18n, even in preview modes, so the translation
            // catalog is loaded for tr() lookups.
            if previewBypass || previewLogin || previewOnboarding {
                let preferred = String(Locale.current.identifier.split(separator: "_").first ?? "it")
                try? await koin.i18n.bootstrap(preferred: preferred)
            } else {
                await vm.start()
            }
        }
        .onDisappear { vm.stop() }
        .onChange(of: scenePhase) { _, newPhase in
            guard newPhase == .active else { return }
            // Il gate del rinnovo si riapre da qui: la fase è derivata da
            // `auth.currentUser`, quindi appena il record aggiornato arriva,
            // `evaluatePhase` rivaluta da solo.
            Task { await vm.refreshOnForeground() }
        }
        .animation(.smooth, value: vm.phase)
    }
}

// MARK: - Splash
//
// Matches the static UILaunchScreen (solid Mensa blue + white M+globe glyph)
// so the hand-off from the system launch surface is visually invisible. We add
// the LoadingDots once auth.init() takes longer than a frame; the dots themselves
// fade in to acknowledge the wait without breaking the continuity.

private struct SplashView: View {
    @State private var showDots = false
    var body: some View {
        ZStack {
            AppTheme.Colors.mensaBlue.ignoresSafeArea()
            VStack(spacing: 36) {
                MensaMark(size: 120, inBlueBadge: false)
                    .accessibilityLabel("Mensa Italia")
                LoadingDots()
                    .opacity(showDots ? 1 : 0)
            }
        }
        .task {
            try? await Task.sleep(nanoseconds: 250_000_000)
            withAnimation(.easeOut(duration: 0.4)) { showDots = true }
        }
    }
}
