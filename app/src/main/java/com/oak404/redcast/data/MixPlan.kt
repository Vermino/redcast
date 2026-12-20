package com.oak404.redcast.data

import kotlin.math.pow

/** Relative shares within a page. Empty groups give their turns to groups with clips. */
internal enum class MixReason(val weight: Int, val explanation: String) {
    Established(40, "Matches your pins or longer-term interests"),
    Recent(20, "Related to clips you enjoyed recently"),
    Following(15, "From a creator you follow"),
    Adjacent(15, "Matches another learned or related tag"),
    Discovery(10, "A chance to discover something new"),
}

internal data class MixPick(val gif: Gif, val reason: MixReason)

internal fun <T> List<T>.rotated(by: Int): List<T> {
    if (isEmpty()) return this
    val index = by.mod(size)
    return drop(index) + take(index)
}

/** Keep one rotation for a feed, so its pages advance predictably across refreshes. */
internal class MixPlan(
    val round: Int = 0,
    previous: List<Gif> = emptyList(),
    val broaden: Boolean = false,
) {
    private companion object { const val WINDOW_SECONDS = 30L * 86_400L }
    private val previousClips = previous.take(30)
    private val previousIds = previousClips.mapTo(hashSetOf()) { it.id }
    private val older = previous.drop(30).mapTo(hashSetOf()) { it.id }

    fun fresh(gif: Gif) = gif.id !in previousIds && previousClips.none { isRepeat(it, gif) }

    fun recent(taste: Taste, nowSec: Long) = taste.recent.filter { it.atSec in (nowSec - WINDOW_SECONDS)..nowSec &&
            it.id !in taste.hiddenGifs && it.id != taste.pendingPass?.id &&
            it.topic.creator !in taste.hiddenCreators && it.topic.tags.none { tag -> tag in taste.hiddenTags || taste.mutes(tag) }
        }

    /** Score old preferences less than recent ones. Preserve the underlying scores and explicit pins. */
    fun profile(taste: Taste, nowSec: Long): Taste {
        val usable = recent(taste, nowSec)
        if (taste.recent.isEmpty()) return taste
        fun discount(scores: Map<String, Double>, matches: (Interest, String) -> Boolean) = scores.mapValues { (key, value) ->
            val latest = usable.firstOrNull { matches(it.topic, key) }?.atSec
            val ageDays = if (latest == null) 30.0 else (nowSec - latest) / 86_400.0
            if (value <= 0) value else value * (0.25 + 0.75 * 0.5.pow(ageDays / 7.0))
        }
        return taste.copy(
            baseTags = discount(taste.tagScores) { topic, tag -> tag in topic.tags },
            baseCreators = discount(taste.creatorScores) { topic, name -> topic.creator == name },
            credits = LikeCredits(), pendingPass = null, recent = usable,
        )
    }

    fun sources(taste: Taste, recent: List<Interest>, follows: List<String>, adjacent: List<String>): List<ApiFeed> {
        val tags = taste.topTags(Int.MAX_VALUE).rotated(round).take(5)
        val creators = taste.topCreators(Int.MAX_VALUE).rotated(round).take(4)
        val favorites = (0 until maxOf(tags.size, creators.size)).flatMap { i ->
            listOfNotNull(tags.getOrNull(i)?.let { FeedSource.Tag(it) }, creators.getOrNull(i)?.let { FeedSource.CreatorGifs(it) })
        }
        val following = follows.filterNot { it in taste.hiddenCreators }.rotated(round).take(4).map { FeedSource.CreatorGifs(it) }
        // Related tags from an unpersonalized Trending page can select that same
        // page again. Give a cold refresh two consecutive pages instead.
        if (favorites.isEmpty() && recent.isEmpty() && following.isEmpty() && !broaden) {
            return listOf(FeedSource.Trending)
        }
        val nearby = adjacent.filterNot { it in tags || it in taste.hiddenTags || taste.mutes(it) || taste.tagWeights[it] == 0.0 }
            .distinct().rotated(round).take(3)
        val current = recent.flatMap { it.tags }.distinct().filterNot { it in taste.hiddenTags || taste.mutes(it) || taste.tagWeights[it] == 0.0 }
            .rotated(round).take(3).map { FeedSource.Query(SearchQuery(tags = listOf(it), order = SearchOrder.Latest)) }
        return buildList {
            if (broaden) add(FeedSource.Trending)
            favorites.firstOrNull()?.let { add(it) }
            following.firstOrNull()?.let { add(it) }
            current.firstOrNull()?.let { add(it) }
            if (round % 2 == 1 && nearby.isNotEmpty()) add(FeedSource.Tag(nearby.first()))
            add(FeedSource.Trending)
            favorites.getOrNull(1)?.let { add(it) }
            nearby.forEach { add(FeedSource.Tag(it)) }
            addAll(favorites.drop(2))
            addAll(following.drop(1))
            addAll(current.drop(1))
            if (isEmpty()) add(FeedSource.Trending)
        }.distinct()
    }

    fun select(
        candidates: List<Gif>,
        taste: Taste,
        follows: Set<String>,
        recent: List<Interest>,
        showPromoted: Boolean,
        discovery: Int = 25,
        adjacent: Set<String> = emptySet(),
        lastCreator: String? = null,
    ): List<MixPick> {
        val watched = taste.seen.toHashSet()
        val favorites = taste.topTags(Int.MAX_VALUE).rotated(round).take(5).toSet() + taste.pinnedTags
        val creators = taste.topCreators(Int.MAX_VALUE).rotated(round).take(4).toSet()
        val recentTags = recent.flatMap { it.tags }.filterNot { taste.tagWeights[it] == 0.0 }.toSet()
        val recentCreators = recent.map { it.creator }.filterNot { taste.creatorWeights[it] == 0.0 }.toSet()
        fun reason(gif: Gif) = when {
            gif.userName in follows -> MixReason.Following
            gif.userName in recentCreators || gif.tags.any { it in recentTags } -> MixReason.Recent
            gif.userName in creators || gif.tags.any { it in favorites } -> MixReason.Established
            gif.tags.any { taste.tagWeights[it] != 0.0 && (it in adjacent || (taste.tagScores[it] ?: 0.0) > 0.0) } -> MixReason.Adjacent
            else -> MixReason.Discovery
        }
        val ranked = candidates.distinctBy { it.id }
            .filterNot { it.id in watched || taste.hides(it) || it.promoted && !showPromoted }
            .sortedByDescending { MixRanker.score(it, taste) }
            .withoutRepeats(emptyList())
        val (fresh, fallback) = ranked.partition(::fresh)
        val (unexposed, familiar) = fresh.partition { it.id !in older }
        val out = mutableListOf<MixPick>()
        for (pool in listOf(unexposed, familiar, fallback)) {
            val available = pool.groupByTo(linkedMapOf<MixReason, MutableList<Gif>>(), ::reason)
            val used = mutableMapOf<MixReason, Int>()
            fun share(group: MixReason): Int {
                val percent = discovery.coerceIn(if (broaden) 60 else 0, 100)
                return when (group) {
                    MixReason.Adjacent, MixReason.Discovery -> group.weight * percent * 3
                    else -> group.weight * (100 - percent)
                }
            }
            while (available.isNotEmpty()) {
                val last = out.lastOrNull()?.gif?.userName ?: lastCreator
                val different = available.filterValues { clips -> clips.any { it.userName != last } }
                val choices = different.ifEmpty { available }
                val weight = available.keys.sumOf(::share).coerceAtLeast(1)
                val group = choices.keys.maxBy { share(it) * (used.values.sum() + 1) - (used[it] ?: 0) * weight }
                val clips = available.getValue(group)
                val index = clips.indexOfFirst { it.userName != last }.coerceAtLeast(0)
                out += MixPick(clips.removeAt(index), group)
                used[group] = (used[group] ?: 0) + 1
                if (clips.isEmpty()) available.remove(group)
            }
        }
        return out
    }
}
