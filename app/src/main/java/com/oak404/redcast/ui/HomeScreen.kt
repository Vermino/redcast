package com.oak404.redcast.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Surface
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.key
import androidx.compose.ui.platform.testTag
import com.oak404.redcast.data.ApiChangedException
import com.oak404.redcast.data.ClipFilter
import com.oak404.redcast.data.SavedSearch
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.SuggestionChip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import com.oak404.redcast.data.SearchOrder
import com.oak404.redcast.data.SearchQuery
import com.oak404.redcast.data.searchOf
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.itemsIndexed as staggeredItemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import android.content.res.Configuration
import com.oak404.redcast.data.Creator
import com.oak404.redcast.data.Feed
import com.oak404.redcast.data.FeedLayout
import com.oak404.redcast.data.FeedSource
import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.SignInRequiredException
import com.oak404.redcast.data.aspectRatio
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Whatever the bottom bar has picked. An open search shows Explore over any page. */
@Composable
fun HomeScreen(viewModel: MainViewModel) {
    BackHandler(enabled = viewModel.searching) { viewModel.closeSearch() }
    when (if (viewModel.searching) Section.Explore else viewModel.tab.section) {
        Section.Feeds -> FeedsPage(viewModel)
        Section.Explore -> ExplorePage(viewModel)
        Section.Library -> LibraryPage(viewModel)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FeedsPage(viewModel: MainViewModel) {
    val signedIn by viewModel.session.signedIn.collectAsStateWithLifecycle()
    val tab = viewModel.tab
    val locked = tab == HomeTab.ForYou && !signedIn
    AppScaffold(viewModel, "Redcast", shuffle = viewModel.feedFor(tab).takeUnless { locked }) {
        ApiChangedBanner(viewModel)
        PrimaryTabRow(selectedTabIndex = HomeTab.feeds.indexOf(tab).coerceAtLeast(0)) {
            HomeTab.feeds.forEach { feed ->
                Tab(
                    selected = feed == tab,
                    onClick = { viewModel.showFeed(feed) },
                    text = { Text(feed.label, maxLines = 1) },
                    unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        when {
            locked -> SignInPrompt()
            tab == HomeTab.Mix -> {
                val mix = viewModel.mix
                MixHeader(viewModel)
                key(mix) {
                    val loading by mix.loading.collectAsStateWithLifecycle()
                    val clips by mix.items.collectAsStateWithLifecycle()
                    PullToRefreshBox(
                        isRefreshing = loading && clips.isEmpty(),
                        onRefresh = { viewModel.freshMix() },
                        modifier = Modifier.weight(1f).fillMaxWidth().testTag("mix-gallery"),
                    ) { FeedGrid(viewModel, mix) }
                }
            }
            else -> FeedGrid(viewModel, viewModel.feedFor(tab))
        }
    }
}

/** The search box and everything for building a search. The header's search button lands here. */
@Composable
private fun ExplorePage(viewModel: MainViewModel) {
    var query by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    // Opened over another page, back closes it; as the Explore tab itself there is nowhere back to go.
    val overAnotherPage = viewModel.searching && (viewModel.tab.section != Section.Explore || viewModel.backStack.isNotEmpty())
    val close = {
        query = ""
        viewModel.closeSearch()
    }
    LaunchedEffect(viewModel.searching) {
        if (viewModel.searching) focus.requestFocus()
    }
    AppScaffold(viewModel, "Explore", onBack = close.takeIf { overAnotherPage }) {
        TextField(
            value = query,
            onValueChange = {
                query = it
                viewModel.onQueryChanged(it.trim().removePrefix("-"))
            },
            placeholder = { Text("Search, or add tags") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = {
                        query = ""
                        viewModel.onQueryChanged("")
                    }) { Icon(Icons.Default.Close, contentDescription = "Clear what is typed") }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(28.dp),
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                val text = query.trim()
                if (text.startsWith("-")) {
                    val word = text.removePrefix("-").trim()
                    if (word.isNotEmpty()) viewModel.draft = viewModel.draft.withExcluded(word)
                } else {
                    viewModel.search(viewModel.draft.copy(text = text))
                }
                query = ""
                viewModel.onQueryChanged("")
            }),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).focusRequester(focus),
        )
        SearchBuilder(viewModel, query) { query = "" }
    }
}

/**
 * Everything under the open search bar: the tags picked so far, the sort order, suggestions
 * for what's typed, and recent searches and popular tags when nothing is.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchBuilder(viewModel: MainViewModel, typed: String, clearTyped: () -> Unit) {
    val suggestions by viewModel.suggestions.collectAsStateWithLifecycle()
    val trending by viewModel.trendingTags.collectAsStateWithLifecycle()
    val taste by viewModel.library.taste.collectAsStateWithLifecycle()
    val draft = viewModel.draft
    val excluding = typed.trim().startsWith("-")
    val withTyped = draft.copy(text = if (excluding) "" else typed.trim())

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        if (draft.tags.isNotEmpty() || draft.exclude.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                draft.tags.forEach { tag ->
                    InputChip(
                        selected = true,
                        onClick = { viewModel.draft = draft.withExcluded(tag) },
                        label = { Text(tag, maxLines = 1) },
                        trailingIcon = { RemoveChip(tag) { viewModel.draft = draft.without(tag) } },
                    )
                }
                draft.exclude.forEach { word ->
                    InputChip(
                        selected = false,
                        onClick = { viewModel.draft = draft.withTag(word) },
                        label = { Text("−$word", maxLines = 1, textDecoration = TextDecoration.LineThrough) },
                        trailingIcon = { RemoveChip(word) { viewModel.draft = draft.without(word) } },
                        colors = InputChipDefaults.inputChipColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            labelColor = MaterialTheme.colorScheme.onErrorContainer,
                        ),
                    )
                }
            }
            Text(
                "Clips need every tag. Tap a tag to leave it out instead.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(horizontal = 12.dp),
            modifier = Modifier.padding(vertical = 4.dp),
        ) {
            items(SearchOrder.entries) { order ->
                FilterChip(
                    selected = order == draft.order,
                    onClick = { viewModel.draft = draft.copy(order = order) },
                    label = { Text(order.label, maxLines = 1) },
                )
            }
        }

        SortNote(draft.order)

        Button(
            onClick = {
                clearTyped()
                viewModel.search(withTyped)
            },
            enabled = !withTyped.isEmpty,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        ) {
            Icon(Icons.Default.Search, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(
                if (withTyped.isEmpty) "Search" else "Search ${withTyped.title}",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        HorizontalDivider(Modifier.padding(top = 4.dp))

        if (suggestions.isNotEmpty() && typed.isNotBlank()) {
            suggestions.forEach { suggestion ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            clearTyped()
                            viewModel.pickSuggestion(suggestion, exclude = excluding)
                        }
                        .padding(start = 16.dp),
                ) {
                    Icon(
                        when {
                            excluding -> Icons.Default.Block
                            suggestion.isTag -> Icons.Default.Add
                            else -> Icons.Default.Search
                        },
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        if (excluding) "Leave out ${suggestion.text}" else suggestion.text,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 14.dp),
                    )
                    if (suggestion.isTag && !excluding) {
                        IconButton(onClick = {
                            clearTyped()
                            viewModel.pickSuggestion(suggestion, exclude = true)
                        }) {
                            Icon(Icons.Default.Block, contentDescription = "Leave out ${suggestion.text}")
                        }
                    }
                }
            }
            HorizontalDivider()
        }

        if (typed.isBlank()) {
            if (draft.isEmpty && draft.exclude.isEmpty()) {
                RecentSearches(viewModel) { picked -> viewModel.search(picked) }
            }
            val inDraft = (draft.tags + draft.exclude).map { it.lowercase() }.toSet()
            val counts = trending.associate { it.name to it.count }
            val popular = (taste.pinnedTags + trending.map { it.name }).distinct()
                .filterNot { it.lowercase() in inDraft || it in taste.hiddenTags || taste.mutes(it) }
            if (popular.isNotEmpty() && draft.tags.isEmpty()) {
                // One list, two ways to use it: open a tag's own page, or start a search with it.
                Text(
                    "Popular tags",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                )
                popular.take(POPULAR_TAGS).forEach { tag ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable { viewModel.openTag(tag) }.padding(start = 16.dp),
                    ) {
                        Text(tag, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        counts[tag]?.let { Text(compactCount(it), style = MaterialTheme.typography.bodySmall) }
                        IconButton(onClick = { viewModel.draft = draft.withTag(tag) }) {
                            Icon(Icons.Default.Add, contentDescription = "Add $tag to the search")
                        }
                    }
                }
            } else if (popular.isNotEmpty()) {
                Text(
                    "Add another tag",
                    style = MaterialTheme.typography.titleSmall,
                    modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 12.dp),
                ) {
                    popular.take(POPULAR_TAGS).forEach { tag ->
                        SuggestionChip(
                            onClick = { viewModel.draft = draft.withTag(tag) },
                            label = { Text(tag, maxLines = 1) },
                        )
                    }
                }
            }
            Text(
                "Type -word and press search to leave a word out. Mute words everywhere in Settings.",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

@Composable
private fun RemoveChip(label: String, onRemove: () -> Unit) {
    Icon(
        Icons.Default.Close,
        contentDescription = "Remove $label",
        modifier = Modifier.size(18.dp).clickable(onClick = onRemove),
    )
}

/**
 * Tag chips that steer My Mix: the pinned ones, then the tags this viewer has taken to. The site's
 * trending tags only stand in until there is something learned.
 */
@Composable
private fun MixHeader(viewModel: MainViewModel) {
    val taste by viewModel.library.taste.collectAsStateWithLifecycle()
    val trending by viewModel.trendingTags.collectAsStateWithLifecycle()
    val chips = remember(taste, trending) { taste.mixChips(trending.map { it.name }) }
    var adding by remember { mutableStateOf(false) }
    val exhausted by viewModel.mix.exhausted.collectAsStateWithLifecycle()
    val clips by viewModel.mix.items.collectAsStateWithLifecycle()

    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { viewModel.freshMix() }) {
            Icon(Icons.Default.Refresh, contentDescription = "Refresh My Mix")
        }
        IconButton(onClick = { viewModel.openSettings(SettingsPage.Interests) }) {
            Icon(Icons.Default.Tune, contentDescription = "Tune My Mix")
        }
        if (exhausted && clips.isNotEmpty()) {
            TextButton(onClick = { viewModel.freshMix(broaden = true) }) { Text("Explore more") }
        }
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(end = 8.dp),
            modifier = Modifier.weight(1f),
        ) {
            items(chips.pinned, key = { "pinned $it" }) { tag ->
                FilterChip(
                    selected = true,
                    onClick = { viewModel.togglePinned(tag) },
                    label = { Text(tag, maxLines = 1) },
                    leadingIcon = { Icon(Icons.Default.PushPin, contentDescription = "Pinned", modifier = Modifier.size(16.dp)) },
                )
            }
            items(chips.learned + chips.suggested, key = { it }) { tag ->
                FilterChip(
                    selected = false,
                    onClick = { viewModel.togglePinned(tag) },
                    label = { Text(tag, maxLines = 1) },
                )
            }
            item(key = "add a tag") {
                AssistChip(
                    onClick = { adding = true },
                    label = { Text("Add") },
                    leadingIcon = { Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp)) },
                )
            }
        }
    }
    Text(
        when {
            chips.learned.isNotEmpty() -> "Pinned first, then the tags you like and finish most. Tap one to pin it."
            chips.pinned.isNotEmpty() -> "Your pinned tags. More show up here as you like and finish clips."
            else -> "Popular tags for now. Pin a few to steer this feed; it also learns from what you like, finish and skip."
        },
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
    )
    if (adding) AddTagDialog(viewModel) { adding = false }
}

/** Find a tag by name and pin it to My Mix. */
@Composable
private fun AddTagDialog(viewModel: MainViewModel, onDismiss: () -> Unit) {
    val suggestions by viewModel.suggestions.collectAsStateWithLifecycle()
    var typed by remember { mutableStateOf("") }
    val done = {
        viewModel.onQueryChanged("")
        onDismiss()
    }
    AlertDialog(
        onDismissRequest = done,
        title = { Text("Pin a tag to My Mix") },
        text = {
            Column {
                OutlinedTextField(
                    value = typed,
                    onValueChange = {
                        typed = it
                        viewModel.onQueryChanged(it)
                    },
                    label = { Text("Tag") },
                    singleLine = true,
                )
                suggestions.filter { it.isTag }.take(ADD_TAG_SUGGESTIONS).forEach { suggestion ->
                    Text(
                        suggestion.text,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                if (suggestion.text !in viewModel.library.taste.value.pinnedTags) viewModel.togglePinned(suggestion.text)
                                done()
                            }
                            .padding(vertical = 12.dp),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = done) { Text("Done") } },
    )
}

@Composable
fun ListingScreen(viewModel: MainViewModel, feed: Feed) {
    val taste by viewModel.library.taste.collectAsStateWithLifecycle()
    val tag = (feed.source as? FeedSource.Tag)?.name
    val search = searchOf(feed.source)
    val clips by feed.items.collectAsStateWithLifecycle()

    AppScaffold(viewModel, feed.source.title, onBack = viewModel::back, shuffle = feed.takeIf { clips.isNotEmpty() }) {
        (feed.source as? FeedSource.Similar)?.let { source ->
            SimilarChoices(source.discover, source.gif.userName, { viewModel.changeSimilarMode(source, it) }) {
                viewModel.openCreator(source.gif.userName)
            }
        }
        // What only this page can do sits here, so the bar above never changes.
        ActionRow {
            if (tag != null) {
                val pinned = tag in taste.pinnedTags
                ActionChip(Icons.Default.PushPin, if (pinned) "Pinned to My Mix" else "Pin to My Mix", pinned) {
                    viewModel.togglePinned(tag)
                }
                ActionChip(Icons.Default.Block, "Hide this tag") {
                    viewModel.hideTag(tag)
                    viewModel.back()
                }
            }
            if (search != null) {
                val savedSearches by viewModel.library.savedSearches.collectAsStateWithLifecycle()
                val saved = savedSearches.any { it.query == search }
                ActionChip(
                    if (saved) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                    if (saved) "Saved search" else "Save search",
                    saved,
                ) { viewModel.toggleSaved(search) }
                ActionChip(Icons.Default.Edit, "Change search") { viewModel.editSearch(feed) }
            }
            if (feed.source is FeedSource.SavedList) {
                val settings by viewModel.library.settings.collectAsStateWithLifecycle()
                ActionChip(Icons.Default.AutoAwesome, "Then more like these", settings.listDiscovery) {
                    viewModel.setListDiscovery(!settings.listDiscovery)
                }
            }
            if (feed.source == FeedSource.History) {
                ActionChip(Icons.Default.DeleteOutline, "Clear history", onClick = viewModel::clearHistory)
            }
        }
        if (search != null) NarrowRow(viewModel, feed, search)
        (feed.source as? FeedSource.Query)?.let { SortNote(it.search.order) }
        Box(Modifier.weight(1f)) {
            FeedGrid(viewModel, feed)
        }
    }
}

/** Says when a search's order is the phone's doing rather than the site's. */
@Composable
private fun SortNote(order: SearchOrder) {
    val note = order.note ?: return
    Text(note, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
}

/** A page's own actions, in a row under the top bar. Takes no room when the page has none. */
@Composable
fun ActionRow(content: @Composable RowScope.() -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
        content = content,
    )
}

@Composable
fun ActionChip(icon: ImageVector, label: String, selected: Boolean = false, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, maxLines = 1) },
        leadingIcon = { Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp)) },
    )
}

/** Tags that go with a search's results, each one a tap away from narrowing it further. */
@Composable
private fun NarrowRow(viewModel: MainViewModel, feed: Feed, search: SearchQuery) {
    val related by feed.relatedTags.collectAsStateWithLifecycle()
    val inSearch = (search.tags + search.exclude).map { it.lowercase() }.toSet()
    val tags = related.filterNot { it.lowercase() in inSearch }.take(NARROW_TAGS)
    if (tags.isEmpty()) return
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        contentPadding = PaddingValues(horizontal = 8.dp),
    ) {
        items(tags, key = { it }) { tag ->
            SuggestionChip(
                onClick = { viewModel.narrow(feed, tag) },
                label = { Text("+ $tag", maxLines = 1) },
            )
        }
    }
}

@Composable
fun FeedGrid(viewModel: MainViewModel, feed: Feed) {
    val settings by viewModel.library.settings.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf(false) }
    if (editing) {
        LengthDialog(settings, dismiss = { editing = false }) { min, max ->
            viewModel.updateSettings { it.copy(minClipSec = min, maxClipSec = max) }
            editing = false
        }
    }
    Column(Modifier.fillMaxSize()) {
        FeedFilters(viewModel, settings) { editing = true }
        Gallery(viewModel, feed) { editing = true }
    }
}

@Composable
private fun Gallery(viewModel: MainViewModel, feed: Feed, editLength: () -> Unit) {
    val gifs by feed.items.collectAsStateWithLifecycle()
    val waiting = feedWaitMessage(viewModel, feed)
    val loading by feed.loading.collectAsStateWithLifecycle()
    val error by feed.error.collectAsStateWithLifecycle()
    val exhausted by feed.exhausted.collectAsStateWithLifecycle()
    val settings by viewModel.library.settings.collectAsStateWithLifecycle()
    val taste by viewModel.library.taste.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    // Muting or hiding something applies to listings already loaded too. Each clip keeps its
    // place in the feed, which is what the player opens at.
    // The feed itself leaves out clips that don't fit the screen-shape and length filters, so
    // every tile here is one the player plays, in the same order.
    val shown = remember(gifs, taste) { gifs.withIndex().filterNot { taste.hidesByRule(it.value) } }
    val currentShown by rememberUpdatedState(shown)
    val held by feed.held.collectAsStateWithLifecycle()
    val filteredOut by feed.filteredOut.collectAsStateWithLifecycle()
    val portrait = LocalConfiguration.current.orientation != Configuration.ORIENTATION_LANDSCAPE
    // Only the player goes into the picture-in-picture window, where it keeps the full-screen
    // shape (KeepScreenShape). Should a gallery ever show in the window, its shape says nothing
    // about how the phone is held either.
    val inWindow = LocalPictureInPicture.current?.inWindow == true
    LaunchedEffect(portrait, inWindow) { if (!inWindow) viewModel.onScreenShape(portrait) }
    // Per feed: the state of a grid that has left composition keeps reporting its old size.
    // The feed holds the position instead, because these go whenever another screen opens. It
    // holds the clip there too, as the filter may have changed since.
    val start = remember(feed) { feed.scrollIndexIn(shown.map { it.value.id }) }
    val grid = remember(feed) { LazyGridState(start, feed.scrollOffset) }
    val staggered = remember(feed) {
        LazyStaggeredGridState(start, feed.scrollOffset)
    }
    val list = remember(feed) { LazyListState(start, feed.scrollOffset) }
    val layout = settings.layout
    // On its side the screen has its own column count and wide tiles, so more than a sliver of a
    // clip fits its short height. In the staggered grid no tile there is taller than it is wide.
    val columns = if (portrait) settings.columns else settings.landscapeColumns
    val gridShape = if (portrait) 9f / 16f else 16f / 9f
    val narrowest = if (portrait) 0f else 1f

    DisposableEffect(feed, layout) {
        onDispose {
            val (index, offset) = when (layout) {
                FeedLayout.Grid -> grid.firstVisibleItemIndex to grid.firstVisibleItemScrollOffset
                FeedLayout.Staggered -> staggered.firstVisibleItemIndex to staggered.firstVisibleItemScrollOffset
                FeedLayout.List -> list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
            }
            feed.rememberScroll(index, offset, currentShown.getOrNull(index)?.value?.id)
        }
    }

    // Turning the phone (or any change of filter) re-filters the tiles; stay with the clip that
    // was at the top, or the next one still shown.
    val place = remember(feed) { GalleryPlace(feed.filter.value, gifs) }
    val filter by feed.filter.collectAsStateWithLifecycle()
    val firstVisible = {
        when (layout) {
            FeedLayout.Grid -> grid.firstVisibleItemIndex
            FeedLayout.Staggered -> staggered.firstVisibleItemIndex
            FeedLayout.List -> list.firstVisibleItemIndex
        }
    }
    val across by rememberUpdatedState(if (layout == FeedLayout.List) 1 else columns)
    LaunchedEffect(feed, layout) {
        var laidOut = 0
        snapshotFlow {
            firstVisible() to when (layout) {
                FeedLayout.Grid -> grid.layoutInfo.viewportSize.width
                FeedLayout.Staggered -> staggered.layoutInfo.viewportSize.width
                FeedLayout.List -> list.layoutInfo.viewportSize.width
            }
        }.collect { (index, width) ->
            // A new width is the screen turning, not the viewer scrolling.
            val resized = laidOut != 0 && width != laidOut
            laidOut = width
            // Mid re-filter the grid shows whatever lands at the top; that isn't a place to keep.
            if (place.filter != feed.filter.value) return@collect
            val anchor = currentShown.indexOfFirst { it.value.id == place.anchorId }
            when {
                // A turn changes the columns, and may clip the scroll on the way: back to the anchor.
                resized && anchor >= 0 -> when (layout) {
                    FeedLayout.Grid -> grid.requestScrollToItem(anchor)
                    FeedLayout.Staggered -> staggered.requestScrollToItem(anchor)
                    FeedLayout.List -> list.requestScrollToItem(anchor)
                }
                // A grid starts the top row at that row's first clip. While the anchor is still on
                // it, it stays the anchor, so turning there and back doesn't creep up the feed.
                anchor >= 0 && anchor in index until index + across -> Unit
                else -> currentShown.getOrNull(index)?.let { place.anchorId = it.value.id }
            }
        }
    }
    LaunchedEffect(feed, shown, filter) {
        val now = feed.filter.value
        if (filter != now || gifs !== feed.items.value) return@LaunchedEffect
        val unchanged = place.items === gifs
        place.items = gifs
        if (place.filter == now) return@LaunchedEffect
        // Square or unsized clips may all survive a turn. Resume tracking scroll even
        // when the item flow did not emit a new list.
        if (unchanged || shown.isEmpty()) {
            place.filter = now
            return@LaunchedEffect
        }
        val target = feed.placeOf(place.anchorId, shown.map { it.value.id })
        // Once the grid has laid out the new tiles; scrolling the old ones would be undone.
        // Until the new place is taken, what passes through the top isn't a place to keep.
        snapshotFlow {
            when (layout) {
                FeedLayout.Grid -> grid.layoutInfo.totalItemsCount
                FeedLayout.Staggered -> staggered.layoutInfo.totalItemsCount
                FeedLayout.List -> list.layoutInfo.totalItemsCount
            }
        }.first { it == shown.size }
        when (layout) {
            FeedLayout.Grid -> grid.scrollToItem(target)
            FeedLayout.Staggered -> staggered.scrollToItem(target)
            FeedLayout.List -> list.scrollToItem(target)
        }
        place.anchorId = (shown.getOrNull(firstVisible()) ?: shown[target]).value.id
        place.filter = now
    }
    // Observe filter changes without cancelling a page already in flight. Feed applies
    // the latest filter when the reply lands, even if the request started before it.
    LaunchedEffect(feed, layout) {
        // Prime the feed before observing the viewport so initial page read-ahead is preserved.
        if (feed.items.value.isEmpty() && feed.error.value == null) feed.loadMore()
        snapshotFlow {
            val (last, total) = when (layout) {
                FeedLayout.Grid -> grid.layoutInfo.run { visibleItemsInfo.lastOrNull()?.index to totalItemsCount }
                FeedLayout.Staggered -> staggered.layoutInfo.run { visibleItemsInfo.lastOrNull()?.index to totalItemsCount }
                FeedLayout.List -> list.layoutInfo.run { visibleItemsInfo.lastOrNull()?.index to totalItemsCount }
            }
            // The count too, so a filtered load that added only a few clips, still leaving the
            // end in view, asks again. A feed that holds or ends adds nothing, which stops it.
            val count = currentShown.size
            val nearEnd = count == 0 || (total == count && (last ?: 0) >= total - LOAD_AHEAD)
            Triple(nearEnd, count, filter)
        }.collect { (nearEnd, count, _) ->
            if (nearEnd && (count > 0 || feed.error.value == null) &&
                !(feed.source is FeedSource.Similar && feed.error.value != null)
            ) feed.loadMore()
        }
    }
    // With clips already showing there's no room for the full-screen error, so a next page
    // that fails says so in passing; scrolling to the end again retries it.
    LaunchedEffect(error) {
        val failed = error
        if (failed != null && failed !is SignInRequiredException && feed.items.value.isNotEmpty()) {
            viewModel.onLoadMoreFailed(failed)
        }
    }


    Box(Modifier.fillMaxSize()) {
        when {
            gifs.isEmpty() && error is SignInRequiredException -> SignInPrompt()
            gifs.isEmpty() && error != null -> Message(error?.message ?: "Couldn't load this feed") {
                Button(onClick = { scope.launch { feed.loadMore() } }) { Text("Retry") }
                if (error is ApiChangedException) {
                    TextButton(onClick = { viewModel.checkForUpdates(manual = true) }) { Text("Check for updates") }
                }
            }
            gifs.isEmpty() && waiting != null -> Message(waiting)
            gifs.isEmpty() && exhausted && filteredOut > 0 -> Message("Nothing here fits your filters") {
                TextButton(onClick = editLength) { Text("Edit length") }
            }
            gifs.isEmpty() && exhausted && feed.source == FeedSource.Mix -> Message("You're caught up") {
                Button(onClick = { viewModel.freshMix(broaden = true) }) { Text("Explore more") }
            }
            gifs.isEmpty() && exhausted -> Message("Nothing here yet")
            gifs.isEmpty() && held -> Message("Nothing here fits your filters yet") {
                Button(onClick = { scope.launch { feed.lookFurther() } }) { Text("Look further") }
            }
            gifs.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                if (loading) CircularProgressIndicator()
            }
            layout == FeedLayout.List -> InlineList(viewModel, feed, shown, list)

            layout == FeedLayout.Staggered -> LazyVerticalStaggeredGrid(
                columns = StaggeredGridCells.Fixed(columns),
                state = staggered,
                contentPadding = PaddingValues(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalItemSpacing = 4.dp,
                modifier = Modifier.fillMaxSize(),
            ) {
                staggeredItemsIndexed(shown, key = { _, item -> item.value.id }) { _, (index, gif) ->
                    GifCard(gif, gif.aspectRatio.coerceAtLeast(narrowest)) { viewModel.openGif(feed, index) }
                }
            }
            else -> LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                state = grid,
                contentPadding = PaddingValues(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                itemsIndexed(shown, key = { _, item -> item.value.id }) { _, (index, gif) ->
                    GifCard(gif, gridShape) { viewModel.openGif(feed, index) }
                }
            }
        }
        // The filter held loading back after a few thin pages; more only when asked for.
        if (waiting != null && gifs.isNotEmpty()) {
            Surface(Modifier.align(Alignment.BottomCenter), tonalElevation = 6.dp) {
                Text(waiting, modifier = Modifier.padding(12.dp))
            }
        } else if (feed.source is FeedSource.Similar && error != null && gifs.isNotEmpty()) {
            Button(
                onClick = { scope.launch { feed.loadMore() } },
                modifier = Modifier.align(Alignment.BottomCenter),
            ) { Text("Retry missing matches") }
        } else if (held && gifs.isNotEmpty() && !loading) {
            Box(Modifier.fillMaxSize().padding(16.dp), Alignment.BottomCenter) {
                Button(onClick = { scope.launch { feed.lookFurther() } }) { Text("Look further") }
            }
        }
    }
}

/** The clip at the top of a gallery, kept across a change of [filter]. */
private class GalleryPlace(var filter: ClipFilter, var items: List<Gif>, var anchorId: String? = null)

@Composable
private fun GifCard(gif: Gif, aspectRatio: Float, onClick: () -> Unit) {
    Box(
        Modifier
            .aspectRatio(aspectRatio)
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xFF1B1B1F))
            .clickable(onClick = onClick),
    ) {
        AsyncImage(
            model = gif.thumbnailUrl,
            contentDescription = "Video by ${gif.userName}",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Text(
            "${gif.durationSec.toInt()}s",
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(4.dp)
                .background(Color(0x99000000), RoundedCornerShape(4.dp))
                .padding(horizontal = 4.dp, vertical = 1.dp),
        )
    }
}

@Composable
private fun RecentSearches(viewModel: MainViewModel, onPick: (SearchQuery) -> Unit) {
    val searches by viewModel.library.searches.collectAsStateWithLifecycle()
    if (searches.isEmpty()) return
    Text(
        "Recent",
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(start = 16.dp, top = 8.dp),
    )
    searches.take(VISIBLE_SEARCHES).map(SearchQuery::fromRecent).filterNot { it.isEmpty }.forEach { search ->
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onPick(search) }
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Icon(Icons.Default.History, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(
                search.title + if (search.order != SearchOrder.Trending) " · ${search.order.label}" else "",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
    }
    TextButton(onClick = viewModel.library::clearSearches) { Text("Clear recent searches") }
    HorizontalDivider()
}

/**
 * Everything kept: likes, follows and history up top, then saved searches with how many clips are
 * new, then the lists.
 */
@Composable
private fun LibraryPage(viewModel: MainViewModel) {
    val saved by viewModel.library.savedSearches.collectAsStateWithLifecycle()
    val newClips by viewModel.newClips.collectAsStateWithLifecycle()
    val lists by viewModel.library.lists.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.refreshNewClips() }

    AppScaffold(viewModel, "Library") {
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    LibraryTile(Icons.Default.ThumbUp, "Liked", Modifier.weight(1f), viewModel::openLiked)
                    LibraryTile(Icons.Default.PersonAdd, "Following", Modifier.weight(1f), viewModel::openFollowing)
                    LibraryTile(Icons.Default.History, "History", Modifier.weight(1f), viewModel::openHistory)
                }
            }
            item { LibraryHeading("Saved searches") }
            if (saved.isEmpty()) {
                item { LibraryHint("Save a search from its results. New clips for it show up here.") }
            }
            items(saved, key = { it.query.toJson().toString() }) { search ->
                SavedSearchRow(viewModel, search, newClips[search.query])
                HorizontalDivider()
            }
            item { LibraryHeading("Lists") }
            if (lists.isEmpty()) {
                item { LibraryHint("Hold a clip in the player to drop it into a list, or use its save button.") }
            }
            items(lists.keys.toList(), key = { "list $it" }) { name ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable { viewModel.openSavedList(name) }.padding(16.dp),
                ) {
                    Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Text(clips(lists[name].orEmpty().size), style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun LibraryTile(icon: ImageVector, label: String, modifier: Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text(label, style = MaterialTheme.typography.titleSmall, maxLines = 1)
        }
    }
}

@Composable
private fun LibraryHeading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

@Composable
private fun LibraryHint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
}

private fun clips(count: Int) = if (count == 1) "1 clip" else "$count clips"

/** 1234 as 1.2K, 3400000 as 3.4M: tag sizes are only worth a glance. */
internal fun compactCount(count: Long): String = when {
    count >= 1_000_000 -> "%.1fM".format(java.util.Locale.US, count / 1_000_000.0)
    count >= 1_000 -> "%.1fK".format(java.util.Locale.US, count / 1_000.0)
    else -> count.toString()
}

@Composable
private fun SavedSearchRow(viewModel: MainViewModel, search: SavedSearch, fresh: com.oak404.redcast.data.NewClips?) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { viewModel.openSavedSearch(search, newestFirst = false) }
            .padding(start = 16.dp, top = 4.dp, bottom = 4.dp),
    ) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(search.query.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(search.query.order.label, style = MaterialTheme.typography.bodySmall)
        }
        if (fresh != null) {
            AssistChip(
                onClick = { viewModel.openSavedSearch(search, newestFirst = true) },
                label = { Text(fresh.label) },
            )
        }
        IconButton(onClick = { viewModel.unsave(search.query) }) {
            Icon(Icons.Default.Close, contentDescription = "Remove ${search.query.title} from Searches")
        }
    }
}

/** Says plainly when RedGIFs has changed something, instead of leaving feeds looking empty. */
@Composable
private fun ApiChangedBanner(viewModel: MainViewModel) {
    val changed by viewModel.apiChanged.collectAsStateWithLifecycle()
    val problem = changed ?: return
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp)) {
            Icon(Icons.Default.Warning, contentDescription = null)
            Text(
                problem.message.orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp),
            )
            TextButton(onClick = { viewModel.checkForUpdates(manual = true) }) { Text("Update") }
            IconButton(onClick = viewModel::dismissApiChanged) {
                Icon(Icons.Default.Close, contentDescription = "Dismiss")
            }
        }
    }
}

@Composable
fun FollowingScreen(viewModel: MainViewModel) {
    val signedIn by viewModel.session.signedIn.collectAsStateWithLifecycle()
    val creators by viewModel.following.collectAsStateWithLifecycle()
    AppScaffold(viewModel, "Following", onBack = viewModel::back) {
        when {
            !signedIn -> SignInPrompt()
            creators.isEmpty() -> Message("You are not following anyone yet")
            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(creators, key = Creator::userName) { creator ->
                    Text(
                        creator.userName,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.openCreator(creator.userName) }
                            .padding(16.dp),
                    )
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun SignInPrompt() {
    val context = LocalContext.current
    Message("Sign in to see your feeds") {
        Button(onClick = { startLogin(context) }) { Text("Sign in") }
    }
}

@Composable
fun Message(text: String, action: @Composable () -> Unit = {}) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(text)
        Spacer(Modifier.height(16.dp))
        action()
    }
}

private const val LOAD_AHEAD = 12
private const val VISIBLE_SEARCHES = 6
private const val POPULAR_TAGS = 30
private const val NARROW_TAGS = 25
private const val ADD_TAG_SUGGESTIONS = 8
