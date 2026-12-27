package com.oak404.redcast.cast

import com.oak404.redcast.data.Feed

/**
 * Decides what the receiver's queue should hold.
 *
 * The receiver only ever gets a short window of the feed. Queue items carry a sequence number
 * that keeps counting past the end of the feed, so a finished feed loops instead of stopping
 * the TV, and the window is topped up as playback moves through it.
 */
internal object CastQueuePlan {

    const val BATCH_SIZE = 12
    private const val LOW_WATER = 4
    private const val KEEP_BEHIND = 3

    data class Start(val index: Int, val positionMs: Long, val paused: Boolean)

    /** Referring to a clip by its old queue number would jump after filtering. */
    fun afterFilter(
        feed: Feed, currentId: String?, positionMs: Long, paused: Boolean, previousIds: List<String> = emptyList(),
    ): Start? {
        val ids = feed.items.value.map { it.id }
        if (ids.isEmpty()) return null
        // Reconciliation can remove the item from Feed's underlying order too.
        // Locate its first surviving successor using the pre-retry snapshot.
        val previous = previousIds.indexOf(currentId)
        val index = if (previous >= 0 && currentId !in ids) {
            val positions = ids.withIndex().associate { it.value to it.index }
            previousIds.drop(previous + 1).firstNotNullOfOrNull { positions[it] }
                ?: previousIds.take(previous).asReversed().firstNotNullOfOrNull { positions[it] }
                ?: 0
        } else feed.placeOf(currentId, ids)
        val position = if (ids[index] == currentId) positionMs.coerceAtLeast(0) else 0L
        return Start(index, position, paused)
    }

    fun needsMore(currentSeq: Int, nextSeq: Int): Boolean = nextSeq - currentSeq - 1 < LOW_WATER

    /** Feed index for [seq], or null when the feed hasn't loaded that far. */
    fun feedIndex(seq: Int, feedSize: Int, exhausted: Boolean): Int? = when {
        feedSize == 0 -> null
        seq < feedSize -> seq
        exhausted -> seq % feedSize
        else -> null
    }

    /** The run of feed indices that can be queued starting at [fromSeq]. */
    fun nextIndices(fromSeq: Int, feedSize: Int, exhausted: Boolean): List<Int> = buildList {
        for (seq in fromSeq until fromSeq + BATCH_SIZE) {
            add(feedIndex(seq, feedSize, exhausted) ?: break)
        }
    }

    /** Played items worth dropping so the queue doesn't grow through a long session. */
    fun staleSeqs(queuedSeqs: List<Int>, currentSeq: Int): List<Int> =
        queuedSeqs.filter { it < currentSeq - KEEP_BEHIND }
}

/**
 * A load already sent to the TV can arrive after a newer filter makes the feed empty.
 * Keep the generations actually sent in this session, including those still in flight.
 */
internal class ReceiverQueues {
    private val sent = mutableSetOf<Long>()
    private var invalidatedThrough = -1L
    private var stopping: Long? = null
    private var foreign = false
    private var repeatPending: Long? = null

    fun sent(generation: Long) {
        sent += generation
        // queueLoad includes the latest preference.
        repeatPending = null
    }

    fun owns(generation: Long) = generation in sent && !invalid(generation)

    /** Acknowledgements are allowed to edit only the item we kept or the new tail. */
    fun canFinishEdit(playing: ReceiverItem?, kept: ReceiverItem?, edit: Long): Boolean =
        !foreign && playing != null && owns(playing.generation) &&
            (playing == kept || playing.generation == edit)

    fun mayRecover(playing: ReceiverItem?): Boolean = !foreign && playing != null && owns(playing.generation)

    fun requestRepeat(generation: Long) {
        repeatPending = generation
    }

    fun takeRepeat(active: Long?): Boolean {
        if (active == null || repeatPending != active || active !in sent || invalid(active) || foreign) return false
        repeatPending = null
        return true
    }

    /** A gap between items belongs to the last known sender, never to a stale anchor. */
    fun observe(hasItem: Boolean, generation: Long?): Boolean {
        if (hasItem) foreign = generation == null || generation !in sent
        return !foreign
    }

    fun invalidate(generation: Long) {
        invalidatedThrough = generation
    }

    /** Never stop another sender's content, or send another stop on a repeated status. */
    fun shouldStop(generation: Long?): Boolean {
        if (generation == null || generation !in sent || generation > invalidatedThrough || generation == stopping) {
            return false
        }
        stopping = generation
        return true
    }

    fun invalid(generation: Long?) = generation != null && generation in sent && generation <= invalidatedThrough
}
