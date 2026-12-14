import Foundation
import Shared

/// Shared date helpers used across the Events module.
enum EventDateUtil {
    // Calcolati e non `static let`: un formatter tenuto la prima volta
    // resterebbe nella lingua di allora. La cache per lingua e' in `AppLocale`.
    static var fullFormatter: DateFormatter { AppLocale.dateFormatter(date: .full, time: .short) }

    static var mediumFormatter: DateFormatter { AppLocale.dateFormatter(date: .medium, time: .short) }

    /// Giorno e mese abbreviato ("12 mar", "Mar 12").
    static var dayMonthFormatter: DateFormatter { AppLocale.dateFormatter(template: "dMMM") }

    static var timeFormatter: DateFormatter { AppLocale.dateFormatter(date: .none, time: .short) }

    static func date(_ instant: Kotlinx_datetimeInstant) -> Date {
        Date(timeIntervalSince1970: Double(instant.epochSeconds))
    }

    /// True quando l'evento è concluso. Preferiamo `whenEnd` (la fine reale),
    /// ma se non è popolato (alcuni record legacy hanno solo `whenStart`)
    /// fallback su `whenStart`. Una giornata di tolleranza non serve: PB
    /// mantiene whenEnd sull'orario di chiusura e il confronto con `now`
    /// è preciso al secondo.
    static func isPast(_ event: EventModel) -> Bool {
        let now = Int64(Date().timeIntervalSince1970)
        let end = event.whenEnd.epochSeconds
        if end > 0 { return end < now }
        return event.whenStart.epochSeconds < now
    }
}
