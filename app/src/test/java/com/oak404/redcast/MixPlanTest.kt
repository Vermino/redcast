package com.oak404.redcast

import com.oak404.redcast.data.*
import kotlinx.coroutines.runBlocking
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class MixPlanTest {
    private fun clip(id: String, creator: String = id, tag: String = "other") =
        Gif(id, creator, "", "", "https://fake/$id.jpg", "", 10.0, listOf(tag))

    @Test
    fun exploreMoreNeverReducesAHigherDiscoveryPreference() {
        val taste = Taste(pinnedTags = listOf("pin"))
        val candidates = (1..32).flatMap { listOf(clip("f$it", tag = "pin"), clip("u$it")) }
        fun discoveries(percent: Int, broader: Boolean = false) = MixPlan(broaden = broader)
            .select(candidates, taste, emptySet(), emptyList(), false, percent).take(20)
            .count { it.reason == MixReason.Discovery }
        assertEquals(0, discoveries(0))
        assertEquals(20, discoveries(100))
        assertEquals(20, discoveries(100, true))
        assertTrue(discoveries(50, true) >= discoveries(50))
        assertTrue(discoveries(80, true) >= discoveries(80))
    }

    @Test
    fun expiredHiddenAndPendingPassesHaveNoRecentBoost() {
        val now = 10_000_000L
        val taste = Taste(hiddenGifs = setOf("hidden"))
            .rememberInterest(clip("old"), now - 40L * 86_400)
            .rememberInterest(clip("hidden"), now)
            .rememberInterest(clip("pass"), now)
            .rememberInterest(clip("active"), now)
            .pass(clip("pass"))
        assertEquals(listOf("active"), MixPlan().recent(taste, now).map { it.id })
    }

    @Test
    fun theFirstTwentyRepresentAllAvailableGroupsAndAvoidStreaks() {
        val taste = Taste(pinnedTags = listOf("pin", "b", "c", "d", "e"))
        val pool = (1..24).flatMap { i ->
            listOf(clip("p$i", tag = "pin"), clip("r$i", tag = "now"), clip("following$i", "followed"),
                clip("a$i", tag = "adjacent"), clip("discovery$i"))
        }
        val picks = MixPlan().select(pool, taste, setOf("followed"), listOf(Interest("recent", listOf("now"))),
            false, adjacent = setOf("adjacent"))
        val head = picks.take(20)
        assertEquals(listOf(8, 4, 3, 3, 2), MixReason.entries.map { group -> head.count { it.reason == group } })
        assertTrue(head.zipWithNext().all { (a, b) -> a.gif.userName != b.gif.userName })
        assertEquals(pool.size, picks.map { it.gif.id }.distinct().size)
    }

    private suspend fun MixPages.next(page: Int) = load(page, emptyList(), { Taste() }, { false }, emptyList(), { ClipFilter() })

    @Test
    fun duplicateInventoryCannotUnlockRepeatsBetweenSparseBatches() = runBlocking {
        val old = (0..29).map { clip("old$it") }
        val pages = MixPages(MixPlan(1, old), (0..11).map { FeedSource.Tag("tag$it") }) { source, _, _ ->
            val index = (source as FeedSource.Tag).name.removePrefix("tag").toInt()
            val fresh = when (index / 4) {
                0 -> (0..7)
                1 -> (0..15)
                else -> (16..45)
            }
            GifPage(old + fresh.map { clip("fresh$it") }, 1)
        }
        val results = (1..3).map { pages.next(it).gifs }
        assertEquals(listOf(8, 8), results.take(2).map { it.size })
        val head = results.flatten().take(30)
        assertEquals(30, head.distinctBy { it.id }.size)
        assertTrue(head.none { it in old })
    }

    @Test
    fun anEmptyFailedBatchDoesNotStarveOtherSourcesOnRetry() = runBlocking {
        val pages = MixPages(MixPlan(), (0..4).map { FeedSource.Tag("tag$it") }) { source, cursor, _ ->
            assertEquals(1, cursor)
            when ((source as FeedSource.Tag).name) {
                "tag4" -> GifPage(listOf(clip("healthy")), 1)
                "tag0" -> throw IOException("offline")
                else -> GifPage(emptyList(), 1)
            }
        }
        assertTrue(runCatching { pages.next(1) }.exceptionOrNull() is IOException)
        assertEquals("healthy", pages.next(1).gifs.single().id)
    }

    @Test
    fun initialSourcesCanIncludeBothDiscoveryAndASinglePin() {
        val sources = MixPlan().sources(Taste(pinnedTags = listOf("Leaf")), emptyList(), emptyList(), emptyList())
        assertEquals(listOf(FeedSource.Tag("Leaf"), FeedSource.Trending), sources)
    }

    @Test
    fun aRefreshDefersOldClipsAcrossBatchesAndRetriesAPartiallyFailedSource() = runBlocking {
        val old = (0..29).map { clip("old$it") }
        val requests = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Int>>()
        val pages = MixPages(MixPlan(1, old), (0..4).map { FeedSource.Tag("tag$it") }) { source, page, _ ->
            val tag = (source as FeedSource.Tag).name
            requests += tag to page
            when (tag) {
                "tag0" -> GifPage(old + (0..7).map { clip("extra$it") }, 1)
                "tag1" -> if (requests.count { it.first == tag } == 1) throw IOException("temporary")
                    else GifPage(listOf(clip("recovered")), 1)
                "tag4" -> GifPage((0..29).map { clip("new$it") }, 1)
                else -> GifPage(emptyList(), 1)
            }
        }
        val first = pages.next(1)
        assertEquals(8, first.gifs.size)
        assertEquals(4, requests.size)
        val second = pages.next(2)
        assertTrue((first.gifs + second.gifs).take(30).none { it in old })
        assertTrue(second.gifs.any { it.id == "recovered" })
        assertEquals(listOf(1, 1), requests.filter { it.first == "tag1" }.map { it.second })
        assertEquals(2, second.pages)
    }

    @Test
    fun recentChoicesAreIndependentByClipAndLikeScope() {
        val a = clip("a", creator = "shared")
        val b = a.copy(id = "b")
        val two = Taste().rememberInterest(a).rememberInterest(b)
        assertEquals(listOf("b"), two.pass(a).commitPass().recent.map { it.id })
        assertEquals(two.recent, two.likeFeedback(a, true).likeFeedback(a, false).recent)
        val liked = Taste().likeFeedback(a, true).likeFeedback(a, true, "account")
        assertTrue(liked.likeFeedback(a, false).recent.isNotEmpty())
        assertTrue(liked.likeFeedback(a, false).likeFeedback(a, false, "account").recent.isEmpty())
    }

    @Test
    fun aRotatedPinAndAFollowAreAvailableAndStreaksDoNotCrossPages() {
        val taste = Taste(pinnedTags = (0..6).map { "p$it" })
        val plan = MixPlan(6)
        val sources = plan.sources(taste, emptyList(), listOf("favorite"), listOf("near"))
        assertTrue(FeedSource.CreatorGifs("favorite") in sources.take(4))
        assertTrue(FeedSource.Trending in sources.take(4))
        val result = plan.select(listOf(clip("same", "last", "p6"), clip("alternative")), taste,
            emptySet(), emptyList(), false, lastCreator = "last")
        assertEquals("alternative", result.first().gif.id)
        assertEquals(MixReason.Established, result.last().reason)
    }

    @Test
    fun sparseInventoryReassignsSharesAndNeverBringsBackHiddenSeenOrPromotedClips() {
        val taste = Taste(hiddenGifs = setOf("hide"), seen = listOf("seen"), hiddenCreators = setOf("blocked"),
            hiddenTags = setOf("muted"), mutedWords = setOf("skip"))
        val pool = listOf(clip("hide"), clip("seen"), clip("blocked"), clip("ad").copy(promoted = true),
            clip("one", tag = "muted"), clip("two", tag = "skip"), clip("ok"), clip("ok"),
            clip("copy").copy(posterUrl = "https://fake/ok.jpg"))
        val selected = MixPlan(previous = listOf(clip("ok"))).select(pool, taste, emptySet(), emptyList(), false)
        assertEquals(listOf("ok"), selected.map { it.gif.id })
    }

    @Test
    fun repeatedRefreshShowsAtLeastTwentyFourDifferentClipsWhenAvailable() {
        val pool = (0..79).map { clip("item$it", creator = "owner${it % 6}") }
        var previous = pool.take(30)
        repeat(5) { turn ->
            val next = MixPlan(turn + 1, previous).select(pool, Taste(), emptySet(), emptyList(), false)
                .take(30).map { it.gif }
            assertEquals(30, next.size)
            assertTrue((next - previous.toSet()).size >= 24)
            previous = next
        }
    }

    @Test
    fun pinsBeyondTheFirstFiveRotateAndOldPreferencesFadeWithoutChangingTheOriginal() {
        val pins = (0..10).map { "pin$it" }
        val taste = Taste(pinnedTags = pins, baseTags = mapOf("old" to 10.0, "new" to 10.0))
            .rememberInterest(clip("new", tag = "new"), 1_000_000L)
        val firstSources = pins.indices.map { round ->
            MixPlan(round).sources(taste, emptyList(), emptyList(), emptyList()).first { it is FeedSource.Tag }
        }
        assertEquals(pins, firstSources.map { (it as FeedSource.Tag).name })
        val profile = MixPlan().profile(taste, 1_000_000L)
        assertTrue(profile.tagScores.getValue("new") > profile.tagScores.getValue("old"))
        assertEquals(10.0, taste.tagScores.getValue("old"), 0.0)
        assertEquals(taste, tasteFrom(taste.toJson()))
        assertTrue(MixPlan().profile(taste, 4_000_000L).recent.isEmpty())
    }
}
