package it.mensa.shared.text

/**
 * Pure-logic helpers ported from `LocalOfficeView.swift`.
 *
 * Kept in commonMain so all platforms (iOS / Android / desktop) share the same
 * formatting rules without relying on platform locale APIs (which are not
 * available in commonMain).
 */
object TextFormatters {
    /**
     * Mirrors the Swift `titleCase(_:)` helper:
     *
     *   s.split(separator: " ").map { word in
     *       first.uppercased() + rest.lowercased()
     *   }.joined(separator: " ")
     *
     * Note: Swift's `split(separator: " ")` drops empty subsequences, so multiple
     * consecutive spaces collapse. We replicate that with `split(' ').filter { it.isNotEmpty() }`.
     */
    fun titleCase(s: String): String =
        s.split(' ')
            .filter { it.isNotEmpty() }
            .joinToString(" ") { word ->
                val first = word.substring(0, 1).uppercase()
                val rest = word.substring(1).lowercase()
                first + rest
            }
}

// Qui c'era `DateFormatters.italianLongDate`, con mesi e giorni in italiano
// scritti a mano: le date per l'utente si formattano nelle app, nella lingua
// scelta in Profilo → Lingua (iOS `AppLocale`, Android `AppFormat`).
