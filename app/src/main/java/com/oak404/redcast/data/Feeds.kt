package com.oak404.redcast.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Collections
import java.util.WeakHashMap

/** Builds the feed for a source, including the ones assembled on the phone. */
class Feeds(
    private val api: RedgifsApi,
    private val library: Library,
    /** How many clips carry each tag; tag sizes barely move. */
    private val tagSizes: TagSizes = TagSizes(),
) {

    // Every feed still in use, so a change of filter reaches the ones already open.
    private val live = Collections.newSetFromMap(WeakHashMap<Feed, Boolean>())

    @Volatile
    private var filter = ClipFilter()

    /** The screen-shape and length filter every feed applies, those already open included. */
    fun setFilter(filter: ClipFilter) {
        this.filter = filter
        val open = synchronized(live) { live.toList() }
        open.forEach { it.setFilter(filter) }
    }

    /** A feed for [source], filtered like every other. */
    fun create(source: FeedSource): Feed = track(build(source))

    /** Membership comes from the listing before a duration, mute or shape filter hides a tile. */
    fun liked(onPage: (List<String>, Boolean) -> Unit): Feed = track(accountFeed(FeedSource.Liked, onPage))

    private fun accountFeed(source: ApiFeed, onPage: ((List<String>, Boolean) -> Unit)? = null): Feed {
        val version = api.accountVersion
        return Feed(source) { page ->
            if (version != api.accountVersion) throw SignInRequiredException()
            val result = api.feed(source, page)
            if (version != api.accountVersion) throw SignInRequiredException()
            onPage?.invoke(result.gifs.map { it.id }, page >= result.pages)
            visible(result)
        }
    }

    /** [feed] in random order, filtered like every other. */
    fun shuffled(feed: Feed): Feed {
        val source = if (feed.source == FeedSource.Mix || feed.source is FeedSource.Similar) build(feed.source) else feed
        return track(source.shuffled())
    }

    fun mix(follows: List<String>): Feed = track(mixFeed(MixPlan(), follows, emptyList()))

    /** Manual refresh rotates the sources and keeps recent gallery clips behind fresh ones. */
    fun refreshMix(previous: Feed, round: Int, follows: List<String>, broaden: Boolean, older: List<Gif> = emptyList()): Feed {
        val history = (previous.items.value.take(30) + older).distinctBy { it.id }.take(90)
        return track(mixFeed(MixPlan(round, history, broaden), follows, previous.relatedTags.value))
    }

    private fun track(feed: Feed): Feed {
        feed.setFilter(filter)
        synchronized(live) { live += feed }
        // A change that came in between is caught here.
        feed.setFilter(filter)
        return feed
    }

    private fun build(source: FeedSource): Feed = when (source) {
        is FeedSource.SharedClip -> Feed(source) {
            visible(GifPage(listOf(api.sharedClip(source.id)), 1))
        }
        // An order the phone applies goes a page at a time, so clips already showing keep their
        // places in the gallery, the player and the Cast queue.
        is FeedSource.Query -> Feed(source) { page ->
            searchPage(source.search, page).let { it.copy(gifs = source.search.order.arrange(it.gifs)) }
        }
        is ApiFeed -> if (source.requiresUser) accountFeed(source) else Feed(source) { page -> visible(api.feed(source, page)) }
        FeedSource.Mix -> mixFeed(MixPlan(), emptyList(), emptyList())
        is FeedSource.Similar -> {
            var previousCreator: String? = null
            val quick = mutableListOf<Gif>()
            Feed(source) { page ->
                val result = loadSimilar(source, page, previousCreator, quick)
                previousCreator = result.gifs.lastOrNull(filter::passes)?.userName ?: previousCreator
                result
            }
        }
        is FeedSource.SavedList -> {
            val saved = library.lists.value[source.name].orEmpty()
            val discover = library.settings.value.listDiscovery && saved.isNotEmpty()
            Feed(source) { page ->
                when {
                    page == 1 -> GifPage(saved, if (discover) Int.MAX_VALUE else 1)
                    else -> loadLike(saved, page - 1)
                }
            }
        }
        FeedSource.History -> Feed(source) { page ->
            if (page > 1) GifPage(emptyList(), 1) else visible(GifPage(library.history.value, 1))
        }
    }

    /**
     * Whether [feed] is held back by RedGIFs' rate limit: loading, with every request waiting
     * out a cool-off. Null while it isn't, so a screen can say "waiting" instead of an error.
     */
    fun waiting(feed: Feed): Flow<FeedWaiting?> =
        combine(feed.loading, api.coolingOffUntil) { loading, until ->
            if (loading && until != null) FeedWaiting(until) else null
        }.distinctUntilChanged()

    /** One page of [query], without hidden clips or the words it leaves out. */
    private suspend fun searchPage(
        query: SearchQuery,
        page: Int,
        count: Int = RedgifsApi.PAGE_SIZE,
        fresh: Boolean = false,
    ): GifPage {
        val excluded = WordFilter(query.exclude)
        val found = visible(api.feed(FeedSource.Query(query), page, count, fresh))
        return found.copy(
            gifs = found.gifs.filterNot(excluded::matches),
            relatedTags = found.relatedTags.filterNot(excluded::matches),
        )
    }

    /** Clips posted to [saved] since it was last opened, from its newest page. */
    suspend fun newClips(saved: SavedSearch): NewClips = withContext(ApiPriority.background) {
        val newest = searchPage(saved.query.copy(order = SearchOrder.Latest), 1, NEW_CHECK_SIZE, fresh = true)
        val count = countNew(newest.gifs, saved.seenUpTo)
        // A page that's new all the way down means there are more than it shows.
        NewClips(count, atLeast = count > 0 && count == newest.gifs.size && newest.pages > 1)
    }

    /**
     * Up to three of [gif]'s least common tags that together still turn up plenty of clips,
     * so "more like this" follows what's particular about it rather than what's everywhere.
     */
    // Not background work: the viewer asked for "more like this" and is waiting on the answer.
    suspend fun similarTags(gif: Gif): List<String> {
        val taste = library.taste.value
        val tags = gif.tags.filterNot { it in taste.hiddenTags || taste.mutes(it) }.take(MAX_TAGS_CONSIDERED)
        if (tags.isEmpty()) return emptyList()
        coroutineScope {
            tags.filterNot { it in tagSizes }.map { tag ->
                async {
                    try {
                        api.tagSize(tag)?.let { tagSizes[tag] = it }
                    } catch (_: IOException) {
                        // An unknown size just leaves the tag in its original place.
                    }
                }
            }.awaitAll()
        }
        val ranked = distinctiveTags(tags, tagSizes.snapshot(), MIN_TAG_SIZE)
        val tries = (minOf(SIMILAR_TAGS, ranked.size) downTo 2).map { ranked.take(it) }
        val counts = coroutineScope {
            tries.map { candidate ->
                async {
                    try {
                        api.count(SearchQuery(tags = candidate))
                    } catch (_: IOException) {
                        0
                    }
                }
            }.awaitAll()
        }
        return tries.zip(counts).firstOrNull { (_, found) -> found >= MIN_SIMILAR_RESULTS }?.first ?: ranked.take(1)
    }

    private fun visible(page: GifPage): GifPage {
        val taste = library.taste.value
        val showPromoted = library.settings.value.showPromoted
        return page.copy(
            gifs = page.gifs.filterNot { taste.hides(it) || (it.promoted && !showPromoted) },
            relatedTags = page.relatedTags.filterNot { it in taste.hiddenTags || taste.mutes(it) },
        )
    }

    private fun mixFeed(plan: MixPlan, follows: List<String>, adjacent: List<String>): Feed {
        val version = api.accountVersion
        val profile = { plan.profile(library.taste.value, System.currentTimeMillis() / 1000) }
        val pages by lazy {
            val taste = profile()
            val sources = plan.sources(taste, taste.recent.map { it.topic }, follows, adjacent)
            MixPages(plan, sources) { source, cursor, fresh -> api.feed(source, cursor, fresh = fresh) }
        }
        return Feed(FeedSource.Mix) { page ->
            if (version != api.accountVersion && follows.isNotEmpty()) throw SignInRequiredException()
            val response = pages.load(page, follows, profile, { library.settings.value.showPromoted }, adjacent,
                { filter }, library.settings.value.discovery)
            if (version != api.accountVersion && follows.isNotEmpty()) throw SignInRequiredException()
            response
        }.also { it.accountBound = follows.isNotEmpty() }
    }

    /** More like a collection: its own tags and creators, ranked by how often they appear in it. */
    private suspend fun loadLike(saved: List<Gif>, page: Int): GifPage {
        val inList = saved.mapTo(HashSet()) { it.id }
        val found = ranked(collectionTaste(saved, library.taste.value), page)
        return visible(found.copy(gifs = found.gifs.filterNot { it.id in inList }))
    }

    private suspend fun ranked(taste: Taste, page: Int): GifPage {
        val tags = taste.topTags(MIX_TAGS).map { FeedSource.Tag(it) }
        val creators = taste.topCreators(MIX_CREATORS).map { FeedSource.CreatorGifs(it) }
        // Tags and creators in turn, strongest first, so every page has some of each.
        val sources = (0 until maxOf(tags.size, creators.size))
            .flatMap { listOfNotNull(tags.getOrNull(it), creators.getOrNull(it)) }
        if (sources.isEmpty()) return GifPage(emptyList(), 0)

        // A few sources per page, taking turns, rather than every source every page: a third
        // of the requests, and still all of them every few pages.
        val results = coroutineScope {
            mixRotation(sources, page, MIX_SOURCES_PER_PAGE).map { (source, sourcePage) ->
                async {
                    // One dead creator or tag shouldn't sink the whole page.
                    runCatchingIo { api.feed(source, sourcePage, MIX_SOURCE_SIZE).gifs }
                }
            }.awaitAll()
        }
        // All of them failing is the network or a rate limit, not the end of the mix: say so,
        // or five empty pages in a row would end the feed for good.
        if (results.all { it.isFailure }) throw results.first().exceptionOrNull() as IOException
        val candidates = results.flatMap { it.getOrDefault(emptyList()) }
        return GifPage(MixRanker.rank(candidates, taste), Int.MAX_VALUE)
    }

    private suspend fun loadSimilar(
        source: FeedSource.Similar, page: Int, previous: String?, quick: MutableList<Gif>,
    ): GifPage {
        val gif = source.gif
        val taste = library.taste.value
        val tags = source.tags.filterNot { it in taste.hiddenTags || taste.mutes(it) }
        var retry: IOException? = null
        val fromTags = try {
            when {
                source.discover && tags.isEmpty() -> api.feed(FeedSource.Trending, page)
                source.discover -> api.feed(FeedSource.Query(SearchQuery(tags = tags.take(1), order = SearchOrder.Latest)), page)
                tags.isEmpty() -> GifPage(emptyList(), 1)
                else -> api.feed(FeedSource.Tag(tags.joinToString(",")), page)
            }
        } catch (e: IOException) {
            if (page > 1 || (e is ApiException && e.status == 429)) throw e
            retry = e
            GifPage(emptyList(), 1)
        }
        if (page == 1) {
            try {
                val refreshed = api.recommended(gif.id)
                quick.clear()
                quick.addAll(refreshed)
            } catch (e: IOException) {
                if (retry != null || (e is ApiException && e.status == 429)) throw e
                retry = e
            }
        }
        val scorer = Similarity(gif, library.taste.value, tags, tagSizes.snapshot(), source.discover)
        val ranked = scorer.rank(fromTags.gifs, quick, library.settings.value.showPromoted, previous,
            searchIncomplete = retry != null || page < fromTags.pages, laterPage = page > 1)
        return visible(fromTags.copy(gifs = ranked, retry = retry))
    }

    private companion object {
        const val MIX_TAGS = 5
        const val MIX_CREATORS = 4
        const val MIX_SOURCES_PER_PAGE = 4
        const val MIX_SOURCE_SIZE = RedgifsApi.PAGE_SIZE
        const val SIMILAR_TAGS = 3
        const val MAX_TAGS_CONSIDERED = 12
        const val MIN_TAG_SIZE = 500L
        const val MIN_SIMILAR_RESULTS = 60
        const val NEW_CHECK_SIZE = 40
    }
}

/**
 * The sources page [page] of a mix asks, each with the page of its own to ask for: [perPage]
 * of [sources] at a time, round and round, so each source's pages follow on from the last
 * time it came up.
 */
internal fun <T> mixRotation(sources: List<T>, page: Int, perPage: Int): List<Pair<T, Int>> {
    if (sources.isEmpty()) return emptyList()
    val take = minOf(perPage, sources.size)
    // Turn t of the endless round goes to source t % size, for the (t / size + 1)th time.
    val first = (page - 1) * take
    return (first until first + take).map { turn -> sources[turn % sources.size] to turn / sources.size + 1 }
}

/** [block]'s result, or the [IOException] it threw; anything else (cancellation too) still throws. */
private inline fun <T> runCatchingIo(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: IOException) {
    Result.failure(e)
}

/** A feed waiting out a rate limit; requests go again at [resumesAtMs], in wall-clock ms. */
data class FeedWaiting(val resumesAtMs: Long)

/** New clips in a saved search; [atLeast] when there are more than were counted. */
data class NewClips(val count: Int, val atLeast: Boolean = false) {
    val label: String get() = "$count${if (atLeast) "+" else ""} new"
}

/**
 * What a collection is about, as a taste: every clip in it counts as liked. The person's own
 * hidden tags, creators and seen clips still apply, so discovery doesn't repeat itself.
 */
internal fun collectionTaste(saved: List<Gif>, own: Taste): Taste =
    saved.fold(Taste()) { taste, gif -> taste.record(gif, Signal.Liked) }.copy(
        hiddenGifs = own.hiddenGifs,
        hiddenCreators = own.hiddenCreators,
        hiddenTags = own.hiddenTags,
        mutedWords = own.mutedWords,
        seen = own.seen,
    )
