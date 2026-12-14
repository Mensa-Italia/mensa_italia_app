import SwiftUI
import Combine
// Serve per `UserModel` e per i tipi Kotlin dietro `koin`: finora questo file
// toccava solo tipi Swift e non ne aveva bisogno.
import Shared

/// 4-tab shell (5 with "Gruppo locale") with iOS 26 Liquid Glass tab bar.
/// iOS 26 automatically applies the Liquid Glass style to TabView.
struct MainTabView: View {
    @State private var selectedTab: AppTab = {
        let args = ProcessInfo.processInfo.arguments
        if let i = args.firstIndex(of: "--initial-tab"), i + 1 < args.count {
            switch args[i + 1] {
            case "today": return .today
            case "discover": return .discover
            case "local_group": return .localGroup
            case "search": return .search
            // The card lives in the Home tab now.
            case "card": return .today
            case "profile": return .profile
            default: return .today
            }
        }
        return .today
    }()

    /// Push deep-link destination presented as a modal sheet over the tab bar.
    /// Mirrors Flutter's `handleNotificationActions` (master_model.dart): a
    /// tapped notification opens the referenced object regardless of which tab
    /// the user is on.
    @State private var pushDestination: NotificationTarget?

    /// Whether the "Gruppo locale" tab exists (flag on and signed in).
    @State private var localGroup = LocalGroupStore.shared

    /// Francobollo da confermare, arrivato da un link universale.
    @State private var stampClaim: PendingStamp?

    /// Slot shared with `AppDelegate` for cold-launch taps that arrive before
    /// this view is mounted (mirrors Flutter `getInitialMessage`). We observe
    /// `target` so a tap that lands the value while we're already alive also
    /// gets consumed without relying on `NotificationCenter` timing.
    @StateObject private var pendingDeepLink = PendingDeepLink.shared

    /// Local mirrors of `AudioPlayerService` state, bridged via `onReceive`
    /// /`onChange` so this view doesn't observe the audio service directly —
    /// that would re-render the whole TabView at the 10 Hz time-observer
    /// cadence and reset NavigationStack contents.
    @State private var hasAudioTrack: Bool = false
    @State private var isPresentingFullPlayer: Bool = false
    @Namespace private var nowPlayingNamespace

    /// Live-measured bottom inset of the iOS 26 floating tab bar
    /// (tab-bar pill height + home-indicator). Captured by reading
    /// `safeAreaInsets.bottom` from inside a Tab's content — at that depth
    /// the system includes the tab bar's footprint. The hardcoded 92pt is
    /// only the initial fallback before the first measurement arrives.
    @State private var tabBarBottomInset: CGFloat = 92

    /// Gap adjustment between the mini-player and the floating tab bar.
    /// The measured `safeAreaInsets.bottom` from inside a Tab includes a
    /// generous system padding above the floating tab bar (~30pt on iPhone),
    /// so we subtract to tuck the mini-player close to the tab bar
    /// Apple-Music-style.
    private let miniPlayerGap: CGFloat = -24

    var body: some View {
        ZStack(alignment: .bottom) {
        tabShell
        .task {
            // Ask for push permission once we're past auth + onboarding.
            // Non-blocking; the system dialog is owned by UNUserNotificationCenter.
            _ = await PushPermissionRequester.requestIfNeeded()
            // Se FCM ha già prodotto un token prima che il login finisse, lo
            // si pubblica adesso che l'id utente c'è. `ensureRegistered`
            // verifica contro il server, quindi copre anche il caso in cui il
            // device sia stato cancellato dall'elenco nel frattempo.
            await PushTokenStore.shared.ensureRegistered()
            // La versione dell'app al server. Qui e non dentro
            // `ensureRegistered`: quello esce subito se non c'e' un token push,
            // quindi chi ha negato le notifiche non riporterebbe mai niente.
            if let user = koin.auth.currentUser.value as? UserModel {
                let version = Bundle.main
                    .infoDictionary?["CFBundleShortVersionString"] as? String ?? ""
                try? await koin.metadata.syncAppVersion(userId: user.id, version: version)
            }
        }
        .onReceive(NotificationCenter.default.publisher(for: .mensaDeepLink)) { note in
            if let target = note.userInfo?[PushDeepLinkRouter.payloadKey] as? NotificationTarget {
                pushDestination = target
                _ = pendingDeepLink.consume()
            }
        }
        .onAppear {
            // Cold-launch path: AppDelegate stashed the target before
            // MainTabView was mounted (RootView was still on SplashView
            // while auth/onboarding evaluated). Drain it now.
            if let target = pendingDeepLink.consume() {
                pushDestination = target
            }
            if let stamp = pendingDeepLink.consumeStamp() {
                stampClaim = stamp
            }
        }
        .onChange(of: localGroup.available || !localGroup.availabilityKnown, initial: true) { _, mayShow in
            // The tab is gone (flag off, signed out, or never there for
            // `--initial-tab local_group`) while it was the one selected.
            if !mayShow, selectedTab == .localGroup {
                selectedTab = .today
            }
        }
        .onChange(of: pendingDeepLink.stamp) { _, newValue in
            if newValue != nil, let stamp = pendingDeepLink.consumeStamp() {
                stampClaim = stamp
            }
        }
        .sheet(item: $stampClaim) { claim in
            StampConfirmSheet(stampId: claim.stampId, code: claim.code) {
                stampClaim = nil
            }
        }
        .onDisappear {
            // Se la shell sparisce con una conferma ancora aperta (l'account e'
            // stato sospeso proprio ora), la richiesta torna in coda: la raccoglie
            // `AccountSuspendedView`, che la rimostra.
            if let open = pushDestination, open.isExAppConfirmation {
                pendingDeepLink.set(open)
            }
        }
        .onChange(of: pendingDeepLink.target) { _, newValue in
            // Belt-and-braces: any push tap that lands a target while we're
            // already alive gets consumed even if the NotificationCenter
            // publisher missed it (e.g. observer attached after the post).
            if let target = newValue {
                pushDestination = target
                _ = pendingDeepLink.consume()
            }
        }
        .sheet(item: $pushDestination) { target in
            // AccountConfirmationSheet is self-contained (brings its own
            // NavigationStack + presentationDetents) — present it directly
            // instead of wrapping in another NavigationStack.
            if target.isExAppConfirmation {
                ExAppConfirmationSheet(target: target, onDismiss: { pushDestination = nil })
            } else {
                NavigationStack {
                    pushDestinationView(for: target)
                }
            }
        }
        // Mini-player floats above the iOS 26 tab bar as a SIBLING of the
        // TabView inside this ZStack. The TabView itself receives NO modifier
        // change when audio state flips — only the sibling appears/disappears
        // — so NavigationStack state is preserved across playback events.
        // Hardcoded bottom inset (`miniPlayerBottomInset`) clears the floating
        // tab bar's visual footprint.
        // From iOS 26.1 the player is the tab bar's own accessory instead
        // (`MiniPlayerTabAccessory` on `tabShell`).
        if hasAudioTrack && !MiniPlayerTabAccessory.usesSystemAccessory {
            MiniAudioPlayer()
                .padding(.horizontal, 12)
                .padding(.bottom, tabBarBottomInset + miniPlayerGap)
                .transition(.move(edge: .bottom).combined(with: .opacity))
        }
        } // end ZStack
        .animation(.spring(response: 0.4, dampingFraction: 0.86), value: hasAudioTrack)
        .onPreferenceChange(TabBarBottomInsetKey.self) { newValue in
            if newValue > 0 && tabBarBottomInset != newValue {
                tabBarBottomInset = newValue
            }
        }
        .modifier(NowPlayingPresentation(
            isPresented: $isPresentingFullPlayer,
            namespace: nowPlayingNamespace
        ))
        .onReceive(
            AudioPlayerService.shared.$currentTrack
                .map { $0 != nil }
                .removeDuplicates()
        ) { active in
            hasAudioTrack = active
        }
        .onReceive(
            AudioPlayerService.shared.$isPresentingFullPlayer.removeDuplicates()
        ) { presenting in
            if isPresentingFullPlayer != presenting {
                isPresentingFullPlayer = presenting
            }
        }
        .onChange(of: isPresentingFullPlayer) { _, newValue in
            if AudioPlayerService.shared.isPresentingFullPlayer != newValue {
                AudioPlayerService.shared.isPresentingFullPlayer = newValue
            }
        }
    }

    /// The 4-tab shell. iOS 18+ uses the `Tab` builder (needed for the
    /// `.search` role and the iOS 26 floating bar); iOS 17 falls back to the
    /// classic `.tabItem`/`.tag` syntax, which renders the same tabs.
    @ViewBuilder
    private var tabShell: some View {
        if #available(iOS 18.0, *) {
            TabView(selection: $selectedTab) {
                Tab(tr("app.tab.today", fallback: "Oggi"), systemImage: "sparkles", value: AppTab.today) { // i18n
                    todayContent
                }
                Tab(tr("app.tab.discover", fallback: "Scopri"), systemImage: "square.grid.2x2", value: AppTab.discover) { // i18n
                    DiscoverView().collapsesSidebarWhenNarrow() // owns its NavigationSplitView
                }
                if localGroup.available {
                    Tab(tr("app.tab.local_group", fallback: "Gruppo locale"), systemImage: "mappin.and.ellipse", value: AppTab.localGroup) { // i18n
                        localGroupContent
                    }
                }
                Tab(tr("app.tab.search", fallback: "Cerca"), systemImage: "magnifyingglass", value: AppTab.search, role: .search) { // i18n
                    SearchView().collapsesSidebarWhenNarrow() // owns its NavigationSplitView
                }
                Tab(tr("app.tab.profile", fallback: "Profilo"), systemImage: "person.crop.circle", value: AppTab.profile) { // i18n
                    ProfileView().collapsesSidebarWhenNarrow() // owns its NavigationSplitView
                }
            }
            .modifier(SearchTabActivation())
            .modifier(MiniPlayerTabAccessory(isEnabled: hasAudioTrack))
        } else {
            TabView(selection: $selectedTab) {
                todayContent
                    .tabItem { Label(tr("app.tab.today", fallback: "Oggi"), systemImage: "sparkles") } // i18n
                    .tag(AppTab.today)
                DiscoverView().collapsesSidebarWhenNarrow() // owns its NavigationSplitView
                .tabItem { Label(tr("app.tab.discover", fallback: "Scopri"), systemImage: "square.grid.2x2") } // i18n
                .tag(AppTab.discover)
                if localGroup.available {
                    localGroupContent
                        .tabItem { Label(tr("app.tab.local_group", fallback: "Gruppo locale"), systemImage: "mappin.and.ellipse") } // i18n
                        .tag(AppTab.localGroup)
                }
                SearchView().collapsesSidebarWhenNarrow() // owns its NavigationSplitView
                .tabItem { Label(tr("app.tab.search", fallback: "Cerca"), systemImage: "magnifyingglass") } // i18n
                .tag(AppTab.search)
                ProfileView().collapsesSidebarWhenNarrow() // owns its NavigationSplitView
                .tabItem { Label(tr("app.tab.profile", fallback: "Profilo"), systemImage: "person.crop.circle") } // i18n
                .tag(AppTab.profile)
            }
        }
    }

    private var localGroupContent: some View {
        NavigationStack {
            LocalGroupView()
        }
    }

    private var todayContent: some View {
        NavigationStack {
            TodayView()
        }
        // Measure the bottom safe-area inset from inside a Tab — at
        // this depth `safeAreaInsets.bottom` includes the floating
        // tab bar's reserved footprint plus the home indicator,
        // which is exactly what we need to position the mini-player.
        .background(
            GeometryReader { proxy in
                Color.clear
                    .preference(
                        key: TabBarBottomInsetKey.self,
                        value: proxy.safeAreaInsets.bottom
                    )
            }
        )
    }

    @ViewBuilder
    private func pushDestinationView(for target: NotificationTarget) -> some View {
        switch target {
        case .event(let id):          EventDetailView(eventId: id)
        case .deal(let id):           DealDetailView(dealId: id)
        case .singleDocument(let id): DocumentDetailView(documentId: id)
        case .multipleDocuments:      AreaDocumentsView()
        case .ticketPurchase:         TicketsListView()
        case .paymentUpdateStatus:    ReceiptsListView()
        case .quid(let id):           QuidIssueView(issueId: Int64(id) ?? 0, issueName: "Quid")
        case .quidArticle(let id):    QuidArticleView(articleId: Int64(id) ?? 0)
        case .quidPdf(let id):        QuidPDFDeepLinkLoader(recordId: Int64(id) ?? 0)
        case .localOffice(let slug):  LocalOfficeBySlugLoader(slug: slug)
        case .accountConfirmation, .dataExportConfirmation:
            EmptyView() // handled directly in .sheet
        case .member(let id):         MemberDetailView(memberId: id)
        case .eventsList:             EventListView()
        case .developerMessage, .birthday, .wrap: EmptyView() // aperto da `openInPlace()`
        }
    }
}

/// Bubbles up the bottom safe-area inset measured from inside a Tab's
/// content. iOS 26 puts the floating tab bar inside the bottom safe area,
/// so this value equals `tab-bar pill height + home-indicator` and is
/// exactly the offset we need to float the mini-player above the tab bar.
private struct TabBarBottomInsetKey: PreferenceKey {
    static let defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) {
        let next = nextValue()
        if next > 0 { value = next }
    }
}

/// Selecting the Search tab activates its search field. That is also what
/// makes the tab prominent (`UITabBarController.prominentTabIdentifier`
/// falls back to a search tab with `automaticallyActivatesSearch`), so
/// iPhone Duo's vertical bar draws Search apart from the other tabs instead
/// of inside the same capsule.
private struct SearchTabActivation: ViewModifier {
    func body(content: Content) -> some View {
        if #available(iOS 26.0, *) {
            content.tabViewSearchActivation(.searchTabSelection)
        } else {
            content
        }
    }
}

// `NotificationTarget` is declared in `Features/Notifications/NotificationsListView.swift`
// and conforms to `Hashable`. We need `Identifiable` for `.sheet(item:)`.
extension NotificationTarget: Identifiable {
    public var id: String {
        switch self {
        case .event(let id):          return "event:\(id)"
        case .deal(let id):           return "deal:\(id)"
        case .singleDocument(let id): return "singleDocument:\(id)"
        case .multipleDocuments:      return "multipleDocuments"
        case .ticketPurchase:         return "ticketPurchase"
        case .paymentUpdateStatus:    return "paymentUpdateStatus"
        case .quid(let id):           return "quid:\(id)"
        case .quidArticle(let id):    return "quidArticle:\(id)"
        case .quidPdf(let id):        return "quidPdf:\(id)"
        case .localOffice(let slug):  return "localOffice:\(slug)"
        case .accountConfirmation(let appId, _, _): return "accountConfirmation:\(appId)"
        case .dataExportConfirmation(let requestId, _, _, _, _): return "dataExportConfirmation:\(requestId)"
        case .member(let id):         return "member:\(id)"
        case .developerMessage:       return "developerMessage"
        case .birthday:               return "birthday"
        case .wrap(let id):           return "wrap:\(id)"
        case .eventsList:             return "eventsList"
        }
    }
}
