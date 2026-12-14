import SwiftUI
import Shared

/// I colori del marchio del wrap: gli stessi della pagina.
enum WrapPalette {
    static let deep = Color(red: 24 / 255, green: 66 / 255, blue: 149 / 255)      // #184295
    static let blue = Color(red: 41 / 255, green: 73 / 255, blue: 165 / 255)      // #2949A5
    static let sky = Color(red: 112 / 255, green: 209 / 255, blue: 242 / 255)     // #70D1F2
    static let lavender = Color(red: 147 / 255, green: 163 / 255, blue: 209 / 255) // #93A3D1
}

/// La scheda del wrap in Home, sotto la tessera: compare solo quando il server
/// dice che ce n'e' uno.
///
/// Struttura, angoli (18, come le altre schede della Home), tipografia
/// dinamica, pulsante e accessibilita' sono quelli di sistema; il pulsante
/// "Guarda" e' il Liquid Glass prominente di iOS 26, materiale sopra un
/// contenuto, dove il vetro ha senso. Di custom c'e' solo cio' che la fa
/// notare: il fondo con i colori del marchio che si muove piano, un riflesso
/// che passa ogni tanto, le barrette delle storie e il timbro. Con "Riduci
/// movimento" il fondo resta fermo. Testo bianco sul blu (contrasto oltre
/// 4,5:1), macchie di colore lontane dal testo, uguale in chiaro e in scuro
/// come la tessera. Mirrors Android `WrapCard`.
struct WrapCard: View {
    let wrap: WrapInfo
    let onOpen: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase
    @State private var onScreen = false

    private var animate: Bool { !reduceMotion && onScreen && scenePhase == .active }

    private var title: String {
        wrap.title.isEmpty ? tr("today.wrap.title", fallback: "Il tuo anno in Mensa") : wrap.title
    }

    var body: some View {
        // Un orologio solo per fondo e barrette: fermo, disegna il primo fotogramma.
        TimelineView(.animation(minimumInterval: 1.0 / 30, paused: !animate)) { context in
            let t = animate ? context.date.timeIntervalSinceReferenceDate : 0
            content(time: t)
                .background { WrapCardBackground(time: t, still: !animate) }
        }
        .clipShape(.rect(cornerRadius: 18))
        .overlay {
            RoundedRectangle(cornerRadius: 18)
                .strokeBorder(.white.opacity(0.18), lineWidth: 1)
        }
        .contentShape(.rect(cornerRadius: 18))
        .onTapGesture(perform: onOpen)
        .shadow(color: WrapPalette.deep.opacity(0.28), radius: 14, x: 0, y: 6)
        .onAppear { onScreen = true }
        .onDisappear { onScreen = false }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isButton)
        .accessibilityAction { onOpen() }
    }

    private func content(time: TimeInterval) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            WrapStoryBars(progress: animate ? (time.truncatingRemainder(dividingBy: 5) / 5) : 1)
            HStack(spacing: 14) {
                WrapStampBadge()
                VStack(alignment: .leading, spacing: 2) {
                    if wrap.year > 0 {
                        Text(tr("today.wrap.kicker", fallback: "Il tuo anno · {year}", ["year": "\(wrap.year)"]))
                            .font(.caption.weight(.semibold))
                            .foregroundStyle(WrapPalette.sky)
                    }
                    Text(title)
                        .font(.headline)
                        .foregroundStyle(.white)
                        .fixedSize(horizontal: false, vertical: true)
                    Text(tr("today.wrap.subtitle", fallback: "Timbri, eventi e compagni di viaggio: rivivi il tuo anno."))
                        .font(.subheadline)
                        .foregroundStyle(.white.opacity(0.88))
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 0)
            }
            Button(action: onOpen) {
                Label(tr("today.wrap.cta", fallback: "Guarda"), systemImage: "play.fill")
                    .font(.subheadline.weight(.semibold))
                    .foregroundStyle(WrapPalette.deep)
                    .padding(.horizontal, 6)
            }
            .compatGlassProminentButtonStyle()
            .tint(.white)
        }
        .padding(16)
        .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// Il fondo: il gradiente del marchio con due macchie (azzurro e lavanda) che
/// girano piano sulla destra, e ogni sette secondi un riflesso in diagonale.
private struct WrapCardBackground: View {
    let time: TimeInterval
    let still: Bool

    var body: some View {
        Canvas { ctx, size in
            let rect = CGRect(origin: .zero, size: size)
            ctx.fill(Path(rect), with: .linearGradient(
                Gradient(colors: [WrapPalette.deep, WrapPalette.blue]),
                startPoint: .zero,
                endPoint: CGPoint(x: size.width, y: size.height)
            ))
            let angle = still ? 0.9 : (time / 16).truncatingRemainder(dividingBy: 1) * 2 * .pi
            let reach = max(size.width, size.height)
            blob(ctx, color: WrapPalette.sky, radius: reach * 0.55, center: CGPoint(
                x: size.width * (0.86 + 0.06 * cos(angle)),
                y: size.height * (0.30 + 0.12 * sin(angle))
            ))
            blob(ctx, color: WrapPalette.lavender, radius: reach * 0.60, center: CGPoint(
                x: size.width * (0.70 + 0.08 * sin(angle)),
                y: size.height * (1.0 + 0.10 * cos(angle))
            ))
            // Il riflesso passa nel primo quinto del giro, poi la scheda riposa.
            guard !still else { return }
            let phase = (time / 7).truncatingRemainder(dividingBy: 1)
            guard phase < 0.2 else { return }
            let x = (phase / 0.2) * size.width * 1.6 - size.width * 0.3
            let band = size.width * 0.18
            ctx.fill(Path(rect), with: .linearGradient(
                Gradient(stops: [
                    .init(color: .clear, location: 0),
                    .init(color: .white.opacity(0.16), location: 0.5),
                    .init(color: .clear, location: 1)
                ]),
                startPoint: CGPoint(x: x - band, y: 0),
                endPoint: CGPoint(x: x + band, y: size.height * 0.35)
            ))
        }
        .accessibilityHidden(true)
    }

    private func blob(_ ctx: GraphicsContext, color: Color, radius: CGFloat, center: CGPoint) {
        let rect = CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2)
        ctx.fill(Path(ellipseIn: rect), with: .radialGradient(
            Gradient(colors: [color.opacity(0.26), .clear]),
            center: center,
            startRadius: 0,
            endRadius: radius
        ))
    }
}

/// Le barrette delle storie, come in cima alla pagina: la prima si riempie.
private struct WrapStoryBars: View {
    let progress: Double

    var body: some View {
        HStack(spacing: 4) {
            ForEach(0..<4, id: \.self) { index in
                GeometryReader { proxy in
                    ZStack(alignment: .leading) {
                        Capsule().fill(.white.opacity(0.3))
                        if index == 0 {
                            Capsule().fill(.white)
                                .frame(width: proxy.size.width * progress)
                        }
                    }
                }
            }
        }
        .frame(height: 3)
        .accessibilityHidden(true)
    }
}

/// Il timbro: un cerchio perforato, come quello del passaporto Tableport.
private struct WrapStampBadge: View {
    var body: some View {
        ZStack {
            Circle().fill(.white.opacity(0.14))
            Circle()
                .strokeBorder(.white.opacity(0.75), style: StrokeStyle(lineWidth: 1.5, dash: [3, 2.5]))
            Circle()
                .strokeBorder(WrapPalette.sky.opacity(0.5), lineWidth: 1.5)
                .padding(6)
            Image(systemName: "sparkles")
                .font(.system(size: 20, weight: .semibold))
                .foregroundStyle(.white)
        }
        .frame(width: 48, height: 48)
        .accessibilityHidden(true)
    }
}
