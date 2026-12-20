package com.oak404.redcast.data

import kotlin.math.abs
import kotlin.math.log10

/** Compare tag-search hits and the service's quick picks on the same scale. */
internal class Similarity(
    private val seed: Gif,
    private val taste: Taste,
    selected: List<String>,
    sizes: Map<String, Long>,
    private val discover: Boolean = false,
) {
    private val watched = taste.seen.toHashSet()
    private val weights = seed.tags.distinct().filterNot { it in taste.hiddenTags || taste.mutes(it) }.associateWith { tag ->
        val size = sizes[tag]?.takeIf { it > 0 }
        val rarity = if (size == null) 1.0 else (7.0 - log10(size.toDouble())).coerceIn(1.0, 4.0)
        rarity * if (tag in selected) 2.0 else 1.0
    }

    private fun score(clip: Gif, serviceIndex: Int?): Double {
        val tags = if (weights.isEmpty() || clip.tags.isEmpty()) .5
            else clip.tags.distinct().sumOf { weights[it] ?: 0.0 } / weights.values.sum()
        val service = serviceIndex?.let { .5 + .5 / (1.0 + it * .1) } ?: .5
        val creator = when {
            seed.userName.isBlank() || clip.userName.isBlank() -> .5
            seed.userName == clip.userName -> if (discover) 0.0 else 1.0
            else -> if (discover) 1.0 else 0.0
        }
        val fit = MixRanker.score(clip.copy(likes = 0), taste)
        val preference = .5 + .5 * fit / (10.0 + abs(fit))
        val length = if (clip.durationSec > 0 && seed.durationSec > 0)
            minOf(clip.durationSec, seed.durationSec) / maxOf(clip.durationSec, seed.durationSec) else .5
        val orientation = when {
            seed.width <= 0 || seed.height <= 0 || clip.width <= 0 || clip.height <= 0 -> .5
            seed.width == seed.height || clip.width == clip.height -> .5
            (seed.width > seed.height) == (clip.width > clip.height) -> 1.0
            else -> 0.0
        }
        return .35 * tags + .25 * service + .15 * creator + .10 * preference + .10 * length + .05 * orientation
    }

    fun rank(
        search: List<Gif>, recommended: List<Gif>, showPromoted: Boolean,
        previousCreator: String? = null, searchIncomplete: Boolean = false, laterPage: Boolean = false,
    ): List<Gif> {
        val service = recommended.map { it.id }.distinct().withIndex().associate { it.value to it.index }
        // A second page or retry can supply metadata the quick endpoint omitted.
        // Keep unconfirmed picks out of the playable queue when missing fields
        // could change a visibility decision. A later search match is scored normally.
        val verify = searchIncomplete && (!showPromoted || taste.hiddenTags.isNotEmpty() ||
            taste.mutedWords.isNotEmpty() || taste.hiddenCreators.isNotEmpty())
        val confirmed = search.mapTo(hashSetOf()) { it.id }
        val usable = if (verify || laterPage) recommended.filter { it.id in confirmed } else recommended
        // A sparse quick pick must never erase metadata supplied by search.
        val ranked = (search + usable).groupBy { it.id }.values.mapNotNull { copies ->
            if (copies.any { it.id == seed.id || isRepeat(it, seed) || taste.hides(it) || (it.promoted && !showPromoted) }) {
                return@mapNotNull null
            }
            copies.reduce { full, other ->
                full.copy(
                    tags = (full.tags + other.tags).distinct(),
                    userName = full.userName.ifBlank { other.userName },
                    durationSec = full.durationSec.takeIf { it > 0 } ?: other.durationSec,
                    width = full.width.takeIf { it > 0 } ?: other.width,
                    height = full.height.takeIf { it > 0 } ?: other.height,
                    hasAudio = full.hasAudio ?: other.hasAudio,
                    promoted = full.promoted || other.promoted,
                )
            }
        }
            .map { it to score(it, service[it.id]) }
            .sortedWith(compareBy<Pair<Gif, Double>> { it.first.id in watched }.thenByDescending { it.second })
            .map { it.first }.withoutRepeats(listOf(seed))
        return buildList<Gif> {
            // Keep seen clips available for explicit replay, behind fresh alternatives.
            for (group in listOf(false, true)) {
                val pool = ranked.filter { (it.id in watched) == group }.toMutableList()
                while (pool.isNotEmpty()) {
                    val last = lastOrNull()?.userName ?: previousCreator
                    val index = pool.indexOfFirst { it.userName != last }.coerceAtLeast(0)
                    add(pool.removeAt(index))
                }
            }
        }
    }
}
