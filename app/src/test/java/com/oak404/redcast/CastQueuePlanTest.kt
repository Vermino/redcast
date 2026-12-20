package com.oak404.redcast

import com.oak404.redcast.cast.CastQueuePlan
import com.oak404.redcast.cast.ReceiverQueues
import com.oak404.redcast.cast.ReceiverItem
import com.oak404.redcast.data.ClipFilter
import com.oak404.redcast.data.Feed
import com.oak404.redcast.data.FeedSource
import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.GifPage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CastQueuePlanTest {

    @Test
    fun aWithdrawnPlayingItemContinuesAtItsSurvivingSuccessor() = runBlocking {
        val clips = listOf("A", "B", "C").map { Gif(it, it, "", "", "", "", 10.0, emptyList()) }
        val source = Feed(FeedSource.Similar(clips[0], emptyList())) { GifPage(clips, 1) }
        source.ensureLoaded(3)
        val before = source.items.value.map { it.id }
        source.remove(setOf("B"))
        val result = CastQueuePlan.afterFilter(source, "B", 1700, true, before)
        assertEquals(CastQueuePlan.Start(1, 0, true), result)
        assertEquals("C", source.items.value[requireNotNull(result).index].id)
        assertEquals(CastQueuePlan.Start(1, 1700, false), CastQueuePlan.afterFilter(source, "C", 1700, false, before))
    }

    @Test
    fun playNextAcknowledgementRespectsTheKeptItemAndQueueOwnership() {
        val queues = ReceiverQueues()
        val current = ReceiverItem(1, 2, "current")
        val next = ReceiverItem(2, 4, "pick")
        queues.sent(1)
        queues.sent(2)
        assertTrue(queues.canFinishEdit(current, current, 2))
        assertTrue(queues.canFinishEdit(next, current, 2))
        assertFalse(queues.canFinishEdit(current.copy(itemId = 3), current, 2))
        assertTrue(queues.mayRecover(current.copy(itemId = 3)))
        assertFalse(queues.canFinishEdit(null, current, 2))
        queues.observe(true, 10)
        assertFalse(queues.mayRecover(current))
        assertFalse(queues.canFinishEdit(next, current, 2))
        queues.observe(true, 2)
        queues.invalidate(2)
        assertFalse(queues.canFinishEdit(next, current, 2))
    }

    @Test
    fun repeatChangesDuringAnItemTransitionAreAppliedOnceToTheOwnedQueue() {
        val queues = ReceiverQueues()
        queues.sent(7)
        queues.requestRepeat(7)
        assertFalse(queues.takeRepeat(null))
        assertFalse(queues.takeRepeat(6))
        assertTrue(queues.takeRepeat(7))
        assertFalse(queues.takeRepeat(7))
        queues.requestRepeat(7)
        queues.sent(8)
        assertFalse(queues.takeRepeat(7))
        queues.requestRepeat(8)
        queues.invalidate(8)
        assertFalse(queues.takeRepeat(8))
    }

    @Test
    fun aForeignQueueKeepsOwnershipAcrossMissingItemMetadata() {
        val queues = ReceiverQueues()
        queues.sent(10)
        assertTrue(queues.observe(true, 10))
        assertTrue(queues.observe(false, null))
        assertFalse(queues.observe(true, 20))
        assertFalse(queues.observe(false, null))
        assertFalse(queues.observe(true, null))
        assertFalse(queues.observe(false, null))
        queues.sent(30)
        assertTrue(queues.observe(true, 30))
    }

    @Test
    fun emptyOrFailedReplacementStopsOldAndLateLoadsButNeverAnotherSender() {
        val queues = ReceiverQueues()
        queues.sent(10)
        queues.sent(12)
        // A third filter yields no items or fails to load while 10 is still playing.
        queues.invalidate(13)
        assertFalse(queues.shouldStop(null))
        assertTrue(queues.shouldStop(10))
        assertFalse(queues.shouldStop(10))
        assertTrue(queues.invalid(10))
        assertFalse(queues.shouldStop(11))
        assertTrue(queues.shouldStop(12))
        queues.sent(14)
        assertFalse(queues.shouldStop(14))
        assertFalse(queues.invalid(14))
    }

    @Test
    fun changingFiltersRebasesTheReceiverByClipAndDropsIneligibleQueueItems() = runBlocking {
        val clips = listOf(false, true, false, null, true).mapIndexed { index, sound ->
            Gif("clip$index", "user$index", "", "", "", "", 8.0, emptyList(), hasAudio = sound)
        }
        val feed = Feed(FeedSource.Trending) { GifPage(clips, 1) }
        feed.ensureLoaded(5)
        feed.setFilter(ClipFilter(soundOnly = true))
        val kept = CastQueuePlan.afterFilter(feed, "clip1", 3400, paused = true)
        assertEquals(CastQueuePlan.Start(0, 3400, true), kept)
        val moved = CastQueuePlan.afterFilter(feed, "clip2", 3400, paused = false)
        assertEquals(CastQueuePlan.Start(1, 0, false), moved)
        val filtered = feed.items.value
        val queued = CastQueuePlan.nextIndices(requireNotNull(moved).index, filtered.size, feed.exhausted.value)
        assertEquals(listOf("clip3", "clip4", "clip1"), queued.take(3).map { filtered[it].id })
        assertTrue(queued.none { filtered[it].hasAudio == false })
        feed.setFilter(ClipFilter(minSec = 10))
        assertNull(CastQueuePlan.afterFilter(feed, "clip1", 3400, paused = true))
        feed.setFilter(ClipFilter())
        assertEquals(CastQueuePlan.Start(3, 1500, false), CastQueuePlan.afterFilter(feed, "clip3", 1500, false))
    }

    @Test
    fun topsUpOnlyWhenTheQueueRunsLow() {
        assertFalse(CastQueuePlan.needsMore(currentSeq = 0, nextSeq = 12))
        assertFalse(CastQueuePlan.needsMore(currentSeq = 7, nextSeq = 12))
        assertTrue(CastQueuePlan.needsMore(currentSeq = 8, nextSeq = 12))
        assertTrue(CastQueuePlan.needsMore(currentSeq = 11, nextSeq = 12))
    }

    @Test
    fun waitsForMoreItemsWhileTheFeedIsStillLoading() {
        assertNull(CastQueuePlan.feedIndex(seq = 40, feedSize = 40, exhausted = false))
        assertEquals((30 until 40).toList(), CastQueuePlan.nextIndices(30, 40, exhausted = false))
    }

    @Test
    fun loopsAFinishedFeedInsteadOfStopping() {
        assertEquals(0, CastQueuePlan.feedIndex(seq = 40, feedSize = 40, exhausted = true))
        assertEquals(
            listOf(38, 39, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9),
            CastQueuePlan.nextIndices(38, 40, exhausted = true),
        )
    }

    @Test
    fun loopsAFeedShorterThanOneBatch() {
        assertEquals(12, CastQueuePlan.nextIndices(0, 3, exhausted = true).size)
        assertEquals(listOf(0, 1, 2, 0), CastQueuePlan.nextIndices(0, 3, exhausted = true).take(4))
    }

    @Test
    fun anEmptyFeedQueuesNothing() {
        assertTrue(CastQueuePlan.nextIndices(0, 0, exhausted = true).isEmpty())
    }

    @Test
    fun dropsOnlyClipsWellBehindThePlayhead() {
        assertEquals(listOf(5, 6), CastQueuePlan.staleSeqs(listOf(5, 6, 7, 8, 9, 10, 11), 10))
        assertTrue(CastQueuePlan.staleSeqs(listOf(9, 10, 11), 10).isEmpty())
    }
}
