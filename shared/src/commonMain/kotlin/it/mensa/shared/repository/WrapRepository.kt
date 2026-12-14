package it.mensa.shared.repository

import it.mensa.shared.api.ApiConfig
import io.ktor.client.plugins.ClientRequestException
import it.mensa.shared.api.endpoints.WrapApi
import it.mensa.shared.api.endpoints.WrapUnavailableException
import it.mensa.shared.model.WrapInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Il wrap di fine anno: se ce n'e' uno da vedere (la scheda in Home) e la sua
 * pagina (il lettore a tutto schermo).
 *
 * Solo rete, niente database: la disponibilita' la decide il server a ogni
 * richiesta (finestra `start`/`end`, soci in anteprima) e la pagina non va
 * tenuta (`Cache-Control: no-store`).
 */
class WrapRepository(
    private val api: WrapApi,
) {
    private val _current = MutableStateFlow<WrapInfo?>(null)

    /**
     * L'origine del server, da usare come indirizzo base della vista web: cosi'
     * i percorsi assoluti degli asset (`/api/files/...`) si risolvono e le
     * immagini sono dello stesso host, quindi il canvas non resta "sporco".
     */
    val baseUrl: String get() = ApiConfig.BASE_URL

    /** L'ultimo wrap disponibile letto, null se non ce n'e'. */
    fun observeCurrent(): Flow<WrapInfo?> = _current.asStateFlow()

    /**
     * Chiede al server se c'e' un wrap da vedere. Non fallisce mai per la rete:
     * la Home non deve rompersi per una scheda in piu'. Con il server che
     * risponde "niente" (o 404) la scheda sparisce; con un errore di rete resta
     * quello che si sapeva prima.
     */
    @Throws(Exception::class)
    suspend fun current(): WrapInfo? {
        try {
            _current.value = api.availability().current
        } catch (e: CancellationException) {
            throw e
        } catch (_: ClientRequestException) {
            // 4xx: il server sa e dice di no (rotta assente su un server vecchio, 404).
            _current.value = null
        } catch (_: Exception) {
            // Rete, 5xx, JSON inatteso: si tiene quello che c'era.
        }
        return _current.value
    }

    /**
     * La pagina del wrap [id] per il socio.
     * @throws WrapUnavailableException se non e'
     * (piu') disponibile; in quel caso sparisce anche la scheda.
     */
    @Throws(Exception::class)
    suspend fun html(id: String): String {
        try {
            return api.html(id)
        } catch (e: WrapUnavailableException) {
            if (_current.value?.id == id) _current.value = null
            throw e
        }
    }
}
