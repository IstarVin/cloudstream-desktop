package desktop.local

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit

/** One title TMDB gave for a search. */
@Serializable
data class TmdbHit(
    val id: Int,
    val title: String? = null,
    val name: String? = null,
    @SerialName("original_title") val originalTitle: String? = null,
    @SerialName("original_name") val originalName: String? = null,
    @SerialName("release_date") val releaseDate: String? = null,
    @SerialName("first_air_date") val firstAirDate: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    val overview: String? = null,
    @SerialName("vote_count") val votes: Int = 0,
) {
    val called get() = title ?: name ?: originalTitle ?: originalName ?: "?"
    val year get() = (releaseDate ?: firstAirDate)?.take(4)?.toIntOrNull()
}

/** What the library keeps about a title from TMDB. Pictures are paths there, see [Tmdb.image]. */
@Serializable
data class LocalDetails(
    val name: String,
    /** The language it was asked for in. */
    val language: String = "",
    val originalName: String? = null,
    val year: Int? = null,
    val plot: String? = null,
    val poster: String? = null,
    val backdrop: String? = null,
    val logo: String? = null,
    val tags: List<String> = emptyList(),
    val score: Double? = null,
    val minutes: Int? = null,
    val contentRating: String? = null,
    /** More episodes may come. */
    val running: Boolean = false,
    val ended: Boolean = false,
    val imdbId: String? = null,
    val cast: List<Person> = emptyList(),
    /** Ids on YouTube. */
    val trailers: List<String> = emptyList(),
    /** How many episodes each regular season has. */
    val seasons: Map<Int, Int> = emptyMap(),
    val seasonNames: Map<Int, String> = emptyMap(),
    /** By season and number, as `1x2`; only of seasons that were asked for. */
    val episodes: Map<String, Episode> = emptyMap(),
) {
    @Serializable
    data class Person(val name: String, val picture: String? = null, val role: String? = null)

    @Serializable
    data class Episode(
        val name: String? = null, val plot: String? = null, val picture: String? = null, val date: String? = null, val minutes: Int? = null, val score: Double? = null,
    )

    /**
     * The season and number that TMDB has for an episode. Files of anime are often numbered through, as if all seasons were
     * the first: then TMDB has it in a later one, under the same number or counted from that season's start.
     */
    fun place(season: Int, number: Int): Pair<Int, Int> {
        val first = seasons[1] ?: return season to number
        if (season != 1 || number <= first || "1x$number" in episodes) return season to number
        seasons.keys.filter { it > 1 }.sorted().firstOrNull { "${it}x$number" in episodes && "${it}x1" !in episodes }?.let { return it to number }
        var left = number
        for ((n, count) in seasons.toSortedMap()) {
            if (left <= count) return n to left
            left -= count
        }
        return season to number
    }
}

/** TMDB (themoviedb.org) as far as the library needs it. [key] is an API key or a read access token, empty for none. */
class Tmdb(
    private val http: () -> OkHttpClient,
    private val api: String = API,
    val language: () -> String,
    private val key: () -> String,
) {
    /** TMDB doesn't take the key. */
    class KeyRefused : IOException("TMDB doesn't accept the API key")

    val hasKey get() = key().isNotBlank()

    private val client by lazy { http().newBuilder().callTimeout(20, TimeUnit.SECONDS).build() }

    /** The answer, null when TMDB has no such thing. Throws an [IOException] when it can't be asked. */
    private suspend fun get(path: String, vararg query: Pair<String, String?>): JsonObject? = withContext(Dispatchers.IO) {
        val key = key().trim()
        val url = "$api/$path".toHttpUrl().newBuilder().apply {
            addQueryParameter("language", language())
            for ((name, value) in query) if (value != null) addQueryParameter(name, value)
            if (!isToken(key)) addQueryParameter("api_key", key)
        }.build()
        val request = Request.Builder().url(url).apply { if (isToken(key)) header("Authorization", "Bearer $key") }.build()
        repeat(TRIES) { turn ->
            val wait = client.newCall(request).execute().use { res ->
                when {
                    res.isSuccessful -> return@withContext try {
                        json.parseToJsonElement(res.body.string()).jsonObject
                    } catch (e: IllegalArgumentException) {
                        // A network that wants a login first answers in TMDB's place.
                        throw IOException("That wasn't TMDB", e)
                    }
                    res.code == 404 -> return@withContext null
                    res.code == 401 || res.code == 403 -> throw KeyRefused()
                    // Too much at once, or trouble of its own.
                    res.code == 429 || res.code >= 500 -> res.header("Retry-After")?.toLongOrNull()?.coerceIn(1, 30) ?: (turn + 1L)
                    else -> throw IOException("TMDB answered ${res.code}")
                }
            }
            if (turn < TRIES - 1) delay(wait * 1000)
        }
        throw IOException("TMDB is busy")
    }

    private fun type(show: Boolean) = if (show) "tv" else "movie"

    suspend fun search(show: Boolean, name: String, year: Int?): List<TmdbHit> = hits(
        get("search/${type(show)}", "query" to name, "include_adult" to "false", (if (show) "first_air_date_year" else "year") to year?.toString())?.get("results"),
    )

    /** The title with an id on IMDb. */
    suspend fun find(show: Boolean, imdbId: String): TmdbHit? = hits(get("find/$imdbId", "external_source" to "imdb_id")?.get("${type(show)}_results")).firstOrNull()

    private fun hits(list: JsonElement?): List<TmdbHit> = list?.let { json.decodeFromJsonElement<List<TmdbHit>>(it) }.orEmpty()

    /** Everything about a title, null when there is none with [id]. Of a show, the episodes of the [seasons]; with null those of all regular ones. */
    suspend fun details(show: Boolean, id: Int, seasons: Set<Int>? = emptySet()): LocalDetails? {
        val more = if (show) "aggregate_credits,content_ratings" else "credits,release_dates"
        val about = get("${type(show)}/$id", "append_to_response" to "external_ids,images,videos,$more", "include_image_language" to "${language().take(2)},en,null") ?: return null
        val found = json.decodeFromJsonElement<Answer>(about)
        val counts = found.seasons.filter { it.number > 0 }.associate { it.number to it.count }
        val episodes = HashMap<String, LocalDetails.Episode>()
        if (show) for (some in (seasons ?: counts.keys).filter { s -> found.seasons.any { it.number == s } }.sorted().chunked(MAX_APPENDED)) {
            val answer = get("tv/$id", "append_to_response" to some.joinToString(",") { "season/$it" }) ?: continue
            for (n in some) for (e in answer["season/$n"]?.let { json.decodeFromJsonElement<Season>(it) }?.episodes.orEmpty()) {
                episodes["${n}x${e.number}"] = LocalDetails.Episode(
                    e.name?.ifBlank { null }, e.overview?.ifBlank { null }, e.still, e.date?.ifBlank { null }, e.runtime?.takeIf { it > 0 }, e.score?.takeIf { it > 0 },
                )
            }
        }
        return read(found).copy(seasons = counts, episodes = episodes)
    }

    private fun read(a: Answer): LocalDetails {
        val own = language().take(2)
        // The app can't draw SVG.
        val logos = a.images?.logos.orEmpty().filter { !it.path.endsWith(".svg", ignoreCase = true) }
        val logo = logos.firstOrNull { it.language == own } ?: logos.firstOrNull { it.language == "en" } ?: logos.firstOrNull { it.language == null }
        val countries = listOf(language().substringAfter('-', "US"), "US")
        val rating = countries.firstNotNullOfOrNull { country ->
            (a.releases?.results.orEmpty().filter { it.country == country }.flatMap { it.releases }.map { it.certification } +
                a.ratings?.results.orEmpty().filter { it.country == country }.map { it.rating }).firstOrNull { it.isNotBlank() }
        }
        return LocalDetails(
            language = language(),
            name = a.title ?: a.name ?: a.originalTitle ?: a.originalName ?: "?",
            originalName = a.originalTitle ?: a.originalName,
            year = (a.releaseDate ?: a.firstAirDate)?.take(4)?.toIntOrNull(),
            plot = a.overview?.ifBlank { null },
            poster = a.posterPath,
            backdrop = a.backdropPath,
            logo = logo?.path,
            tags = a.genres.map { it.name },
            score = a.score?.takeIf { it > 0 },
            minutes = (a.runtime ?: a.episodeRunTime.firstOrNull())?.takeIf { it > 0 },
            contentRating = rating,
            running = a.status in setOf("Returning Series", "In Production", "Planned", "Pilot"),
            ended = a.status in setOf("Ended", "Canceled"),
            imdbId = a.imdbId?.ifBlank { null } ?: a.externalIds?.imdbId?.ifBlank { null },
            cast = (a.aggregateCredits ?: a.credits)?.cast.orEmpty().take(30).map { LocalDetails.Person(it.name, it.picture, it.character?.ifBlank { null } ?: it.roles.firstOrNull()?.character?.ifBlank { null }) },
            trailers = a.videos?.results.orEmpty().filter { it.site == "YouTube" && it.type == "Trailer" }.sortedByDescending { it.official }.map { it.key }.take(3),
            seasonNames = a.seasons.filter { !it.name.isNullOrBlank() }.associate { it.number to it.name!! },
        )
    }

    @Serializable
    private data class Answer(
        val title: String? = null,
        val name: String? = null,
        @SerialName("original_title") val originalTitle: String? = null,
        @SerialName("original_name") val originalName: String? = null,
        val overview: String? = null,
        @SerialName("release_date") val releaseDate: String? = null,
        @SerialName("first_air_date") val firstAirDate: String? = null,
        @SerialName("poster_path") val posterPath: String? = null,
        @SerialName("backdrop_path") val backdropPath: String? = null,
        val genres: List<Genre> = emptyList(),
        @SerialName("vote_average") val score: Double? = null,
        val runtime: Int? = null,
        @SerialName("episode_run_time") val episodeRunTime: List<Int> = emptyList(),
        val status: String? = null,
        @SerialName("imdb_id") val imdbId: String? = null,
        @SerialName("external_ids") val externalIds: Ids? = null,
        val credits: Credits? = null,
        /** A show's `credits` only have those of its latest season. */
        @SerialName("aggregate_credits") val aggregateCredits: Credits? = null,
        val images: Images? = null,
        val videos: Videos? = null,
        @SerialName("release_dates") val releases: Releases? = null,
        @SerialName("content_ratings") val ratings: Ratings? = null,
        val seasons: List<SeasonInfo> = emptyList(),
    )

    @Serializable private data class Genre(val name: String)
    @Serializable private data class Ids(@SerialName("imdb_id") val imdbId: String? = null)
    @Serializable private data class Credits(val cast: List<Cast> = emptyList())
    @Serializable private data class Cast(val name: String, val character: String? = null, val roles: List<Role> = emptyList(), @SerialName("profile_path") val picture: String? = null)
    @Serializable private data class Role(val character: String? = null)
    @Serializable private data class Images(val logos: List<Logo> = emptyList())
    @Serializable private data class Logo(@SerialName("file_path") val path: String, @SerialName("iso_639_1") val language: String? = null)
    @Serializable private data class Videos(val results: List<Video> = emptyList())
    @Serializable private data class Video(val key: String, val site: String? = null, val type: String? = null, val official: Boolean = false)
    @Serializable private data class Releases(val results: List<Country> = emptyList())
    @Serializable private data class Country(@SerialName("iso_3166_1") val country: String, @SerialName("release_dates") val releases: List<Release> = emptyList())
    @Serializable private data class Release(val certification: String = "")
    @Serializable private data class Ratings(val results: List<Rating> = emptyList())
    @Serializable private data class Rating(@SerialName("iso_3166_1") val country: String, val rating: String = "")
    @Serializable private data class SeasonInfo(@SerialName("season_number") val number: Int, @SerialName("episode_count") val count: Int = 0, val name: String? = null)
    @Serializable private data class Season(val episodes: List<Ep> = emptyList())
    @Serializable private data class Ep(
        @SerialName("episode_number") val number: Int, val name: String? = null, val overview: String? = null, @SerialName("still_path") val still: String? = null,
        @SerialName("air_date") val date: String? = null, val runtime: Int? = null, @SerialName("vote_average") val score: Double? = null,
    )

    companion object {
        const val API = "https://api.themoviedb.org/3"
        private const val IMAGES = "https://image.tmdb.org/t/p"
        /** TMDB appends no more requests than that to one. */
        private const val MAX_APPENDED = 20
        private const val TRIES = 4
        /** Lenient about what TMDB leaves out, which it says with null. */
        private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

        /** The address of the picture at [path], in one of TMDB's sizes. */
        fun image(path: String?, size: String): String? = path?.let { "$IMAGES/$size$it" }

        /** TMDB gives out two things to sign requests with; the longer one goes into a header. */
        private fun isToken(key: String) = key.length > 64

        /** The key this build came with, see `tmdbKey` in core/build.gradle.kts. Empty when it was built without one. */
        val builtInKey: String by lazy { Tmdb::class.java.getResourceAsStream("/desktop/local/tmdb.key")?.use { it.readBytes().decodeToString().trim() }.orEmpty() }
    }
}
