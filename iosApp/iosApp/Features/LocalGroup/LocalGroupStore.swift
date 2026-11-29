import Shared
import SwiftUI

/// The "Gruppo locale" tab's state, read once and shared by the tab bar
/// (whether the tab exists) and the tab's pages: the shared
/// `LocalGroupRepository`, which keeps the last snapshot per user.
@MainActor
@Observable
final class LocalGroupStore {
    static let shared = LocalGroupStore()

    private(set) var state: LocalGroupState = LocalGroupStateLoading.shared
    /// The `local_group_enabled` flag is on and a member is signed in (or the fixtures are on).
    private(set) var available = false
    /// True once `available` holds the repository's answer, not just the initial false.
    private(set) var availabilityKnown = false
    /// True once the repository published anything but its first `Loading`:
    /// from then on the toolbar menu stays, even on `NoRegion` / `NoOffice`
    /// (that is where a member registered abroad picks an office).
    private(set) var settled = false
    /// The office chosen with `selectOffice`, nil while the tab shows the
    /// member's own (or, with none, the empty state). Saved by the repository:
    /// after a restart it is the last choice.
    private(set) var selectedOfficeId: String?
    /// The member's own office, from the last snapshot that was not an
    /// override: `listOffices()` leaves it out, the association page names it.
    private(set) var ownOffice: LocalOfficeModel?
    private var subscriptions: [Closeable] = []

    private init() {
        subscriptions = [
            // `LocalGroupState` is a protocol in Swift (a Kotlin sealed
            // interface), so the flow is read as NSObject and cast.
            subscribeFlow(koin.localGroup.observe() as Kotlinx_coroutines_coreFlow) { [weak self] (value: NSObject) in
                guard let state = value as? LocalGroupState else { return }
                Task { @MainActor [weak self] in
                    self?.state = state
                    if !(state is LocalGroupStateLoading) { self?.settled = true }
                    if let ready = state as? LocalGroupStateReady, !ready.snapshot.isOverride {
                        self?.ownOffice = ready.snapshot.office
                    }
                }
            },
            subscribeFlow(koin.localGroup.observeAvailable() as Kotlinx_coroutines_coreFlow) { [weak self] (value: KotlinBoolean) in
                Task { @MainActor [weak self] in
                    self?.available = value.boolValue
                    self?.availabilityKnown = true
                }
            },
            subscribeOptionalFlow(koin.localGroup.observeSelectedOffice() as Kotlinx_coroutines_coreFlow) { [weak self] (value: NSString?) in
                Task { @MainActor [weak self] in self?.selectedOfficeId = value as String? }
            },
        ]
    }

    /// The snapshot to show: the ready one, or the cached one under an error.
    var snapshot: LocalGroupSnapshot? {
        if let ready = state as? LocalGroupStateReady { return ready.snapshot }
        if let failed = state as? LocalGroupStateFailed { return failed.cached }
        return nil
    }

    /// Nothing to show yet: still loading, or failed with no snapshot saved.
    var needsInitialLoad: Bool {
        if state is LocalGroupStateLoading { return true }
        if let failed = state as? LocalGroupStateFailed { return failed.cached == nil }
        return false
    }

    /// Rereads everything. Network errors end up in `state`, never here.
    func refresh() async {
        try? await koin.localGroup.refresh()
    }

    /// The region of the member's own office, "" when they have none (abroad,
    /// or no office for their region). The snapshot carries it even when it
    /// is of another office, which matters after a cold start on a restored
    /// choice: `ownOffice` is still nil then.
    var homeRegion: String {
        if let snapshot { return snapshot.homeRegion }
        guard let ownOffice else { return "" }
        let region = ownOffice.region.trimmingCharacters(in: .whitespaces)
        return region.isEmpty ? ownOffice.name.trimmingCharacters(in: .whitespaces) : region
    }

    /// The member has an office of their own to go back to: the picker's
    /// "Il mio gruppo locale" row and the banner's way back depend on it.
    var hasHomeOffice: Bool { !homeRegion.isEmpty }

    /// Any member: shows `id`'s office in the tab instead of their own (nil
    /// goes back to it, or to the empty state for a member with none). The
    /// repository saves the choice. Errors end up in `state`, as for `refresh`.
    func selectOffice(_ id: String?) async {
        try? await koin.localGroup.selectOffice(officeId: id)
    }
}

/// Shared helpers of the "Gruppo locale" pages.
enum LocalGroupFormat {
    /// "2026-11-03" -> "03/11/2026"; the raw text when it isn't a date.
    static func day(_ iso: String) -> String {
        let parts = iso.prefix(10).split(separator: "-")
        guard parts.count == 3 else { return iso }
        return "\(parts[2])/\(parts[1])/\(parts[0])"
    }

    /// The label of a member's movement.
    static func changeLabel(_ change: MemberChangeModel) -> String {
        switch change.changeKind {
        case MemberChangeKind.joined: tr("local_group.change.joined", fallback: "Nuovo socio")
        case MemberChangeKind.movedIn: tr("local_group.change.moved_in", fallback: "Arrivato da altra regione")
        case MemberChangeKind.left: tr("local_group.change.left", fallback: "Non rinnovato")
        case MemberChangeKind.movedOut: tr("local_group.change.moved_out", fallback: "Trasferito in altra regione")
        default: change.kind
        }
    }
}
