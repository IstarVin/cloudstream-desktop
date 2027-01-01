package desktop.local

import desktop.api.NotFound
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/** Finds the titles of the library in TMDB, by their names or by the ids in those. */
class LocalMatcher(private val store: LocalStore, private val tmdb: Tmdb) {
    private val log = LoggerFactory.getLogger(LocalMatcher::class.java)

    /**
     * Looks up every title that is due, a few at a time, and calls [left] with how many there are still. An [java.io.IOException] says that
     * TMDB can't be asked now; what was found until then is saved.
     */
    suspend fun run(now: Long, left: (Int) -> Unit) = coroutineScope {
        val titles = store.titles()
        val files = filesOf(titles)
        val turns = Semaphore(AT_ONCE)
        val due = titles.filter { due(it, files[it.id].orEmpty(), now) }
        val open = AtomicInteger(due.size)
        left(due.size)
        due.map { t ->
            async {
                turns.withPermit {
                    try {
                        lookUp(t, files.getValue(t.id), now)
                    } catch (e: SerializationException) {
                        // One strange answer shouldn't keep the others from theirs.
                        log.warn("TMDB's answer about {} can't be read", t.name, e)
                        if (t.details == null) save(t, found(t, null, null, Match.UNSURE, now))
                    }
                }
                left(open.decrementAndGet())
            }
        }.awaitAll()
        Unit
    }

    /** The files of each title, with those of the titles that go under it. */
    private fun filesOf(titles: List<LocalTitle>): Map<Long, List<LocalFile>> {
        val own = store.files().groupBy { it.title }
        val under = titles.filter { it.sameAs != null }.groupBy { it.sameAs }
        return titles.associate { t -> t.id to own[t.id].orEmpty() + under[t.id].orEmpty().flatMap { own[it.id].orEmpty() } }
    }

    private fun due(t: LocalTitle, files: List<LocalFile>, now: Long): Boolean {
        if (t.kind == TitleKind.VIDEO || files.isEmpty()) return false
        return when (t.match) {
            Match.NONE -> false
            Match.NEW -> true
            // It may have been added since.
            Match.UNSURE -> now - t.checked > AGAIN_MS
            Match.AUTO, Match.PICKED -> {
                val d = t.details?.let(::read) ?: return true
                if (d.language != tmdb.language()) return true
                if (t.kind != TitleKind.SHOW) return false
                val unknown = files.filter { it.episode != null }.map { d.place(it.season ?: 1, it.episode!!) }.filter { (s, n) -> "${s}x$n" !in d.episodes }
                // Of a season that nobody asked about so far, or of one that TMDB may have more about by now.
                unknown.any { (s, _) -> s in d.seasons && d.episodes.keys.none { it.startsWith("${s}x") } } ||
                    (unknown.isNotEmpty() && now - t.checked > EPISODES_MS) || (d.running && now - t.checked > AGAIN_MS)
            }
        }
    }

    private suspend fun lookUp(t: LocalTitle, files: List<LocalFile>, now: Long) {
        val show = t.kind == TitleKind.SHOW
        val (id, match) = when {
            t.tmdbId != null && t.match != Match.NEW -> t.tmdbId to t.match
            t.tmdbHint != null -> t.tmdbHint to Match.PICKED
            else -> (t.imdbHint?.let { tmdb.find(show, it)?.id }?.let { it to Match.PICKED }) ?: (guess(show, t.name, t.year)?.let { it to Match.AUTO }) ?: (null to Match.UNSURE)
        }
        val details = id?.let { details(show, it, files) }
        if (details == null && id != null && id == t.tmdbId && t.details != null) return save(t, t.copy(checked = now))
        // An id in a file's name can be wrong: then its name has to do.
        if (details == null && match == Match.PICKED && id != t.tmdbId) {
            val other = guess(show, t.name, t.year)
            return save(t, found(t, other, other?.let { details(show, it, files) }, Match.AUTO, now))
        }
        save(t, found(t, id, details, match, now))
    }

    private fun found(t: LocalTitle, id: Int?, details: LocalDetails?, match: Match, now: Long) =
        if (id == null || details == null) t.copy(match = Match.UNSURE, tmdbId = null, details = null, checked = now)
        else t.copy(match = match, tmdbId = id, details = Json.encodeToString(details), checked = now)

    private suspend fun details(show: Boolean, id: Int, files: List<LocalFile>): LocalDetails? {
        val numbered = files.filter { it.episode != null }
        val d = tmdb.details(show, id, numbered.mapTo(HashSet()) { it.season ?: 1 }) ?: return null
        // Numbered through all seasons, so any of them may be needed.
        val through = d.seasons[1]?.let { first -> numbered.any { (it.season ?: 1) == 1 && it.episode!! > first } } == true
        return if (through) tmdb.details(show, id, null) ?: d else d
    }

    /** Makes the title [id] the one with [tmdbId], or none at all. */
    suspend fun pick(id: Long, tmdbId: Int?, now: Long = System.currentTimeMillis()) {
        val t = store.title(id) ?: throw NotFound("There is no such title")
        require(t.kind != TitleKind.VIDEO) { "This video stands for itself" }
        val details = tmdbId?.let { details(t.kind == TitleKind.SHOW, it, store.files().filter { f -> f.title == id }) ?: throw NotFound("TMDB has no title with that id") }
        store.db.transaction {
            // It counts whatever else happened to the title in the meantime.
            val current = store.title(id) ?: throw NotFound("There is no such title")
            store.saveTitle(if (details == null) current.copy(match = Match.NONE, tmdbId = null, details = null, checked = now) else found(current, tmdbId, details, Match.PICKED, now))
            if (current.tmdbId != tmdbId) regroup(id)
        }
    }

    /** What TMDB has for [query], which can also be an address there or an id on IMDb. */
    suspend fun search(kind: TitleKind, query: String, year: Int?): List<TmdbHit> {
        val show = kind == TitleKind.SHOW
        IMDB_ID.find(query)?.let { return listOfNotNull(tmdb.find(show, it.value)) }
        TMDB_PAGE.find(query)?.let { page ->
            val (type, id) = page.destructured
            if ((type == "tv") != show) return emptyList()
            return listOfNotNull(tmdb.details(show, id.toInt())?.let { TmdbHit(id.toInt(), title = it.name, releaseDate = it.year?.toString(), posterPath = it.poster, overview = it.plot) })
        }
        return tmdb.search(show, query, year)
    }

    /** Saves [after] unless someone changed the title while TMDB was asked about [before]. */
    private fun save(before: LocalTitle, after: LocalTitle) = store.db.transaction {
        val now = store.title(before.id) ?: return@transaction
        if (now.copy(sameAs = before.sameAs) != before) return@transaction
        store.saveTitle(after.copy(sameAs = now.sameAs))
        if (now.tmdbId != after.tmdbId) regroup(after.id)
    }

    /** Puts the title [id] under another one with the same entry in TMDB, if there is one, and on its own otherwise. */
    private fun regroup(id: Long) {
        val all = store.titles()
        val t = all.first { it.id == id }
        val under = all.filter { it.sameAs == id }
        if (under.isNotEmpty()) {
            // What is left without it stays together, and so does what was watched of that.
            val first = under.first()
            under.forEach { store.saveTitle(it.copy(sameAs = if (it.id == first.id) null else first.id)) }
            store.moveHistory(id, first.id)
        }
        val other = if (t.tmdbId == null) null else store.titles().firstOrNull { it.id != id && it.sameAs == null && it.kind == t.kind && it.tmdbId == t.tmdbId }
        if (other?.id == t.sameAs) return
        store.saveTitle(t.copy(sameAs = other?.id))
        if (other != null) store.moveHistory(id, other.id)
    }

    /** The id of the title called [name], null when none fits or several do: wrong pictures are worse than none. */
    internal suspend fun guess(show: Boolean, name: String, year: Int?): Int? {
        if (year == null) return choose(tmdb.search(show, name, null), name)?.id
        // A file can be dated by another country's release, and a show's by one of its later seasons.
        return choose(tmdb.search(show, name, year), name)?.id
            ?: tmdb.search(show, name, null).let { all -> choose(all.filter { it.year != null && (show || abs(it.year!! - year) <= 1) }, name, only = false) }?.id
            // The year was part of the name: `Wonder Woman 1984`.
            ?: choose(tmdb.search(show, "$name $year", null), "$name $year", only = false)?.id
    }

    private fun choose(hits: List<TmdbHit>, name: String, only: Boolean = true): TmdbHit? {
        val wanted = LocalNames.key(name)
        fun names(h: TmdbHit) = listOfNotNull(h.title, h.name, h.originalTitle, h.originalName)
        val exact = hits.filter { h -> names(h).any { LocalNames.key(it) == wanted } }
        // `Frieren` for `Frieren: Beyond Journey's End`.
        val begins = exact.ifEmpty { hits.filter { h -> names(h).any { ':' in it && LocalNames.key(it.substringBefore(':')) == wanted } } }
        // Names are used again and again, mostly by things nobody has heard of.
        val (first, second) = begins.sortedByDescending { it.votes }.let { it.firstOrNull() to it.getOrNull(1) }
        if (first != null) return first.takeIf { second == null || first.votes >= second.votes * CLEARLY }
        return if (only) hits.singleOrNull() else null
    }

    companion object {
        private val IMDB_ID = Regex("""\btt\d{6,10}\b""")
        private val TMDB_PAGE = Regex("""themoviedb\.org/(movie|tv)/(\d{1,9})""")
        private const val AT_ONCE = 4
        private const val CLEARLY = 5
        private const val AGAIN_MS = 7 * 24 * 3600_000L
        private const val EPISODES_MS = 24 * 3600_000L

        private val json = Json { ignoreUnknownKeys = true }
        fun read(details: String): LocalDetails? = try { json.decodeFromString<LocalDetails>(details) } catch (_: IllegalArgumentException) { null }
    }
}
