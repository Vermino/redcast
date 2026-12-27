package com.oak404.redcast

import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.MixRanker
import com.oak404.redcast.data.Signal
import com.oak404.redcast.data.Taste
import com.oak404.redcast.data.parseGif
import com.oak404.redcast.data.tasteFrom
import com.oak404.redcast.data.toJson
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TasteTest {

    private fun gif(
        id: String,
        user: String = "creator-$id",
        tags: List<String> = emptyList(),
        likes: Long = 0,
    ) = Gif(id, user, "https://m/$id.mp4", "https://m/$id-mobile.mp4", "", "", 10.0, tags, likes = likes)

    @Test
    fun likingAndUnlikingDoesNotInflateTaste() {
        val clip = gif("x", "ann", listOf("Leaf", "Leaf"))
        var taste = Taste()
        repeat(4) {
            taste = taste.likeChanged(clip, true)
            assertEquals(3.0, taste.tagScores.getValue("Leaf"), 0.0)
            assertEquals(3.0, taste.creatorScores.getValue("ann"), 0.0)
            taste = taste.likeChanged(clip, false)
        }
        assertTrue(taste.topTags(10).isEmpty())
        assertTrue(taste.topCreators(10).isEmpty())
    }

    @Test
    fun undoPassPreservesOtherActivityAndScoresNearTheLowerBound() {
        val clip = gif("a", "ann", listOf("Leaf", "Stone"))
        val before = Taste(baseTags = mapOf("Leaf" to -9.0))
        val changed = before.pass(clip).record(gif("b", "ben", listOf("Leaf")), Signal.Saved)
        val restored = changed.copy(pendingPass = null)
        assertEquals(mapOf("Leaf" to -7.0), restored.tagScores)
        assertEquals(mapOf("ben" to 2.0), restored.creatorScores)
        val skipped = before.pass(clip).record(clip, Signal.Skipped)
        assertEquals(before.record(clip, Signal.Skipped), skipped.copy(pendingPass = null))
        assertEquals(skipped.commitPass(), tasteFrom(skipped.toJson()))
    }

    @Test
    fun repeatedAndImportedLikesAreOneReversibleContributionEvenAtTheLimits() {
        val clip = gif("a", "ann", listOf("Leaf"))
        for (score in listOf(-10.0, -9.0, 49.0, 50.0)) {
            val base = Taste(baseTags = mapOf("Leaf" to score), baseCreators = mapOf("ann" to score))
            val liked = base.likeChanged(clip, true)
            val loaded = tasteFrom(JSONObject(liked.toJson().toString()))
            assertEquals(liked, loaded.likeChanged(clip, true))
            assertEquals(liked, loaded.mergedWith(liked))
            assertEquals(base, loaded.likeChanged(clip, false))
            assertEquals(liked, loaded.likeChanged(clip, false).likeChanged(clip, true))
        }
    }

    @Test
    fun negativeFeedbackCannotIncreaseMigratedScoresAtTheFloor() {
        val clip = gif("x", "ann", listOf("Leaf"))
        val old = Taste(baseTags = mapOf("Leaf" to -10.0), baseCreators = mapOf("ann" to -10.0))
        val converted = old.withLegacyLikes(listOf(clip))
        for (taste in listOf(converted.record(clip, Signal.Skipped), converted.pass(clip), converted.pass(clip).commitPass())) {
            assertEquals(-10.0, taste.tagScores.getValue("Leaf"), 0.0)
            assertEquals(-10.0, taste.creatorScores.getValue("ann"), 0.0)
        }
    }

    @Test
    fun accountAndGuestMembershipHaveOneVoteAndIndependentRemoval() {
        val clip = gif("a", "ann", listOf("Leaf"))
        val guest = Taste().likeChanged(clip, true)
        val all = guest.likeChanged(clip, true, "one").likeChanged(clip, true, "two")
        val read = tasteFrom(JSONObject(all.toJson().toString()))
        assertEquals(3.0, read.tagScores.getValue("Leaf"), 0.0)
        val one = read.likeChanged(clip, false, "one")
        assertEquals(guest.tagScores, one.tagScores)
        assertEquals(guest, one.likeChanged(clip, false, "two"))
        assertEquals(guest.tagScores, one.likeChanged(clip, false).tagScores)
    }

    @Test
    fun malformedManualWeightsDoNotRemoveAnInterest() {
        val backup = Taste(baseTags = mapOf("Leaf" to 2.0)).toJson()
        backup.put("tagWeights", JSONObject().put("Leaf", "invalid").put("other", -4).put("gone", 0))
        val restored = tasteFrom(backup)
        assertEquals(mapOf("gone" to 0.0), restored.tagWeights)
        assertEquals(2.0, restored.tagScores.getValue("Leaf"), 0.0)
    }

    @Test
    fun manualWeightsRoundTripWithoutOverwritingLearnedScores() {
        val liked = Taste().likeChanged(gif("a", "ann", listOf("Leaf")), true)
        val custom = liked.adjust("Leaf", false, 40.0).adjust("ann", true, 0.0)
        val restored = tasteFrom(JSONObject(custom.toJson().toString()))
        assertEquals(custom, restored)
        assertEquals(40.0, restored.tagScores.getValue("Leaf"), 0.0)
        assertTrue("ann" !in restored.creatorScores)
        assertEquals(liked, restored.adjust("Leaf", false, null).adjust("ann", true, null))
        assertTrue(restored.credits.entries.isNotEmpty())
    }

    @Test
    fun likingAClipRaisesItsTagsAndCreator() {
        val taste = Taste().record(gif("a", "ann", listOf("x", "y")), Signal.Liked)
        assertEquals(3.0, taste.tagScores["x"]!!, 0.0)
        assertEquals(3.0, taste.creatorScores["ann"]!!, 0.0)
    }

    @Test
    fun skippingLowersAScoreAndItLeavesTheTopList() {
        val clip = gif("a", "ann", listOf("x"))
        val taste = Taste().record(clip, Signal.Finished).record(clip, Signal.Skipped).record(clip, Signal.Skipped)
        assertTrue(taste.topTags(5).isEmpty())
        assertTrue(taste.topCreators(5).isEmpty())
    }

    @Test
    fun pinnedTagsComeFirstEvenWithoutAScore() {
        val taste = Taste().record(gif("a", tags = listOf("learned")), Signal.Liked).togglePinned("pinned")
        assertEquals(listOf("pinned", "learned"), taste.topTags(5))
        assertEquals(listOf("learned"), taste.togglePinned("pinned").topTags(5))
    }

    @Test
    fun hidesByClipCreatorOrTag() {
        val taste = Taste(hiddenGifs = setOf("a"), hiddenCreators = setOf("bob"), hiddenTags = setOf("no"))
        assertTrue(taste.hides(gif("a")))
        assertTrue(taste.hides(gif("b", "bob")))
        assertTrue(taste.hides(gif("c", tags = listOf("no", "ok"))))
        assertFalse(taste.hides(gif("d", tags = listOf("ok"))))
    }

    @Test
    fun rankingPutsAFittingClipAboveAMerelyPopularOne() {
        val taste = Taste().record(gif("old", tags = listOf("loved")), Signal.Liked)
        val fit = gif("fit", tags = listOf("loved"), likes = 10)
        val popular = gif("popular", tags = listOf("other"), likes = 100_000)
        assertEquals(listOf("fit", "popular"), MixRanker.rank(listOf(popular, fit), taste).map { it.id })
    }

    @Test
    fun popularityBreaksTiesBetweenEquallyFittingClips() {
        val ranked = MixRanker.rank(listOf(gif("low", likes = 1), gif("high", likes = 5000)), Taste())
        assertEquals(listOf("high", "low"), ranked.map { it.id })
    }

    @Test
    fun rankingDropsSeenHiddenAndDuplicateClips() {
        val taste = Taste(seen = listOf("seen"), hiddenGifs = setOf("hidden"))
        val ranked = MixRanker.rank(listOf(gif("seen"), gif("hidden"), gif("new"), gif("new")), taste)
        assertEquals(listOf("new"), ranked.map { it.id })
    }

    @Test
    fun oneCreatorCannotFillTheWholeMix() {
        val own = (1..8).map { gif("c$it", "busy") }
        val ranked = MixRanker.rank(own + gif("other", "someone-else"), Taste())
        assertEquals(3, ranked.count { it.userName == "busy" })
        assertTrue(ranked.any { it.id == "other" })
    }

    @Test
    fun seenListStaysBounded() {
        val taste = (1..3100).fold(Taste()) { acc, i -> acc.markSeen("id$i") }
        assertEquals(3000, taste.seen.size)
        assertEquals("id3100", taste.seen.last())
    }

    @Test
    fun scoresStayBoundedAndTheWeakestGoFirst() {
        val loved = gif("loved", tags = listOf("Keeper"))
        var taste = Taste()
        repeat(5) { taste = taste.record(loved, Signal.Liked) }
        repeat(3000) { taste = taste.record(gif("g$it", user = "u$it", tags = listOf("Tag$it")), Signal.Finished) }

        assertTrue("kept ${taste.tagScores.size}", taste.tagScores.size <= 2200)
        assertTrue(taste.creatorScores.size <= 2200)
        assertEquals(15.0, taste.tagScores.getValue("Keeper"), 0.0)
    }

    @Test
    fun aClipWithManyTagsIsRecordedInOneGo() {
        val taste = Taste().record(gif("a", tags = listOf("One", "Two", "One")), Signal.Liked)
        assertEquals(mapOf("One" to 6.0, "Two" to 3.0), taste.tagScores)
    }

    @Test
    fun tasteSurvivesSavingAndLoading() {
        val taste = Taste(
            baseTags = mapOf("x" to 2.5),
            baseCreators = mapOf("ann" to 1.0),
            pinnedTags = listOf("p"),
            hiddenGifs = setOf("g"),
            hiddenCreators = setOf("c"),
            hiddenTags = setOf("t"),
            seen = listOf("s"),
        )
        assertEquals(taste, tasteFrom(JSONObject(taste.toJson().toString())))
    }

    @Test
    fun savedClipsSurviveSavingAndLoading() {
        val clip = gif("a", "ann", listOf("x"), likes = 7).copy(width = 1920, height = 1080)
        assertEquals(clip, parseGif(JSONObject(clip.toJson().toString())))
    }

    @Test
    fun passingOutweighsASkipAndLowersTheCreatorAndTags() {
        val pass = Taste().record(gif("a", "ann", listOf("x")), Signal.Passed)
        val skip = Taste().record(gif("a", "ann", listOf("x")), Signal.Skipped)
        assertTrue(pass.tagScores.getValue("x") < skip.tagScores.getValue("x"))
        assertTrue(pass.creatorScores.getValue("ann") < 0)
    }

    @Test
    fun myMixChipsAreTheViewersOwnTagsNotTheSitesTrending() {
        val popular = listOf("Trending A", "Trending B", "Hidden")
        val fresh = Taste(hiddenTags = setOf("Hidden"))
        // Nothing learned yet: the site's tags, as suggestions only.
        assertEquals(listOf("Trending A", "Trending B"), fresh.mixChips(popular).suggested)

        val learned = fresh.copy(
            baseTags = mapOf("Beach" to 9.0, "Blonde" to 3.0, "Skipped" to -2.0, "Pinned" to 5.0, "Hidden" to 8.0),
            pinnedTags = listOf("Pinned"),
            mutedWords = setOf("blonde"),
        )
        val chips = learned.mixChips(popular)
        assertEquals(listOf("Pinned"), chips.pinned)
        // Strongest first; nothing pinned twice, hidden, muted or disliked.
        assertEquals(listOf("Beach"), chips.learned)
        assertTrue(chips.suggested.isEmpty())
    }
}
