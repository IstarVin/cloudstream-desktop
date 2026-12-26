package desktop.plugins

import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.app

/** What the Cloudstream library expects its app to have set up before a plugin runs. */
object PluginLibrary {
    /**
     * Every client NiceHttp builds for a request (`newBuilder()` per interceptor or timeout) shares the base client's
     * dispatcher, so this caps parallel requests per host across all plugins. Waiting calls queue in OkHttp instead
     * of holding threads.
     */
    fun limitRequestsPerHost(max: Int) {
        app.baseClient.dispatcher.maxRequestsPerHost = max
    }

    /**
     * `addMalId`, `addAniListId` and friends store ids in a load response's `syncData` under these keys. The app sets
     * them from its sync services at startup; without that they're all "", so every id would overwrite the others.
     * Same values as the app's (MALApi, AniListApi, KitsuApi, SimklApi `idPrefix`).
     */
    fun setSyncIdPrefixes() {
        LoadResponse.malIdPrefix = "MAL"
        LoadResponse.aniListIdPrefix = "AniList"
        LoadResponse.kitsuIdPrefix = "Kitsu"
        LoadResponse.simklIdPrefix = "SIMKL"
    }
}
