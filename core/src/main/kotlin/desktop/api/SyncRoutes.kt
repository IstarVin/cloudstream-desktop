package desktop.api

import desktop.sync.SyncKind
import desktop.sync.SyncService
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route

/** Sharing with other servers through a hub, see docs/SYNC.md. Each change answers with what `GET /sync` says after it. */
internal fun Route.syncRoutes(sync: SyncService) = route("/sync") {
    get { call.respond(sync.describe()) }
    post("/connect") {
        val req = call.receive<SyncConnectRequest>()
        sync.connect(req.url, req.key)
        call.respond(sync.describe())
    }
    post("/join") {
        val req = call.receive<SyncJoinRequest>()
        require(req.use == "hub" || req.use == "merge") { "use must be hub or merge" }
        sync.join(merge = req.use == "merge", prefer = if (req.keepProfiles) setOf(SyncKind.PROFILES) else emptySet())
        call.respond(sync.describe())
    }
    post("/now") {
        sync.exchange()
        call.respond(sync.describe())
    }
    post("/replace-hub") {
        sync.replaceHub()
        call.respond(sync.describe())
    }
    post("/restore") {
        sync.restore(call.receive<SyncRestoreRequest>().id)
        call.respond(sync.describe())
    }
    post("/disconnect") {
        sync.disconnect()
        call.respond(sync.describe())
    }
}
