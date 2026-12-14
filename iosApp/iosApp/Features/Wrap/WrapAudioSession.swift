import AVFoundation

/// La sessione audio mentre il wrap e' aperto.
///
/// La musica della pagina si deve sentire anche con l'interruttore silenzioso:
/// serve la categoria `.playback`. Alla chiusura si rimette la sessione com'era,
/// senza rompere quella del podcast (`AudioPlayerService`, `.playback` con
/// `.spokenAudio`): se un episodio e' caricato la sessione resta attiva, come
/// lui se l'aspetta (attiva la sessione una volta sola).
@MainActor
enum WrapAudioSession {
    private struct Saved {
        let category: AVAudioSession.Category
        let mode: AVAudioSession.Mode
        let options: AVAudioSession.CategoryOptions
    }

    private static var saved: Saved?

    static func begin() {
        guard saved == nil else { return }
        // Il wrap ha la sua musica: il podcast si ferma invece di sovrapporsi.
        // Non riparte da solo alla chiusura, come dopo una telefonata.
        AudioPlayerService.shared.pause()
        let session = AVAudioSession.sharedInstance()
        saved = Saved(category: session.category, mode: session.mode, options: session.categoryOptions)
        do {
            try session.setCategory(.playback, mode: .default, options: [])
            try session.setActive(true)
        } catch {
            // Un'altra app con la sessione esclusiva (una chiamata): la pagina
            // suona comunque appena si libera, o mostra "tocca per iniziare".
            _ = error
        }
    }

    static func end() {
        guard let previous = saved else { return }
        saved = nil
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(previous.category, mode: previous.mode, options: previous.options)
        if AudioPlayerService.shared.currentTrack == nil {
            // Ridà l'audio alle altre app (la musica che il socio ascoltava prima).
            try? session.setActive(false, options: .notifyOthersOnDeactivation)
        }
    }
}
