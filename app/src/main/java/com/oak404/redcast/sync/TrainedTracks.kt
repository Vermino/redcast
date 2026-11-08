package com.oak404.redcast.sync

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * A clip's toy track as the viewer pressed it out in train mode: one level 0-9 per
 * [MotionTimeline.STEP_MS], or '.' where nothing was recorded yet.
 */
data class TrainedTrack(
    val gifId: String,
    val creator: String,
    val levels: String,
    /** The levels as they were last sent, so a sent track isn't sent again until it changes. */
    val sent: String = "",
) {
    /** How much of the clip has been pressed out, 0-1. */
    val covered: Float get() = if (levels.isEmpty()) 0f else levels.count { it != '.' }.toFloat() / levels.length

    /** Something pressed out that hasn't been sent as it is now. */
    val unsent: Boolean get() = covered > 0f && levels != sent

    /** As a timeline the toy can follow; unrecorded steps are still. */
    fun timeline(): MotionTimeline = MotionTimeline(
        FloatArray(levels.length) { i -> levels[i].digitToIntOrNull()?.div(9f) ?: 0f },
        null,
    )

    companion object {
        /** Writes [level] (0-1) at [positionMs] into [levels], growing it to fit. */
        fun record(levels: String, positionMs: Long, level: Float, lengthMs: Long): String {
            val steps = (lengthMs / MotionTimeline.STEP_MS).toInt().coerceAtLeast(1)
            val chars = (if (levels.length < steps) levels.padEnd(steps, '.') else levels).toCharArray()
            val index = (positionMs / MotionTimeline.STEP_MS).toInt()
            if (index !in chars.indices) return String(chars)
            chars[index] = ('0' + (level.coerceIn(0f, 1f) * 9).toInt().coerceIn(0, 9))
            return String(chars)
        }
    }
}

/** Trained tracks kept on the phone: the toy follows them, and they're sent with the toy feedback. */
class TrainedTracks(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("trained_tracks", Context.MODE_PRIVATE)

    private val _tracks = MutableStateFlow(read())
    val tracks: StateFlow<Map<String, TrainedTrack>> = _tracks.asStateFlow()

    operator fun get(gifId: String): TrainedTrack? = _tracks.value[gifId]

    /** Records [level] for the moment just played. Kept in memory; [save] writes it out. */
    fun record(gifId: String, creator: String, positionMs: Long, level: Float, lengthMs: Long) {
        val before = _tracks.value[gifId]
        val levels = TrainedTrack.record(before?.levels.orEmpty(), positionMs, level, lengthMs)
        if (levels != before?.levels) {
            _tracks.value = _tracks.value + (gifId to TrainedTrack(gifId, creator, levels, before?.sent.orEmpty()))
        }
    }

    fun save() {
        val all = JSONObject()
        _tracks.value.values.forEach {
            all.put(it.gifId, JSONObject().put("creator", it.creator).put("levels", it.levels).put("sent", it.sent))
        }
        prefs.edit().putString(KEY, all.toString()).apply()
    }

    /**
     * These tracks were sent as they are now. They stay on the phone, so the toy keeps following
     * them, but aren't sent again until they change.
     */
    fun markSent(sent: Collection<TrainedTrack>) {
        _tracks.value = _tracks.value + sent.mapNotNull { track -> _tracks.value[track.gifId]?.let { it.gifId to it.copy(sent = track.levels) } }
        save()
    }

    fun remove(gifIds: Collection<String>) {
        _tracks.value = _tracks.value - gifIds.toSet()
        save()
    }

    fun clear() {
        _tracks.value = emptyMap()
        save()
    }

    private fun read(): Map<String, TrainedTrack> = runCatching {
        val all = JSONObject(prefs.getString(KEY, "{}") ?: "{}")
        all.keys().asSequence().associateWith { id ->
            val one = all.getJSONObject(id)
            TrainedTrack(id, one.optString("creator"), one.optString("levels"), one.optString("sent"))
        }
    }.getOrDefault(emptyMap())

    companion object {
        private const val KEY = "tracks"
    }
}
