package com.istarvin.cloudstream.ui

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import desktop.api.SearchItem
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.error
import com.istarvin.cloudstream.data.provider
import com.istarvin.cloudstream.data.results
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class SearchViewModel(application: Application) : AndroidViewModel(application) {
    private val api = application.app.api
    val results = MutableStateFlow<List<Pair<String, List<SearchItem>>>>(emptyList())
    val errors = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val searching = MutableStateFlow(false)
    /** Failed sources being asked again; they stay listed meanwhile. */
    val retrying = MutableStateFlow<Set<String>>(emptySet())
    var lastQuery by mutableStateOf("")
        private set
    /** The only source asked, or null for all of them. */
    private var lastSource: String? = null
    private var job: Job? = null
    private val retries = mutableListOf<Job>()

    init {
        // A change to this device's NSFW choice changes which providers are searched.
        viewModelScope.launch { api.showNsfwChoice.drop(1).collect { if (lastQuery.isNotEmpty()) search(lastQuery, lastSource) } }
    }

    /** Searches every provider, or only [source]; results arrive per provider over SSE. */
    fun search(q: String, source: String?) {
        val query = q.trim()
        if (query.isEmpty()) return
        reset()
        lastQuery = query
        lastSource = source
        searching.value = true
        job = viewModelScope.launch {
            try {
                collect(query, only = source)
            } finally {
                if (currentCoroutineContext().isActive) searching.value = false
            }
        }
    }

    /** Asks one failed source again, leaving the others (and a search still running) alone. "Search" repeats the whole search. */
    fun retry(provider: String) {
        if (provider in retrying.value) return
        retrying.update { it + provider }
        retries += viewModelScope.launch {
            val failure = errors.value.firstOrNull { it.first == provider }
            try {
                collect(lastQuery, if (provider == "Search") lastSource else provider)
                // It answered: what is listed is no longer true, unless it has just failed again.
                errors.update { e -> e.filterNot { it === failure } }
            } finally {
                retrying.update { it - provider }
            }
        }
    }

    /** Forgets the search, as when its text is cleared. */
    fun reset() {
        job?.cancel()
        retries.forEach { it.cancel() }
        retries.clear()
        retrying.value = emptySet()
        lastQuery = ""
        results.value = emptyList()
        errors.value = emptyList()
        searching.value = false
    }

    private suspend fun collect(query: String, only: String?) {
        fun failed(provider: String, message: String) = errors.update { it.filterNot { error -> error.first == provider } + (provider to message) }
        try {
            api.search(query, only?.let(::listOf)).collect { ev ->
                when (ev.event) {
                    "results" -> ev.results().let { r ->
                        errors.update { it.filterNot { error -> error.first == r.provider } }
                        // Some providers repeat a title; the list is keyed by URL.
                        val items = r.items.distinctBy { it.url }
                        if (items.isNotEmpty()) results.update { it.filterNot { p -> p.first == r.provider } + (r.provider to items) }
                    }
                    "error" -> failed(ev.provider() ?: "Search", ev.error() ?: "Search failed")
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(only ?: "Search", e.userMessage())
        }
    }
}

private class TypeGroup(val icon: ImageVector, val types: Set<String>)

private val TYPE_GROUPS = linkedMapOf(
    "Movies" to TypeGroup(Lucide.Film, setOf("Movie", "AnimeMovie")),
    "Series" to TypeGroup(Lucide.Tv, setOf("TvSeries", "AsianDrama", "Cartoon", "Documentary")),
    "Anime" to TypeGroup(Lucide.Sparkles, setOf("Anime", "OVA", "AnimeMovie")),
    "Live" to TypeGroup(Lucide.Radio, setOf("Live")),
)

/** Searches every source, or with [initialSource] only that one until the user asks for all of them. */
@Composable
fun SearchScreen(initial: String, initialSource: String? = null, onTitle: (String, String) -> Unit) {
    val vm: SearchViewModel = viewModel()
    val prefs = LocalContext.current.app.prefs
    val scope = rememberCoroutineScope()
    val tv = LocalTv.current
    // A phone keeps the field and filters at hand; a TV, or a phone on its side, has no height to spare for that.
    val pinned = !tv && !LocalCatalogLayout.current.short
    var query by rememberSaveable { mutableStateOf(initial.ifEmpty { vm.lastQuery }) }
    var source by rememberSaveable { mutableStateOf(initialSource) }
    var type by rememberSaveable { mutableStateOf<String?>(null) }
    val results by vm.results.collectAsState()
    val errors by vm.errors.collectAsState()
    val searching by vm.searching.collectAsState()
    val retrying by vm.retrying.collectAsState()
    val recents by prefs.recentSearches.collectAsState(emptyList())
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val list = rememberLazyListState()
    // The source a remote asked again, and then the one whose titles it moves to.
    var retried by remember { mutableStateOf<String?>(null) }
    var arrive by remember { mutableStateOf<String?>(null) }
    val field = remember { FocusRequester() }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    // Set once the recent searches are cleared, for the remote that was on their "Clear".
    var focusField by remember { mutableStateOf(false) }

    /** For a control that goes when pressed: a remote would otherwise be thrown to the rail. */
    fun keepFocus() {
        if (tv) field.requestFocus()
    }

    fun run(text: String) {
        if (text.isBlank()) return
        query = text
        keyboard?.hide()
        vm.search(text, source)
        scope.launch { prefs.addRecentSearch(text) }
    }
    /** Asks every source for what is in the field. The button that does this goes with it. */
    fun searchAll() {
        keepFocus()
        source = null
        run(query)
    }
    fun edit(text: String) {
        query = text
        if (text.isBlank()) {
            vm.reset()
            type = null
        }
    }

    LaunchedEffect(focusField) {
        if (!focusField) return@LaunchedEffect
        // After the dialog has gone, which holds the focus until then.
        withFrameNanos { }
        keepFocus()
        focusField = false
    }

    LaunchedEffect(initial) { if (initial.isNotBlank() && initial == query && initial != vm.lastQuery) vm.search(initial, source) }

    val visible = results.map { (p, items) -> p to items.filter { type == null || it.type in TYPE_GROUPS.getValue(type!!).types } }
        .filter { it.second.isNotEmpty() }
    val searched = vm.lastQuery.isNotEmpty()
    /** The search itself didn't get through, rather than one source of many. */
    val broken = errors.firstOrNull { it.first == "Search" || it.first == source }

    LaunchedEffect(retried, retrying, errors) {
        val source = retried ?: return@LaunchedEffect
        if (source in retrying) return@LaunchedEffect
        // Its "Try again" is gone with the failure; a remote goes to what it brought, after the heading, field and count.
        val at = visible.indexOfFirst { it.first == source }
        if (tv && at >= 0 && errors.none { it.first == source }) {
            list.scrollToItem(3 + at)
            arrive = source
        }
        // Last: changing a key ends this effect.
        retried = null
    }

    // Opened to search one source, with nothing typed yet: a phone goes straight to typing.
    var typing by rememberSaveable { mutableStateOf(!tv && initialSource != null && initial.isBlank()) }

    val bar: @Composable () -> Unit = {
        LaunchedEffect(Unit) {
            if (typing) {
                typing = false
                field.requestFocus()
            }
        }
        Box(Modifier.fillMaxWidth().background(Palette.bg)) {
            Column(Modifier.padding(bottom = if (searched) 12.dp else 0.dp)) {
                RemoteTextField(
                    query, ::edit,
                    placeholder = { Text(source?.let { "Search $it" } ?: "Search every provider", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    // A remote can't reach buttons inside the field: there the keyboard's search key does it.
                    leadingIcon = {
                        if (tv) Icon(Lucide.Search, null)
                        else IconButton(
                            onClick = { run(query) }, enabled = query.isNotBlank(),
                            // The field's icon, which an empty field shouldn't dim.
                            colors = IconButtonDefaults.iconButtonColors(disabledContentColor = LocalContentColor.current),
                        ) { Icon(Lucide.Search, "Search") }
                    },
                    trailingIcon = if (tv || query.isEmpty()) null else ({
                        IconButton(onClick = { edit("") }) { Icon(Lucide.X, "Clear search text") }
                    }),
                    singleLine = true,
                    shape = CircleShape,
                    colors = findFieldColors(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { run(query) }),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = 8.dp).focusRequester(field)
                        .then(if (initialSource != null) Modifier.tvInitialFocus() else Modifier)
                        .semantics { contentDescription = source?.let { "Search $it" } ?: "Search all sources" },
                )
                source?.let { SearchScope(it, ::searchAll) }
                if (searched) TypeFilters(type) { type = it }
            }
            // In the space under the filters, so that nothing moves when it goes.
            if (searching || retrying.isNotEmpty()) LinearProgressIndicator(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = Gutter))
        }
    }

    val space = LocalBarSpace.current
    // The field that stays at hand stays below the bar of a wide window, so everything here does.
    LazyColumn(
        Modifier.fillMaxSize().padding(top = if (pinned) space.top else 0.dp), state = list,
        contentPadding = PaddingValues(start = LocalRailSpace.current, top = if (pinned) 0.dp else space.top, bottom = 24.dp + space.bottom),
    ) {
        item(key = "heading") {
            ScreenHeading("Search", subtitle = (source?.let { "Find a title on $it." } ?: "Find a title across your providers.").takeUnless { searched }, bottom = 8.dp) { CastButton() }
        }
        if (pinned) stickyHeader(key = "bar") { bar() } else item(key = "bar") { bar() }
        // Nothing is counted when the search itself failed.
        if (searched && (broken == null || visible.isNotEmpty())) item(key = "count") {
            val count = visible.sumOf { it.second.size }
            Text(
                if (searching) "Searching for “${vm.lastQuery}”… · $count found"
                else "$count ${if (count == 1) "result" else "results"} for “${vm.lastQuery}”",
                style = MaterialTheme.typography.bodySmall,
                color = Palette.muted,
                modifier = Modifier.padding(start = Gutter, end = Gutter, top = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (searching && visible.isEmpty()) item(key = "loading") { CatalogLoading() }
        if (!searching && !searched) {
            if (recents.isEmpty()) item(key = "idle") {
                EmptyState(Lucide.Search, "What are you in the mood for?", "Search for a movie, series, or anime to get started.")
            } else {
                item(key = "recents") {
                    Row(Modifier.fillMaxWidth().padding(start = Gutter, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        SectionTitle("Recent searches", Modifier.weight(1f))
                        TextButton(shape = MaterialTheme.shapes.control, onClick = { confirmClear = true }, modifier = Modifier.tvFocusIndicator()) { Text("Clear") }
                    }
                }
                itemsIndexed(recents, key = { _, it -> "recent-$it" }) { index, r ->
                    // The two sit side by side, not one in the other, so that a remote can reach the X.
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            Modifier.weight(1f).heightIn(min = 52.dp).clip(MaterialTheme.shapes.control).tvFocusIndicator()
                                .clickable(role = Role.Button, onClickLabel = "Search for $r") { keepFocus(); run(r) }.padding(horizontal = Gutter - 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Icon(Lucide.History, null, tint = Palette.muted)
                            Text(r, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        IconButton(
                            onClick = {
                                // The X goes with its entry: a remote moves to the next one's, or the one before.
                                if (recents.size == 1) keepFocus()
                                else if (tv) focus.moveFocus(if (index < recents.lastIndex) FocusDirection.Down else FocusDirection.Up)
                                scope.launch { prefs.removeRecentSearch(r) }
                            },
                            modifier = Modifier.tvFocusIndicator(),
                        ) { Icon(Lucide.X, "Remove $r from recent searches", tint = Palette.muted) }
                    }
                }
            }
        }
        items(visible, key = { it.first }) { (provider, items) ->
            Column(Modifier.padding(top = 16.dp)) {
                Row(Modifier.padding(horizontal = Gutter, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SectionTitle(provider)
                    Text("${items.size}", style = MaterialTheme.typography.bodySmall.merge(TabularNumbers), color = Palette.muted)
                }
                Shelf {
                    itemsIndexed(items, key = { _, it -> it.url }) { index, item ->
                        Poster(
                            item.name, item.poster, Modifier.arrivingFocus(index == 0 && arrive == provider) { arrive = null }.tvRemembersFocus("result:${item.provider}:${item.url}"),
                            headers = item.posterHeaders,
                            subtitle = listOfNotNull(item.year?.toString(), item.type?.let(::typeLabel)).joinToString(" · "),
                            quality = item.quality, savedIn = savedList(item.provider, item.url), onClick = { onTitle(item.provider, item.url) },
                        )
                    }
                }
            }
        }
        if (!searching && searched && visible.isEmpty()) {
            if (results.isNotEmpty()) item(key = "filtered") {
                EmptyState(Lucide.Search, "No matching titles", "Try another content type or show all results.", actionLabel = "Show all results", onAction = { keepFocus(); type = null })
            } else if (broken == null) item(key = "none") {
                EmptyState(
                    Lucide.Search, "No titles match “${vm.lastQuery}”",
                    if (errors.isEmpty()) "Check the spelling or try fewer words." else "Some sources didn't answer. Try them again, or try other words.",
                )
            }
        }
        if (broken != null) item(key = "broken") {
            LoadError(source?.let { "Couldn't search $it" } ?: "Couldn't search", broken.second, { retried = broken.first; vm.retry(broken.first) }, busy = broken.first in retrying)
        }
        val failed = errors.filter { it.first != "Search" && it.first != source }
        if (failed.isNotEmpty()) {
            item(key = "failed") { SectionTitle("Sources that didn't answer", Modifier.padding(start = Gutter, end = Gutter, top = 24.dp, bottom = 4.dp)) }
            items(failed, key = { "err-" + it.first }) { (provider, error) ->
                LoadError(
                    provider, error, { retried = provider; vm.retry(provider) },
                    Modifier.padding(horizontal = Gutter, vertical = 4.dp), block = false, busy = provider in retrying,
                )
            }
        }
    }
    if (confirmClear) ConfirmDialog(
        "Clear recent searches?",
        "This removes every recent search saved on this device.",
        "Clear searches",
        onDismiss = { confirmClear = false },
    ) {
        confirmClear = false
        focusField = true
        scope.launch { prefs.clearRecentSearches() }
    }
}

/** The one source being searched, and the way to all of them. */
@Composable
private fun SearchScope(source: String, onAll: () -> Unit) {
    // As wide as the field above, so a remote passing between it and the filters stops here.
    Row(
        Modifier.fillMaxWidth().focusGroup().padding(start = Gutter, end = Gutter - 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            buildAnnotatedString {
                append("Searching in ")
                withStyle(SpanStyle(color = Palette.text, fontWeight = FontWeight.SemiBold)) { append(source) }
            },
            Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall, color = Palette.muted,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        TextButton(shape = MaterialTheme.shapes.control, onClick = onAll, modifier = Modifier.tvFocusIndicator()) { Text("Search all sources") }
    }
}

/** Coming into the row lands on the filter in use. */
@Composable
private fun TypeFilters(type: String?, onType: (String?) -> Unit) {
    val selected = remember { FocusRequester() }
    // As wide as the field above, so a remote going up from any poster stops here.
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).focusProperties { onEnter = { selected.requestFocus() } }.focusGroup()
            .padding(horizontal = Gutter),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        (listOf("All") + TYPE_GROUPS.keys).forEach { label ->
            val value = label.takeUnless { it == "All" }
            TypeChip(
                label, TYPE_GROUPS[label]?.icon ?: Lucide.LayoutGrid, type == value, { onType(value) },
                if (type == value) Modifier.focusRequester(selected) else Modifier,
            )
        }
    }
}
