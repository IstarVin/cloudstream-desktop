package com.istarvin.cloudstream.ui

import desktop.api.PluginDto
import desktop.api.PluginSourceDto
import desktop.api.StatusDto

/** Why Home has no source to show, with what to say about it; the states and wording of web/src/lib/home.ts. */
internal enum class HomeEmpty(val title: String, val text: String) {
    Loading("Loading your plugins…", "This can take a few minutes the first time."),
    NoRepos("Add a repository to start browsing", "Plugins come from the repositories you add."),
    NoPlugins("No plugins found", "Open plugins to check where they come from."),
    NoneEnabled("Turn on a plugin to start browsing", "None of your plugins is on yet."),
    Failed("Your plugins couldn’t load", "Open plugins to see what went wrong."),
    NoHome("Nothing to browse", "The plugins that are on have no home page. Search still works with them."),
}

/** Anything not fetched yet counts as still loading, and so does a desktop's setup being put in place ([settingUp]). */
internal fun homeEmptyState(status: StatusDto?, plugins: List<PluginDto>?, source: PluginSourceDto?, settingUp: Boolean = false): HomeEmpty {
    if (settingUp || status == null || plugins == null || source == null || status.building) return HomeEmpty.Loading
    val enabled = plugins.filter { it.enabled }
    // At startup an enabled plugin is "missing", with no reason yet, until it has been loaded.
    if (enabled.any { it.status == "missing" && it.error.isNullOrEmpty() }) return HomeEmpty.Loading
    return when {
        source.mode == "repo" && source.repoUrls.isEmpty() -> HomeEmpty.NoRepos
        plugins.isEmpty() -> HomeEmpty.NoPlugins
        enabled.isEmpty() -> HomeEmpty.NoneEnabled
        enabled.any { it.status == "loaded" } -> HomeEmpty.NoHome
        else -> HomeEmpty.Failed
    }
}
