import SwiftUI

extension View {
    /// The large title, allowed to wrap: office and region names are long
    /// ("Piemonte e Valle d'Aosta") and the system large title cuts them with
    /// an ellipsis. On iOS 26 the same title goes in the bar's large title
    /// slot (`ToolbarItemPlacement.largeTitle`, which takes precedence over
    /// `navigationTitle`) on up to two lines; the inline title on scroll and
    /// the back button keep `navigationTitle`, which the caller still sets.
    /// Earlier systems keep the system title. Nil leaves the system title.
    func wrappingLargeTitle(_ title: String?) -> some View {
        modifier(WrappingLargeTitle(title: title))
    }
}

private struct WrappingLargeTitle: ViewModifier {
    let title: String?

    func body(content: Content) -> some View {
        content.toolbar {
            if #available(iOS 26.0, *), let title {
                ToolbarItem(placement: .largeTitle) {
                    // The large title's look; a single word too long for the
                    // width shrinks a little instead of breaking.
                    Text(title)
                        .font(.largeTitle.bold())
                        .foregroundStyle(.primary)
                        .lineLimit(2)
                        .minimumScaleFactor(0.8)
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .accessibilityAddTraits(.isHeader)
                }
            }
        }
    }
}
