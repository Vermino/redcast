package com.oak404.redcast.sync

import org.json.JSONObject

/**
 * Vibe tracks made ahead of time by `tools/vibetracks/build_tracks.py`, a
 * slower and closer reading of each clip than the phone can do before it
 * plays. For now they ship in the app ([ASSET]); a clip without one falls
 * back to the live sound or motion reading.
 */
class PreparedTracks(private val load: () -> String?) {

    private val tracks: Map<String, MotionTimeline> by lazy {
        runCatching { load()?.let(::parse) }.getOrNull().orEmpty()
    }

    operator fun get(id: String): MotionTimeline? = tracks[id]

    val size: Int get() = tracks.size

    companion object {
        const val ASSET = "vibetracks.json"

        /** Tracks file: `{"v":1,"tracks":{"<id>":{"step":50,"bpm":96,"levels":[0..100,...]}}}`. */
        fun parse(text: String): Map<String, MotionTimeline> {
            val all = JSONObject(text).optJSONObject("tracks") ?: return emptyMap()
            val out = HashMap<String, MotionTimeline>(all.length())
            for (id in all.keys()) {
                val track = all.getJSONObject(id)
                // Built at the timeline's own step; anything else is from a newer builder.
                if (track.optLong("step") != MotionTimeline.STEP_MS) continue
                val raw = track.getJSONArray("levels")
                val levels = FloatArray(raw.length()) { (raw.getInt(it) / 100f).coerceIn(0f, 1f) }
                val bpm = if (track.isNull("bpm")) null else track.optInt("bpm").takeIf { it > 0 }
                if (levels.isNotEmpty()) out[id] = MotionTimeline(levels, bpm)
            }
            return out
        }
    }
}
