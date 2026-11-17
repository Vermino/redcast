package com.oak404.redcast.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONException
import java.io.IOException

/** One paged listing, shared by the grid, the phone player and the Cast queue. */
class Feed(
    val source: FeedSource,
    /** Which clips this listing shows; the rest of each page is passed over. */
    private val keep: (Gif) -> Boolean = { true },
    private val loader: suspend (Int) -> GifPage,
) {

    private val _items = MutableStateFlow<List<Gif>>(emptyList())
    val items: StateFlow<List<Gif>> = _items.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _error = MutableStateFlow<Throwable?>(null)
    val error: StateFlow<Throwable?> = _error.asStateFlow()

    private val _exhausted = MutableStateFlow(false)
    val exhausted: StateFlow<Boolean> = _exhausted.asStateFlow()

    private val _relatedTags = MutableStateFlow<List<String>>(emptyList())
    /** Tags that go with this listing, from its first page, for narrowing it down. */
    val relatedTags: StateFlow<List<String>> = _relatedTags.asStateFlow()

    private val mutex = Mutex()
    private var nextPage = 1

    /** Where the gallery was left, kept here because its scroll state goes with the screen. */
    var scrollIndex = 0
        private set
    var scrollOffset = 0
        private set

    fun rememberScroll(index: Int, offset: Int) {
        scrollIndex = index
        scrollOffset = offset
    }

    /** Fetches the next page, unless a load is already running or the feed has ended. */
    suspend fun loadMore() {
        if (_exhausted.value) return
        if (!mutex.tryLock()) return
        try {
            fetchNext()
        } finally {
            mutex.unlock()
        }
    }

    /** Suspends until [count] items exist or the feed can't supply more. */
    suspend fun ensureLoaded(count: Int) {
        mutex.withLock {
            while (_items.value.size < count && !_exhausted.value) {
                if (!fetchNext()) return
            }
        }
    }

    /** Puts [gif] first, for a change made in the app that the listing would only show after a reload. */
    fun prepend(gif: Gif) {
        _items.update { items -> if (items.none { it.id == gif.id }) listOf(gif) + items else items }
    }

    fun remove(gifIds: Set<String>) {
        if (gifIds.isNotEmpty()) _items.update { items -> items.filterNot { it.id in gifIds } }
    }

    /**
     * The same listing showing only clips that pass [keep], from where this one has got to, with
     * [tapped] kept in its place whatever it is. The clips that pass stay in their order around
     * it, so swiping on from [tapped] carries on down the listing rather than starting at the top.
     */
    fun filtered(tapped: Gif, keep: (Gif) -> Boolean): Feed = Feed(source, keep, loader).also { child ->
        val items = _items.value
        val at = items.indexOfFirst { it.id == tapped.id }
        child._items.value = if (at < 0) {
            listOf(tapped) + items.filter { keep(it) }
        } else {
            items.take(at).filter(keep) + tapped + items.drop(at + 1).filter(keep)
        }
        child.nextPage = nextPage
        child._exhausted.value = _exhausted.value
    }

    /** A new feed over the same source, shuffled a page at a time. */
    fun shuffled(): Feed = Feed(source, keep) { page ->
        loader(page).let { it.copy(gifs = it.gifs.shuffled()) }
    }

    private suspend fun fetchNext(): Boolean {
        _loading.value = true
        _error.value = null
        return try {
            // Muted words, or a filtered listing, can pass over a whole page while more remain,
            // so look a few pages further for something to show.
            var skipped = 0
            while (true) {
                val page = loader(nextPage)
                nextPage++
                if (_relatedTags.value.isEmpty()) _relatedTags.value = page.relatedTags
                // prepend and remove can run while a page loads, so add to whatever is there now.
                var added = 0
                _items.update { items ->
                    val known = items.mapTo(HashSet()) { it.id }
                    val fresh = page.gifs.filter { keep(it) && known.add(it.id) }
                    added = fresh.size
                    items + fresh
                }
                if (nextPage > page.pages) _exhausted.value = true
                if (added > 0 || _exhausted.value) break
                if (++skipped >= MAX_EMPTY_PAGES) {
                    _exhausted.value = true
                    break
                }
            }
            true
        } catch (t: IOException) {
            _error.value = t
            false
        } catch (t: JSONException) {
            _error.value = t
            false
        } finally {
            _loading.value = false
        }
    }

    private companion object {
        const val MAX_EMPTY_PAGES = 5
    }
}

