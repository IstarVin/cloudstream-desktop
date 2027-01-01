package desktop.local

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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory

/**
 * The films and shows in folders on this server. It keeps the tables up to date with the folders, and puts them together to what the
 * source [LocalProvider] shows.
 */
class LocalLibrary(
    db: Database,
    private val settings: Settings,
    val storage: LocalStorage,
    /** Where a player gets the file with an id. */
    val address: (file: Long) -> Address,
) {
    class Address(val url: String, val headers: Map<String, String> = emptyMap())

    /** One section on Home: a [folder], or without one what came last to all of them. */
    class Section(val name: String, val folder: Long?, val wide: Boolean, val sort: LocalSort)

    /** An episode with all its files. [key] is its part of the data that names it. */
    class Episode(val key: String, val season: Int, val number: Int?, val name: String?, val files: List<LocalFile>)

    /** A title as people see it, with everything that goes under it. */
    class Title(val id: Long, val kind: TitleKind, val name: String, val year: Int?, val files: List<LocalFile>) {
        val poster: String? get() = null
        val backdrop: String? get() = null
        val added = files.maxOf { it.added }
        val folders = files.mapTo(HashSet()) { it.folder }
        val searched = LocalNames.key(name)
        /** Without the article, which nobody looks for a name under. */
        val sortedAs = name.lowercase().replace(Regex("^(?:the|an?) (?=.)"), "")

        val episodes: List<Episode> by lazy {
            if (kind != TitleKind.SHOW) return@lazy emptyList()
            val (numbered, others) = files.partition { it.episode != null }
            numbered.groupBy { (it.season ?: 1) to it.episode!! }.map { (at, files) ->
                val (season, number) = at
                val last = files.firstNotNullOfOrNull { it.lastEpisode }
                Episode("${season}x$number", season, number, files.firstNotNullOfOrNull { it.episodeName } ?: last?.let { "Episodes $number–$it" }, files)
            }.sortedWith(compareBy({ it.season }, { it.number })) +
                others.sortedBy { it.path.lowercase() }.map { Episode("f${it.id}", it.season ?: 0, null, it.episodeName ?: it.name, listOf(it)) }
        }
    }

    private class Snapshot(val folders: List<LocalFolder>, val titles: Map<Long, Title>, val shownAs: Map<Long, Long>, val files: Map<Long, LocalFile>)

    private val log = LoggerFactory.getLogger(LocalLibrary::class.java)
    val store = LocalStore(db)
    private val scanner = LocalScanner(store, storage)
    private val api = LocalProvider(this)
    private val provider = PluginHost.Provider(
        api, PluginHost.Record(ModuleInfo(LocalProvider.ID, null, "Videos in folders on this server", null, emptyList(), null, 1)).apply { status = PluginHost.Status.LOADED }, LocalProvider.ID,
    )

    /** Called when titles or sections are different from before. */
    @Volatile var onChanged: () -> Unit = {}

    @Volatile private var snapshot: Snapshot? = null
    private fun now(): Snapshot = snapshot ?: synchronized(this) { snapshot ?: read().also { snapshot = it } }

    private fun read(): Snapshot = store.db.transaction {
        val titles = store.titles().associateBy { it.id }
        val files = store.files()
        val shown = files.groupBy { titles[it.title]?.shownAs ?: it.title }.mapNotNull { (id, files) ->
            titles[id]?.let { Title(id, it.kind, it.name, it.year, files.sortedByDescending { f -> f.quality ?: 0 }) }
        }
        Snapshot(store.folders(), shown.associateBy { it.id }, titles.values.associate { it.id to it.shownAs }, files.associateBy { it.id })
    }

    /** What was read from the tables is out of date. */
    private fun changed() {
        synchronized(this) { snapshot = null }
        onChanged()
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
        return now().titles.values.filter { wanted in it.searched }.sortedWith(compareBy({ !it.searched.startsWith(wanted) }, { it.sortedAs }, { it.year }))
    }

    /** The title with [id], or the one that is shown in its place. */
    fun title(id: Long): Title? = now().run { titles[shownAs[id] ?: id] }

    /** The files of a film or an episode, by the data that the source gave for it. */
    fun filesOf(data: String): List<LocalFile> {
        val title = LocalProvider.titleId(data)?.let(::title) ?: return emptyList()
        return if (title.kind == TitleKind.SHOW) title.episodes.firstOrNull { it.key == data.substringAfter('/', "") }?.files.orEmpty() else title.files
    }

    fun isThere(file: LocalFile): Boolean = storage.file(file.location) != null

    /** The video with [id] to read from, null when it isn't there (now). */
    fun file(id: Long): SavedFile? = now().files[id]?.let { storage.file(it.location) }

    /** The subtitle file that [LocalProvider] named [url], null when it isn't one of its. */
    fun subtitle(url: String): SavedFile? {
        if (!url.startsWith(LocalProvider.SUBTITLE)) return null
        val (file, index) = url.removePrefix(LocalProvider.SUBTITLE).split('/', limit = 3).takeIf { it.size == 3 } ?: return null
        return file.toLongOrNull()?.let { now().files[it] }?.subtitles?.getOrNull(index.toIntOrNull() ?: return null)?.let { storage.file(it.location) }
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
            val before = store.folders().firstOrNull { it.id == id } ?: throw desktop.api.NotFound("There is no such folder")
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
        store.deleteFolder(id)
        changed()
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
    /** Whether the folders are being read, or are about to be. */
    val scanning get() = reading || waiting

    /** Reads the folders soon; one more time when that is going on already. */
    fun scan() {
        waiting = true
        wanted.trySend(Unit)
    }

    /** Reads the folders now, as often as somebody asks for it, and every [everyMs]. */
    fun start(scope: CoroutineScope, everyMs: Long = EVERY_MS) {
        settings.onChange { if (it == Settings.LOCAL_RECENT) changed() }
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
        if (store.folders().isEmpty()) return@withContext
        reading = true
        try {
            val started = System.nanoTime()
            val different = scanner.scan { isActive }
            ensureActive()
            // Also when nothing is: the folders say when they were read.
            synchronized(this@LocalLibrary) { snapshot = null }
            if (different) onChanged()
            log.info("Read {} folders in {} ms: {} titles", folders.size, (System.nanoTime() - started) / 1_000_000, now().titles.size)
        } finally {
            reading = false
        }
    }

    private companion object {
        const val EVERY_MS = 6 * 3600_000L
    }
}
