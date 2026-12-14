package it.mensa.shared.api

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.HttpRequestData
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.headersOf
import io.ktor.serialization.kotlinx.json.json
import it.mensa.shared.api.endpoints.WrapApi
import it.mensa.shared.api.endpoints.WrapUnavailableException
import it.mensa.shared.model.WrapInfo
import it.mensa.shared.repository.WrapRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** Le due rotte del wrap (contratto §3) e la regola "la Home non si rompe". */
class WrapApiTest {

    private val jsonHeaders = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
    private val htmlHeaders = headersOf(HttpHeaders.ContentType, "text/html; charset=utf-8")

    private class Server(
        var availability: String = """{"available":false}""",
        var availabilityStatus: HttpStatusCode = HttpStatusCode.OK,
        var html: String = "<!doctype html><title>Wrap</title>",
        var htmlStatus: HttpStatusCode = HttpStatusCode.OK,
        var throwOnAvailability: Boolean = false,
    ) {
        val requests = mutableListOf<HttpRequestData>()
    }

    private fun client(server: Server) = HttpClient(MockEngine { request ->
        server.requests += request
        when {
            request.url.encodedPath == "/api/cs/wrap" -> {
                if (server.throwOnAvailability) error("rete giu'")
                respond(server.availability, server.availabilityStatus, jsonHeaders)
            }
            request.url.encodedPath.endsWith("/html") -> respond(server.html, server.htmlStatus, htmlHeaders)
            else -> respond("{}", HttpStatusCode.NotFound, jsonHeaders)
        }
    }) {
        // Come il client di produzione (`mensaDefaults`).
        expectSuccess = true
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }) }
        defaultRequest {
            url(ApiConfig.BASE_URL)
            contentType(ContentType.Application.Json)
        }
    }

    private fun repo(server: Server) = WrapRepository(WrapApi(client(server)))

    @Test
    fun availableWrapIsParsed() = runTest {
        val server = Server(
            availability = """{"available":true,"wrap":{"id":"w2026","year":2026,"title":"Il tuo 2026 in Mensa",""" +
                """"start":"2027-01-06T00:00:00Z","end":"2027-02-01T00:00:00Z","extra":1}}""",
        )
        val wrap = repo(server).current()
        assertEquals(WrapInfo("w2026", 2026, "Il tuo 2026 in Mensa", "2027-01-06T00:00:00Z", "2027-02-01T00:00:00Z"), wrap)
        assertEquals("GET", server.requests.single().method.value)
        assertEquals("svc.mensa.it", server.requests.single().url.host)
    }

    @Test
    fun notAvailableMeansNoCard() = runTest {
        assertNull(repo(Server(availability = """{"available":false}""")).current())
        // `available` vero ma senza wrap, o con un id vuoto: niente scheda.
        assertNull(repo(Server(availability = """{"available":true}""")).current())
        assertNull(repo(Server(availability = """{"available":true,"wrap":{"id":""}}""")).current())
        // Un wrap senza `available` non basta.
        assertNull(repo(Server(availability = """{"wrap":{"id":"w1"}}""")).current())
    }

    @Test
    fun aNotFoundRouteHidesTheCardWithoutThrowing() = runTest {
        val server = Server(availability = """{"available":true,"wrap":{"id":"w1","title":"T"}}""")
        val repo = repo(server)
        assertEquals("w1", repo.current()?.id)
        server.availabilityStatus = HttpStatusCode.NotFound
        server.availability = """{"message":"not found"}"""
        assertNull(repo.current())
    }

    @Test
    fun aNetworkErrorKeepsWhatWasKnown() = runTest {
        val server = Server(availability = """{"available":true,"wrap":{"id":"w1","title":"T"}}""")
        val repo = repo(server)
        assertEquals("w1", repo.current()?.id)
        server.throwOnAvailability = true
        assertEquals("w1", repo.current()?.id)
        server.throwOnAvailability = false
        server.availabilityStatus = HttpStatusCode.InternalServerError
        assertEquals("w1", repo.current()?.id)
    }

    @Test
    fun malformedJsonDoesNotThrow() = runTest {
        assertNull(repo(Server(availability = "<html>proxy</html>")).current())
    }

    @Test
    fun htmlIsReturnedAsText() = runTest {
        val server = Server(html = "<!doctype html><p>Ciao Matteo, 12 timbri</p>")
        val html = WrapApi(client(server)).html("w 1/x")
        assertEquals("<!doctype html><p>Ciao Matteo, 12 timbri</p>", html)
        // L'id finisce nel percorso codificato, non apre altre rotte.
        assertEquals("/api/cs/wrap/w%201%2Fx/html", server.requests.single().url.encodedPath)
    }

    @Test
    fun htmlNotFoundIsUnavailableAndHidesTheCard() = runTest {
        val server = Server(
            availability = """{"available":true,"wrap":{"id":"w1","title":"T"}}""",
            htmlStatus = HttpStatusCode.NotFound,
        )
        val repo = repo(server)
        repo.current()
        val e = assertFailsWith<WrapUnavailableException> { repo.html("w1") }
        assertEquals("w1", e.wrapId)
        assertNull(repo.observeCurrent().first())
    }

    @Test
    fun htmlServerErrorIsNotUnavailable() = runTest {
        val server = Server(htmlStatus = HttpStatusCode.InternalServerError)
        val e = runCatching { WrapApi(client(server)).html("w1") }.exceptionOrNull()
        assertEquals(false, e is WrapUnavailableException)
        assertEquals(true, e != null)
    }

    @Test
    fun baseUrlIsTheServerOrigin() {
        assertEquals(ApiConfig.BASE_URL, repo(Server()).baseUrl)
    }

}
