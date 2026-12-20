package com.oak404.redcast.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONException
import java.io.IOException

/**
 * One paged listing, shared by the grid, the phone player and the Cast queue.
 *
 * It keeps every clip it has fetched and shows, in [items], the ones that pass its
 * [ClipFilter], so all of them walk one list: the clip after a tile in the player is the tile
 * after it in the gallery.
 */
class Feed(val source: FeedSource, private val loader: suspend (Int) -> GifPage) {
    internal var accountBound = source.requiresUser

    // Every clip fetched, in order, and the one clip kept showing whatever the filter. Guarded
    // by [lock]: pages land off the main thread while the filter changes on it.
    private val lock = Any()
    private var all: List<Gif> = emptyList()
    private var partialIds = emptySet<String>()
    private val explanations = mutableMapOf<String, String>()

    /** The original reason, even if the viewer has changed their interests since. */
    fun why(id: String): String = synchronized(lock) {
        explanations[id] ?: "This clip was added to your queue while browsing."
    }
    private var pinnedId: String? = null

    private val _items = MutableStateFlow<List<Gif>>(emptyList())

    /** The clips this feed shows: those fetched so far that pass [filter]. */
    val items: StateFlow<List<Gif>> = _items.asStateFlow()

    private val _filteredOut = MutableStateFlow(0)

    /** How many clips fetched so far the filter leaves out. */
    val filteredOut: StateFlow<Int> = _filteredOut.asStateFlow()

    private val _filter = MutableStateFlow(ClipFilter())
    val filter: StateFlow<ClipFilter> = _filter.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    private val _error = MutableStateFlow<Throwable?>(null)
    val error: StateFlow<Throwable?> = _error.asStateFlow()

    private val _exhausted = MutableStateFlow(false)
    val exhausted: StateFlow<Boolean> = _exhausted.asStateFlow()

    private val _held = MutableStateFlow(false)

    /**
     * Set when the filter left out so much that a load spent its whole page budget for too
     * little. Loading stops there, so a strict filter can't run through the API; it goes on
     * after [lookFurther] or a change of filter.
     */
    val held: StateFlow<Boolean> = _held.asStateFlow()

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
    private var scrollAnchor: String? = null

    /** Remembers the gallery's place; [anchorId], the clip at it, keeps the place across a re-filter. */
    fun rememberScroll(index: Int, offset: Int, anchorId: String? = null) {
        scrollIndex = index
        scrollOffset = offset
        scrollAnchor = anchorId
    }

    /** Where the gallery left off, as an index into [shown] (the ids it shows now). */
    fun scrollIndexIn(shown: List<String>): Int =
        scrollAnchor?.let { placeOf(it, shown) } ?: scrollIndex.coerceIn(0, maxOf(0, shown.size - 1))

    /**
     * Where [anchorId] is in [shown], or if it isn't shown any more, the first clip after it
     * that is (else the last before it), so a re-filter keeps the viewer's place.
     */
    fun placeOf(anchorId: String?, shown: List<String>): Int {
        if (shown.isEmpty() || anchorId == null) return 0
        shown.indexOf(anchorId).takeIf { it >= 0 }?.let { return it }
        val order = synchronized(lock) { all }.map { it.id }
        val at = order.indexOf(anchorId)
        if (at < 0) return 0
        val index = shown.withIndex().associate { it.value to it.index }
        order.subList(at, order.size).firstNotNullOfOrNull { index[it] }?.let { return it }
        return order.subList(0, at).asReversed().firstNotNullOfOrNull { index[it] } ?: 0
    }

    /** Shows only clips that pass [filter], over what's already loaded too. */
    fun setFilter(filter: ClipFilter) {
        synchronized(lock) {
            if (filter == _filter.value) return
            _filter.value = filter
            publish()
        }
        _held.value = false
    }

    /**
     * Keeps [gifId] showing whatever the filter, or none when null: the clip on screen in the
     * player, so turning the phone or starting to cast doesn't pull it away mid-watch.
     */
    fun pin(gifId: String?) {
        synchronized(lock) {
            if (gifId == pinnedId) return
            pinnedId = gifId
            publish()
        }
    }

    /** Fetches the next page, unless a load is already running, the feed has ended or is [held]. */
    suspend fun loadMore() {
        if (_exhausted.value || _held.value) return
        if (!mutex.tryLock()) return
        try {
            fetchNext()
        } finally {
            mutex.unlock()
        }
    }

    /** Asked for by the viewer: goes on past a filter that held loading back. */
    suspend fun lookFurther() {
        _held.value = false
        loadMore()
    }

    /** Suspends until [count] items show or the feed can't supply more without being asked. */
    suspend fun ensureLoaded(count: Int) {
        mutex.withLock {
            while (_items.value.size < count && !_exhausted.value && !_held.value) {
                if (!fetchNext()) return
            }
        }
    }

    /** Puts [gif] first, for a change made in the app that the listing would only show after a reload. */
    fun prepend(gif: Gif) {
        synchronized(lock) {
            if (all.any { it.id == gif.id }) return
            all = listOf(gif) + all
            publish()
        }
    }

    /**
     * Puts [gif] straight after the clip [afterId], moving it there if the feed already has it;
     * the listing carries on from there as before. False, changing nothing, when [afterId] isn't
     * in the feed or is [gif] itself. The filter still applies to [gif].
     */
    fun playNext(gif: Gif, afterId: String): Boolean {
        synchronized(lock) {
            if (gif.id == afterId) return false
            val others = all.filterNot { it.id == gif.id }
            val at = others.indexOfFirst { it.id == afterId }
            if (at < 0) return false
            all = others.subList(0, at + 1) + gif + others.subList(at + 1, others.size)
            publish()
            return true
        }
    }

    fun remove(gifIds: Set<String>) {
        if (gifIds.isEmpty()) return
        synchronized(lock) {
            all = all.filterNot { it.id in gifIds }
            publish()
        }
    }

    /** Keep the current clip and everything behind it in place when interests change. */
    internal fun rerankUpcoming(currentId: String, taste: Taste) {
        if (source != FeedSource.Mix) return
        synchronized(lock) {
            val current = all.indexOfFirst { it.id == currentId }
            if (current < 0) return
            all = all.take(current + 1) + all.drop(current + 1).sortedByDescending { MixRanker.score(it, taste) }
            publish()
        }
    }

    /** A new feed over the same source, shuffled a page at a time, with the same filter. */
    fun shuffled(): Feed = Feed(source) { page ->
        loader(page).let { it.copy(gifs = it.gifs.shuffled()) }
    }.also {
        it.accountBound = accountBound
        it.setFilter(_filter.value)
    }

    /** Call holding [lock]. */
    private fun publish() {
        val filter = _filter.value
        val pinned = pinnedId
        _items.value = if (!filter.active) all else all.filter { filter.passes(it) || it.id == pinned }
        _filteredOut.value = all.size - _items.value.size
    }

    /** Loads pages until something more shows; false when nothing could be added. */
    private suspend fun fetchNext(): Boolean {
        _loading.value = true
        _error.value = null
        return try {
            // Muted words, repeats or the filter can leave a page with nothing to add while more
            // remain, so look a few pages further, within a budget.
            var pages = 0
            var shown = 0
            var filteredOut = false
            while (true) {
                val page = loader(nextPage)
                val ownClips = source.isOwnClips(nextPage)
                if (page.retry == null) nextPage++
                pages++
                if (_relatedTags.value.isEmpty()) _relatedTags.value = page.relatedTags
                // prepend and remove can run while a page loads, so add to whatever is there now.
                val filter: ClipFilter
                synchronized(lock) {
                    filter = _filter.value
                    // A retry may reveal hidden metadata or change the ranking of
                    // a quick pick. Replace the provisional page before deduplicating.
                    if (partialIds.isNotEmpty()) all = all.filterNot { it.id in partialIds }
                    val known = all.mapTo(HashSet()) { it.id }
                    var fresh = page.gifs.filter { known.add(it.id) }
                    if (!ownClips) fresh = fresh.withoutRepeats(all)
                    partialIds = if (page.retry == null) emptySet() else fresh.mapTo(hashSetOf()) { it.id }
                    if (page.explanations.isNotEmpty()) fresh.forEach { clip ->
                        page.explanations[clip.id]?.let { explanations[clip.id] = it }
                    }
                    val passing = if (filter.active) fresh.count(filter::passes) else fresh.size
                    if (passing < fresh.size) filteredOut = true
                    shown += passing
                    all = all + fresh
                    publish()
                }
                if (page.retry != null) {
                    _error.value = page.retry
                    return false
                }
                if (nextPage > page.pages) _exhausted.value = true
                if (_exhausted.value) break
                // Unfiltered, a page with anything on it will do, as it always has. Filtered,
                // pages come thinner, so go on to about a screenful rather than have the grid
                // ask again and again for a clip or two at a time.
                if (shown >= if (filter.active) FILTERED_TARGET else 1) break
                if (pages >= MAX_PAGES_PER_LOAD) {
                    // Out of budget. If the filter is why, hold rather than end: turning the
                    // phone or changing the filter may show plenty, and the viewer can ask for more.
                    if (filteredOut || (filter.active && shown > 0)) {
                        _held.value = true
                    } else if (shown == 0) {
                        _exhausted.value = true
                    }
                    break
                }
            }
            shown > 0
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
        /** Pages one load may fetch while they add nothing to show (or, filtered, too little). */
        const val MAX_PAGES_PER_LOAD = 5

        /** Clips a filtered load looks for before it stops: about a screenful of tiles. */
        const val FILTERED_TARGET = 12
    }
}
