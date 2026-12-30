package desktop.api

import desktop.links.ClientStreams
import desktop.sync.HubFailure
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPagesConfig
import io.ktor.server.request.uri
import io.ktor.server.response.respond
import io.ktor.util.cio.ChannelWriteException
import io.ktor.utils.io.ClosedByteChannelException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.isActive
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

private val log = LoggerFactory.getLogger("desktop.Server")

/** Bodies as JSON, the way the clients expect them. */
fun Application.installJson() {
    install(ContentNegotiation) {
        json(Json { encodeDefaults = true; ignoreUnknownKeys = true; explicitNulls = false })
    }
}

suspend fun ApplicationCall.respondError(status: HttpStatusCode, message: String?) = respond(status, mapOf("error" to message))

/** What a failed request answers on every host. The clients act on the codes: a 410 tells a player its links have expired. */
fun StatusPagesConfig.commonErrors() {
    exception<NotFound> { call, e -> call.respondError(HttpStatusCode.NotFound, e.message) }
    exception<ClientStreams.Gone> { call, e -> call.respondError(HttpStatusCode.Gone, e.message) }
    exception<IllegalArgumentException> { call, e -> call.respondError(HttpStatusCode.BadRequest, e.message) }
    exception<BadRequestException> { call, e -> call.respondError(HttpStatusCode.BadRequest, e.cause?.message ?: e.message) }
    exception<PluginFailure> { call, e -> call.respondError(HttpStatusCode.BadGateway, e.message) }
    exception<HubFailure> { call, e -> call.respondError(HttpStatusCode.BadGateway, e.message) }
    exception<TimeoutCancellationException> { call, _ -> call.respondError(HttpStatusCode.GatewayTimeout, "The provider took too long") }
    suspend fun failed(call: ApplicationCall, e: Throwable) {
        log.warn("Request {} failed", call.request.local.uri, e)
        call.respondError(HttpStatusCode.InternalServerError, e.message ?: e.javaClass.simpleName)
    }
    // The client left while it was being answered (a closed tab with an event stream, a player that skips), or the
    // server is stopping: nothing went wrong, and nobody is there to hear about it.
    exception<ChannelWriteException> { _, _ -> }
    exception<ClosedByteChannelException> { _, _ -> }
    exception<CancellationException> { call, e -> if (call.isActive) failed(call, e) }
    exception<Throwable> { call, e -> failed(call, e) }
}
