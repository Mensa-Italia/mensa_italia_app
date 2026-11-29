import Shared
import SwiftUI

/// Root of the "Gruppo locale" tab: the member's local office, built from
/// the blocks of the office page (`LocalOfficeBlocks.swift`) and of Today
/// (`TodayBlocks.swift`, `EventRowCard`, `DealCardView`), so it reads like
/// the rest of the app. The navigation title is the office on screen. Any
/// member can look at another office instead (the toolbar menu, or the
/// empty state's button for one with no office of their own); a notice over
/// the tab bar says the office is not theirs, with the way back to their own
/// when they have one. For the office's admins, the way
/// into the admin area. Mirrors Android `LocalGroupScreen`. Lives in the
/// tab's NavigationStack.
struct LocalGroupView: View {
    @State private var store = LocalGroupStore.shared
    @State private var appeared = false
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    /// The office picker sheet, from the menu and the empty states.
    @State private var showsOfficePicker = false

    var body: some View {
        content
            // The office on screen is the page's subject; "Gruppo locale" (also the
            // tab's name) only while there is none.
            .navigationTitle(store.snapshot?.office.name ?? tr("local_group.title", fallback: "Gruppo locale"))
            .wrappingLargeTitle(store.snapshot?.office.name)
            .cleanNavBar()
            // Only when there is nothing to show: `.task` reruns on every
            // return from a pushed screen. Pull to refresh does the rest.
            .task { if store.needsInitialLoad { await store.refresh() } }
            .localGroupDestinations()
            .toolbar {
                // Not during the very first load: there is no state yet to switch away from.
                if store.settled {
                    ToolbarItem(placement: .topBarTrailing) { officeMenu }
                }
            }
            .sheet(isPresented: $showsOfficePicker) {
                LocalGroupOfficePickerView()
            }
    }

    /// Every member: look at another office, or go back to their own. The
    /// board also reaches the whole association's figures from here.
    private var officeMenu: some View {
        Menu {
            Button {
                showsOfficePicker = true
            } label: {
                Label(tr("local_group.board.switch", fallback: "Cambia gruppo locale"), systemImage: "building.2")
            }
            if store.snapshot?.isBoard == true {
                NavigationLink(value: LocalGroupRoute.association) {
                    Label(tr("local_group.board.association", fallback: "Statistiche dell'associazione"), systemImage: "chart.bar.xaxis")
                }
            }
            if store.snapshot?.isOverride == true && store.hasHomeOffice {
                Button {
                    Task { await store.selectOffice(nil) }
                } label: {
                    Label(tr("local_group.board.back_to_mine", fallback: "Torna al mio gruppo locale"), systemImage: "arrow.uturn.backward")
                }
            }
        } label: {
            Image(systemName: "ellipsis.circle")
                .accessibilityLabel(Text(tr("local_group.board.menu", fallback: "Altre opzioni")))
        }
    }

    @ViewBuilder
    private var content: some View {
        let state = store.state
        if let snapshot = store.snapshot {
            page(snapshot, failed: state is LocalGroupStateFailed)
        } else if state is LocalGroupStateNoRegion {
            unavailable(tr("local_group.state.no_region_pick",
                           fallback: "Il registro soci non indica una regione italiana per te. Puoi comunque scegliere un gruppo locale da consultare."),
                        systemImage: "mappin.slash", action: .pickOffice)
        } else if state is LocalGroupStateNoOffice {
            unavailable(tr("local_group.state.no_office_pick",
                           fallback: "Non c'è un gruppo locale per la tua regione. Puoi comunque sceglierne uno da consultare."),
                        systemImage: "building.2", action: .pickOffice)
        } else if state is LocalGroupStateFailed {
            unavailable(tr("local_group.state.failed", fallback: "Non siamo riusciti a caricare il gruppo locale."),
                        systemImage: "wifi.exclamationmark", action: .retry)
        } else {
            LoadingDots()
        }
    }

    /// What the empty state's button does: reload after a failure, or let a
    /// member with no office of their own pick one to look at.
    private enum UnavailableAction {
        case retry
        case pickOffice
    }

    private func unavailable(_ message: String, systemImage: String, action: UnavailableAction) -> some View {
        ContentUnavailableView {
            Label(tr("local_group.title", fallback: "Gruppo locale"), systemImage: systemImage)
        } description: {
            Text(message)
        } actions: {
            switch action {
            case .retry:
                Button(tr("local_group.retry", fallback: "Riprova")) {
                    Task { await store.refresh() }
                }
                .buttonStyle(.bordered)
            case .pickOffice:
                Button(tr("local_group.pick_office", fallback: "Scegli un gruppo locale")) {
                    showsOfficePicker = true
                }
                .buttonStyle(.borderedProminent)
            }
        }
    }

    // MARK: - The office page

    /// Same composition as `LocalOfficeView.officeContent`: hero, intro, then
    /// the sections. The intro keeps only the bio: the title already names the office.
    private func page(_ snapshot: LocalGroupSnapshot, failed: Bool) -> some View {
        let showsNotice = snapshot.isOverride
        return ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                LocalOfficeHero(office: snapshot.office, inset: true)
                LocalOfficeIntro(office: snapshot.office, showsHeading: false)

                if failed {
                    block(0) {
                        Button {
                            Task { await store.refresh() }
                        } label: {
                            TodayEmptyState(
                                icon: "exclamationmark.triangle",
                                message: tr("local_group.state.failed", fallback: "Non siamo riusciti a caricare il gruppo locale.")
                                    + " " + tr("local_group.retry", fallback: "Riprova")
                            )
                        }
                        .buttonStyle(.plain)
                    }
                }

                if !snapshot.admins.isEmpty {
                    block(1) {
                        LocalOfficeAdminsSection(
                            admins: snapshot.admins,
                            title: tr("local_group.section.secretariat", fallback: "Segreteria"),
                            showsMail: true
                        )
                    }
                }

                // Only with a link to preview: a header over an empty block says nothing.
                if !LocalOfficeLinktreeSection.previewLinks(snapshot.links).isEmpty {
                    block(2) {
                        LocalOfficeLinktreeSection(
                            officeId: snapshot.office.id,
                            rows: snapshot.links,
                            title: tr("local_group.section.contacts", fallback: "Contatti")
                        )
                    }
                }

                if snapshot.ranking != nil || showsRegionMedals(snapshot) {
                    block(3) { rankingSection(snapshot) }
                }

                if let stats = snapshot.stats {
                    block(4) { membersSection(stats, officeId: snapshot.office.id) }
                }

                block(5) { nextEventSection(snapshot.nextEvent) }

                block(6) { dealsSection(snapshot.deals, regionKey: snapshot.regionKey) }

                if snapshot.isAdmin {
                    block(7) { adminSection(snapshot) }
                }

                Color.clear.frame(height: 40)
            }
        }
        .refreshableOnReconnect { await store.refresh() }
        // An inset, not an overlay: the page scrolls clear of the notice.
        .safeAreaInset(edge: .bottom) {
            if showsNotice {
                otherOfficeNotice(homeRegion: snapshot.homeRegion)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .animation(.snappy, value: showsNotice)
        .onAppear {
            withAnimation(.easeOut(duration: 0.35)) { appeared = true }
        }
    }

    /// While the tab shows an office that is not the member's own: a light
    /// reminder floating over the tab bar, in the mini player's shape (symbol,
    /// two lines, one trailing control on a glass capsule). A member with an
    /// office of their own gets the way back to it. A member with none (abroad)
    /// gets only the statement that they are not part of this group, with no
    /// control, so a screenshot of the page can't pass them off as one of its
    /// members. At accessibility sizes the button goes under the text and the
    /// capsule becomes a rounded card.
    private func otherOfficeNotice(homeRegion: String) -> some View {
        let stacked = dynamicTypeSize.isAccessibilitySize
        let hasHome = !homeRegion.isEmpty
        let layout = stacked
            ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8))
            : AnyLayout(HStackLayout(spacing: 12))
        return layout {
            HStack(spacing: 12) {
                Image(systemName: "mappin.and.ellipse")
                    .font(.body.weight(.semibold))
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 1) {
                    Text(hasHome
                         ? tr("local_group.other.notice", fallback: "Non è il tuo gruppo locale")
                         : tr("local_group.other.abroad_notice", fallback: "Sei un socio estero"))
                        .font(.subheadline.weight(.semibold))
                        .lineLimit(stacked ? nil : 1)
                    // The abroad statement wraps rather than lose its meaning to an ellipsis.
                    Text(hasHome
                         ? tr("local_group.other.yours", fallback: "Il tuo è {region}", ["region": homeRegion])
                         : tr("local_group.other.abroad_detail", fallback: "Consulti questo gruppo locale, non ne fai parte"))
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(stacked ? nil : (hasHome ? 1 : 2))
                        .truncationMode(.middle)
                        .fixedSize(horizontal: false, vertical: !hasHome)
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .accessibilityElement(children: .combine)

            if hasHome {
                Button(tr("local_group.board.back_short", fallback: "Torna al tuo")) {
                    Task { await store.selectOffice(nil) }
                }
                .buttonStyle(.bordered)
                .buttonBorderShape(.capsule)
                .controlSize(.small)
                // An explicit tint gives the bezel its tinted fill: the default grey one vanishes on glass.
                .tint(.accentColor)
                .fixedSize()
            }
        }
        .padding(.leading, 16)
        // The button sits closer to the edge, as the player's; text alone keeps the same margin on both sides.
        .padding(.trailing, hasHome ? 10 : 16)
        .padding(.vertical, 8)
        .frame(minHeight: 56)
        .compatGlass(cornerRadius: stacked ? 24 : 28)
        .padding(.horizontal, 12)
        .padding(.bottom, 8)
    }

    private func block<Content: View>(_ index: Int, @ViewBuilder content: @escaping () -> Content) -> some View {
        LocalOfficeSectionBlock(index: index, appeared: appeared, content: content)
    }

    /// A section of cards: the office page's title, then the content.
    private func section<Content: View>(_ title: String, @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            LocalOfficeSectionHeader(title: title)
            content()
        }
    }

    // MARK: Ranking and medals (rows of Today's membership card)

    /// The region medals row: with the feature on and the office's region known.
    private func showsRegionMedals(_ snapshot: LocalGroupSnapshot) -> Bool {
        koin.regionMedals.isEnabled && !snapshot.regionKey.isEmpty
    }

    /// The office's region on the regions' ranking, and its medals: both of
    /// the office on screen, never the member's own (for a member abroad
    /// there is none).
    private func rankingSection(_ snapshot: LocalGroupSnapshot) -> some View {
        section(tr("local_group.section.ranking", fallback: "Classifica e medaglie")) {
            VStack(spacing: 0) {
                if let ranking = snapshot.ranking {
                    NavigationLink(value: LocalGroupRoute.leaderboard) {
                        TodayMembershipRow(
                            icon: "trophy.fill",
                            color: .orange,
                            title: tr("local_group.ranking.position", fallback: "Posizione in classifica"),
                            detail: tr("local_group.ranking.points", fallback: "{0} punti",
                                       ["0": "\(Int(ranking.score.rounded()))"]),
                            value: "\(Int(ranking.position))°"
                        )
                    }
                    .buttonStyle(.plain)
                }

                if showsRegionMedals(snapshot) {
                    if snapshot.ranking != nil {
                        Divider().padding(.leading, 60)
                    }
                    NavigationLink(value: LocalGroupRoute.medals(regionKey: snapshot.regionKey, regionName: snapshot.office.name)) {
                        TodayMembershipRow(
                            icon: "medal.fill",
                            color: .yellow,
                            title: tr("local_group.medals", fallback: "Medaglie della regione")
                        )
                    }
                    .buttonStyle(.plain)
                }
            }
            .compatGlass(cornerRadius: 18)
        }
    }

    // MARK: Members

    private func membersSection(_ stats: LocalOfficeStatsModel, officeId: String) -> some View {
        section(tr("local_group.section.members", fallback: "Soci")) {
            VStack(spacing: 0) {
                TodayMembershipRow(
                    icon: "person.3.fill",
                    color: .indigo,
                    title: tr("local_group.members.active", fallback: "Iscritti in regione"),
                    value: "\(stats.membersActive)",
                    showsChevron: false
                )
                Divider().padding(.leading, 60)
                NavigationLink(value: LocalGroupRoute.newMembers(officeId: officeId)) {
                    TodayMembershipRow(
                        icon: "person.badge.plus",
                        color: .green,
                        title: tr("local_group.members.new_week", fallback: "Nuovi nell'ultima settimana"),
                        value: "\(stats.membersNew7d)"
                    )
                }
                .buttonStyle(.plain)
            }
            .compatGlass(cornerRadius: 18)
        }
    }

    // MARK: Next event (as Today's)

    private func nextEventSection(_ event: EventModel?) -> some View {
        section(tr("local_group.events.next", fallback: "Prossimo evento")) {
            if let event {
                NavigationLink(value: LocalGroupRoute.event(id: event.id)) {
                    EventRowCard(event: event)
                }
                .buttonStyle(.plain)
            } else {
                TodayEmptyState(icon: "calendar.badge.exclamationmark",
                                message: tr("local_group.events.none", fallback: "Nessun evento in programma"))
            }
            seeAll(tr("local_group.events.all", fallback: "Tutti gli eventi"), route: .allEvents)
        }
    }

    // MARK: Deals (as the deals list)

    private func dealsSection(_ deals: [DealModel], regionKey: String) -> some View {
        section(tr("local_group.section.deals", fallback: "Convenzioni")) {
            if deals.isEmpty {
                TodayEmptyState(icon: "tag.slash",
                                message: tr("local_group.deals.none", fallback: "Nessuna convenzione attiva in regione"))
            } else {
                LazyVStack(spacing: 10) {
                    ForEach(Array(deals.prefix(3)), id: \.id) { deal in
                        NavigationLink(value: LocalGroupRoute.deal(id: deal.id)) {
                            DealCardView(deal: deal)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
            seeAll(tr("local_group.deals.all", fallback: "Tutte le convenzioni"), route: .allDeals(regionKey: regionKey))
        }
    }

    // MARK: Admin area

    /// One card, no title above it: the row already says "Area segreteria".
    private func adminSection(_ snapshot: LocalGroupSnapshot) -> some View {
        NavigationLink(value: LocalGroupRoute.admin) {
            TodayMembershipRow(
                icon: "person.badge.key.fill",
                color: .purple,
                title: tr("local_group.admin.title", fallback: "Area segreteria"),
                detail: tr("local_group.admin.subtitle", fallback: "Soci, statistiche ed eventi della sede")
            )
        }
        .buttonStyle(.plain)
        .compatGlass(cornerRadius: 18)
    }

    /// Today's "Vedi tutte" line, in its own glass card under the section's content.
    private func seeAll(_ title: String, route: LocalGroupRoute) -> some View {
        NavigationLink(value: route) {
            TodaySeeAllRow(title: title)
        }
        .buttonStyle(.plain)
        .compatGlass(cornerRadius: 18)
    }
}
