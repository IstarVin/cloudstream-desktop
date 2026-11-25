package desktop

import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.HttpClient
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.server.application.install
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.compression.CompressionConfig
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CompressionTest {
    private val big = "x".repeat(4096)

    private fun ApplicationTestBuilder.app() {
        install(Compression, CompressionConfig::configureCompression)
        routing {
            get("/json") { call.respondText(big, ContentType.Application.Json) }
            get("/small") { call.respondText("{}", ContentType.Application.Json) }
            get("/sse") { call.respondText(big, ContentType.Text.EventStream) }
            get("/proxy/t/e") { call.respondText(big, ContentType.Text.Plain) }
            get("/api/auth/sessions") { call.respondText(big, ContentType.Application.Json) }
            get("/bin") { call.respondBytes(big.toByteArray(), ContentType.Application.OctetStream) }
            get("/video") { call.respondBytes(big.toByteArray(), ContentType.Video.MP4) }
        }
    }

    private suspend fun HttpClient.encoding(path: String) =
        get(path) { header(HttpHeaders.AcceptEncoding, "gzip") }.headers[HttpHeaders.ContentEncoding]

    @Test
    fun compressesLargeTextOnly() = testApplication {
        app()
        assertEquals("gzip", client.encoding("/json"))
        assertNull(client.encoding("/small"), "under the minimum size")
        assertNull(client.encoding("/sse"), "SSE must stay unbuffered")
        assertNull(client.encoding("/proxy/t/e"), "proxied media is never compressed")
        assertNull(client.encoding("/api/auth/sessions"), "responses with tokens are never compressed")
        assertNull(client.encoding("/bin"))
        assertNull(client.encoding("/video"))
    }
}
