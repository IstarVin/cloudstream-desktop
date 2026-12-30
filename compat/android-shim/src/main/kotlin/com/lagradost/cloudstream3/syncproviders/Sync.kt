package com.lagradost.cloudstream3.syncproviders

import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.syncproviders.providers.AniListApi
import com.lagradost.cloudstream3.utils.UiText

// The app's account sync (AniList, MyAnimeList…), which plugins read the user's lists from. There are no such
// accounts here: nobody is signed in, and there are no lists.

abstract class SyncAPI {
    data class LibraryList(val name: UiText, val items: List<SearchResponse>)
    data class LibraryMetadata(val allLibraryLists: List<LibraryList>)
}

data class AuthUser(val name: String?, val id: Int)

class SyncRepo(@Suppress("unused") private val api: SyncAPI) {
    fun authUser(): AuthUser? = null

    @Suppress("RedundantSuspendModifier") // Plugins were compiled against a suspending one.
    suspend fun library(): Result<SyncAPI.LibraryMetadata?> = Result.success(null)
}

class AccountManager {
    companion object {
        val aniListApi = AniListApi()
    }
}
