package com.oak404.redcast.sync

import com.oak404.redcast.data.Gif
import com.oak404.redcast.data.parseGif
import org.json.JSONObject

/**
 * Vibe tracks made ahead of time by `tools/vibetracks/build_tracks.py`, a
 * slower and closer reading of each clip than the phone can do before it
 * plays. For now they ship in the app ([ASSET]); a clip without one falls
 * back to the live sound or motion reading.
 */
class PreparedTracks(private val load: () -> String?) {

    private val file: JSONObject? by lazy { runCatching { load()?.let(::JSONObject) }.getOrNull() }

    private val tracks: Map<String, MotionTimeline> by lazy {
        runCatching { file?.let(::parse) }.getOrNull().orEmpty()
    }

    /** Clips picked to try the tracks on, for a list in the app, or null. */
    val testList: TestList? by lazy { runCatching { file?.let(::parseTestList) }.getOrNull() }

    operator fun get(id: String): MotionTimeline? = tracks[id]

    val size: Int get() = tracks.size

    companion object {
        const val ASSET = "vibetracks.json"

        /** Tracks file: `{"v":1,"tracks":{"<id>":{"step":50,"bpm":96,"levels":[0..100,...]}}}`. */
        fun parse(text: String): Map<String, MotionTimeline> = parse(JSONObject(text))

        fun parse(json: JSONObject): Map<String, MotionTimeline> {
            val all = json.optJSONObject("tracks") ?: return emptyMap()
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

        /** `"testList":{"name":"Toy test","gifs":[<API gif>,...]}`, stamped with the file's build time. */
        fun parseTestList(json: JSONObject): TestList? {
            val list = json.optJSONObject("testList") ?: return null
            val raw = list.optJSONArray("gifs") ?: return null
            val gifs = (0 until raw.length()).mapNotNull { parseGif(raw.getJSONObject(it)) }
            val name = list.optString("name").ifEmpty { return null }
            return if (gifs.isEmpty()) null else TestList(name, gifs, json.optLong("built"))
        }
    }

    data class TestList(val name: String, val gifs: List<Gif>, val built: Long)
}
