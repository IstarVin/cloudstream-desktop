package com.istarvin.cloudstream.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.istarvin.cloudstream.data.Api
import kotlinx.coroutines.launch

/** The titles the server has in a bookmark list: provider and url to the list. */
internal val LocalSavedTitles = compositionLocalOf { emptyMap<Pair<String, String>, String>() }

/** The list a title is in, or null when it is in none or that isn't known. */
@Composable
internal fun savedList(provider: String, url: String): String? = LocalSavedTitles.current[provider to url]

/**
 * Asks for the lists when the app is returned to, after this device changes one, and when what it may be shown changes.
 * A failure only means no new marks. A TV shows none, so it doesn't ask.
 */
@Composable
internal fun rememberSavedTitles(api: Api): Map<Pair<String, String>, String> {
    var saved by remember { mutableStateOf(emptyMap<Pair<String, String>, String>()) }
    if (LocalTv.current) return saved
    val scope = rememberCoroutineScope()
    val changes by api.bookmarkChanges.collectAsState()
    val nsfw by api.showNsfwChoice.collectAsState()
    LifecycleResumeEffect(changes, nsfw) {
        val job = scope.launch {
            runCatching { api.bookmarks() }.onSuccess { list -> saved = list.associate { (it.provider to it.url) to it.list } }
        }
        onPauseOrDispose { job.cancel() }
    }
    return saved
}
