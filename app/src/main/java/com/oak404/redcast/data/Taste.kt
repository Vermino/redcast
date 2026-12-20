package com.oak404.redcast.data

import kotlin.math.log10
import kotlin.math.sqrt

enum class Signal(val weight: Double) {
    Liked(3.0),
    Saved(2.0),
    Finished(1.0),
    Skipped(-1.0),
    Passed(-3.0),
}

/** Clip metadata needed to reverse feedback. No URLs or account identifiers. */
data class Interest(val creator: String, val tags: List<String>) {
    constructor(gif: Gif) : this(gif.userName, gif.tags.distinct())
}

data class RecentInterest(val id: String, val topic: Interest, val atSec: Long, val likeOnly: Boolean = false)

/** A single like per clip, even if the same listing is imported or fetched again. */
data class LikeCredits(val entries: Map<String, Interest> = emptyMap()) {
    // A clip can be liked locally and on more than one account. It still has one vote.
    private val distinct by lazy { entries.mapKeys { it.key.substringAfter(':') }.values }
    val tags by lazy { distinct.flatMap { it.tags }.groupingBy { it }.eachCount() }
    val creators by lazy { distinct.groupingBy { it.creator }.eachCount() }

    fun merged(other: Map<String, Interest>): LikeCredits {
        val combined = entries + other
        return LikeCredits(if (combined.size <= LIMIT) combined else combined.toList().takeLast(LIMIT).toMap())
    }

    companion object { const val LIMIT = 3000 }
}

/** What this person has shown they like. Stored on the phone only. */
data class Taste(
    val baseTags: Map<String, Double> = emptyMap(),
    val baseCreators: Map<String, Double> = emptyMap(),
    val pinnedTags: List<String> = emptyList(),
    val hiddenGifs: Set<String> = emptySet(),
    val hiddenCreators: Set<String> = emptySet(),
    val hiddenTags: Set<String> = emptySet(),
    val mutedWords: Set<String> = emptySet(),
    val seen: List<String> = emptyList(),
    val credits: LikeCredits = LikeCredits(),
    val pendingPass: RecentInterest? = null,
    val recent: List<RecentInterest> = emptyList(),
    val tagWeights: Map<String, Double> = emptyMap(),
    val creatorWeights: Map<String, Double> = emptyMap(),
) {
    val tagScores by lazy { baseTags.adjusted(credits.tags, pendingPass?.topic?.tags.orEmpty()).tuned(tagWeights) }
    val creatorScores by lazy { baseCreators.adjusted(credits.creators, listOfNotNull(pendingPass?.topic?.creator)).tuned(creatorWeights) }

    private fun Map<String, Double>.tuned(weights: Map<String, Double>) =
        if (weights.isEmpty()) this else (this + weights).filterKeys { weights[it] != 0.0 }

    /** Null restores automatic learning. Zero explicitly removes an interest from ranking. */
    fun adjust(name: String, creator: Boolean, value: Double?): Taste {
        if (name.isBlank() || value?.isFinite() == false) return this
        val current = if (creator) creatorWeights else tagWeights
        val next = if (value == null) current - name else current + (name to value.coerceIn(0.0, MAX_SCORE))
        return if (creator) copy(creatorWeights = next) else copy(
            tagWeights = next,
            pinnedTags = if (next[name] == 0.0) pinnedTags - name else pinnedTags,
        )
    }

    val isEmpty: Boolean get() = tagScores.isEmpty() && pinnedTags.isEmpty()

    private val muted by lazy { WordFilter.of(mutedWords) }

    fun hides(gif: Gif): Boolean = gif.id in hiddenGifs || hidesByRule(gif)

    /** Hidden by its creator, a tag or a muted word, rather than one clip at a time. */
    fun hidesByRule(gif: Gif): Boolean =
        gif.userName in hiddenCreators || gif.tags.any { it in hiddenTags } || muted.matches(gif)

    /**
     * This taste with an imported one folded in: everything hidden or muted in either stays so,
     * and a score only comes from the import when there isn't one here already, so importing
     * the same file twice changes nothing.
     */
    fun mergedWith(imported: Taste): Taste = copy(
        baseTags = imported.baseTags + baseTags,
        baseCreators = imported.baseCreators + baseCreators,
        tagWeights = imported.tagWeights + tagWeights,
        creatorWeights = imported.creatorWeights + creatorWeights,
        credits = imported.credits.merged(credits.entries),
        recent = (recent + imported.recent).sortedByDescending { it.atSec }.distinctBy { it.id }.take(RECENT_LIMIT),
        pinnedTags = (pinnedTags + imported.pinnedTags).distinct().filterNot { (tagWeights[it] ?: imported.tagWeights[it]) == 0.0 },
        hiddenGifs = hiddenGifs + imported.hiddenGifs,
        hiddenCreators = hiddenCreators + imported.hiddenCreators,
        hiddenTags = hiddenTags + imported.hiddenTags,
        mutedWords = mutedWords + imported.mutedWords,
        seen = (imported.seen + seen).distinct().takeLast(MAX_SEEN),
    )

    fun mutes(tag: String): Boolean = muted.matches(tag)

    /** A short, separate window of affirmative choices. Merely paging past a clip adds nothing. */
    fun rememberInterest(gif: Gif, atSec: Long = System.currentTimeMillis() / 1000) = copy(
        recent = (listOf(RecentInterest(gif.id, Interest(gif), atSec)) + recent.filterNot { it.id == gif.id })
            .take(RECENT_LIMIT),
    )

    internal fun likeFeedback(gif: Gif, liked: Boolean, scope: String = "local"): Taste {
        val updated = likeChanged(gif, liked, scope)
        val existing = recent.find { it.id == gif.id }
        if (existing != null && !existing.likeOnly) return updated
        if (!liked && updated.credits.entries.keys.any { it.substringAfter(':') == gif.id }) return updated
        val remaining = recent.filterNot { it.id == gif.id }
        if (!liked) return updated.copy(recent = remaining)
        val added = RecentInterest(gif.id, Interest(gif), System.currentTimeMillis() / 1000, likeOnly = true)
        return updated.copy(recent = (listOf(added) + remaining).take(RECENT_LIMIT))
    }

    fun record(gif: Gif, signal: Signal): Taste = copy(
        baseTags = baseTags.bumped(gif.tags, signal.weight),
        baseCreators = baseCreators.bumped(listOf(gif.userName), signal.weight),
    )

    /** Called for changes to the local list or confirmed changes on the site. */
    fun likeChanged(gif: Gif, liked: Boolean, scope: String = "local"): Taste {
        val key = "$scope:${gif.id}"
        if (liked == (key in credits.entries)) return this
        return copy(credits = if (liked) credits.merged(mapOf(key to Interest(gif))) else LikeCredits(credits.entries - key))
    }

    /** Legacy local likes are already in the aggregate. Separate their existing
     * contribution once so a later unlike and relike returns to the same total. */
    internal fun withLegacyLikes(gifs: List<Gif>): Taste {
        if (gifs.isEmpty()) return this
        val imported = LikeCredits().merged(gifs.associate { "local:${it.id}" to Interest(it) })
        fun separate(base: Map<String, Double>, counts: Map<String, Int>) = base.mapValues { (key, value) ->
            value - (counts[key] ?: 0) * Signal.Liked.weight
        }
        return copy(
            baseTags = separate(baseTags, imported.tags),
            baseCreators = separate(baseCreators, imported.creators),
            credits = imported,
        )
    }

    /** Keep the undoable vote apart from other changes, even at the score limits. */
    fun pass(gif: Gif) = commitPass().copy(pendingPass = RecentInterest(gif.id, Interest(gif), 0))

    fun commitPass(): Taste {
        val pass = pendingPass ?: return this
        return copy(
            baseTags = baseTags.bumped(pass.topic.tags, Signal.Passed.weight),
            baseCreators = baseCreators.bumped(listOf(pass.topic.creator), Signal.Passed.weight),
            recent = recent.filterNot { it.id == pass.id },
            pendingPass = null,
        )
    }

    private fun Map<String, Double>.adjusted(likes: Map<String, Int>, passed: List<String>): Map<String, Double> {
        val base = if (passed.isEmpty()) this else bumped(passed, Signal.Passed.weight)
        if (likes.isEmpty() && base.values.all { it >= MIN_SCORE }) return base
        val scores = LinkedHashMap(base)
        likes.forEach { (key, count) ->
            scores[key] = ((scores[key] ?: 0.0) + count * Signal.Liked.weight).coerceAtMost(MAX_SCORE)
        }
        return scores.mapValues { it.value.coerceAtLeast(MIN_SCORE) }.trimmed()
    }

    fun markSeen(gifId: String): Taste =
        if (gifId in seen) this else copy(seen = (seen + gifId).takeLast(MAX_SEEN))

    fun togglePinned(tag: String): Taste =
        copy(pinnedTags = if (tag in pinnedTags) pinnedTags - tag else pinnedTags + tag,
            tagWeights = if (tagWeights[tag] == 0.0) tagWeights - tag else tagWeights)

    /** Pinned tags first, then the strongest learned ones. */
    fun topTags(count: Int): List<String> =
        (pinnedTags + strongest(tagScores)).distinct().filterNot { it in hiddenTags || mutes(it) }.take(count)

    /**
     * The chips over My Mix: pinned tags, then the tags this person has taken to most. Only with
     * nothing learned yet does it fall back to [popular] (the site's trending tags, the same for
     * everyone), so the row is about the viewer rather than the site.
     */
    fun mixChips(popular: List<String>, learnedCount: Int = MIX_LEARNED, popularCount: Int = MIX_POPULAR): MixChips {
        val shown = { tag: String -> tag !in hiddenTags && !mutes(tag) && tagWeights[tag] != 0.0 }
        val pinned = pinnedTags.filter(shown)
        val learned = strongest(tagScores).filter { it !in pinnedTags && shown(it) }.take(learnedCount)
        val suggested = if (learned.isNotEmpty()) emptyList() else
            popular.distinct().filter { it !in pinnedTags && shown(it) }.take(popularCount)
        return MixChips(pinned, learned, suggested)
    }

    fun topCreators(count: Int): List<String> =
        strongest(creatorScores).filterNot { it in hiddenCreators }.take(count)

    private fun strongest(scores: Map<String, Double>) =
        scores.entries.filter { it.value > 0 }.sortedByDescending { it.value }.map { it.key }

    /** One copy of the scores with every one of [keys] moved by [by], however many keys there are. */
    private fun Map<String, Double>.bumped(keys: List<String>, by: Double): Map<String, Double> {
        val scores = LinkedHashMap(this)
        keys.forEach { key ->
            val old = scores[key] ?: 0.0
            // A migrated base may be below the floor because its local votes have
            // been separated. A negative action must never raise that baseline.
            scores[key] = (old + by).coerceIn(minOf(old, MIN_SCORE), MAX_SCORE)
        }
        return scores.trimmed()
    }

    private fun Map<String, Double>.trimmed(): Map<String, Double> {
        val scores = this
        if (scores.size <= MAX_SCORES + SCORES_SLACK) return scores
        // Years of watching would otherwise grow this for ever: the scores nearest nothing go first.
        val keep = scores.entries.sortedByDescending { kotlin.math.abs(it.value) }.take(MAX_SCORES).mapTo(HashSet()) { it.key }
        return scores.filterKeys { it in keep }
    }

    private companion object {
        const val MAX_SEEN = 3000
        const val RECENT_LIMIT = 40
        const val MIN_SCORE = -10.0
        const val MAX_SCORE = 50.0
        const val MIX_LEARNED = 10
        const val MIX_POPULAR = 8
        const val MAX_SCORES = 2000
        const val SCORES_SLACK = 200
    }
}

/** My Mix's tag chips. [suggested] is only filled while there is nothing [learned]. */
data class MixChips(val pinned: List<String>, val learned: List<String>, val suggested: List<String>) {
    val isEmpty: Boolean get() = pinned.isEmpty() && learned.isEmpty() && suggested.isEmpty()
}

/** Orders candidates by personal fit, with overall popularity as a tie-breaker. */
internal object MixRanker {

    private const val PINNED_BONUS = 4.0
    private const val CREATOR_WEIGHT = 1.5
    private const val POPULARITY_WEIGHT = 0.5
    private const val MAX_PER_CREATOR = 3

    fun score(gif: Gif, taste: Taste): Double {
        val tags = gif.tags.sumOf { tag ->
            (taste.tagScores[tag] ?: 0.0) + if (tag in taste.pinnedTags) PINNED_BONUS else 0.0
        }
        // A long tag list shouldn't beat a short one that fits better.
        val tagFit = if (gif.tags.isEmpty()) 0.0 else tags / sqrt(gif.tags.size.toDouble())
        val creatorFit = (taste.creatorScores[gif.userName] ?: 0.0) * CREATOR_WEIGHT
        return tagFit + creatorFit + log10(gif.likes + 1.0) * POPULARITY_WEIGHT
    }

    fun rank(candidates: List<Gif>, taste: Taste): List<Gif> {
        val seen = taste.seen.toHashSet()
        val perCreator = HashMap<String, Int>()
        return candidates.distinctBy { it.id }
            .filterNot { taste.hides(it) || it.id in seen }
            .sortedByDescending { score(it, taste) }
            .filter { gif ->
                val count = perCreator.getOrDefault(gif.userName, 0)
                perCreator[gif.userName] = count + 1
                count < MAX_PER_CREATOR
            }
    }
}

/**
 * Whole words or phrases to keep out, in any case: "gay" catches the tags "Gay" and "Gay Porn"
 * and a description that says it, but not a longer word that happens to start with the same letters.
 */
class WordFilter(words: Collection<String>) {

    private val pattern: Regex? = words.map { it.trim() }.filter { it.isNotEmpty() }.takeIf { it.isNotEmpty() }
        ?.joinToString("|", """(?<![\p{L}\p{N}])(?:""", """)(?![\p{L}\p{N}])""") { Regex.escape(it) }
        ?.let { Regex(it, RegexOption.IGNORE_CASE) }

    val isEmpty: Boolean get() = pattern == null

    fun matches(text: String): Boolean = pattern?.containsMatchIn(text) ?: false

    fun matches(gif: Gif): Boolean =
        pattern != null && (gif.tags.any { matches(it) } || matches(gif.description))

    companion object {
        @Volatile
        private var last: Pair<Set<String>, WordFilter>? = null

        /**
         * The filter for [words], kept from the last call when they are the same set: taste is
         * copied on every clip watched, and the muted words in it almost never change.
         */
        fun of(words: Set<String>): WordFilter {
            last?.let { (known, filter) -> if (known === words) return filter }
            return WordFilter(words).also { last = words to it }
        }
    }
}

/** A muted word as typed, tidied so the same word isn't kept twice. */
fun normalizeWord(text: String): String = text.trim().replace(Regex("""\s+"""), " ").lowercase()
