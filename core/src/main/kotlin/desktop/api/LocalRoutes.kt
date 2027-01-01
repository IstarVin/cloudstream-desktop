package desktop.api

import desktop.local.LocalFolder
import desktop.local.LocalKind
import desktop.local.LocalLibrary
import desktop.local.LocalSort
import desktop.local.TitleKind
import desktop.local.Tmdb
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.plugins.partialcontent.PartialContent
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondFile
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The library of files on this server (desktop.local): its folders and the files themselves. Each change answers with what `GET /local` says after it. */
internal fun Route.localRoutes(local: LocalLibrary) = route("/local") {
    get { call.respond(local.dto()) }
    post("/scan") {
        local.scan()
        call.respond(local.dto())
    }
    post("/folders") {
        val req = call.receive<LocalFolderRequest>()
        local.addFolder(req.location, req.name, LocalKind.of(req.kind))
        call.respond(local.dto())
    }
    put("/folders/order") {
        local.orderFolders(call.receive<List<Long>>())
        call.respond(local.dto())
    }
    put("/folders/{id}") {
        val change = call.receive<LocalFolderChange>()
        local.saveFolder(call.id()) { f ->
            f.copy(
                name = change.name ?: f.name, kind = change.kind?.let(LocalKind::of) ?: f.kind, onHome = change.onHome ?: f.onHome,
                sort = change.sort?.let(LocalSort::of) ?: f.sort, wide = change.wide ?: f.wide,
            )
        }
        call.respond(local.dto())
    }
    delete("/folders/{id}") {
        local.deleteFolder(call.id())
        call.respond(local.dto())
    }
    get("/browse") {
        val place = withContext(Dispatchers.IO) { local.browse(call.request.queryParameters["at"]) }
        call.respond(LocalPlaceDto(place.location, place.parent, place.folders.map { LocalPlaceDto.LocalPlace(it.name, it.location) }))
    }
    get("/titles") { call.respond(local.titles(call.request.queryParameters["match"] == "unsure")) }
    get("/titles/{id}/matches") {
        val query = call.request.queryParameters
        call.respond(local.candidates(call.id(), query["q"], query["year"]?.toIntOrNull()).map { LocalMatchDto(it.id, it.called, it.year, Tmdb.image(it.posterPath, "w185"), it.overview) })
    }
    put("/titles/{id}/match") {
        val req = call.receive<LocalMatchRequest>()
        if (req.again) local.lookUpAgain(call.id()) else local.pick(call.id(), req.tmdbId)
        call.respond(local.dto())
    }
    get("/thumbnails/{id}") {
        val picture = local.thumbnail(call.id()) ?: throw NotFound("There is no picture of that video")
        // Another video has another address.
        call.response.header(HttpHeaders.CacheControl, "private, max-age=31536000, immutable")
        call.respondFile(picture)
    }
    route("/files/{id}") {
        install(PartialContent)
        get { call.respondSaved(local.file(call.id()) ?: throw NotFound("That file is gone, or its drive isn't connected")) }
    }
}

private fun ApplicationCall.id(): Long = parameters["id"]?.toLongOrNull() ?: throw IllegalArgumentException("Bad id")

private fun LocalLibrary.dto(): LocalLibraryDto {
    // First, so that what follows is no older than it: "done" has to come with what was found.
    val busy = scanning
    val tmdb = tmdbState.run { LocalTmdbDto(key, error, left, matched, unsure) }
    return LocalLibraryDto(folders.map { dto(it) }, busy, tmdb, browsable, version)
}

private fun LocalLibrary.titles(unsure: Boolean): List<LocalTitleDto> {
    val files = examples()
    return known(unsure).mapNotNull { t ->
        val file = files[t.id] ?: return@mapNotNull null
        val found = t.tmdbId?.let { id -> detailsOf(t.id)?.let { LocalMatchDto(id, it.name, it.year, Tmdb.image(it.poster, "w185")) } }
        LocalTitleDto(t.id, t.name, t.year, t.kind == TitleKind.SHOW, file.path, t.match.name.lowercase(), found)
    }
}

private fun LocalLibrary.dto(f: LocalFolder) =
    LocalFolderDto(f.id, storage.where(f.location), f.name, f.kind.id, f.onHome, f.sort.id, f.wide, count(f.id), f.scanned, f.error)
