package desktop.local

import com.lagradost.cloudstream3.app
import desktop.api.NotFound
import desktop.api.PluginFailure
import desktop.config.Settings
import desktop.db.Database
import desktop.download.SavedFile
import desktop.plugins.ModuleInfo
import desktop.plugins.PluginHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/**
 * The films and shows in folders on this server. It keeps the tables up to date with the folders, and puts them together to what the
 * source [LocalProvider] shows.
 */
class LocalLibrary(
    db: Database,
    private val settings: Settings,
    val storage: LocalStorage,
    /** Where TMDB is, for tests. */
    tmdb: String = Tmdb.API,
    /** For the videos that have no picture; null where none can be taken. */
    private val thumbnails: Thumbnails? = null,
    /** Answers for TMDB when it can't be asked, see [Tmdb]. */
    tmdbMirror: String? = Tmdb.MIRROR.takeIf { tmdb == Tmdb.API },
    /** Where a player gets the file with an id. */
    val address: (file: Long) -> Address,
) {
    class Address(val url: String, val headers: Map<String, String> = emptyMap())

    /** One section on Home: a [folder], or without one what came last to all of them. */
    class Section(val name: String, val folder: Long?, val wide: Boolean, val sort: LocalSort)

    /** An episode with all its files. [key] is its part of the data that names it. */
    class Episode(val key: String, val season: Int, val number: Int?, val name: String?, val files: List<LocalFile>, val details: LocalDetails.Episode? = null)

    /** A title as people see it, with everything that goes under it. */
    class Title(val id: Long, val kind: TitleKind, private val called: String, private val dated: Int?, val files: List<LocalFile>, val details: LocalDetails?) {
        val name = details?.name ?: called
        val year = details?.year ?: dated
        val added = files.maxOf { it.added }
        val folders = files.mapTo(HashSet()) { it.folder }
        /** Every name it can be searched by. */
        val searched = setOfNotNull(name, called, details?.originalName).map(LocalNames::key)
        /** The file to take a picture from: of a show its first episode's, and not that of something extra. */
        val pictured get() = (episodes.firstOrNull { it.season > 0 } ?: episodes.firstOrNull())?.files?.first() ?: files.first()
        /** Without the article, which nobody looks for a name under. */
        val sortedAs = name.lowercase().replace(Regex("^(?:the|an?) (?=.)"), "")

        val episodes: List<Episode> by lazy {
            if (kind != TitleKind.SHOW) return@lazy emptyList()
            val (numbered, others) = files.partition { it.episode != null }
            numbered.groupBy { (it.season ?: 1) to it.episode!! }.map { (at, files) ->
                val (season, number) = at
                val last = files.firstNotNullOfOrNull { it.lastEpisode }
                val (inSeason, place) = details?.place(season, number) ?: at
                val about = (place..place + (last?.minus(number)?.coerceIn(0, 50) ?: 0)).map { details?.episodes?.get("${inSeason}x$it") }
                val name = about.map { it?.name ?: return@map null }.takeIf { null !in it }?.joinToString(" / ")
                    ?: files.firstNotNullOfOrNull { it.episodeName } ?: last?.let { "Episodes $number–$it" }
                // The key stays that of the file, or what was watched would be lost with the next match.
                Episode("${season}x$number", inSeason, place, name, files, about.first())
            }.sortedWith(compareBy({ it.season }, { it.number })) +
                others.sortedBy { it.path.lowercase() }.map { Episode("f${it.id}", it.season ?: 0, null, it.episodeName ?: it.name, listOf(it)) }
        }
    }

    private class Snapshot(
        val folders: List<LocalFolder>, val titles: Map<Long, Title>, val all: Map<Long, LocalTitle>, val files: Map<Long, LocalFile>,
        /** By the title, with the JSON each was read from. */
        val details: Map<Long, Pair<String, LocalDetails>>,
    ) {
        /** Titles that have files and that TMDB could know. */
        val known = files.values.mapTo(HashSet()) { it.title }.mapNotNull { all[it] }.filter { it.kind != TitleKind.VIDEO }
        val unsure = known.count { it.match == Match.UNSURE }
    }

    private val log = LoggerFactory.getLogger(LocalLibrary::class.java)
    val store = LocalStore(db)
    private val scanner = LocalScanner(store, storage)
    private val api = LocalProvider(this)
    private val provider = PluginHost.Provider(
        api, PluginHost.Record(ModuleInfo(LocalProvider.ID, null, "Videos in folders on this server", null, emptyList(), null, 1)).apply { status = PluginHost.Status.LOADED }, LocalProvider.ID,
    )

    /** Called when titles or sections are different from before. */
    @Volatile var onChanged: () -> Unit = {}

    /** From the time, so that it is another one after a restart too. */
    private val changes = AtomicLong(System.currentTimeMillis())
    /** Another number whenever titles or sections are different from before. */
    val version get() = changes.get()

    @Volatile private var snapshot: Snapshot? = null
    /** The one before, whose details needn't be read from JSON again. */
    private var last: Snapshot? = null
    private fun now(): Snapshot = snapshot ?: synchronized(this) { snapshot ?: read().also { snapshot = it; last = it } }

    private fun read(): Snapshot = store.db.transaction {
        val titles = store.titles().associateBy { it.id }
        val files = store.files()
        val known = last?.details.orEmpty()
        val details = HashMap<Long, Pair<String, LocalDetails>>()
        if (settings.bool(Settings.LOCAL_TMDB)) for (t in titles.values) {
            val json = t.details ?: continue
            details[t.id] = known[t.id]?.takeIf { it.first == json } ?: LocalMatcher.read(json)?.let { json to it } ?: continue
        }
        val shown = files.groupBy { titles[it.title]?.shownAs ?: it.title }.mapNotNull { (id, files) ->
            val t = titles[id] ?: return@mapNotNull null
            // Each that goes under it may have been asked about other seasons.
            val about = (listOf(id) + files.map { it.title }).distinct().mapNotNull { details[it]?.second }
            val merged = about.firstOrNull()?.let { d -> if (about.size == 1) d else d.copy(episodes = about.fold(emptyMap()) { all, one -> one.episodes + all }) }
            Title(id, t.kind, t.name, t.year, files.sortedByDescending { f -> f.quality ?: 0 }, merged)
        }
        Snapshot(store.folders(), shown.associateBy { it.id }, titles, files.associateBy { it.id }, details)
    }

    /** What was read from the tables is out of date. */
    private fun changed() {
        synchronized(this) { snapshot = null }
        announce()
    }

    private fun announce() {
        onChanged()
        // Last, so that whoever sees the new number doesn't get what was kept from before.
        changes.incrementAndGet()
    }

    /** The source, once there is a folder to show. */
    fun providers(): List<PluginHost.Provider> = if (now().folders.isEmpty()) emptyList() else listOf(provider)

    val folders: List<LocalFolder> get() = now().folders
    fun count(folder: Long) = now().titles.values.count { folder in it.folders }

    fun sections(): List<Section> = buildList {
        val folders = folders
        // With a single folder its own section says the same.
        if (folders.size > 1 && settings.bool(Settings.LOCAL_RECENT)) add(Section("Recently added", null, wide = false, LocalSort.ADDED))
        folders.filter { it.onHome }.mapTo(this) { Section(it.name, it.id, it.wide, it.sort) }
    }

    fun titlesIn(section: Section): List<Title> {
        val titles = now().titles.values.filter { section.folder == null || section.folder in it.folders }
        val byName = compareBy<Title>({ it.sortedAs }, { it.year }, { it.id })
        return titles.sortedWith(
            when (section.sort) {
                LocalSort.ADDED -> compareByDescending<Title> { it.added }.then(byName)
                LocalSort.NAME -> byName
                LocalSort.YEAR -> compareByDescending<Title> { it.year ?: 0 }.then(byName)
            },
        )
    }

    fun search(query: String): List<Title> {
        val wanted = LocalNames.key(query).ifEmpty { return emptyList() }
        return now().titles.values.filter { t -> t.searched.any { wanted in it } }.sortedWith(compareBy({ t -> t.searched.none { it.startsWith(wanted) } }, { it.sortedAs }, { it.year }))
    }

    /** The title with [id], or the one that is shown in its place. */
    fun title(id: Long): Title? = now().run { titles[all[id]?.shownAs ?: id] }

    /** The files of a film or an episode, by the data that the source gave for it. */
    fun filesOf(data: String): List<LocalFile> {
        val title = LocalProvider.titleId(data)?.let(::title) ?: return emptyList()
        return if (title.kind == TitleKind.SHOW) title.episodes.firstOrNull { it.key == data.substringAfter('/', "") }?.files.orEmpty() else title.files
    }

    fun isThere(file: LocalFile): Boolean = storage.file(file.location) != null

    /** The video with [id] to read from, null when it isn't there (now). */
    fun file(id: Long): SavedFile? = now().files[id]?.let { storage.file(it.location) }

    /** The address of the picture taken from [file], null where none are. It may turn out that none can be. */
    fun thumbnailUrl(file: LocalFile): String? = thumbnails?.let { "/api/local/thumbnails/${file.id}?v=${Thumbnails.version(file)}" }

    /** That picture of the video with [id], made now if it wasn't before. */
    suspend fun thumbnail(id: Long): File? = now().files[id]?.let { f -> thumbnails?.of(f) { isThere(f) } }

    /** The subtitle file that [LocalProvider] named [url], null when it isn't one of its. */
    fun subtitle(url: String): SavedFile? {
        if (!url.startsWith(LocalProvider.SUBTITLE)) return null
        val (file, index) = url.removePrefix(LocalProvider.SUBTITLE).split('/', limit = 3).takeIf { it.size == 3 } ?: return null
        return file.toLongOrNull()?.let { now().files[it] }?.subtitles?.getOrNull(index.toIntOrNull() ?: return null)?.let { storage.file(it.location) }
    }

    /** A folder somebody looks into for one to add, or without a location where to start. */
    class Place(val location: String?, val parent: String?, val folders: List<LocalStorage.Item>)

    val browsable get() = storage.places != null

    /** The folders in the one at [location], by default the places where they can be. */
    fun browse(location: String?): Place {
        val places = storage.places ?: throw NotFound("Folders can't be looked through here")
        // With one place there is nothing to choose yet.
        val at = location?.let(storage::check) ?: places.singleOrNull()?.location ?: return Place(null, null, places)
        val folders = try {
            storage.children(at)
        } catch (e: IOException) {
            throw IllegalArgumentException("That folder can't be read", e)
        }.filter { it.isFolder && !it.name.startsWith('.') }.sortedBy { it.name.lowercase() }
        return Place(at, storage.parent(at), folders)
    }

    // ---- the folders -----------------------------------------------------------------------------------------------

    fun addFolder(location: String, name: String?, kind: LocalKind): LocalFolder {
        val at = storage.check(location)
        val id = storage.identity(at)
        require(store.folders().none { storage.identity(it.location) == id }) { "That folder is in the library already" }
        return store.addFolder(at, named(name ?: storage.name(at)), kind).also { changed(); scan() }
    }

    fun saveFolder(id: Long, change: (LocalFolder) -> LocalFolder): LocalFolder {
        val (before, after) = store.db.transaction {
            val before = store.folders().firstOrNull { it.id == id } ?: throw NotFound("There is no such folder")
            val after = change(before).let { it.copy(name = named(it.name)) }
            store.saveFolder(after)
            before to after
        }
        changed()
        if (before.kind != after.kind) scan()
        return after
    }

    private fun named(name: String) = name.trim().also { require(it.length in 1..80) { "A section's name has 1 to 80 characters" } }

    fun deleteFolder(id: Long) {
        val location = store.folders().firstOrNull { it.id == id }?.location
        store.deleteFolder(id)
        changed()
        location?.let(storage::release)
        // Its files may belong to a folder around it.
        scan()
    }

    fun orderFolders(ids: List<Long>) {
        store.orderFolders(ids)
        changed()
    }

    // ---- reading them ----------------------------------------------------------------------------------------------

    private val wanted = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var reading = false
    @Volatile private var waiting = false
    /** Whether the folders are being read or are about to be, or what was found is about to be looked up. */
    val scanning get() = reading || waiting || toLookUp

    /** Reads the folders soon; one more time when that is going on already. */
    fun scan() {
        waiting = true
        wanted.trySend(Unit)
    }

    /** Reads the folders now, as often as somebody asks for it, and every [everyMs]. */
    fun start(scope: CoroutineScope, everyMs: Long = EVERY_MS) {
        settings.onChange {
            if (it == Settings.LOCAL_RECENT || it == Settings.LOCAL_TMDB) changed()
            if (it in TMDB_SETTINGS) match()
        }
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                try {
                    matchNow()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.warn("The titles couldn't be looked up", e)
                }
                // Every scan asks for it, so only what failed has to come back by itself.
                if (offline) withTimeoutOrNull(AGAIN_MS) { toMatch.receive() } else toMatch.receive()
            }
        }
        scope.launch(Dispatchers.IO) {
            while (isActive) {
                try {
                    scanNow()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    log.warn("The folders couldn't be read", e)
                }
                withTimeoutOrNull(everyMs) { wanted.receive() }
            }
        }
    }

    /** Reads the folders once, and returns when that is done. */
    suspend fun scanNow() = withContext(Dispatchers.IO) {
        waiting = false
        // Here, so that those of the last folder to be removed go too.
        if (store.folders().isEmpty()) return@withContext thumbnails?.keepOnly(emptyList()) ?: Unit
        reading = true
        try {
            val started = System.nanoTime()
            val different = scanner.scan { isActive }
            ensureActive()
            // Also when nothing is: the folders say when they were read.
            synchronized(this@LocalLibrary) { snapshot = null }
            if (different) announce()
            thumbnails?.keepOnly(store.files())
            log.info("Read {} folders in {} ms: {} titles", folders.size, (System.nanoTime() - started) / 1_000_000, now().titles.size)
            match()
        } finally {
            reading = false
        }
    }

    // ---- TMDB ------------------------------------------------------------------------------------------------------

    private fun ownKey() = settings.string(Settings.LOCAL_TMDB_KEY).trim()
    private val tmdb = Tmdb({ app.baseClient }, tmdb, tmdbMirror, { settings.string(Settings.LOCAL_TMDB_LANGUAGE) }) { listOf(ownKey(), Tmdb.builtInKey, Tmdb.SITE_KEY) }
    private val matcher = LocalMatcher(store, this.tmdb)
    private val toMatch = Channel<Unit>(Channel.CONFLATED)
    private val matching = Mutex()
    @Volatile private var offline = false
    @Volatile private var toLookUp = false

    /** What the lookup is at. */
    class TmdbState(val key: String, val error: String?, val left: Int, val matched: Int, val unsure: Int)
    /** Why TMDB couldn't be asked last time, null when it could. */
    @Volatile private var tmdbError: String? = null
    @Volatile private var left = 0
    val tmdbState get() = now().run {
        val own = ownKey()
        val error = tmdbError ?: "TMDB doesn't accept your API key, so titles are looked up without it".takeIf { tmdb.isRefused(own) }
        TmdbState(if (own.isNotEmpty()) "own" else "builtin", error, left, known.count { it.tmdbId != null }, unsure)
    }

    /** Looks up soon what there is to look up. */
    private fun match() {
        toLookUp = true
        toMatch.trySend(Unit)
    }

    /** Looks up every title that is due, and returns when that is done or TMDB can't be asked. */
    suspend fun matchNow() = matching.withLock {
        offline = false
        tmdbError = null
        tmdb.retry()
        if (!settings.bool(Settings.LOCAL_TMDB)) {
            toLookUp = false
            return@withLock
        }
        var shown = System.nanoTime()
        var found = false
        try {
            matcher.run(System.currentTimeMillis()) { left ->
                this.left = left
                toLookUp = false
                if (left > 0) found = true
                // As they come in, but the whole library isn't put together anew for each.
                if (System.nanoTime() - shown > SHOW_NS) {
                    shown = System.nanoTime()
                    changed()
                }
            }
        } catch (e: Tmdb.KeyRefused) {
            tmdbError = "TMDB doesn't accept the API key"
        } catch (e: IOException) {
            log.info("TMDB can't be asked: {}", e.message)
            offline = true
            tmdbError = "TMDB can't be reached now"
        } finally {
            left = 0
            toLookUp = false
            if (found) changed()
        }
    }

    /** The titles by the names of their files, for setting right which entry of TMDB they are; with [unsure] only those without one. */
    fun known(unsure: Boolean): List<LocalTitle> = now().run { if (unsure) known.filter { it.match == Match.UNSURE } else known }.sortedWith(compareBy({ it.name.lowercase() }, { it.year }, { it.id }))

    /** A file of each title, to tell what it is. */
    fun examples(): Map<Long, LocalFile> = now().files.values.groupBy { it.title }.mapValues { (_, files) -> files.minBy { it.path } }

    fun detailsOf(title: Long): LocalDetails? = now().details[title]?.second

    /** What TMDB has that the title [id] could be, by default by its own name. */
    suspend fun candidates(id: Long, query: String?, year: Int?): List<TmdbHit> {
        val t = now().all[id] ?: throw NotFound("There is no such title")
        return asking { if (query.isNullOrBlank()) matcher.search(t.kind, t.name, t.year).ifEmpty { matcher.search(t.kind, t.name, null) } else matcher.search(t.kind, query.trim(), year) }
    }

    /** Says that the title [id] is the one with [tmdbId], or with null that TMDB doesn't have it. */
    suspend fun pick(id: Long, tmdbId: Int?) {
        if (tmdbId == null) matcher.pick(id, null) else asking { matcher.pick(id, tmdbId) }
        changed()
    }

    /** Forgets what was picked for the title [id], and looks it up again. */
    fun lookUpAgain(id: Long) {
        store.db.transaction { store.saveTitle((store.title(id) ?: throw NotFound("There is no such title")).copy(match = Match.NEW)) }
        changed()
        match()
    }

    private suspend fun <T> asking(ask: suspend () -> T): T {
        try {
            return ask()
        } catch (e: Tmdb.KeyRefused) {
            throw IllegalArgumentException("TMDB doesn't accept the API key")
        } catch (e: IOException) {
            throw PluginFailure("TMDB can't be reached now", e)
        }
    }

    private companion object {
        const val EVERY_MS = 6 * 3600_000L
        /** How soon TMDB is asked again after it couldn't be. */
        const val AGAIN_MS = 10 * 60_000L
        const val SHOW_NS = 2_000_000_000L
        val TMDB_SETTINGS = setOf(Settings.LOCAL_TMDB, Settings.LOCAL_TMDB_KEY, Settings.LOCAL_TMDB_LANGUAGE)
    }
}
