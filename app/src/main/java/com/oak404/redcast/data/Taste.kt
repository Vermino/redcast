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

/** What this person has shown they like. Stored on the phone only. */
data class Taste(
    val tagScores: Map<String, Double> = emptyMap(),
    val creatorScores: Map<String, Double> = emptyMap(),
    val pinnedTags: List<String> = emptyList(),
    val hiddenGifs: Set<String> = emptySet(),
    val hiddenCreators: Set<String> = emptySet(),
    val hiddenTags: Set<String> = emptySet(),
    val mutedWords: Set<String> = emptySet(),
    val seen: List<String> = emptyList(),
) {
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
        tagScores = imported.tagScores + tagScores,
        creatorScores = imported.creatorScores + creatorScores,
        pinnedTags = (pinnedTags + imported.pinnedTags).distinct(),
        hiddenGifs = hiddenGifs + imported.hiddenGifs,
        hiddenCreators = hiddenCreators + imported.hiddenCreators,
        hiddenTags = hiddenTags + imported.hiddenTags,
        mutedWords = mutedWords + imported.mutedWords,
        seen = (imported.seen + seen).distinct().takeLast(MAX_SEEN),
    )

    fun mutes(tag: String): Boolean = muted.matches(tag)

    fun record(gif: Gif, signal: Signal): Taste = copy(
        tagScores = tagScores.bumped(gif.tags, signal.weight),
        creatorScores = creatorScores.bumped(listOf(gif.userName), signal.weight),
    )

    fun markSeen(gifId: String): Taste =
        if (gifId in seen) this else copy(seen = (seen + gifId).takeLast(MAX_SEEN))

    fun togglePinned(tag: String): Taste =
        copy(pinnedTags = if (tag in pinnedTags) pinnedTags - tag else pinnedTags + tag)

    /** Pinned tags first, then the strongest learned ones. */
    fun topTags(count: Int): List<String> =
        (pinnedTags + strongest(tagScores)).distinct().filterNot { it in hiddenTags || mutes(it) }.take(count)

    fun topCreators(count: Int): List<String> =
        strongest(creatorScores).filterNot { it in hiddenCreators }.take(count)

    private fun strongest(scores: Map<String, Double>) =
        scores.entries.filter { it.value > 0 }.sortedByDescending { it.value }.map { it.key }

    /** One copy of the scores with every one of [keys] moved by [by], however many keys there are. */
    private fun Map<String, Double>.bumped(keys: List<String>, by: Double): Map<String, Double> {
        val scores = LinkedHashMap(this)
        keys.forEach { key -> scores[key] = ((scores[key] ?: 0.0) + by).coerceIn(MIN_SCORE, MAX_SCORE) }
        if (scores.size <= MAX_SCORES + SCORES_SLACK) return scores
        // Years of watching would otherwise grow this for ever: the scores nearest nothing go first.
        val keep = scores.entries.sortedByDescending { kotlin.math.abs(it.value) }.take(MAX_SCORES).mapTo(HashSet()) { it.key }
        return scores.filterKeys { it in keep }
    }

    private companion object {
        const val MAX_SEEN = 3000
        const val MIN_SCORE = -10.0
        const val MAX_SCORE = 50.0
        const val MAX_SCORES = 2000
        const val SCORES_SLACK = 200
    }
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
