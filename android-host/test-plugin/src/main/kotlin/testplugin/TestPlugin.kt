package testplugin

import android.content.Context
import android.content.SharedPreferences
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink

@CloudstreamPlugin
class TestPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(TestProvider(context.getSharedPreferences("TestPlugin", Context.MODE_PRIVATE)))
    }
}

/** One movie on whatever site the setting "site" names. */
class TestProvider(private val prefs: SharedPreferences) : MainAPI() {
    override var name = "Test"
    override var mainUrl = "http://127.0.0.1"
    override val supportedTypes = setOf(TvType.Movie)
    override val hasMainPage = true
    override val mainPage = mainPageOf("all" to "All")

    private val site get() = prefs.getString("site", "http://unset.invalid")!!

    private fun movie(): SearchResponse = newMovieSearchResponse("Test Movie", "$site/movie", TvType.Movie)

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse = newHomePageResponse(request.name, listOf(movie()))

    override suspend fun search(query: String): List<SearchResponse> = listOf(movie())

    override suspend fun load(url: String): LoadResponse = newMovieLoadResponse(app.get(url).text, url, TvType.Movie, "$site/links")

    override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit): Boolean {
        val stream = app.get(data).text
        callback(newExtractorLink(name, name, stream, ExtractorLinkType.M3U8) { headers = mapOf("X-Key" to "secret") })
        subtitleCallback(newSubtitleFile("English", "$site/en.vtt"))
        return true
    }
}
