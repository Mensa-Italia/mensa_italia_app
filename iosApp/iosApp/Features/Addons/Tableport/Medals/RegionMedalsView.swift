import Shared
import SwiftUI

/// One region's medals and nothing else: no personal cabinet, no "Le mie /
/// La mia regione" switch. Any region, not only the member's: the "Gruppo
/// locale" tab opens it on the office on screen, which for a member
/// registered abroad is never their own. Drawn by `RegionMedalsBoard`, as
/// the cabinet's region page. Mirrors Android `RegionMedalsScreen`.
struct RegionMedalsView: View {
    /// The region as `RegionKey` normalizes it, as the server filters on it.
    let regionKey: String
    /// The page's title: the office's name for its region.
    let regionName: String

    @State private var content: RegionMedalsContent?
    @State private var failed = false
    @State private var selected: Medal?
    @State private var showInfo = false
    @State private var openSeasons = Set<Int>()

    var body: some View {
        ScrollView {
            if let content {
                VStack(spacing: 24) {
                    RegionMedalsBoard(content: content, openSeasons: $openSeasons) { selected = $0 }
                }
                .padding(.horizontal, 20)
                .padding(.top, 8)
                .padding(.bottom, 32)
            }
        }
        .overlay {
            if content == nil {
                if failed {
                    ContentUnavailableView {
                        Label(regionName, systemImage: "medal")
                    } description: {
                        Text(tr("medals.region.load_error", fallback: "Non riesco a leggere le medaglie della regione. Riprova più tardi."))
                    } actions: {
                        Button(tr("app.retry", fallback: "Riprova")) {
                            Task { await load() }
                        }
                        .buttonStyle(.bordered)
                    }
                } else {
                    ProgressView()
                }
            }
        }
        .navigationTitle(regionName)
        .wrappingLargeTitle(regionName)
        .navigationBarTitleDisplayMode(.large)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button { showInfo = true } label: {
                    Label(tr("leaderboard.how_it_works", fallback: "Come funziona"), systemImage: "info.circle")
                }
            }
        }
        .darkStage()
        .sheet(item: $selected) { medal in
            MedalShowcaseView(medal: medal)
        }
        .sheet(isPresented: $showInfo) { RegionMedalsInfoSheet() }
        .refreshable { await load() }
        // Once: `.task` reruns on every return from a pushed screen.
        .task { if content == nil { await load() } }
    }

    /// Reads the region's medals; a failure shows only while nothing was read before.
    private func load() async {
        do {
            content = RegionMedalsContent(try await koin.regionMedals.load(regionKey: regionKey))
            failed = false
        } catch {
            if error is CancellationError { return }
            failed = content == nil
        }
    }
}
