package com.oak404.redcast

import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.Similarity
import com.oak404.redcast.data.Taste
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SimilarityTest {
    private fun clip(id: String, owner: String = id, tags: List<String> = listOf("Leaf", "Nature")) =
        Gif(id, owner, "", "", "https://fixture/$id.jpg", "", 12.5, tags, 720, 1280)

    private val seed = clip("seed")
    private fun scorer(taste: Taste = Taste(), discover: Boolean = false) =
        Similarity(seed, taste, listOf("Leaf"), mapOf("Leaf" to 700L, "Nature" to 800_000L), discover)

    @Test
    fun aDistinctiveMatchBeatsTheFirstWeakServicePick() {
        val related = clip("rare", tags = listOf("Leaf"))
        val broad = clip("broad", tags = listOf("Nature")).copy(durationSec = 50.0, width = 1280, height = 720)
        val service = listOf(broad, clip("unrelated", tags = listOf("Road")))
        assertEquals("broad", (service + related).first().id)
        assertEquals("rare", scorer().rank(listOf(related), service, false).first().id)
    }

    @Test
    fun excludesTheSeedAndReuploadsDownranksWatchedAndHonorsVisibility() {
        val taste = Taste(seen = listOf("watched"), hiddenCreators = setOf("hidden"), mutedWords = setOf("Road"))
        val candidates = listOf(seed, seed.copy(id = "upload"), clip("hidden"), clip("ad").copy(promoted = true),
            clip("muted", tags = listOf("Road")), clip("watched"), clip("new"))
        assertEquals(listOf("new", "watched"), scorer(taste).rank(candidates, candidates, false).map { it.id })
    }

    @Test
    fun creatorStreaksYieldToAlternativesAndDiscoveryFavorsNewCreators() {
        val clips = listOf(clip("a", "seed").copy(durationSec = 14.0),
            clip("b", "seed").copy(durationSec = 16.0), clip("c", "other"))
        val ranked = scorer().rank(clips, emptyList(), true)
        assertEquals(listOf("seed", "other", "seed"), ranked.map { it.userName })
        assertEquals("other", scorer(discover = true).rank(clips, emptyList(), true).first().userName)
    }

    @Test
    fun duplicateQuickPicksCannotStripVisibilityRulesOrUsefulMetadata() {
        val sparse = clip("same").copy(width = 0, height = 0, tags = emptyList(), hasAudio = null)
        val full = clip("same").copy(hasAudio = false)
        val ranker = scorer(Taste(hiddenTags = setOf("Hidden")))
        val merged = ranker.rank(listOf(full), listOf(sparse), false).single()
        assertEquals(full, merged)
        assertTrue(ranker.rank(listOf(full.copy(promoted = true)), listOf(sparse), false).isEmpty())
        assertTrue(ranker.rank(listOf(full.copy(tags = listOf("Hidden"))), listOf(sparse), true).isEmpty())
    }

    @Test
    fun incompleteSearchDoesNotExposeAnUnverifiedPickThatMayViolateFilters() {
        val quick = clip("sparse").copy(tags = emptyList())
        val ranker = scorer(Taste(mutedWords = setOf("muted")))
        assertTrue(ranker.rank(emptyList(), listOf(quick), true, searchIncomplete = true).isEmpty())
        assertTrue(ranker.rank(listOf(quick.copy(tags = listOf("muted"))), emptyList(), true).isEmpty())
        assertTrue(scorer().rank(emptyList(), listOf(quick), false, searchIncomplete = true).isEmpty())
        assertEquals(listOf(quick), scorer().rank(emptyList(), listOf(quick), true, searchIncomplete = true))
        val later = ranker.rank(listOf(clip("other"), clip("sparse")), listOf(quick, clip("unconfirmed")), true, laterPage = true)
        assertEquals(listOf("sparse", "other"), later.map { it.id })
    }

    @Test
    fun unknownMetadataDoesNotDisqualifyAClip() {
        val unknown = clip("unknown").copy(width = 0, height = 0, tags = emptyList(), durationSec = 0.0)
        assertTrue(scorer().rank(emptyList(), listOf(unknown), false).contains(unknown))
    }
}
