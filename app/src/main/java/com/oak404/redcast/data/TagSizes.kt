package com.oak404.redcast.data

import android.content.SharedPreferences
import java.util.concurrent.ConcurrentHashMap

/**
 * How many clips carry each tag, for "more like this". Sizes barely move, so they are kept on
 * the phone in [prefs] (a file of their own) for [maxAgeSec], and only asked for again after.
 * Without [prefs] they last the session.
 */
class TagSizes(
    private val prefs: SharedPreferences? = null,
    private val nowSec: () -> Long = { System.currentTimeMillis() / 1000 },
    private val maxAgeSec: Long = MAX_AGE_SEC,
) {

    // Read on first use, off whatever thread built the app's objects.
    private val sizes: ConcurrentHashMap<String, Long> by lazy {
        val oldest = nowSec() - maxAgeSec
        ConcurrentHashMap<String, Long>().also { map ->
            prefs?.all?.forEach { (tag, value) ->
                val (size, savedAt) = (value as? String)?.split(',')?.mapNotNull { it.toLongOrNull() }
                    ?.takeIf { it.size == 2 } ?: return@forEach
                if (savedAt >= oldest) map[tag] = size
            }
        }
    }

    operator fun get(tag: String): Long? = sizes[tag]

    operator fun contains(tag: String): Boolean = sizes.containsKey(tag)

    operator fun set(tag: String, size: Long) {
        sizes[tag] = size
        prefs?.edit()?.putString(tag, "$size,${nowSec()}")?.apply()
    }

    /** The sizes known now, for ranking. */
    fun snapshot(): Map<String, Long> = HashMap(sizes)

    private companion object {
        const val MAX_AGE_SEC = 14L * 24 * 3600
    }
}
