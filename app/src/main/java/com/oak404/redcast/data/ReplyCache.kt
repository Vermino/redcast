package com.oak404.redcast.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.cancellation.CancellationException

/**
 * Recent API replies, kept for a few minutes in memory, so reopening a tab or a creator asks
 * the site nothing new. A request identical to one already on its way waits for that one
 * instead of going out again.
 */
internal class ReplyCache(private val nowMs: () -> Long, private val maxEntries: Int = MAX_ENTRIES) {

    private class Entry(val value: Any, val expiresAtMs: Long)

    private val lock = Any()
    private val entries = object : LinkedHashMap<String, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > maxEntries
    }
    private val loading = HashMap<String, CompletableDeferred<Any>>()

    /**
     * [key]'s reply if one younger than [ttlMs] is kept, else [load]'s, which is then kept.
     * [fresh] skips what is kept (but still joins a request on its way and keeps the result).
     */
    @Suppress("UNCHECKED_CAST")
    suspend fun <T : Any> get(key: String, ttlMs: Long, fresh: Boolean = false, load: suspend () -> T): T {
        while (true) {
            val pending: CompletableDeferred<Any>
            val mine: Boolean
            synchronized(lock) {
                if (!fresh) entries[key]?.takeIf { it.expiresAtMs > nowMs() }?.let { return it.value as T }
                val existing = loading[key]
                mine = existing == null
                pending = existing ?: CompletableDeferred<Any>().also { loading[key] = it }
            }
            if (!mine) {
                try {
                    return pending.await() as T
                } catch (e: CancellationException) {
                    // The request we joined was given up by whoever sent it; send our own,
                    // unless it is us who has been cancelled.
                    currentCoroutineContext().ensureActive()
                    continue
                }
            }
            try {
                val value = load()
                synchronized(lock) {
                    entries[key] = Entry(value, nowMs() + ttlMs)
                    loading.remove(key)
                }
                pending.complete(value)
                return value
            } catch (t: Throwable) {
                synchronized(lock) { loading.remove(key) }
                pending.completeExceptionally(t)
                throw t
            }
        }
    }

    fun clear() = synchronized(lock) { entries.clear() }

    private companion object {
        const val MAX_ENTRIES = 300
    }
}
