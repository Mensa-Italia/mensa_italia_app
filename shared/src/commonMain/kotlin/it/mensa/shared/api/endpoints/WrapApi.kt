package it.mensa.shared.api.endpoints

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.ClientRequestException
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.encodeURLPathPart
import io.ktor.utils.io.charsets.Charsets
import it.mensa.shared.model.WrapAvailability

/**
 * Il wrap non e' piu' disponibile per questo socio (`GET /api/cs/wrap/{id}/html`
 * risponde 404): finestra chiusa, o una notifica vecchia. La UI lo dice con
 * garbo invece di mostrare un errore di rete.
 */
class WrapUnavailableException(val wrapId: String) :
    Exception("Wrap $wrapId non disponibile")

/**
 * Le due rotte del wrap per il socio (contratto server/pagina/app, §3). Passano
 * dal client autenticato condiviso, quindi token, rinnovo e prova di integrita'
 * sono quelli di ogni altra richiesta.
 */
class WrapApi(private val client: HttpClient) {

    /** `GET /api/cs/wrap`: c'e' un wrap da vedere adesso? */
    @Throws(Exception::class)
    suspend fun availability(): WrapAvailability =
        client.get("/api/cs/wrap").body()

    /**
     * `GET /api/cs/wrap/{id}/html`: la pagina con le maniglie gia' riempite.
     * Il 404 diventa [WrapUnavailableException]; gli altri errori arrivano come
     * sono.
     */
    @Throws(Exception::class)
    suspend fun html(id: String): String {
        try {
            return client.get("/api/cs/wrap/${id.encodeURLPathPart()}/html")
                .bodyAsText(Charsets.UTF_8)
        } catch (e: ClientRequestException) {
            if (e.response.status.value == 404) throw WrapUnavailableException(id)
            throw e
        }
    }
}
