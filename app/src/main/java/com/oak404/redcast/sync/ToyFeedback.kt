package com.oak404.redcast.sync

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What the person said about how the toy felt at one moment of a clip. */
data class FeedbackEntry(
    val gifId: String,
    val creator: String,
    val positionMs: Long,
    val label: String,
    /** Toy level when they tapped, out of [ceiling]. */
    val level: Int,
    val ceiling: Int,
    /** The 0-1 intensity the toy was being fed, if it was running. */
    val intensity: Float?,
    val source: String?,
    val bpm: Int?,
    val note: String = "",
    /** With several toys or motors: what each was sent, e.g. "Lush 6 · Edge 6/3". */
    val toys: String = "",
    val atMs: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("gif", gifId).put("creator", creator).put("pos", positionMs).put("label", label)
        .put("level", level).put("ceiling", ceiling).put("intensity", intensity?.toDouble() ?: JSONObject.NULL)
        .put("source", source ?: JSONObject.NULL).put("bpm", bpm ?: JSONObject.NULL)
        .put("note", note).put("toys", toys).put("at", atMs)

    companion object {
        fun from(json: JSONObject) = FeedbackEntry(
            gifId = json.getString("gif"),
            creator = json.optString("creator"),
            positionMs = json.optLong("pos"),
            label = json.optString("label"),
            level = json.optInt("level"),
            ceiling = json.optInt("ceiling"),
            intensity = if (json.isNull("intensity")) null else json.optDouble("intensity").toFloat(),
            source = json.optString("source").takeIf { !json.isNull("source") && it.isNotEmpty() },
            bpm = if (json.isNull("bpm")) null else json.optInt("bpm"),
            note = json.optString("note"),
            toys = json.optString("toys"),
            atMs = json.optLong("at"),
        )
    }
}

/**
 * Toy feedback taken on the phone during a test session, kept on the device until it's shared.
 * The labels are the ones the dev overlay offers.
 */
class ToyFeedback(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("toy_feedback", Context.MODE_PRIVATE)

    private val _entries = MutableStateFlow(read())
    val entries: StateFlow<List<FeedbackEntry>> = _entries.asStateFlow()

    fun add(entry: FeedbackEntry) = save(_entries.value + entry)

    /** Takes back the latest entry, for a mistaken tap. */
    fun undo() = save(_entries.value.dropLast(1))

    fun clear() = save(emptyList())

    /** Drops the oldest [count] entries, once they've been filed. */
    fun removeFirst(count: Int) = save(_entries.value.drop(count))

    private fun save(list: List<FeedbackEntry>) {
        _entries.value = list
        prefs.edit().putString(KEY, JSONArray().also { array -> list.forEach { array.put(it.toJson()) } }.toString()).apply()
    }

    private fun read(): List<FeedbackEntry> = runCatching {
        val array = JSONArray(prefs.getString(KEY, "[]"))
        (0 until array.length()).map { FeedbackEntry.from(array.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    companion object {
        private const val KEY = "entries"
        val LABELS = listOf("Good", "Too strong", "Too weak", "Off-beat", "Should stop", "Should go")
    }
}

/** A plain-text report, grouped by clip in the order they were tested, to paste into a chat. */
fun feedbackReport(entries: List<FeedbackEntry>, version: String): String {
    val day = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
    val out = StringBuilder("Redcast toy feedback, build $version, ${day.format(Date())}\n")
    entries.groupBy { it.gifId }.forEach { (gifId, list) ->
        out.append("\n").append(list.first().creator.ifEmpty { "?" }).append(" (").append(gifId).append(")\n")
        list.forEach { e ->
            out.append("- ").append(clock(e.positionMs)).append(" ").append(e.label)
            out.append(" | toy ").append(e.level).append("/").append(e.ceiling)
            e.intensity?.let { out.append(", track ").append(String.format(Locale.US, "%.1f", it * 10)).append("/10") }
            e.source?.let { out.append(", ").append(it) }
            e.bpm?.let { out.append(" ").append(it).append("/min") }
            if (e.toys.isNotBlank()) out.append(" | ").append(e.toys)
            if (e.note.isNotBlank()) out.append(" | \"").append(e.note.trim()).append("\"")
            out.append("\n")
        }
    }
    return out.toString()
}

fun clock(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(s / 60, s % 60)
}
