package com.oak404.redcast.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import java.io.IOException

/** One Feed serializes calls to this loader. Commit cursor changes only after a usable reply. */
internal class MixPages(
    private val plan: MixPlan,
    sources: List<ApiFeed>,
    private val read: suspend (ApiFeed, Int, Boolean) -> GifPage,
) {
    private var remaining = sources.associateWith { 1 }
    private var deferred = emptyList<Gif>()
    private var previousCreator: String? = null
    // Only used until the refresh has enough distinct, eligible clips to fill the first screen.
    private val emitted = mutableListOf<Gif>()
    private var filling = plan.round > 0

    suspend fun load(
        page: Int,
        follows: List<String>,
        profile: () -> Taste,
        showPromoted: () -> Boolean,
        adjacent: List<String>,
        filter: () -> ClipFilter,
        discovery: Int = 25,
    ): GifPage {
        val pending = LinkedHashMap(remaining)
        val candidates = deferred.toMutableList()
        val related = linkedSetOf<String>()
        val refresh = page == 1 && plan.round > 0
        var budget = 4
        var failure: IOException? = null
        val failed = mutableSetOf<ApiFeed>()
        while (budget > 0) {
            val requests = pending.filterKeys { it !in failed }.toList().take(budget)
            if (requests.isEmpty()) break
            budget -= requests.size
            val replies = coroutineScope {
                requests.map { (source, cursor) ->
                    async {
                        try { Result.success(read(source, cursor, refresh)) }
                        catch (e: IOException) { Result.failure(e) }
                    }
                }.awaitAll()
            }
            for ((index, request) in requests.withIndex()) {
                val (source, cursor) = request
                val result = replies[index]
                pending.remove(source)
                val reply = result.getOrNull()
                if (reply == null) {
                    val cause = result.exceptionOrNull() as IOException
                    if (cause is ApiException && cause.status == 429) throw cause
                    failure = cause
                    failed += source
                    pending[source] = cursor
                } else {
                    candidates += reply.gifs
                    related += reply.relatedTags
                    if (cursor < reply.pages) pending[source] = cursor + 1
                }
            }
            // A refresh of one small source may need the following page. Never
            // request more than four listings, and never retry a failure in this turn.
            if (!refresh || candidates.filter(plan::fresh).distinctBy { it.id }.size >= 24) break
        }
        val taste = profile()
        val ranked = plan.select(
            candidates, taste, follows.toSet(), taste.recent.map { it.topic }, showPromoted(), discovery,
            adjacent.toSet(), previousCreator,
        )
        val picks = if (!filling) ranked else ranked.filterNot { pick ->
            emitted.any { it.id == pick.gif.id || isRepeat(it, pick.gif) }
        }
        // Successful empty sources still rotate out. A retry can reach another source
        // without skipping the failed cursor or re-requesting an exhausted listing.
        remaining = pending
        if (picks.isEmpty() && failure != null) throw failure
        val visible = filter()
        val delayRepeats = filling && page < 5 && pending.isNotEmpty() &&
            emitted.count(visible::passes) + picks.count { plan.fresh(it.gif) && visible.passes(it.gif) } < 24
        val (now, later) = if (delayRepeats) picks.partition { plan.fresh(it.gif) } else picks to emptyList()
        val items = now.map { it.gif }
        if (delayRepeats) emitted += items else {
            filling = false
            emitted.clear()
        }
        deferred = later.map { it.gif }
        previousCreator = items.lastOrNull { visible.passes(it) }?.userName ?: previousCreator
        val tags = related.filterNot { it in taste.hiddenTags || taste.mutes(it) }
        return GifPage(items, if (pending.isEmpty()) page else Int.MAX_VALUE, tags,
            explanations = now.associate { it.gif.id to it.reason.explanation })
    }
}
