package desktop.local

import org.slf4j.LoggerFactory
import java.io.IOException

/** Brings the tables up to date with what is in the folders. */
class LocalScanner(private val store: LocalStore, private val storage: LocalStorage) {
    private val log = LoggerFactory.getLogger(LocalScanner::class.java)

    private class Found(val folder: LocalFolder, val video: FoundVideo, var name: LocalName) {
        val kind get() = if (folder.kind == LocalKind.OTHER) TitleKind.VIDEO else if (name.show) TitleKind.SHOW else TitleKind.MOVIE
        val key get() = if (kind == TitleKind.VIDEO) null else "${kind.name.lowercase()}:${LocalNames.key(name.title).ifEmpty { name.title }}:${name.year ?: ""}"
        /** The file as it was known before, here or under another name. */
        var known: LocalFile? = null
    }

    /** Reads all folders, and then saves everything at once. [going] turning false ends it with nothing saved. Returns whether anything is different. */
    fun scan(now: Long = System.currentTimeMillis(), going: () -> Boolean = { true }): Boolean {
        val folders = store.folders()
        val places = folders.associateBy { storage.identity(it.location) }
        val had = store.files().groupingBy { it.folder }.eachCount()
        val walks = HashMap<Long, Walk>()
        val failed = HashMap<Long, String>()
        // Asked once: where folders are kept by another app, each answer takes a while.
        val names = HashMap<Long, String>()
        for (f in folders) {
            if (!going()) return false
            try {
                val walk = storage.walk(f.location, places.keys)
                // A drive that isn't plugged in can leave its empty place behind.
                if (walk.bare && (had[f.id] ?: 0) > 0) failed[f.id] = "The folder is empty. Is its drive connected?" else {
                    names[f.id] = storage.name(f.location)
                    walks[f.id] = walk
                }
            } catch (e: IOException) {
                log.info("{} can't be read: {}", f.location, e.message)
                failed[f.id] = "The folder can't be read now. Is its drive connected?"
            }
        }
        if (!going()) return false
        return store.db.transaction { save(now, walks, names, failed) }
    }

    private fun save(now: Long, walks: Map<Long, Walk>, names: Map<Long, String>, failed: Map<Long, String>): Boolean {
        // As they are now: one may have been removed or set up differently while they were read.
        val folders = store.folders()
        val rows = store.files()
        val found = folders.flatMap { f ->
            walks[f.id]?.videos.orEmpty().filter { f.kind == LocalKind.OTHER || !LocalNames.isExtra(it.folders, it.name) }
                .map { Found(f, it, LocalNames.parse(names.getValue(f.id), it.folders, it.name, f.kind)) }
        }
        shareYears(found)

        val byPath = rows.associateBy { it.folder to it.path }
        for (f in found) f.known = byPath[f.folder.id to f.video.path]
        val seen = found.mapNotNullTo(HashSet()) { it.known?.id }
        val gone = rows.filterTo(mutableListOf()) { r -> r.id !in seen && walks[r.folder]?.let { w -> w.unread.none { r.path.startsWith("$it/") } } == true }
        // Renamed or moved: the same size, and either the name or the time still fits.
        for (f in found) if (f.known == null) {
            val same = gone.firstOrNull { it.size == f.video.size && it.name == f.video.name }
                ?: gone.firstOrNull { it.size == f.video.size && it.modified == f.video.modified && f.video.modified > 0 } ?: continue
            gone.remove(same)
            f.known = same
        }

        var changed = false
        val titles = store.titles().associateByTo(HashMap()) { it.id }
        val byKey = titles.values.filter { it.key != null }.associateByTo(HashMap()) { it.key }
        val matched = found.mapNotNullTo(HashSet()) { it.known?.id }.apply { gone.forEach { add(it.id) } }
        /** Titles with files that couldn't be looked at. */
        val kept = rows.filter { it.id !in matched }.mapTo(HashSet()) { it.title }

        // A title all of whose files are called something else now is still the same title.
        for ((id, files) in found.filter { it.known != null && it.key != null }.groupBy { it.known!!.title }) {
            val old = titles[id]?.takeIf { it.key != null && id !in kept } ?: continue
            val key = files.mapTo(HashSet()) { it.key }.singleOrNull()?.takeIf { it != old.key } ?: continue
            val name = files.first()
            if (name.kind != old.kind) continue
            val there = byKey[key]
            byKey.remove(old.key)
            if (there != null) {
                titles.remove(old.id)
                val under = titles.values.filter { it.sameAs == old.id }
                // What was watched belongs to the title that people saw. That may be another one, which stays, or this one: then
                // it goes to what was shown under it, and only without any to the title that the files go to.
                val by = old.sameAs ?: (under.firstOrNull { it.id == there.id } ?: under.firstOrNull())?.id ?: there.shownAs
                if (old.sameAs == null) store.moveHistory(old.id, by)
                store.replaceTitle(old.id, by)
                for (t in under) t.copy(sameAs = by.takeIf { it != t.id }).let { titles[it.id] = it; if (it.key != null) byKey[it.key] = it }
            } else {
                // A better name may find what the old one didn't.
                val again = old.match == Match.AUTO || old.match == Match.UNSURE
                val renamed = old.copy(key = key, name = name.name.title, year = name.name.year, match = if (again) Match.NEW else old.match)
                store.saveTitle(renamed)
                titles[id] = renamed
                byKey[key] = renamed
            }
            changed = true
        }

        // Videos that stand for themselves and were gone, with what was watched of them.
        val left = titles.values.filter { it.kind == TitleKind.VIDEO && it.key != null }.groupByTo(HashMap()) { LocalStore.withoutFolders(it.key!!) }
        fun back(v: FoundVideo): LocalTitle? {
            val same = left[LocalStore.leftKey(v.size, v.name)]?.ifEmpty { null } ?: return null
            val t = LocalStore.leftKey(v.size, v.path).let { key -> same.firstOrNull { it.key == key } } ?: same.first()
            same.remove(t)
            byKey.remove(t.key)
            return t.copy(key = null).also { store.saveTitle(it); titles[it.id] = it }
        }

        for (f in found) {
            val before = f.known
            val n = f.name
            val wanted = LocalTitle(0, f.kind, f.key, n.title, n.year, n.tmdbId, n.imdbId)
            val title = (if (f.key == null) before?.let { titles[it.title] }?.takeIf { it.kind == TitleKind.VIDEO } ?: back(f.video) else byKey[f.key])
                ?: wanted.copy(id = store.addTitle(wanted)).also { titles[it.id] = it; if (it.key != null) byKey[it.key] = it }
            val better = title.copy(
                name = if (title.key == null) n.title else title.name, tmdbHint = n.tmdbId ?: title.tmdbHint, imdbHint = n.imdbId ?: title.imdbHint,
            )
            if (better != title) {
                val hinted = better.tmdbHint != title.tmdbHint || better.imdbHint != title.imdbHint
                val saved = if (hinted && title.match != Match.PICKED && title.match != Match.NONE) better.copy(match = Match.NEW) else better
                store.saveTitle(saved)
                titles[title.id] = saved
                if (saved.key != null) byKey[saved.key] = saved
                changed = true
            }
            val v = f.video
            val file = LocalFile(
                before?.id ?: 0, f.folder.id, v.path, v.location, v.size, v.modified, title.id, n.season, n.episode, n.lastEpisode, n.episodeName, n.quality, v.subtitles,
                // All is new in a folder that was just added, so there the files themselves say when they came.
                before?.added ?: if (f.folder.scanned == 0L && v.modified in 1..now) v.modified else now,
            )
            if (file == before) continue
            if (before == null) store.addFile(file) else store.saveFile(file)
            changed = true
        }
        store.deleteFiles(gone)
        for (f in folders) {
            if (f.id in walks) store.folderRead(f.id, now) else failed[f.id]?.let { store.folderFailed(f.id, it) }
        }
        return changed || gone.isNotEmpty()
    }

    /** A name without a year means the one title of that name which has one. */
    private fun shareYears(found: List<Found>) {
        for (same in found.filter { it.kind != TitleKind.VIDEO }.groupBy { it.kind to LocalNames.key(it.name.title) }.values) {
            val year = same.mapNotNullTo(HashSet()) { it.name.year }.singleOrNull() ?: continue
            for (f in same) if (f.name.year == null) f.name = f.name.copy(year = year)
        }
    }
}
