package desktop.local

import com.lagradost.cloudstream3.Actor
import com.lagradost.cloudstream3.ActorData
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageList
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.LoadResponse.Companion.addImdbId
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageData
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.Score
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SeasonData
import com.lagradost.cloudstream3.ShowStatus
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.addDate
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import desktop.api.Quality

/** The files in the folders of the [library], as a source like those that plugins bring. */
class LocalProvider(private val library: LocalLibrary) : MainAPI() {
    override var name = ID
    /** No site: nothing that looks for a source by its address finds this one. */
    override var mainUrl = ""
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries, TvType.Others)
    override val hasDownloadSupport = false
    override val hasMainPage get() = mainPage.isNotEmpty()

    override val mainPage: List<MainPageData>
        get() = library.sections().map { MainPageData(it.name, it.folder?.toString() ?: RECENT, it.wide) }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val section = library.sections().firstOrNull { (it.folder?.toString() ?: RECENT) == request.data }
        val titles = section?.let(library::titlesIn).orEmpty()
        val items = titles.drop((page - 1) * PAGE).take(PAGE).map { card(it, section?.wide == true) }
        return newHomePageResponse(HomePageList(request.name, items, request.horizontalImages), hasNext = titles.size > page * PAGE)
    }

    override suspend fun search(query: String): List<SearchResponse> = library.search(query).map { card(it, wide = false) }

    private fun card(t: LocalLibrary.Title, wide: Boolean): SearchResponse {
        val poster = Tmdb.image(t.details?.poster, "w500") ?: library.thumbnailUrl(t.pictured)
        val picture = if (wide) Tmdb.image(t.details?.backdrop, "w780") ?: poster else poster
        val rating = t.details?.score?.let(Score::from10)
        return if (t.kind == TitleKind.SHOW) newTvSeriesSearchResponse(t.name, url(t.id), TvType.TvSeries, fix = false) { posterUrl = picture; year = t.year; score = rating }
        else newMovieSearchResponse(t.name, url(t.id), type(t), fix = false) { posterUrl = picture; year = t.year; score = rating }
    }

    private fun type(t: LocalLibrary.Title) = when (t.kind) {
        TitleKind.MOVIE -> TvType.Movie
        TitleKind.SHOW -> TvType.TvSeries
        TitleKind.VIDEO -> TvType.Others
    }

    override suspend fun load(url: String): LoadResponse {
        val t = library.title(titleId(url) ?: throw IllegalArgumentException("Not a title of this library")) ?: throw IllegalStateException(GONE)
        val address = url(t.id)
        if (t.kind != TitleKind.SHOW) return newMovieLoadResponse(t.name, address, type(t), address) { describe(t) }
        val episodes = t.episodes.map { e -> episode(t, e) }
        return newTvSeriesLoadResponse(t.name, address, TvType.TvSeries, episodes) {
            describe(t)
            showStatus = t.details?.let { if (it.ended) ShowStatus.Completed else if (it.running) ShowStatus.Ongoing else null }
            seasonNames = seasons(t)
        }
    }

    private suspend fun LoadResponse.describe(t: LocalLibrary.Title) {
        year = t.year
        val d = t.details
        val frame = if (d?.poster == null) library.thumbnailUrl(t.pictured) else null
        posterUrl = Tmdb.image(d?.poster, "w500") ?: frame
        backgroundPosterUrl = Tmdb.image(d?.backdrop, "original") ?: frame
        if (d == null) return
        logoUrl = Tmdb.image(d.logo, "w500")
        plot = d.plot
        tags = d.tags
        score = d.score?.let(Score::from10)
        duration = d.minutes
        contentRating = d.contentRating
        actors = d.cast.map { ActorData(Actor(it.name, Tmdb.image(it.picture, "w185")), roleString = it.role) }
        d.imdbId?.let { addImdbId(it) }
        d.trailers.forEach { addTrailer("https://www.youtube.com/watch?v=$it") }
    }

    private fun episode(t: LocalLibrary.Title, e: LocalLibrary.Episode): Episode = newEpisode(url(t.id) + "/" + e.key, {
        season = e.season
        episode = e.number
        name = e.name
        posterUrl = Tmdb.image(e.details?.picture, "w300") ?: library.thumbnailUrl(e.files.first())
        e.details?.let { d ->
            description = d.plot
            runTime = d.minutes
            score = d.score?.let(Score::from10)
            addDate(d.date)
        }
    }, fix = false)

    private fun seasons(t: LocalLibrary.Title): List<SeasonData> {
        val numbers = t.episodes.map { it.season }.distinct().sorted()
        return numbers.map { n -> SeasonData(n, if (n != 0) t.details?.seasonNames?.get(n)?.takeUnless { it.matches(NUMBERED) } else if (numbers.size == 1 && t.episodes.all { it.number == null }) "Episodes" else "Specials", n) }
    }

    override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        val files = library.filesOf(data)
        if (files.isEmpty()) throw IllegalStateException(GONE)
        val there = files.filter { library.isThere(it) }
        if (there.isEmpty()) throw IllegalStateException("The file can't be read now. Is its drive connected?")
        for (f in there) {
            val at = library.address(f.id)
            callback(newExtractorLink(ID, f.name.substringBeforeLast('.'), at.url, ExtractorLinkType.VIDEO) {
                quality = f.quality ?: Quality.Unknown.value
                headers = at.headers
            })
            // Named by what it is, since nobody fetches it: see LocalLibrary.subtitle.
            f.subtitles.forEachIndexed { i, s -> subtitleCallback(newSubtitleFile(s.label, "$SUBTITLE${f.id}/$i/${s.name}")) }
        }
        return true
    }

    companion object {
        /** What the source is called everywhere, from the address of its titles to the history. Plugins can't take it. */
        const val ID = "Local"
        const val SUBTITLE = "local-subtitle:"
        private const val TITLE = "local:"
        private const val RECENT = "recent"
        private const val PAGE = 40
        /** A name that says no more than the number: `Season 2`. */
        private val NUMBERED = Regex("""\S+ \d+""")
        private const val GONE = "It is no longer in your folders"

        fun url(title: Long) = "$TITLE$title"

        /** The title in an address or in the data of an episode. */
        fun titleId(url: String): Long? = if (url.startsWith(TITLE)) url.removePrefix(TITLE).substringBefore('/').toLongOrNull() else null
    }
}
