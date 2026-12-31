package com.istarvin.cloudstream.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import desktop.api.HomePage
import desktop.api.HomeRow
import com.istarvin.cloudstream.app
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Merges a home section's pages into rows, dropping repeats (`web/src/lib/home.ts`). */
object HomePages {
    fun merge(pages: List<HomePage>): List<HomeRow> {
        val rows = LinkedHashMap<String, HomeRow>()
        val seen = HashMap<String, MutableSet<Pair<String, String>>>()
        for (page in pages) for (row in page.rows) {
            val keys = seen.getOrPut(row.name) { mutableSetOf() }
            val fresh = row.items.filter { keys.add(it.provider to it.url) }
            rows[row.name] = rows[row.name]?.let { it.copy(items = it.items + fresh) } ?: row.copy(items = fresh)
        }
        return rows.values.toList()
    }

    /** Keep a missing collection empty instead of substituting an unrelated row. */
    fun rowItems(rows: List<HomeRow>, name: String) = rows.firstOrNull { it.name == name }?.items.orEmpty()

    /** Whether to ask for another page: the provider says so and the last page added something new. */
    fun hasMore(pages: List<HomePage>): Boolean {
        val last = pages.lastOrNull() ?: return true
        if (!last.hasNext) return false
        val before = merge(pages.dropLast(1)).associate { r -> r.name to r.items.map { it.provider to it.url }.toSet() }
        return last.rows.any { row -> row.items.any { (it.provider to it.url) !in before[row.name].orEmpty() } }
    }
}

/** Shared pagination state; callers launch requests in their owning ViewModel's scope. */
internal class HomeSectionPager {
    val pages = mutableStateListOf<HomePage>()
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    val rows get() = HomePages.merge(pages)
    val hasMore get() = HomePages.hasMore(pages)

    suspend fun more(fetch: suspend (Int) -> HomePage) {
        if (loading || !hasMore) return
        loading = true
        // The failure stays until a try works, so its "Try again" keeps its place (and a remote its focus) meanwhile.
        try {
            pages.add(fetch(pages.size + 1))
            error = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.userMessage()
        } finally {
            loading = false
        }
    }
}

class SectionViewModel(application: Application) : AndroidViewModel(application) {
    internal val pager = HomeSectionPager()

    fun more(provider: String, section: Int) {
        viewModelScope.launch { pager.more { page -> getApplication<Application>().app.api.home(provider, section, page) } }
    }
}

/** [horizontal] is the shape of the row's cards, until its titles are in and say so themselves. */
@Composable
fun SectionScreen(provider: String, section: Int, row: String, name: String, horizontal: Boolean, onTitle: (String, String) -> Unit, onBack: () -> Unit) {
    // Navigation scopes this ViewModel to the section's back-stack entry, so opening a
    // title retains its pages. The saveable grid state can then restore the same position.
    val vm: SectionViewModel = viewModel()
    val pager = vm.pager
    val pages = pager.pages
    val loading = pager.loading
    val error = pager.error
    val grid = rememberLazyGridState()
    fun more() = vm.more(provider, section)

    LaunchedEffect(Unit) { if (pages.isEmpty() && error == null) more() }
    val rows = remember(pages.toList()) { pager.rows }
    val items = HomePages.rowItems(rows, row)
    val layout = LocalCatalogLayout.current
    val landscape = rows.firstOrNull { it.name == row }?.horizontal ?: horizontal
    val aspect = if (landscape) 16f / 9f else layout.posterAspect
    val nearEnd by remember { derivedStateOf { (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= grid.layoutInfo.totalItemsCount - 6 } }
    LaunchedEffect(nearEnd, pages.size) { if (nearEnd && error == null) more() }

    val bar = LocalBarSpace.current
    Scaffold(
        modifier = Modifier.padding(top = bar.top),
        topBar = {
            TopAppBar(
                title = { Text(row.ifBlank { name }) },
                navigationIcon = { IconButton(onClick = onBack, modifier = Modifier.tvFocusIndicator()) { Icon(Lucide.ArrowLeft, "Back") } },
                actions = { CastButton() },
                colors = TopAppBarDefaults.topAppBarColors(actionIconContentColor = Palette.text),
            )
        },
    ) { padding ->
        LazyVerticalGrid(
            GridCells.Adaptive(if (landscape) layout.landscapeGridMinWidth else layout.gridMinWidth),
            state = grid,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Gutter - CardInset, end = Gutter - CardInset, top = padding.calculateTopPadding(), bottom = 24.dp + bar.bottom),
            horizontalArrangement = Arrangement.spacedBy(layout.cardSpacing),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(items, key = { _, it -> it.provider + it.url }) { index, item ->
                Poster(
                    item.name, item.poster,
                    modifier = (if (index == 0) Modifier.tvInitialFocus() else Modifier).tvRemembersFocus("section:${item.provider}:${item.url}"),
                    headers = item.posterHeaders, width = null, aspect = aspect, subtitle = item.year?.toString(), quality = item.quality,
                    savedIn = savedList(item.provider, item.url),
                    onClick = { onTitle(item.provider, item.url) },
                )
            }
            // The first page has posters' places to fill; later ones show that more is coming.
            if (loading && error == null) {
                if (pages.isEmpty()) items(12) { PosterPlaceholder(Modifier.loadingCell(it), aspect) }
                else item(span = { GridItemSpan(maxLineSpan) }) { Loading() }
            }
            error?.let { item(span = { GridItemSpan(maxLineSpan) }) { LoadError("Couldn't load this collection", it, { more() }, busy = loading) } }
            if (!loading && error == null && pages.isNotEmpty() && items.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyState(Lucide.Layers, "No titles available", "This collection is empty right now. Go back to browse another collection.", actionLabel = "Back to browsing", onAction = onBack)
            }
        }
    }
}
