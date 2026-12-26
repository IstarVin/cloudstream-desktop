package desktop

import desktop.api.NotFound
import desktop.api.PluginFailure
import desktop.api.commonErrors
import desktop.api.installJson
import desktop.links.ClientStreams
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.server.application.install
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals

class AnswersTest {
    @Test
    fun failuresAnswerWithTheCodesClientsActOn() = testApplication {
        val failures: Map<String, suspend () -> Unit> = mapOf(
            "missing" to { throw NotFound("No provider X") },
            "gone" to { throw ClientStreams.Gone("Unknown link") },
            "argument" to { throw IllegalArgumentException("Missing parameter q") },
            "body" to { throw BadRequestException("Bad body") },
            "plugin" to { throw PluginFailure("Site is down", Exception()) },
            "slow" to { withTimeout(1) { awaitCancellation() } },
            "other" to { throw IllegalStateException() },
        )
        application {
            installJson()
            this@application.install(StatusPages) { commonErrors() }
            routing { failures.forEach { (name, fail) -> get("/$name") { fail() } } }
        }
        val answers = failures.keys.associateWith { client.get("/$it").run { status.value to bodyAsText() } }
        assertEquals(
            mapOf(
                "missing" to (404 to """{"error":"No provider X"}"""),
                "gone" to (410 to """{"error":"Unknown link"}"""),
                "argument" to (400 to """{"error":"Missing parameter q"}"""),
                "body" to (400 to """{"error":"Bad body"}"""),
                "plugin" to (502 to """{"error":"Site is down"}"""),
                "slow" to (504 to """{"error":"The provider took too long"}"""),
                "other" to (500 to """{"error":"IllegalStateException"}"""),
            ),
            answers,
        )
    }
}
