package it.mensa.shared.model

import kotlinx.serialization.Serializable

/**
 * Il wrap: il recap di fine anno del socio, una pagina HTML che il server
 * manda gia' riempita con i suoi dati (`GET /api/cs/wrap/{id}/html`). Qui c'e'
 * solo quello che serve all'app per sapere che ce n'e' uno e per mostrarne la
 * scheda in Home.
 *
 * `start` e `end` restano testo RFC3339 come arrivano: l'app non li usa per
 * decidere niente (lo decide il server), e un formato inatteso non deve far
 * sparire la scheda.
 */
@Serializable
data class WrapInfo(
    val id: String = "",
    val year: Int = 0,
    val title: String = "",
    val start: String = "",
    val end: String = "",
)

/** Risposta di `GET /api/cs/wrap`: `{"available":false}` se non c'e' niente da vedere. */
@Serializable
data class WrapAvailability(
    val available: Boolean = false,
    val wrap: WrapInfo? = null,
) {
    /** Il wrap da mostrare, solo se il server dice che c'e' e ha un id. */
    val current: WrapInfo?
        get() = wrap?.takeIf { available && it.id.isNotBlank() }
}
