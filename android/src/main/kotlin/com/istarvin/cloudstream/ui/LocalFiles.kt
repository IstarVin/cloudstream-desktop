package com.istarvin.cloudstream.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.istarvin.cloudstream.data.Api
import com.istarvin.cloudstream.data.ApiException
import desktop.api.LocalLibraryDto
import desktop.api.LocalMatchRequest
import desktop.api.LocalTitleDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.Normalizer
import java.util.Locale

// The source made of files on the server (docs/LOCAL_SOURCE.md), as web/src/lib/local.ts has it.

/** What the source is called; plugins can't take its name. */
internal const val LOCAL_SOURCE = "Local"

/** What is in a folder. */
internal enum class LocalKind(val id: String, val label: String) {
    Auto("auto", "Movies and shows"), Movies("movies", "Movies only"), Shows("shows", "Shows only"), Other("other", "Other videos");

    companion object { fun of(id: String) = entries.firstOrNull { it.id == id } ?: Auto }
}

/** The order of a folder's section on Home. */
internal enum class LocalSort(val id: String, val label: String) {
    Added("added", "Newest first"), Name("name", "By name"), Year("year", "By year");

    companion object { fun of(id: String) = entries.firstOrNull { it.id == id } ?: Added }
}

/** The values of [LocalTitleDto.match] that say more than that there is an entry. */
internal object LocalMatch {
    const val NEW = "new"
    const val PICKED = "picked"
    const val UNSURE = "unsure"
    const val NONE = "none"
}

/** What the settings page for local files has below it, as [SettingsPlace.part]. */
internal object LocalPart {
    /** The titles without an entry in TMDB. */
    const val CHECK = "check"
    const val ALL = "all"
    private const val FOLDER = "folder:"
    private const val FIND = "find:"

    fun folder(id: Long) = "$FOLDER$id"
    /** All titles, with only those called [name] shown at first. */
    fun find(name: String) = "$FIND$name"

    fun folderIn(part: String): Long? = if (part.startsWith(FOLDER)) part.removePrefix(FOLDER).toLongOrNull() else null
    fun nameIn(part: String): String = if (part.startsWith(FIND)) part.removePrefix(FIND) else ""
}

/** Languages TMDB has a good deal in. */
private val LANGUAGES = listOf(
    "ar-SA", "cs-CZ", "da-DK", "de-DE", "el-GR", "en-US", "es-ES", "es-MX", "fi-FI", "fr-FR", "he-IL", "hi-IN", "hu-HU", "id-ID", "it-IT", "ja-JP",
    "ko-KR", "nl-NL", "no-NO", "pl-PL", "pt-BR", "pt-PT", "ro-RO", "ru-RU", "sv-SE", "th-TH", "tl-PH", "tr-TR", "uk-UA", "vi-VN", "zh-CN", "zh-TW",
)

internal fun languageName(code: String): String = Locale.forLanguageTag(code).getDisplayName(Locale.ENGLISH).ifEmpty { code }

/** The languages to choose from, with the one that is set even when it isn't among them. */
internal fun languageOptions(current: String): List<String> = (LANGUAGES + current).distinct().sortedBy(::languageName)

private val MARKS = Regex("\\p{M}")
private fun plain(text: String) = Normalizer.normalize(text.lowercase(), Normalizer.Form.NFKD).replace(MARKS, "")

/** The titles that have [query] in their name, in TMDB's name for them or in their file's. */
internal fun findTitles(titles: List<LocalTitleDto>, query: String): List<LocalTitleDto> {
    val wanted = plain(query.trim()).ifEmpty { return titles }
    return titles.filter { t -> listOf(t.name, t.found?.name.orEmpty(), t.file).any { wanted in plain(it) } }
}

/** What [t] was taken for in TMDB. */
internal fun takenFor(t: LocalTitleDto): String = when (t.match) {
    LocalMatch.NEW -> "Not looked up yet"
    LocalMatch.NONE -> "Not on TMDB"
    else -> t.found?.let { named(it.name, it.year) } ?: "No match"
}

internal fun named(name: String, year: Int?) = if (year == null) name else "$name ($year)"

/** These with the one at [from] moved by [by] places; the same list when it can't go further. */
internal fun List<Long>.moved(from: Int, by: Int): List<Long> =
    if (from !in indices || from + by !in indices) this else toMutableList().apply { add(from + by, removeAt(from)) }

private val LocalLibraryDto.working get() = scanning || tmdb.left > 0

/** Tells from each answer about the library whether Home has to be loaded again. */
internal class LocalChanges {
    private var folders: Any? = null
    private var version: Long? = null

    fun isNew(now: LocalLibraryDto): Boolean {
        val foldersNow = now.folders.map { listOf(it.id, it.name, it.onHome, it.sort, it.wide, it.titles) }
        // Not while titles are still being looked up, or Home would start over with each of them.
        val different = folders != null && folders != foldersNow || version != null && version != now.version && !now.working
        if (different || version == null) version = now.version
        folders = foldersNow
        return different
    }
}

/** The folders of the source "Local" and its titles, for its settings. The web UI's LocalPage.svelte shows the same. */
internal class LocalController(private val api: Api, private val scope: CoroutineScope, private val tell: (String) -> Unit) {
    /** A value of null is a server from before it had a library. */
    var library by mutableStateOf<Load<LocalLibraryDto?>>(Load.Loading)
        private set
    var titles by mutableStateOf<Load<List<LocalTitleDto>>>(Load.Loading)
        private set

    private val changing = Mutex()
    /** Counts the changes made here: what was asked before one is older than its answer. */
    private var changes = 0
    private val seen = LocalChanges()
    private var following: Job? = null

    /** Returns whether the server answered. */
    suspend fun refresh(): Boolean {
        val asked = changes
        try {
            val now = api.local()
            if (asked == changes) show(now)
            if (titles is Load.Failed) loadTitles()
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is ApiException && e.code == 404) library = Load.Ok(null)
            else if (library !is Load.Ok) library = Load.Failed(e.userMessage())
            return false
        }
    }

    private fun show(now: LocalLibraryDto) {
        library = Load.Ok(now)
        if (seen.isNew(now)) announce()
        if (now.working && following?.isActive != true) following = scope.launch { follow() }
    }

    /** Until the server is done, also when the page was left: Home is to show what came of it. */
    private suspend fun follow() {
        while ((library as? Load.Ok)?.value?.working == true) {
            delay(1_500)
            if (!refresh()) break
        }
    }

    /** What the source shows is different from before. */
    fun announce() {
        api.localChanges.value++
        if (titles !is Load.Loading) scope.launch { loadTitles() }
    }

    suspend fun loadTitles() {
        titles = try {
            Load.Ok(api.localTitles())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            titles as? Load.Ok ?: Load.Failed(e.userMessage())
        }
    }

    /** Does something to the library, one after the other, and shows what the server has after it. */
    fun change(failed: (String) -> Unit = tell, done: () -> Unit = {}, block: suspend Api.(now: LocalLibraryDto?) -> LocalLibraryDto) {
        scope.launch {
            try {
                changing.withLock {
                    changes++
                    val now = api.block((library as? Load.Ok)?.value)
                    changes++
                    show(now)
                }
                done()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e.userMessage())
                refresh()
            }
        }
    }

    fun move(folder: Long, by: Int) = change { now ->
        val ids = now?.folders.orEmpty().map { it.id }
        orderLocalFolders(ids.moved(ids.indexOf(folder), by))
    }

    /** Says what the title is in TMDB. */
    fun match(title: Long, match: LocalMatchRequest, failed: (String) -> Unit, done: () -> Unit) =
        // The counts can be what they were.
        change(failed, { announce(); done() }) { matchLocal(title, match) }

    suspend fun browse(at: String?) = api.browseLocal(at)
    suspend fun candidates(title: Long, query: String) = api.localMatches(title, query)
}
